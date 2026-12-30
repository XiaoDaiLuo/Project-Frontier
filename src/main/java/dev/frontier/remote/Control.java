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
            e.getPlayer().displayClientMessage(Component.literal("§e分厂已锁定，先在现场停机交还"),true);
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
                check(IndustryLedger.member(player,unit.team) && b.control.mayView(unit),"已封存");
                info(player,unit);
                if (!IndustryLedger.manager(player,unit.team)) return;
            }
            b.control.preview(player,at,false);
        } catch (IllegalArgumentException ex) { error(player,ex); }
    }

    private boolean mayView(Unit u) {
        if (u.page.getLong("Epoch") != IndustryLedger.epoch(book.server,u.team)) return false;
        for (var chunk : u.claims.keySet()) {
            if (!u.team.equals(IndustryLedger.claim(book.world,new ChunkPos(chunk).getWorldPosition()))) return false;
        }
        return true;
    }

    private static void commands(RegisterCommandsEvent e) {
        var root = Commands.literal("factory");
        root.executes(ctx -> command(ctx.getSource().getPlayerOrException(),"status",null));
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
            check(team != null && IndustryLedger.active(b.server,team),"无法核对队伍");
            if (nonce == null) {
                b.control.overview(p,team,op.equals("stop")); return 1;
            }
            Selection selection = b.control.selections.get(p.getUUID());
            check(selection != null && selection.nonce.equals(nonce) && selection.team.equals(team),
                    "预览过期，请在现场重新点选");
            b.control.selections.remove(p.getUUID());
            b.control.current(p,selection);
            if (op.equals("preview")) b.control.preview(p,selection.click,true);
            else {
                check(selection.managed != op.equals("take"),"登记状态不符");
                b.control.pending.add(new Action(p,selection,op));
            }
            return 1;
        } catch (IllegalArgumentException ex) { error(p,ex); return 0; }
    }

    private void current(ServerPlayer player, Selection s) {
        check(player.serverLevel() == book.world && book.server.getTickCount() <= s.expires
                && IndustryLedger.epoch(book.server,s.team) == s.generation
                && IndustryLedger.revision(book.server,s.team) == s.revision,"队伍或预览已变，请重新点选");
        Site.authority(player,s.team,s.click);
        for (var c : s.claims.entrySet()) {
            var at = new ChunkPos(c.getKey()).getWorldPosition();
            check(s.team.equals(IndustryLedger.claim(book.world,at))
                    && c.getValue() == IndustryLedger.claimEpoch(book.world,at),"预览后领地有变化，请重新点选");
        }
    }

    private void overview(ServerPlayer p, UUID team, boolean stop) {
        var f = book.factory(team);
        if (stop) {
            for (var u : f.units.values()) {
                u.page.putBoolean("Paused",true);
                u.ready = false;
            }
            pending.removeIf(a -> team.equals(a.selection.team));
            selections.values().removeIf(s -> team.equals(s.team));
            IndustryLedger.dirty(book.server);
            p.sendSystemMessage(Component.literal("§e已急停本队值守设备，保留货物和进度。请到现场逐段恢复。"));
            return;
        }
        p.sendSystemMessage(Component.literal("§b分厂 · " + f.status + "  队钟 " + f.data.getLong("Clock")
                + "  设备 " + f.machines + "/128  管带 " + f.links + "/1024  占地 " + f.chunks
                + "/512 区块  库存预留 " + Math.ceilDiv(f.inventoryBytes,1024L) + "/4096 KiB"));
        int shown = 0;
        for (var u : f.units.values()) {
            if (u.transport() && !u.page.contains("Fault")) continue;
            if (++shown > 64) break;
            if (mayView(u)) info(p,u);
            else p.sendSystemMessage(Component.literal("§e已封存"));
        }
        p.sendSystemMessage(Component.literal("§7主手持联控板潜行右击预验，空手右击托管设备交还。试验台与上传口使用各自面板。")
                .append(button("全队急停","stop",null)));
    }
    private static void info(ServerPlayer p, Unit u) {
        var state = u.page.contains("Fault") ? "封存 · "+u.page.getString("Fault") :
                u.page.getBoolean("Paused") ? "停机保管" : u.work.status;
        var msg = Component.translatable("block.frontier."+u.name).withStyle(net.minecraft.ChatFormatting.AQUA)
                .append(" §7" + u.pos.toShortString());
        if (u.mirrored) msg.append(" · 镜像");
        if (u.page.contains("Start")) msg.append(Site.loaded(p.serverLevel(),u.pos) == null ? " · 托管离屏" : " · 托管在场");
        if (u.external() && !u.page.contains("Fault") && !u.page.getBoolean("Paused")) state = "请在设备面板查看";
        msg.append("  §f" + state);
        if (u.work.missing != null && state.equals("等待原料"))
            msg.append(" ").append(Goods.stack(u.work.missing,1).getHoverName());
        if (u.work.capacity>0) msg.append("  " + u.work.energy() + " FE");
        if (u.work.stock.size>0) msg.append("  " + u.work.stock.total() + " 件");
        int mb = u.work.volume("In")+u.work.volume("Out")+u.work.volume("Tank");
        if (mb>0 || u.wet()) msg.append("  " + mb + " mB");
        if (u.work.progress()>0) msg.append("  进度 " + u.work.progress());
        if (u.kind == Unit.Kind.SOURCE) msg.append("  余火 "+u.work.data.getInt("Burning")+" 刻");
        if (u.transport() && u.page.getInt("Wait")>0) msg.append("  剩余 "+u.page.getInt("Wait")+" 刻");
        p.sendSystemMessage(msg);
    }
    private static MutableComponent button(String title, String op, UUID request) {
        return Component.literal("  §a["+title+"]").withStyle(s -> s.withClickEvent(
                new ClickEvent(ClickEvent.Action.RUN_COMMAND,"/factory "+op+(request == null ? "" : " "+request))));
    }
    private static void error(ServerPlayer p, RuntimeException ex) {
        p.sendSystemMessage(Component.literal("§e分厂 · " + ex.getMessage()));
    }

    UUID preview(ServerPlayer p, BlockPos at, boolean branch) {
        UUID team = IndustryLedger.team(p);
        Site.authority(p,team,at);
        boolean managed = book.index.containsKey(at);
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
                    check(u != null && !u.external() && u.team.equals(team),"现场交接边界");
                    Site.verify(book,p,u,true);
                } else {
                    check(u == null,"已登记边界");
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
        check(!selection.isEmpty(),"没有就绪的设备");
        if (!managed) book.factory(team).validate(selection);
        UUID token = UUID.randomUUID();
        Map<Long,Long> claims = new HashMap<>();
        for (var u : selection) for (var point : u.cells.keySet()) {
            claims.computeIfAbsent(ChunkPos.asLong(point),k -> Site.editable(p,team,point));
        }
        selections.put(p.getUUID(),new Selection(token,team,at,book.server.getTickCount()+600,selection,originals,
                managed,IndustryLedger.epoch(book.server,team),IndustryLedger.revision(book.server,team),claims));
        p.sendSystemMessage(Component.literal("§b分厂预验 · " + selection.size()+" 个单元  "+size+" 格  "
                +selection.stream().mapToInt(u -> u.work.production).sum()+" FE/t 额定发电"
                +(edges > 0 ? "  §e未接入的邻格 "+edges : "")));
        if (branch || !managed) for (var u : selection) info(p,u);
        var line = Component.literal("§7");
        if (!branch) line.append(button("预验相连段","preview",token));
        if (managed) {
            line.append(button("暂停","pause",token)).append(button("恢复","resume",token))
                    .append(button("复验领地","renew",token)).append(button("停机交还","return",token));
        } else {
            p.sendSystemMessage(Component.literal("§e确认后仅由分厂控制，关闭红石、普通自动化、原箱和机组菜单。未登记端点不转运。"));
            line.append(button("确认登记","take",token));
        }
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
                a.player.sendSystemMessage(Component.literal("§c交接异常，请核对现场和分厂交接记录。"));
            }
        }
    }

    private void apply(Action action) {
        var p = action.player;
        var s = action.selection;
        current(p,s);
        var f = book.factory(s.team);
        check(!f.damaged,"账目封存");
        List<Unit> units = new ArrayList<>();
        List<BlockEntity> returned = new ArrayList<>();
        boolean renew = action.op.equals("renew");
        for (int i=0; i<s.units.size(); i++) {
            var old = s.units.get(i);
            var chunk = Site.local(book.world,old.pos);
            check(chunk.getBlockEntity(old.pos) == s.originals.get(i),"设备已更换，请重新预验");
            // Old menus may carry live references to the native handler.
            for (var other : book.world.players())
                if (other.containerMenu != other.inventoryMenu && old.pos.distToCenterSqr(other.position()) < 24*24)
                    throw new IllegalArgumentException("请先关闭设备附近的容器菜单");
            if (s.managed) {
                check(book.index.get(old.pos) == old,"登记号已失效");
                Site.verify(book,p,old,renew);
                check(book.fences.confirms(old) && old.cells.keySet().stream().noneMatch(book.fences.sealed::contains),
                        "交接凭据与现场不符");
                check(!old.page.contains("Fault") || renew && old.page.getString("Fault").startsWith("领地改变"),
                        "设备封存中，请核对停机原因");
                if (action.op.equals("return")) returned.add(NativeImage.restore(old,book.world,chunk.getBlockState(old.pos)));
                units.add(old);
            } else {
                var fresh = Site.inspect(book,p,s.team,old.pos,false);
                check(fresh.cells.equals(old.cells) && fresh.claims.equals(old.claims)
                        && fresh.page.getString("Recipe").equals(old.page.getString("Recipe")), "预验后结构、领地或工艺有变化");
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
                if (IndustryLedger.checkpoint(book.server) == 0) throw new IllegalStateException("主账未写稳");
            }
            p.sendSystemMessage(Component.literal("§a分厂已更新 "+units.size()+" 个单元。/factory 查看队钟与状态"));
        } catch (RuntimeException error) {
            if (!action.op.equals("return")) {
                for (Unit u : units) if (book.index.get(u.pos) == u) book.freeze(u,"交接未写稳");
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
