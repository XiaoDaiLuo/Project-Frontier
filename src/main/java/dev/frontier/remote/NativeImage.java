package dev.frontier.remote;

import dev.frontier.industry.Catalog;
import dev.frontier.industry.RemoteIndustry;
import dev.frontier.remote.mixin.LineTimers;
import java.util.UUID;
import net.minecraft.core.HolderLookup;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.nbt.Tag;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.block.EntityBlock;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import net.neoforged.neoforge.fluids.FluidStack;
import static dev.frontier.remote.Unit.check;

/** Converts a native BE image into one canonical working balance. No immutable
 * preimage remains spendable in the team account after conversion. */
final class NativeImage {
    private NativeImage() {}
    static final int SECTION = 216;

    static Unit read(ServerLevel level, UUID team, CompoundTag page, BlockEntity entity) {
        var lookup = level.registryAccess();
        var nativeTag = entity.saveWithoutMetadata(lookup);
        check(!nativeTag.getBoolean("paused"), "请先解除机器暂停");
        check(!nativeTag.contains("LootTable") && !nativeTag.contains("Lock") &&
                !nativeTag.contains("neoforge:attachments"), "带有外部库存或锁定数据的设备，只能留在现场");
        String name = page.getString("Type");
        var kind = Unit.kind(name);
        if (kind == Unit.Kind.MILL) {
            var list = Catalog.list(name);
            int index = nativeTag.getInt("locked");
            check(index >= 0 && index < list.size(), "请先在机器面板固定工艺");
            var op = list.get(index);
            page.putString("Recipe",op.presetKey());
            page.putInt("Time",op.ticks);
            page.putInt("Watts",op.basePower());
        }
        if (kind == Unit.Kind.DRILL) {
            int phase = Math.floorMod(entity.getBlockPos().hashCode(),5);
            page.putInt("Pulse",5 - Math.floorMod(level.getGameTime()+phase,5));
        }
        if (kind == Unit.Kind.BELT || kind == Unit.Kind.PIPE || kind == Unit.Kind.TANK || kind == Unit.Kind.PUMP) {
            int travel = RemoteIndustry.travel(entity,level.getGameTime());
            if (kind == Unit.Kind.PUMP) {
                long due = ((LineTimers)entity).frontier$waterWait();
                page.putInt("Water",Math.clamp(due-level.getGameTime(),0,20));
            }
            if (kind != Unit.Kind.BELT) travel = Math.clamp(((LineTimers)entity).frontier$ready()-level.getGameTime(),0,4);
            page.putInt("Wait", nativeTag.contains("Travel") ? nativeTag.getByte("Travel") : travel);
            nativeTag.remove("Travel");
        }
        page.put("Native",nativeTag);
        page.put("Slots",new CompoundTag());
        var u = new Unit(team,page);
        String energy = u.grid() ? "GridEnergy" : "energy";
        page.putInt("FE",nativeTag.getInt(energy));
        nativeTag.remove(energy);
        switch (kind) {
            case SOURCE -> readOne(u,lookup,"Fuel");
            case DRILL -> readOne(u,lookup,"output");
            case BELT -> readOne(u,lookup,"packet");
            case MILL -> {
                var inv = nativeTag.getCompound("inventory");
                check(inv.getInt("Size") == 9,"机器物品槽数量异常");
                readPage(u.work.stock,lookup,inv,0,9,true);
                nativeTag.remove("inventory");
                readTank(u,lookup,"input","In");
                readTank(u,lookup,"output","Out");
            }
            case PIPE,TANK,PUMP -> readTank(u,lookup,"reservoir","Tank");
            case BOX -> {
                check(RemoteIndustry.storage(entity),"工业箱类型不对");
                for (int start = 0; start < u.work.stock.size; start += SECTION) {
                    String key = "Bay" + start;
                    if (start != 0 && !nativeTag.contains(key)) continue;
                    var section = start == 0 ? nativeTag : nativeTag.getCompound(key);
                    readPage(u.work.stock,lookup,section,start,Math.min(SECTION,u.work.stock.size-start),false);
                    nativeTag.remove(start == 0 ? "Items" : key);
                }
            }
            default -> { }
        }
        u.verify();
        return u;
    }

    private static void readOne(Unit u, HolderLookup.Provider lookup, String key) {
        if (u.work.data.contains(key)) {
            readStack(u.work.stock,lookup,0,u.work.data.getCompound(key));
            u.work.data.remove(key);
        }
    }
    private static void readStack(Stock stock, HolderLookup.Provider lookup, int slot, CompoundTag value) {
        ItemStack s = ItemStack.parseOptional(lookup,value);
        check(!s.isEmpty() && !value.contains("components") && s.getComponentsPatch().isEmpty()
                && s.getCount() <= s.getMaxStackSize() && stock.count(slot) == 0,"特殊物品或槽位重复 " + slot);
        String id = BuiltInRegistries.ITEM.getKey(s.getItem()).toString();
        check(value.getString("id").equals(id),"登记的物品变了");
        stock.add(slot,id,s.getCount(),Goods.max(id));
    }
    static void readPage(Stock stock, HolderLookup.Provider lookup, CompoundTag page, int start, int size, boolean wide) {
        check(page.contains("Items",Tag.TAG_LIST),"找不到物品记录");
        var list = page.getList("Items",Tag.TAG_COMPOUND);
        check(list.size() == ((ListTag)page.get("Items")).size(),"物品记录损坏");
        for (int i=0; i<list.size(); i++) {
            var value = list.getCompound(i);
            check(value.contains("Slot",wide ? Tag.TAG_INT : Tag.TAG_BYTE),"物品槽记录错误");
            int local = wide ? value.getInt("Slot") : Byte.toUnsignedInt(value.getByte("Slot"));
            check(local >= 0 && local < size,"储物范围超出上限");
            readStack(stock,lookup,start+local,value);
        }
    }
    private static void readTank(Unit u, HolderLookup.Provider lookup, String key, String target) {
        check(u.work.data.contains(key,Tag.TAG_COMPOUND),"找不到液体储罐记录");
        var tank = u.work.data.getCompound(key);
        if (!tank.isEmpty()) {
            FluidStack fluid = FluidStack.parseOptional(lookup,tank.getCompound("Fluid"));
            check(!fluid.isEmpty() && fluid.getComponentsPatch().isEmpty(),"不支持这种液体");
            String id = BuiltInRegistries.FLUID.getKey(fluid.getFluid()).toString();
            u.work.fill(target,id,fluid.getAmount(),Integer.MAX_VALUE,false);
        }
        u.work.data.remove(key);
    }

    private static void writeTank(Work w, CompoundTag tag, HolderLookup.Provider lookup, String key, String source) {
        var tank = new CompoundTag();
        if (w.volume(source) > 0) {
            var fluid = BuiltInRegistries.FLUID.getOptional(ResourceLocation.parse(w.liquid(source))).orElseThrow();
            tank.put("Fluid",new FluidStack(fluid,w.volume(source)).save(lookup));
        }
        tag.put(key,tank);
    }
    static CompoundTag writePage(Stock stock, HolderLookup.Provider lookup, int start, int size, boolean wide) {
        var page = new CompoundTag();
        var list = new ListTag();
        for (int n = 0; n < size; n++) {
            int slot = start+n;
            if (stock.count(slot) == 0) continue;
            var item = new CompoundTag();
            if (wide) item.putInt("Slot",n);
            else item.putByte("Slot",(byte)n);
            list.add(Goods.stack(stock.key(slot),stock.count(slot)).save(lookup,item));
        }
        page.put("Items",list);
        if (wide) page.putInt("Size",size);
        return page;
    }

    static CompoundTag write(Unit u, HolderLookup.Provider lookup) {
        u.verify();
        Work w = u.work;
        var tag = w.data.copy();
        if (u.grid()) {
            if (w.energy() > 0) tag.putInt("GridEnergy",w.energy());
        } else if (w.capacity > 0) tag.putInt("energy",w.energy());
        switch (u.kind) {
            case DRILL,SOURCE,BELT -> {
                if (w.stock.count(0) > 0) {
                    String key = u.kind == Unit.Kind.DRILL ? "output" : u.grid() ? "Fuel" : "packet";
                    tag.put(key,Goods.stack(w.stock.key(0),w.stock.count(0)).save(lookup));
                    if (u.name.endsWith("belt")) tag.putByte("Travel",(byte)Math.max(1,u.page.getInt("Wait")));
                }
            }
            case BOX -> {
                for (int start = 0; start < w.stock.size; start += SECTION) {
                    var page = writePage(w.stock,lookup,start,Math.min(SECTION,w.stock.size-start),false);
                    if (start == 0) tag.put("Items",page.get("Items"));
                    else if (!page.getList("Items",Tag.TAG_COMPOUND).isEmpty()) tag.put("Bay"+start,page);
                }
            }
            case MILL -> {
                // A native batch may carry real component-bearing receipts. Preserve
                // those exactly. M4 starts only plain inputs and can reconstruct its
                // receipt when returning a still-unfinished batch to the machine.
                if (tag.getBoolean("TechConsumed") && !tag.contains("TechHeld")) {
                    var op = Catalog.list(u.name).get(tag.getInt("current"));
                    var held = new ListTag();
                    for (var part : op.inputs) if (!op.retains(part)) held.add(part.stack().save(lookup));
                    if (!held.isEmpty()) tag.put("TechHeld",held);
                }
                tag.put("inventory",writePage(w.stock,lookup,0,9,true));
                writeTank(w,tag,lookup,"input","In");
                writeTank(w,tag,lookup,"output","Out");
            }
            case TANK,PIPE,PUMP -> writeTank(w,tag,lookup,"reservoir","Tank");
            default -> { }
        }
        return tag;
    }

    /** Recreate, decode and re-encode before granting ownership. Native lines
     * start their relative travel timer in onLoad, not in loadAdditional. */
    static BlockEntity restore(Unit unit, ServerLevel level, BlockState state) {
        var lookup = level.registryAccess();
        var entity = ((EntityBlock)state.getBlock()).newBlockEntity(unit.pos,state);
        check(entity != null,"无法把设备恢复原样");
        var expected = write(unit,lookup);
        entity.loadWithComponents(expected.copy(),lookup);
        if (entity instanceof LineTimers line) {
            line.frontier$resumeDelay(Math.max(1,unit.page.getInt("Wait")));
            if (unit.kind == Unit.Kind.PUMP) line.frontier$waterWait(level.getGameTime()+unit.page.getInt("Water"));
        }
        var actual = entity.saveWithoutMetadata(lookup);
        if (unit.kind == Unit.Kind.BELT) {
            actual.remove("Travel");
            expected.remove("Travel");
        }
        check(actual.equals(expected),"原设备装不下全部东西，仍留在托管中");
        return entity;
    }
}
