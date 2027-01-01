package dev.frontier.sky;

import dev.frontier.core.IndustryLedger;
import dev.frontier.grid.ClaimAccess;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.function.Supplier;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.component.DataComponents;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.Tag;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.ClickEvent;
import net.minecraft.network.chat.HoverEvent;
import net.minecraft.network.protocol.game.ClientboundContainerSetSlotPacket;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.sounds.SoundEvents;
import net.minecraft.sounds.SoundSource;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.item.BlockItem;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Rarity;
import net.minecraft.world.item.TooltipFlag;
import net.minecraft.world.item.component.CustomData;
import net.minecraft.world.item.context.BlockPlaceContext;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.entity.BlockEntityType;
import net.minecraft.world.level.block.state.BlockState;
import net.neoforged.bus.api.IEventBus;
import net.neoforged.neoforge.capabilities.Capabilities;
import net.neoforged.neoforge.capabilities.RegisterCapabilitiesEvent;
import net.neoforged.neoforge.common.NeoForge;
import net.neoforged.neoforge.event.level.BlockEvent;
import net.neoforged.neoforge.registries.DeferredBlock;
import net.neoforged.neoforge.registries.DeferredItem;
import net.neoforged.neoforge.registries.DeferredRegister;
import org.jetbrains.annotations.Nullable;

/** Eight portable, team-bound orbital receivers per completed project. */
public final class SkyReceiver {
    private SkyReceiver() {}

    static final int OUTPUT = 2048;
    private static final DeferredRegister.Blocks BLOCKS = DeferredRegister.createBlocks("frontier");
    private static final DeferredRegister.Items ITEMS = DeferredRegister.createItems("frontier");
    private static final DeferredRegister<BlockEntityType<?>> TYPES =
        DeferredRegister.create(BuiltInRegistries.BLOCK_ENTITY_TYPE, "frontier");
    static final DeferredBlock<ReceiverBlock.Socket> SOCKET = BLOCKS.register("sky_receiver", ReceiverBlock.Socket::new);
    static final DeferredBlock<ReceiverBlock> PART = BLOCKS.register("sky_receiver_part", () -> new ReceiverBlock(false));
    static final DeferredItem<BlockItem> KIT = ITEMS.register("sky_receiver", () -> new Kit(SOCKET.get()));
    static final Supplier<BlockEntityType<ReceiverUnit>> TYPE = TYPES.register("sky_receiver",
        () -> BlockEntityType.Builder.of(ReceiverUnit::new, SOCKET.get()).build(null));

    public static void init(IEventBus bus) {
        BLOCKS.register(bus);
        ITEMS.register(bus);
        TYPES.register(bus);
        bus.addListener(SkyReceiver::register);
        NeoForge.EVENT_BUS.addListener(SkyReceiver::breakCheck);
    }

    private static void register(RegisterCapabilitiesEvent event) {
        event.registerBlockEntity(Capabilities.EnergyStorage.BLOCK, TYPE.get(), ReceiverUnit::connection);
    }

    /** 0 unclaimed, 1 issued and portable, 2 installed. No dimension or chunk query. */
    public static int status(ServerLevel level, UUID project, int index) {
        if (!level.getServer().isSameThread()) return 0;
        var seat = ReceiverLedger.get(level).find(project, index);
        return seat == null ? 0 : seat.installed() ? 2 : 1;
    }

    private static void location(ServerPlayer actor, ReceiverLedger.Seat seat) {
        String dimension = switch (seat.dimension().toString()) {
            case "minecraft:overworld" -> "主世界";
            case "minecraft:the_nether" -> "下界";
            case "minecraft:the_end" -> "末地";
            default -> seat.dimension().toString();
        };
        String xyz = seat.socket().toShortString().replace(",","");
        String name = "§b"+(seat.index+1)+" 号受电器 · "+SkyOrders.name(seat.index)+" · "+dimension+" · 南侧电口  ";
        actor.sendSystemMessage(Component.literal(name).append(Component.literal("§e["+xyz+"]").withStyle(s->s
            .withClickEvent(new ClickEvent(ClickEvent.Action.COPY_TO_CLIPBOARD,xyz))
            .withHoverEvent(new HoverEvent(HoverEvent.Action.SHOW_TEXT,Component.literal("点击复制方块坐标"))))));
    }
    static boolean locate(ServerPlayer actor, UUID project, int index) {
        var seat=ReceiverLedger.get(actor.serverLevel()).find(project,index);
        if (seat==null || !seat.installed() || !IndustryLedger.same(seat.owner(),SkySite.team(actor))) return false;
        actor.closeContainer();
        location(actor,seat);
        return true;
    }

    static void retired(ServerPlayer actor) {
        var w=actor.serverLevel();
        if (actor.isSpectator() || !actor.mayBuild() || !actor.isShiftKeyDown() ||
                !actor.getMainHandItem().is(Sky.CHART.get())) return;
        var destination=SkySite.team(actor);
        var record=actor.getOffhandItem();
        var data=record.get(DataComponents.CUSTOM_DATA);
        if (destination==null || !record.is(SkyOrders.lookup("frontier:flight_record")) ||
                data==null || !data.copyTag().hasUUID("FrontierFlight")) return;
        int count=ReceiverLedger.get(w).recover(actor.getUUID(),data.copyTag().getUUID("FrontierFlight"),
            destination,seat->location(actor,seat));
        actor.sendSystemMessage(Component.literal(count>0?"§b已拆工程 · 本队还有 "+count+" 台受电器。点已装设备的坐标可以复制。":
            "§e没找到能找回的受电器。请确认你是原登记人，且飞行记录和队伍都对。"));
    }

    /** Server-side confirmation guard. Never add this live ticket to menu telemetry. */
    @Nullable static UUID portableId(ServerLevel level, UUID project, int index) {
        if (project == null || !level.getServer().isSameThread()) return null;
        var seat = ReceiverLedger.get(level).find(project, index);
        return seat == null || seat.busy || seat.installed() ? null : seat.key();
    }

    public static boolean issue(ServerPlayer player, UUID project, UUID team, int index) {
        return grant(player, project, team, index, false);
    }

    public static boolean replace(ServerPlayer player, UUID project, UUID team, int index) {
        return grant(player, project, team, index, true);
    }

    private static boolean grant(ServerPlayer actor, UUID project, UUID team, int index, boolean replace) {
        var level = actor.serverLevel();
        if (!level.getServer().isSameThread() || actor.isSpectator() || !actor.mayBuild()
                || team == null || !IndustryLedger.same(team,SkySite.team(actor))) return false;
        int slot = actor.getInventory().getFreeSlot();
        if (slot < 0) return false;
        var seat = ReceiverLedger.get(level).issue(project, team, index, replace);
        if (seat == null) return false;
        deliver(actor, slot, seat);
        return true;
    }

    private static void deliver(ServerPlayer actor, int slot, ReceiverLedger.Seat seat) {
        ItemStack item = new ItemStack(KIT.get());
        CompoundTag ticket = new CompoundTag();
        ticket.putUUID("SkyProject", seat.project);
        ticket.putInt("Receiver", seat.index);
        ticket.putUUID("Receipt", seat.key());
        item.set(DataComponents.CUSTOM_DATA, CustomData.of(ticket));
        var inv = actor.getInventory();
        inv.setItem(slot, item);
        inv.setChanged();
        // Update the real inventory even while a non-inventory menu is open.
        actor.connection.send(new ClientboundContainerSetSlotPacket(
            ClientboundContainerSetSlotPacket.PLAYER_INVENTORY, 0, slot, item));
    }

    @Nullable private static ReceiverLedger.Seat authenticate(ServerPlayer actor, ItemStack stack) {
        if (!stack.is(KIT.get()) || stack.getCount() != 1) return null;
        CustomData data = stack.get(DataComponents.CUSTOM_DATA);
        if (data == null) return null;
        var n = data.copyTag();
        if (!n.hasUUID("SkyProject") || !n.hasUUID("Receipt") || !n.contains("Receiver", Tag.TAG_INT)) return null;
        var seat = ReceiverLedger.get(actor.serverLevel()).find(n.getUUID("SkyProject"), n.getInt("Receiver"));
        return seat == null || seat.busy || seat.installed() || !seat.key().equals(n.getUUID("Receipt"))
            || !IndustryLedger.same(seat.owner(),SkySite.team(actor)) ? null : seat;
    }

    private static boolean refuse(ServerPlayer actor, String message) {
        actor.displayClientMessage(Component.literal("§e" + message), true);
        return false;
    }

    private static boolean build(ServerLevel level, ServerPlayer actor, BlockPos base, ItemStack stack) {
        if (actor.level() != level || !level.getServer().isSameThread() || actor.isSpectator() || !actor.mayBuild()
                || !actor.canInteractWithBlock(base, 1.0) || level.restoringBlockSnapshots
                || !level.capturedBlockSnapshots.isEmpty()) return false;
        var seat = authenticate(actor, stack);
        if (seat == null) return refuse(actor, "这件受电器物品已作废（补领或放置后旧的就失效），请用本队最新的那件。");
        var core = base.south();
        BlockPos support = base.below();
        if (level.isOutsideBuildHeight(support) || !level.hasChunkAt(support) || !ClaimAccess.canEdit(actor, support)
                || !level.getBlockState(support).isFaceSturdy(level, support, Direction.UP))
            return refuse(actor, "请点结实地面的顶面，点的位置就是底座中心。");
        if (!SkySite.owns(level, core, seat.owner())) return refuse(actor, "请选择本队领地或无主区域。");
        var body = new ArrayList<SkySite.Unit>(ReceiverBlock.USED.length);
        for (int part : ReceiverBlock.USED) {
            BlockPos pos = ReceiverBlock.at(core, part);
            var test = SkySite.canPlace(level, actor, pos);
            if (!test.good()) return refuse(actor, test.text());
            if (!ClaimAccess.sameClaim(level, core, pos)) return refuse(actor, "请将受电器整座放在同一领地内。");
            body.add(new SkySite.Unit(pos, ReceiverBlock.piece(part)));
        }
        // SkySite emits one NeoForge multi-place event and rolls back a veto.
        // Do not leave a second copy of its snapshots in the outer item-use hook.
        boolean capturing = level.captureBlockSnapshots;
        seat.busy = true;
        level.captureBlockSnapshots = false;
        try {
            var result = SkySite.put(level, actor, core, body);
            if (!result.good()) return refuse(actor, result.text());
            if (!(level.getBlockEntity(core) instanceof ReceiverUnit unit)) {
                removePieces(level, core);
                return refuse(actor, "受电器没装上，物品还在。");
            }
            seat.attach(level, core);
            unit.install(seat);
            stack.shrink(1);
        } finally {
            level.captureBlockSnapshots = capturing;
            seat.busy = false;
        }
        level.playSound(null, core, SoundEvents.COPPER_PLACE, SoundSource.BLOCKS, .9f, .82f);
        actor.displayClientMessage(Component.literal("§b轨道受电器已装好：南侧或底面接线，输出 2,048 FE/t"), true);
        return true;
    }

    private static void breakCheck(BlockEvent.BreakEvent event) {
        if (!(event.getState().getBlock() instanceof ReceiverBlock)
                || !(event.getLevel() instanceof ServerLevel level)) return;
        if (!(event.getPlayer() instanceof ServerPlayer player)
                || !permitted(level, event.getPos(), event.getState(), player)) event.setCanceled(true);
    }

    private static boolean permitted(ServerLevel level, BlockPos pos, BlockState state, ServerPlayer actor) {
        if (actor.level() != level || !level.getServer().isSameThread() || !actor.canInteractWithBlock(pos, 1.0)
                || !ClaimAccess.canEdit(actor, pos)) return false;
        if (!actor.isShiftKeyDown()) return refuse(actor, "潜行空手右击它任意部分可整台收回，背包要留一格。");
        BlockPos core = ReceiverBlock.core(pos, state);
        if (!level.hasChunkAt(core) || !level.shouldTickBlocksAt(core)) return refuse(actor, "请先加载受电器所在区块。");
        if (!(level.getBlockEntity(core) instanceof ReceiverUnit unit)) return true;
        var seat = unit.binding(level);
        if (seat == null || !IndustryLedger.same(seat.owner(),SkySite.team(actor)) || !SkySite.owns(level, core, seat.owner()))
            return refuse(actor, "要由原队成员在本队领地或无主区域里收回。");
        if (actor.getInventory().getFreeSlot() < 0) return refuse(actor, "背包已满，请先留一个空格。");
        for (int part : ReceiverBlock.USED) {
            BlockPos p = ReceiverBlock.at(core, part);
            if (!level.shouldTickBlocksAt(p) || !ClaimAccess.canEdit(actor, p) || !ClaimAccess.sameClaim(level, core, p))
                return refuse(actor, "请确认整台受电器都已加载，各部分领地和权限一致。");
        }
        return true;
    }

    static boolean collect(ServerLevel level, BlockPos pos, BlockState state, ServerPlayer actor) {
        if (!permitted(level, pos, state, actor) || !level.getBlockState(pos).is(state.getBlock())) return false;
        BlockPos core = ReceiverBlock.core(pos, state);
        if (!(level.getBlockEntity(core) instanceof ReceiverUnit unit)) {
            // A stray shell left by an admin edit has no deliverable credential.
            return level.removeBlock(pos, false);
        }
        int slot = actor.getInventory().getFreeSlot();
        var seat = unit.binding(level);
        if (seat == null || slot < 0) return false;
        seat.busy = unit.removing = true;
        try {
            removePieces(level, core);
            if (level.getBlockState(core).is(SOCKET.get())) return false;
            seat.detach();
            deliver(actor, slot, seat);
        } finally {
            seat.busy = unit.removing = false;
        }
        level.playSound(null, core, SoundEvents.COPPER_BREAK, SoundSource.BLOCKS, .9f, 1.12f);
        actor.displayClientMessage(Component.literal("§b受电器已收回背包，可以换个地方再放。"), true);
        return true;
    }

    private static void removePieces(ServerLevel level, BlockPos core) {
        for (int part : ReceiverBlock.USED) {
            if (part == ReceiverBlock.ROOT) continue;
            var at = ReceiverBlock.at(core, part);
            if (level.hasChunkAt(at) && ReceiverBlock.isPiece(level.getBlockState(at), part))
                level.removeBlock(at, false);
        }
        if (level.getBlockState(core).is(SOCKET.get())) level.removeBlock(core, false);
    }

    static void removed(ServerLevel level, BlockPos pos, BlockState old) {
        BlockPos core = ReceiverBlock.core(pos, old);
        if (!level.hasChunkAt(core) || !(level.getBlockEntity(core) instanceof ReceiverUnit unit)
                || unit.removing) return;
        unit.invalidateBody();
        // Administrative block removal frees the seat for explicit replacement.
        // Never force-load another chunk or hand a ticket to an unknown actor.
        if (pos.equals(core)) {
            var seat = unit.binding(level);
            if (seat != null) seat.detach();
        }
    }

    private static final class Kit extends BlockItem {
        Kit(Block block) { super(block, new Item.Properties().stacksTo(1).rarity(Rarity.EPIC)); }
        @Override public InteractionResult place(BlockPlaceContext context) {
            if (context.getClickedFace() != Direction.UP) return InteractionResult.FAIL;
            if (context.getLevel().isClientSide) return InteractionResult.SUCCESS;
            if (!(context.getLevel() instanceof ServerLevel level)
                    || !(context.getPlayer() instanceof ServerPlayer actor)) return InteractionResult.FAIL;
            return build(level, actor, context.getClickedPos(), context.getItemInHand())
                ? InteractionResult.CONSUME : InteractionResult.FAIL;
        }

        @Override public void appendHoverText(ItemStack stack, TooltipContext context, List<Component> lines,
                                              TooltipFlag flag) {
            var data = stack.get(DataComponents.CUSTOM_DATA);
            if (data != null) {
                var tag = data.copyTag();
                if (tag.hasUUID("SkyProject") && tag.contains("Receiver", Tag.TAG_INT)) {
                    lines.add(Component.literal("§b枢纽 " + tag.getUUID("SkyProject").toString().substring(0, 8)
                        + " · 受电器编号 " + (tag.getInt("Receiver") + 1) + " / 8"));
                }
            }
            lines.add(Component.literal("§7点地面放置（点处为底座中心），占 3×3×3，南侧或下方接线"));
            lines.add(Component.literal("§b2,048 FE/t，母厂区块不加载也供电"));
            lines.add(Component.literal("§7仅本队可用。潜行空手右击收回；补领后旧的作废。"));
        }
    }
}
