package dev.frontier.remote;

import dev.frontier.core.IndustryLedger;
import dev.frontier.industry.Industry;
import java.util.*;
import net.minecraft.commands.Commands;
import net.minecraft.commands.arguments.UuidArgument;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.network.chat.ClickEvent;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.HoverEvent;
import net.minecraft.network.chat.MutableComponent;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.neoforged.bus.api.EventPriority;
import net.neoforged.bus.api.IEventBus;
import net.neoforged.neoforge.event.RegisterCommandsEvent;
import net.neoforged.neoforge.event.entity.player.PlayerInteractEvent;
import net.neoforged.neoforge.event.level.BlockEvent;
import net.neoforged.neoforge.event.level.ExplosionEvent;
import net.neoforged.neoforge.event.level.PistonEvent;
import static dev.frontier.remote.Unit.check;

/** On-site, two-step handoff. Chat supplies the buttons, never a client position,
 * item count or team UUID. Each request consumes a single short-lived preview. */
final class Control {
    private record Selection(UUID nonce, UUID team, BlockPos click, int expires, List<Unit> units,
                             List<BlockEntity> originals, boolean managed, long generation,
                             long revision, Map<Long,Long> claims) {}
    private record Action(ServerPlayer player, Selection selection, String op) {}
    private record Edge(BlockPos cell, Unit from) {}
    private final Book book;
    private final Map<UUID,Selection> selections = new HashMap<>();
    private final Queue<Action> pending = new ArrayDeque<>();

    Control(Book book) { this.book = book; }

    static void install(IEventBus game) {
        game.addListener(EventPriority.HIGHEST,Control::interact);
        game.addListener(EventPriority.HIGHEST,Control::breaking);
        game.addListener(Control::blast);
        game.addListener(Control::piston);
        game.addListener(Control::commands);
    }
    private static void breaking(BlockEvent.BreakEvent e) {
        if (e.getLevel() instanceof ServerLevel level && RemoteWorks.managed(level,e.getPos())) {
            e.setCanceled(true);
            e.getPlayer().displayClientMessage(Component.literal("§e这台设备正在托管，要先到现场停止托管"),true);
        }
    }
    private static void blast(ExplosionEvent.Detonate e) {
        if (e.getLevel() instanceof ServerLevel level) {
            var b = RemoteWorks.get(level);
            if (b != null) e.getAffectedBlocks().removeIf(b::locked);
        }
    }
    private static void piston(PistonEvent.Pre e) {
        if (!(e.getLevel() instanceof ServerLevel level)) return;
        var b = RemoteWorks.get(level);
        if (b == null || b.index.isEmpty() && b.fences.sealed.isEmpty()) return;
        var r = e.getStructureHelper();
        if (r == null || !r.resolve()) return;
        for (var p : r.getToPush()) if (b.locked(p) || b.locked(p.relative(r.getPushDirection()))) {
            e.setCanceled(true); return;
        }
        if (r.getToDestroy().stream().anyMatch(b::locked)) e.setCanceled(true);
    }

    private static void interact(PlayerInteractEvent.RightClickBlock e) {
        if (!(e.getEntity() instanceof ServerPlayer player)) return;
        var b = RemoteWorks.get(player.serverLevel());
        if (b == null) return;
        BlockPos at = e.getPos().immutable();
        var unit = b.index.get(at);
        if (unit != null && unit.external()) return;
        boolean board = player.isShiftKeyDown() && e.getItemStack().is(Industry.item("control_board"));
        if (!board && !b.locked(at)) return;
        e.setCanceled(true);
        e.setCancellationResult(InteractionResult.SUCCESS);
        if (e.getHand() != InteractionHand.MAIN_HAND) return;
        try {
            if (unit != null) {
                check(IndustryLedger.member(player,unit.team) && b.control.mayView(unit),"已锁定");
                info(player,unit);
                if (!IndustryLedger.manager(player,unit.team)) return;
            }
            b.control.preview(player,at,false);
        } catch (IllegalArgumentException ex) { error(player,ex); }
    }

    private boolean mayView(Unit u) {
        for (var chunk : u.claims.keySet()) {
            if (!IndustryLedger.owns(book.world,new ChunkPos(chunk).getWorldPosition(),u.team)) return false;
        }
        return true;
    }

    private static void commands(RegisterCommandsEvent e) {
        var root = Commands.literal("factory");
        root.executes(ctx -> command(ctx.getSource().getPlayerOrException(),"overview",null));
        for (String name : List.of("status","stop")) root.then(Commands.literal(name)
                .executes(ctx -> command(ctx.getSource().getPlayerOrException(),name,null)));
        for (String name : List.of("preview","take","return","pause","resume","renew"))
            root.then(Commands.literal(name).then(Commands.argument("request",UuidArgument.uuid())
                    .executes(ctx -> command(ctx.getSource().getPlayerOrException(),name,
                            UuidArgument.getUuid(ctx,"request")))));
        e.getDispatcher().register(root);
    }

    static int command(ServerPlayer p, String op, UUID nonce) {
        var b = RemoteWorks.get(p.serverLevel());
        if (b == null) return 0;
        try {
            UUID team = IndustryLedger.team(p);
            check(team != null && IndustryLedger.active(b.server,team),"无法确认你的队伍");
            if (nonce == null) {
                b.control.overview(p,team,op); return 1;
            }
            Selection selection = b.control.selections.get(p.getUUID());
            check(selection != null && selection.nonce.equals(nonce) && IndustryLedger.same(selection.team,team),
                    "检查结果过期了，请到现场重新点选");
            b.control.selections.remove(p.getUUID());
            b.control.current(p,selection);
            if (op.equals("preview")) b.control.preview(p,selection.click,true);
            else {
                check(selection.managed != op.equals("take"),"设备的登记状态对不上");
                b.control.pending.add(new Action(p,selection,op));
            }
            return 1;
        } catch (IllegalArgumentException ex) { error(p,ex); return 0; }
    }

    private void current(ServerPlayer player, Selection s) {
        check(player.serverLevel() == book.world && book.server.getTickCount() <= s.expires
                && IndustryLedger.epoch(book.server,s.team) == s.generation
                && IndustryLedger.revision(book.server,s.team) == s.revision,"队伍或设备有变化，请重新点选");
        Site.authority(player,s.team,s.click);
        for (var c : s.claims.entrySet()) {
            var at = new ChunkPos(c.getKey()).getWorldPosition();
            check(IndustryLedger.owns(book.world,at,s.team)
                    && c.getValue() == IndustryLedger.claimEpoch(book.world,at),"检查之后领地有变化，请重新点选");
        }
    }

    private void overview(ServerPlayer p, UUID team, String op) {
        var registers = book.registers(team);
        if (op.equals("stop")) {
            check(IndustryLedger.manager(p,team),"需要本队管理员权限");
            for (var f : registers) for (var u : f.units.values()) {
                u.page.putBoolean("Paused",true);
                u.ready = false;
            }
            pending.removeIf(a -> IndustryLedger.same(team,a.selection.team));
            selections.values().removeIf(s -> IndustryLedger.same(team,s.team));
            IndustryLedger.dirty(book.server);
            p.sendSystemMessage(Component.literal("§e已紧急停止本队的托管设备，货物和进度都保留。请到现场逐段恢复。"));
            return;
        }
        boolean details = op.equals("status");
        if (!details && registers.stream().allMatch(f -> f.units.isEmpty() && !f.damaged)) {
            p.sendSystemMessage(Component.literal("§b普通机器接线即可跨区供电。§7需要额外托管时，研究 M4 后拿联控板潜行右击机器。"));
            return;
        }
        int shown = 0;
        for (var f : registers) {
            long faults = f.units.values().stream().filter(u -> u.page.contains("Fault")).count();
            long paused = f.units.values().stream().filter(u -> u.page.getBoolean("Paused")).count();
            p.sendSystemMessage(Component.literal("§b托管工厂 · " + f.status + "  设备 " + f.machines + "/128"
                    + (paused>0 ? "  §e暂停 "+paused : "") + (faults>0 ? "  §c异常 "+faults : "")));
            if (details) p.sendSystemMessage(Component.literal("§7队伍时钟 " + f.data.getLong("Clock")
                    + "  传送带和管道 " + f.links + "/1024  占地 " + f.chunks
                    + "/512 区块  库存数据 " + Math.ceilDiv(f.inventoryBytes,1024L) + "/4096 KiB"));
            for (var u : f.units.values()) {
                if (!u.page.contains("Fault") && (!details || u.transport())) continue;
                if (++shown > (details ? 64 : 3)) break;
                if (mayView(u)) info(p,u);
                else p.sendSystemMessage(Component.literal("§e已锁定"));
            }
        }
        var actions = Component.literal("§7右击托管中的机器可查看或停止托管。");
        if (!details) actions.append(button("详情","status",null));
        if (IndustryLedger.manager(p,team)) actions.append(button("暂停全队托管","stop",null));
        p.sendSystemMessage(actions);
    }
    private static void info(ServerPlayer p, Unit u) {
        var state = u.page.contains("Fault") ? "已锁定 · "+u.page.getString("Fault") :
                u.page.getBoolean("Paused") ? "已停机，货物保留" : u.work.status;
        var msg = Component.translatable("block.frontier."+u.name).withStyle(net.minecraft.ChatFormatting.AQUA)
                .append(" §7" + u.pos.toShortString());
        if (u.mirrored) msg.append(" · 镜像");
        if (u.page.contains("Start")) msg.append(" · 托管中");
        if (u.external() && !u.page.contains("Fault") && !u.page.getBoolean("Paused")) state = "请在设备面板查看";
        msg.append("  §f" + state);
        if (u.work.missing != null && state.equals("等待原料"))
            msg.append(" ").append(Goods.stack(u.work.missing,1).getHoverName());
        if (u.work.capacity>0) msg.append("  " + u.work.energy() + " FE");
        if (u.work.stock.size>0) msg.append("  " + u.work.stock.total() + " 件");
        int mb = u.work.volume("In")+u.work.volume("Out")+u.work.volume("Tank");
        if (mb>0 || u.wet()) msg.append("  " + mb + " mB");
        if (u.work.progress()>0) msg.append("  进度 " + u.work.progress());
        if (u.kind == Unit.Kind.SOURCE) msg.append("  燃料还能烧 "+u.work.data.getInt("Burning")+" 刻");
        if (u.transport() && u.page.getInt("Wait")>0) msg.append("  剩余 "+u.page.getInt("Wait")+" 刻");
        p.sendSystemMessage(msg);
    }
    private static MutableComponent button(String title, String op, UUID request) {
        return Component.literal("  §a["+title+"]").withStyle(s -> s.withClickEvent(
                new ClickEvent(ClickEvent.Action.RUN_COMMAND,"/factory "+op+(request == null ? "" : " "+request))));
    }
    private static void error(ServerPlayer p, RuntimeException ex) {
        p.sendSystemMessage(Component.literal("§e托管工厂 · " + ex.getMessage()));
    }

    UUID preview(ServerPlayer p, BlockPos at, boolean branch) {
        UUID who = IndustryLedger.team(p);
        Site.authority(p,who,at);
        var clicked = book.index.get(at);
        boolean managed = clicked != null;
        // One preview covers one register. Its units are saved and released together.
        UUID team = managed && IndustryLedger.same(clicked.team,who) ? clicked.team : book.home(who).team;
        ArrayList<Unit> selection = new ArrayList<>();
        ArrayList<BlockEntity> originals = new ArrayList<>();
        var todo = new ArrayDeque<Edge>();
        var seen = new HashSet<BlockPos>();
        var candidates = new HashMap<BlockPos,Unit>();
        todo.add(new Edge(at,null));
        int size = 0, edges = 0;
        while (!todo.isEmpty()) {
            var edge = todo.removeFirst();
            BlockPos cell = edge.cell;
            if (seen.contains(cell)) continue;
            Unit u = book.index.get(cell);
            try {
                if (candidates.containsKey(cell)) u = candidates.get(cell);
                else if (managed) {
                    check(u != null && !u.external() && u.team.equals(team),"这里不是本队托管中的设备");
                    Site.verify(book,p,u,true);
                } else {
                    check(u == null,"这里已经登记过了");
                    u = Site.inspect(book,p,team,cell,false);
                }
            } catch (IllegalArgumentException ex) {
                if (selection.isEmpty()) throw ex;
                seen.add(cell);
                var chunk = Site.loaded(book.world,cell);
                if (chunk == null || !chunk.getBlockState(cell).isAir()) edges++;
                continue;
            }
            if (edge.from != null && !Flow.connects(edge.from,u)) {
                for (var c : u.cells.keySet()) candidates.put(c,u);
                continue;
            }
            if (size + u.cells.size() > 256 || selection.size() >= 32) { edges++; break; }
            selection.add(u);
            originals.add(Site.local(book.world,u.pos).getBlockEntity(u.pos));
            size += u.cells.size();
            seen.addAll(u.cells.keySet());
            if (!branch) break;
            if (u.formed) {
                for (var h : u.hatches.values()) todo.add(new Edge(h.pos().relative(h.face()),u));
            } else if (u.transport() || u.wet()) {
                for (Direction side : Direction.values()) {
                    if (side != u.face) todo.add(new Edge(u.inlet.relative(side),u));
                }
                todo.add(new Edge(u.outlet.relative(u.face),u));
            } else if (u.kind == Unit.Kind.BOX) {
                for (var c : u.cells.keySet()) for (Direction side : Direction.values())
                    todo.add(new Edge(c.relative(side),u));
            } else for (Direction side : Direction.values()) todo.add(new Edge(u.pos.relative(side),u));
        }
        check(!selection.isEmpty(),"没有能登记的设备");
        if (!managed) book.factory(team).validate(selection);
        UUID token = UUID.randomUUID();
        Map<Long,Long> claims = new HashMap<>();
        for (var u : selection) for (var point : u.cells.keySet()) {
            claims.computeIfAbsent(ChunkPos.asLong(point),k -> Site.editable(p,team,point));
        }
        selections.put(p.getUUID(),new Selection(token,team,at,book.server.getTickCount()+600,selection,originals,
                managed,IndustryLedger.epoch(book.server,team),IndustryLedger.revision(book.server,team),claims));
        if (branch) {
            var names = Component.empty();
            for (var unit : selection) {
                if (unit != selection.getFirst()) names.append("\n");
                names.append(Component.translatable("block.frontier."+unit.name)).append("  "+unit.pos.toShortString());
            }
            p.sendSystemMessage(Component.literal("§b已选 " + selection.size()+" 台设备 §7（悬停查看）"
                    +(edges > 0 ? "  §e未接入的相邻格 "+edges : ""))
                    .withStyle(s -> s.withHoverEvent(new HoverEvent(HoverEvent.Action.SHOW_TEXT,names))));
        } else if (!managed) info(p,selection.getFirst());
        var line = Component.literal("§7");
        if (managed) {
            if (selection.stream().anyMatch(u -> u.page.getString("Fault").startsWith("领地改变"))) {
                line.append(button("重查领地","renew",token));
            } else {
                line.append(button("停止托管","return",token));
                if (selection.stream().anyMatch(u -> u.page.getBoolean("Paused"))) line.append(button("恢复","resume",token));
                if (selection.stream().anyMatch(u -> !u.page.getBoolean("Paused"))) line.append(button("暂停","pause",token));
            }
        } else {
            p.sendSystemMessage(Component.literal("§b跨区供电无需托管。§e托管后只与托管设备传货，暂停红石控制和普通界面。"));
            line.append(button("确认托管","take",token));
        }
        if (!branch) line.append(button("选中相连设备","preview",token));
        p.sendSystemMessage(line);
        return token;
    }

    void finish() {
        selections.values().removeIf(s -> s.expires < book.server.getTickCount());
        int cells = 256, roots = 32;
        while (!pending.isEmpty()) {
            var group = pending.element().selection.units;
            int footprint = group.stream().mapToInt(u -> u.cells.size()).sum();
            if (footprint > cells || group.size() > roots) break;
            cells -= footprint;
            roots -= group.size();
            Action a = pending.remove();
            try { apply(a); }
            catch (IllegalArgumentException ex) { error(a.player,ex); }
            catch (RuntimeException ex) {
                com.mojang.logging.LogUtils.getLogger().error("M4 exchange stopped",ex);
                a.player.sendSystemMessage(Component.literal("§c交接出错，请检查现场设备和托管记录。"));
            }
        }
    }

    private void apply(Action action) {
        var p = action.player;
        var s = action.selection;
        current(p,s);
        var f = book.factory(s.team);
        check(!f.damaged,"记录异常，已锁定");
        List<Unit> units = new ArrayList<>();
        List<BlockEntity> returned = new ArrayList<>();
        boolean renew = action.op.equals("renew");
        for (int i=0; i<s.units.size(); i++) {
            var old = s.units.get(i);
            var chunk = Site.local(book.world,old.pos);
            check(chunk.getBlockEntity(old.pos) == s.originals.get(i),"设备被换过了，请重新检查");
            // Old menus may carry live references to the native handler.
            for (var other : book.world.players())
                if (other.containerMenu != other.inventoryMenu && old.pos.distToCenterSqr(other.position()) < 24*24)
                    throw new IllegalArgumentException("请先关掉附近箱子和机器的界面");
            if (s.managed) {
                check(book.index.get(old.pos) == old,"登记号已失效");
                Site.verify(book,p,old,renew);
                check(book.fences.confirms(old) && old.cells.keySet().stream().noneMatch(book.fences.sealed::contains),
                        "交接记录和现场设备对不上");
                check(!old.page.contains("Fault") || renew && old.page.getString("Fault").startsWith("领地改变"),
                        "设备已锁定。输入 /factory 查看停机原因");
                if (action.op.equals("return")) returned.add(NativeImage.restore(old,book.world,chunk.getBlockState(old.pos)));
                units.add(old);
            } else {
                var fresh = Site.inspect(book,p,s.team,old.pos,false);
                check(fresh.cells.equals(old.cells) && fresh.claims.equals(old.claims)
                        && fresh.page.getString("Recipe").equals(old.page.getString("Recipe")), "检查之后结构、领地或工艺变了，请重新检查");
                units.add(fresh);
            }
        }
        if (!s.managed) f.validate(units);
        try {
            if (action.op.equals("return")) book.giveBack(f,units,returned);
            else {
                for (Unit u : units) {
                    switch(action.op) {
                        case "take" -> book.take(f,u);
                        case "pause" -> u.page.putBoolean("Paused",true);
                        case "resume" -> u.page.remove("Paused");
                        case "renew" -> renew(u,s.claims);
                        default -> throw new IllegalArgumentException("未知操作");
                    }
                }
                IndustryLedger.dirty(book.server);
                if (IndustryLedger.checkpoint(book.server) == 0) throw new IllegalStateException("存档记录还没保存好，请稍后再试");
            }
            p.sendSystemMessage(Component.literal("§a已更新 "+units.size()+" 台设备，输入 /factory 查看托管状态。"));
        } catch (RuntimeException error) {
            if (!action.op.equals("return")) {
                for (Unit u : units) if (book.index.get(u.pos) == u) book.freeze(u,"交接记录没保存好");
            }
            throw error;
        } finally {
            f.rebuild();
            IndustryLedger.dirty(book.server);
        }
    }

    private void renew(Unit u, Map<Long,Long> claims) {
        if (!u.page.contains("Fault") && claims.entrySet().containsAll(u.claims.entrySet())) return;
        var owners = u.page.getCompound("Claims");
        for (var key : u.claims.keySet()) {
            long epoch = claims.get(key);
            owners.putLong(Long.toString(key),epoch);
            u.claims.put(key,epoch);
        }
        if (u.work.data.contains("TechClaims")) u.work.data.putLongArray("TechClaims",u.bindingEpochs());
        u.page.remove("Fault");
        u.page.putBoolean("Paused",true);
    }
}
