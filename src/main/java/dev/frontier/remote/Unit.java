package dev.frontier.remote;

import dev.frontier.core.IndustryLedger;
import dev.frontier.field.Seam;
import dev.frontier.industry.Catalog;
import dev.frontier.industry.Mill;
import dev.frontier.tech.Commissioning;
import dev.frontier.tech.Technology;
import java.util.*;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.Tag;
import net.minecraft.server.MinecraftServer;
import net.minecraft.world.item.crafting.RecipeType;
import net.minecraft.world.level.ChunkPos;

/** Reconstructible indexes and rules only. The balances are in page, never in a BE mirror. */
final class Unit {
    enum Kind { MILL, DRILL, SOURCE, STORE, BOX, BELT, PIPE, TANK, PUMP, BENCH, UPLOAD }
    final UUID id;
    UUID team;
    final BlockPos pos, inlet, outlet;
    final Map<BlockPos, String> cells = new LinkedHashMap<>();
    final Map<BlockPos, Mill.Port> hatches = new HashMap<>();
    final Map<Long, Long> claims = new HashMap<>();
    final List<Mill.Port> sockets = new ArrayList<>();
    final String name;
    final Kind kind;
    final Direction face;
    final CompoundTag page;
    final Work work;
    final int batch, speed, slope;
    final boolean formed, mirrored;
    private Catalog.Process process;
    private Work.Recipe recipe;
    private Work.Part ore;
    private Seam seam;
    private int period;
    boolean ready;
    int sampleTick = -1;

    static void check(boolean ok, String error) {
        if (!ok) throw new IllegalArgumentException(error);
    }

    static Kind kind(String name) {
        if (Catalog.DATA.machines.containsKey(name)) return Kind.MILL;
        return switch (name) {
            case "drill","turbo_drill" -> Kind.DRILL;
            case "hearth_generator","fuel_turbine","fusion_core" -> Kind.SOURCE;
            case "accumulator","matrix_bank" -> Kind.STORE;
            case "industrial_crate","freight_container" -> Kind.BOX;
            case "belt","fast_belt","express_belt","sorter","meter","splitter","merger" -> Kind.BELT;
            case "pipe","manifold" -> Kind.PIPE;
            case "tank" -> Kind.TANK;
            case "pump" -> Kind.PUMP;
            case "trial_bench" -> Kind.BENCH;
            case "upload_port" -> Kind.UPLOAD;
            default -> throw new IllegalArgumentException("这种设备只能在现场运行 " + name);
        };
    }

    Unit(UUID team, CompoundTag page) {
        this.team = team;
        this.page = page;
        check(page.getInt("Version") == 1 && page.hasUUID("Id") && page.contains("Base",Tag.TAG_LONG)
                && page.getLong("Epoch") > 0 && page.hasUUID("World"), "登记数据版本不对");
        id = page.getUUID("Id");
        pos = BlockPos.of(page.getLong("Base"));
        name = page.getString("Type");
        kind = kind(name);
        check(external() || page.contains("Native",Tag.TAG_COMPOUND) && page.contains("Slots",Tag.TAG_COMPOUND),
                "找不到设备或库存记录");
        face = Direction.byName(page.getString("Face"));
        check(face != null, "设备方向异常");
        slope = page.getInt("Slope");
        check(slope == 0 || (slope == -1 || slope == 1) && kind == Kind.BELT && face.getAxis().isHorizontal(),
                "传送带坡度数据无效");
        inlet = slope < 0 ? pos.above() : pos;
        outlet = slope > 0 ? pos.above() : pos;
        formed = page.getBoolean("Formed");
        mirrored = page.getBoolean("Mirrored");
        check(formed == Mill.supports(name) && (formed ? face.getAxis().isHorizontal() : !mirrored), "机器朝向异常");
        var footprint = page.getCompound("Cells");
        var owners = page.getCompound("Claims");
        for (var k : footprint.getAllKeys()) {
            var cell = BlockPos.of(Long.parseLong(k));
            check(k.equals(Long.toString(cell.asLong())) && !footprint.getString(k).isBlank(),"占用位置记录异常");
            cells.put(cell, footprint.getString(k));
            long chunk = ChunkPos.asLong(cell);
            var epoch = owners.getLong(Long.toString(chunk));
            check(epoch > 0, "缺少领地记录");
            claims.put(chunk, epoch);
        }
        check(cells.containsKey(pos) && cells.containsKey(inlet) && cells.containsKey(outlet), "占用位置记录不完整");
        check(owners.size() == claims.size(), "领地记录和占用位置对不上");
        if (formed) {
            check(cells.containsKey(pos.below()), "底座记录不完整");
            // Symmetric footprints can have opposite hatches. Validate every
            // recorded cell before the ledger can run with the site unloaded.
            Mill.states(name,pos,face,false,mirrored).forEach((at,state) ->
                    check(Site.matchesCell(state,cells.get(at)), "机器记录和朝向对不上"));
        }
        if (name.equals("quench") || kind == Kind.PUMP) {
            check(cells.containsKey(pos.below()),"缺少液体源记录");
            for (var side : Direction.values()) if (side != Direction.UP)
                check(cells.containsKey(pos.below().relative(side)),"井壁记录不完整");
        }
        if (external()) check(cells.size() == 1,"接口位置对不上");
        if (formed) for (var h : Mill.ports(name,pos,face,mirrored)) {
            check(cells.containsKey(h.pos()), "机器开口不完整");
            hatches.put(h.pos(),h);
            if (h.role().equals("power")) sockets.add(h);
        }
        batch = switch(name) {
            case "belt" -> 2;
            case "fast_belt" -> 8;
            case "meter" -> page.getCompound("Native").getInt("quota");
            default -> 16;
        };
        speed = switch(name) {
            case "belt" -> 8;
            case "fast_belt" -> 5;
            case "express_belt" -> 3;
            default -> 4;
        };
        work = switch(kind) {
            case DRILL -> new Work(page,1,turbo() ? 80000 : 12000, Integer.MAX_VALUE,0,0);
            case MILL -> {
                int nominal = Catalog.DATA.machines.get(name);
                yield new Work(page,9,Math.max(16000,nominal*300),Math.max(4096,nominal*6),0,0);
            }
            case STORE -> {
                int rate = name.equals("accumulator") ? 4096 : 32768;
                yield new Work(page,0,rate == 4096 ? 4000000 : 64000000,rate,rate,0);
            }
            case SOURCE -> switch(name) {
                case "hearth_generator" -> new Work(page,1,96000,0,256,48);
                case "fuel_turbine" -> new Work(page,1,640000,0,4096,1280);
                default -> new Work(page,1,8192000,0,32768,16384);
            };
            case BOX -> new Work(page,name.equals("industrial_crate") ? 54 : 648,0,0,0,0);
            case PUMP -> new Work(page,0,16000,4096,0,0);
            default -> new Work(page,kind == Kind.BELT ? 1 : 0,0,0,0,0);
        };
        if (!formed && (work.input > 0 || work.output > 0))
            for (var d : Direction.values()) sockets.add(new Mill.Port(pos,d,"power",0));
        if (kind == Kind.MILL) readRecipe();
        if (kind == Kind.DRILL) {
            seam = Seam.valueOf(work.data.getString("seam").toUpperCase(Locale.ROOT));
            period = seam.ticks(turbo(),work.data.getInt("grade"));
            check(period > 0, "钻头不适用");
            ore = new Work.Part(seam.itemId,seam.count,Goods.max(seam.itemId));
        }
    }

    private static Work.Part part(Catalog.Amount a) { return new Work.Part(a.key,a.count,Goods.max(a.key)); }
    private static Work.Part fluid(Catalog.Amount[] list) {
        if (list.length == 0) return null;
        check(list.length == 1 && Goods.liquid(list[0].key), "未知液体");
        return new Work.Part(list[0].key,list[0].count,16000);
    }

    private void readRecipe() {
        var list = Catalog.list(name);
        int i = work.data.getInt("locked");
        check(work.data.contains("locked") && i >= 0 && i < list.size(), "请先固定工艺");
        process = list.get(i);
        String key = process.presetKey();
        check(key.equals(page.getString("Recipe")) && process.ticks == page.getInt("Time")
                && process.basePower() == page.getInt("Watts"), "工艺变了，请到现场重新检查");
        check(process.inputs.length <= 6 && process.outputs.length <= 2, "这个工艺放不进机器的槽位");
        var in = Arrays.stream(process.inputs)
                .map(a -> new Work.Part(a.key,a.count,Goods.max(a.key),process.retains(a))).toList();
        var out = Arrays.stream(process.outputs).map(Unit::part).toList();
        check(in.stream().map(Work.Part::key).distinct().count() == in.size(), "原料记录重复");
        recipe = new Work.Recipe(key,in,out,fluid(process.consume),fluid(process.produce));
    }

    boolean transport() { return kind == Kind.BELT || kind == Kind.PIPE; }
    boolean wet() { return kind == Kind.TANK || kind == Kind.PIPE || kind == Kind.PUMP; }
    boolean external() { return kind == Kind.BENCH || kind == Kind.UPLOAD; }
    boolean turbo() { return name.equals("turbo_drill"); }
    boolean grid() { return kind == Kind.STORE || kind == Kind.SOURCE; }

    // Sparse compound entries are not packed 32-byte records. Reserve the
    // entire fillable capacity, including a margin for maps and typed tags.
    long inventoryBytes() {
        int extra = kind == Kind.MILL ? 2 : wet() || name.equals("meter") || name.equals("sorter") ? 1 : 0;
        // Native receipts can carry item components. Charge their actual NBT
        // footprint against the same team and server limits as visible slots.
        long receipts = work.data.contains("TechHeld") ?
                work.data.getList("TechHeld",Tag.TAG_COMPOUND).sizeInBytes() : 0;
        return 128L + 512L * (work.stock.size + extra) + receipts;
    }
    boolean matches(BlockPos cell, Direction side, String role) {
        if (!formed) return pos.equals(cell) || kind == Kind.BOX && cells.containsKey(cell);
        var h = hatches.get(cell);
        return h != null && h.face() == side && h.role().equals(role);
    }

    int fuel(String id) {
        if (id.isEmpty()) return 0;
        return switch(name) {
            case "hearth_generator" -> {
                if (!id.equals("minecraft:coal") && !id.equals("minecraft:charcoal")) yield 0;
                var s = Goods.stack(id,1);
                yield s.getCraftingRemainingItem().isEmpty() ? s.getBurnTime(RecipeType.SMELTING) : 0;
            }
            case "fuel_turbine" -> id.equals("frontier:fuel_cell") ? 1200 : 0;
            case "fusion_core" -> id.equals("frontier:fusion_cell") ? 6000 : 0;
            default -> 0;
        };
    }

    int inputLimit(String key) {
        if (kind == Kind.MILL) return recipe.inputLimit(key);
        return kind == Kind.BOX || kind == Kind.SOURCE && fuel(key) > 0 ? Goods.max(key) : 0;
    }
    boolean acceptsFluid(String key) {
        return recipe != null && recipe.consume() != null && recipe.consume().key().equals(key);
    }

    int module() {
        return switch(work.stock.key(8)) {
            case "" -> 0;
            case "frontier:drive_module" -> 1;
            case "frontier:efficiency_module" -> 2;
            default -> throw new IllegalArgumentException("未知模块");
        };
    }

    private boolean licensed(MinecraftServer server, String code) {
        return !code.isEmpty() && IndustryLedger.unlocked(server,team,code);
    }

    boolean permitted(MinecraftServer server) {
        var d = work.data;
        if (kind == Kind.MILL) {
            if (d.getBoolean("TechMismatch") || d.getBoolean("TechInvalid") || d.getInt("TechTrial") > 0
                    || !recipe.key().equals(d.getString("TechPreset"))) return false;
            int tier = d.getInt(work.progress() == 0 ? "TechTier" : "TechBatchTier");
            if (d.getInt("TechLimit") > 0 && !licensed(server,"A1")) return false;
            if (tier > 0 && (Technology.scale(name).isEmpty() || !licensed(server,Technology.scale(name)+tier))) return false;
            if (d.getBoolean(work.progress() == 0 ? "TechImprove" : "TechBatchImprove")
                    && !licensed(server,Technology.improvement(process))) return false;
        }
        if (kind == Kind.DRILL && (d.getBoolean("TechImprove") || d.getBoolean("TechBatchImprove"))
                && !licensed(server,"B3")) return false;
        return switch(kind) {
            case MILL -> Technology.allowed(server,team,process,true);
            case DRILL -> Technology.drillAllowed(server,team,turbo(),seam);
            default -> !name.equals("fusion_core") || licensed(server,"D15");
        };
    }

    private Work.Rate next(MinecraftServer server) {
        int tier = work.data.getInt("TechTier");
        String scale = Technology.scale(name);
        if (tier < 1 || tier > 3 || scale.isEmpty() || !licensed(server,scale+tier)) tier = 0;
        boolean improve = work.data.getBoolean("TechImprove") && licensed(server,Technology.improvement(process));
        int module = module();
        var rates = Technology.rates(process,module,improve,tier);
        return new Work.Rate(rates.ticks(),rates.watts(),rates.step(),module,improve,tier);
    }

    void verify() {
        check(work.energy() >= 0 && work.energy() <= work.capacity, "电量数据超出范围");
        check(work.progress() >= 0, "进度数据超出范围");
        check(batch > 0 && batch <= 64, "每批数量要在 1 到 64 之间");
        check(page.getInt("Wait") >= 0 && page.getInt("Wait") <= speed, "运输时间数据无效");
        CompoundTag slots = page.getCompound("Slots");
        for (var slot : slots.getAllKeys()) {
            int i = Integer.parseInt(slot);
            int n = work.stock.count(i);
            var key = work.stock.key(i);
            check(Integer.toString(i).equals(slot) && n > 0 && n <= Goods.max(key), "物品数量异常");
            if (kind == Kind.MILL && i < 6) check(inputLimit(key)>0,"请先取走其他工艺的原料");
            if (kind == Kind.MILL && i == 8) check(n == 1 && module() > 0,"模块数据错误");
            if (kind == Kind.SOURCE) check(fuel(key) > 0,"不支持这种燃料");
            if (kind == Kind.DRILL) check(key.equals(ore.key()),"矿石缓存数据对不上");
            if (kind == Kind.BELT) check(n <= batch,"运输中的货物超过上限");
        }
        var d = work.data;
        if (transport() || wet()) {
            check(d.getInt("cursor") >= 0 && d.getInt("cursor") < 3 && d.getInt("from") >= 0
                    && d.getInt("from") < 6,"运输中货物的数据无效");
            if (kind == Kind.PUMP) check(page.getInt("Water") >= 0 && page.getInt("Water") <= 20,"泵送数据异常");
        }
        if (kind == Kind.DRILL) {
            check(work.progress() < period && page.getInt("Pulse") >= 1 && page.getInt("Pulse") <= 5, "采矿数据异常");
        }
        if (kind == Kind.MILL) {
            check(d.getInt("TechLimit") >= 0 && d.getLong("batches") >= 0,"批次异常");
            check(!d.getBoolean("TechBatchTrial") && !d.getBoolean("TechNextLimit") && !d.getBoolean("TechNextTrial"),
                    "请等本批完成后再托管");
            check(!d.getBoolean("TechConsumed") || work.progress() > 0 && d.getBoolean("TechBatchFixed"),
                    "正在加工，请等本批完成后再托管");
            if (work.progress() > 0) {
                check(d.getInt("current") == d.getInt("locked") && recipe.key().equals(d.getString("TechJob"))
                        && d.getInt("TechModule") == module(), "已换工艺或模块，请等本批完成后再托管");
                var r = Technology.rates(process,module(),d.getBoolean("TechBatchImprove"),d.getInt("TechBatchTier"));
                check(r.ticks() == d.getInt("TechTicks") && r.watts() == d.getInt("TechWatts")
                        && r.step() == d.getInt("TechStep") && work.progress() < r.ticks(), "做到一半的这批，时间或功率变了");
            }
        }
        if (kind == Kind.SOURCE) {
            int left = d.getInt("Burning"), total = d.getInt("Batch");
            check(left >= 0 && left <= total, "燃烧时间数据无效");
            if (left > 0) check(switch(name) {
                case "hearth_generator" -> total == fuel("minecraft:coal") || total == fuel("minecraft:charcoal");
                case "fuel_turbine" -> total == 1200;
                default -> total == 6000;
            }, "剩余燃料无法计算发电量，请先在现场烧完");
        }
        if (d.contains("filter")) check(Goods.allowed(d.getString("filter")), "不支持这个筛选物品");
        if (name.equals("meter")) check(d.contains("filter") && (work.stock.count(0) == 0
                || d.getString("filter").equals(work.stock.key(0))), "请先设定供料目标");
        for (var tank : List.of("In","Out","Tank")) if (page.contains(tank)) {
            int cap = tank.equals("Tank") ? kind == Kind.TANK ? 64000 : kind == Kind.PUMP ? 4000 : 1000 : 16000;
            check(Goods.liquid(work.liquid(tank)) && work.volume(tank) > 0 && work.volume(tank) <= cap, "不支持这种液体");
            if (tank.equals("In")) check(acceptsFluid(work.liquid(tank)), "进来的液体和工艺对不上");
            if (kind == Kind.PUMP) check("minecraft:water".equals(work.liquid(tank)),"水泵内液体异常");
        }
    }

    boolean migrate() {
        boolean changed = false;
        if (work.data.hasUUID("TechTeam") && !work.data.contains("TechPersonal")) {
            work.data.putBoolean("TechPersonal",false);
            changed = true;
        }
        if (kind == Kind.MILL && work.progress() > 0 && !work.data.getBoolean("TechConsumed")
                && work.supplied(recipe)) {
            work.charge(recipe);
            changed = true;
        }
        return changed;
    }

    void follow(UUID holder) {
        team = holder;
        if (page.get("Native") instanceof CompoundTag kept) {
            if (kept.hasUUID("TechTeam")) {
                kept.putUUID("TechTeam",holder);
                kept.putBoolean("TechPersonal",false);
            }
            var extra = kept.getCompound("NeoForgeData");
            if (extra.hasUUID("frontier:builder")) extra.putBoolean("frontier:personal",false);
        }
    }

    long[] bindingEpochs() {
        Set<Long> chunks = new LinkedHashSet<>();
        chunks.add(ChunkPos.asLong(pos));
        if (formed) for (BlockPos cell : Mill.states(name,pos,face,false,mirrored).keySet())
            chunks.add(ChunkPos.asLong(cell));
        return chunks.stream().mapToLong(k -> claims.getOrDefault(k,0L)).toArray();
    }

    Commissioning.Reading reading() {
        var d = work.data;
        int index = d.getInt("locked");
        var options = Catalog.list(name);
        if (page.get("Native") != d || !name.equals(page.getString("Type")) || page.getLong("Base") != pos.asLong()
                || process == null || !d.contains("locked") || index < 0 || index >= options.size()
                || process != options.get(index) || !recipe.key().equals(page.getString("Recipe"))
                || !d.hasUUID("TechTeam")
                || !IndustryLedger.same(d.getUUID("TechTeam"),team)) return null;
        verify();
        String detail = work.status;
        if (work.missing != null) detail += " "+Goods.stack(work.missing,1).getItem().getDescription().getString();
        return work.reading(process.title(),detail);
    }

    void run(MinecraftServer server) {
        if (work.data.getBoolean("paused")) { work.status = "批数做满或已暂停"; return; }
        if (!permitted(server)) { work.status = "还没解锁这个工艺"; return; }
        switch (kind) {
            case SOURCE -> work.generate(work.data.getInt("Burning") > 0 ? 0 : fuel(work.stock.key(0)));
            case PUMP -> work.pump();
            case DRILL -> work.drill(ore, period, turbo(), work.data.getBoolean("TechImprove") && licensed(server,"B3"));
            case MILL -> {
                work.process(recipe, work.progress() == 0 ? next(server) : null);
                sampleTick = server.getTickCount();
            }
            default -> { }
        }
    }
}
