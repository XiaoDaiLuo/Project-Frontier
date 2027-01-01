package dev.frontier.dispatch;

import dev.frontier.grid.ClaimAccess;
import dev.frontier.grid.TransferAccess;
import java.util.ArrayList;
import java.util.IdentityHashMap;
import java.util.Map;
import java.util.function.Supplier;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.inventory.MenuType;
import net.minecraft.world.item.Item;
import net.minecraft.world.level.block.entity.BlockEntityType;
import net.neoforged.bus.api.EventPriority;
import net.neoforged.bus.api.IEventBus;
import net.neoforged.neoforge.capabilities.Capabilities;
import net.neoforged.neoforge.capabilities.RegisterCapabilitiesEvent;
import net.neoforged.neoforge.common.NeoForge;
import net.neoforged.neoforge.common.extensions.IMenuTypeExtension;
import net.neoforged.neoforge.event.level.BlockDropsEvent;
import net.neoforged.neoforge.event.level.BlockEvent;
import net.neoforged.neoforge.event.level.LevelEvent;
import net.neoforged.neoforge.event.tick.LevelTickEvent;
import net.neoforged.neoforge.registries.DeferredBlock;
import net.neoforged.neoforge.registries.DeferredRegister;

public final class Dispatch {
    private static final String KEY = "dispatch_board";
    private static final DeferredRegister.Blocks BLOCKS = DeferredRegister.createBlocks("frontier");
    private static final DeferredRegister.Items ITEMS = DeferredRegister.createItems("frontier");
    private static final DeferredRegister<BlockEntityType<?>> ENTITIES =
        DeferredRegister.create(BuiltInRegistries.BLOCK_ENTITY_TYPE, "frontier");
    private static final DeferredRegister<MenuType<?>> MENUS =
        DeferredRegister.create(BuiltInRegistries.MENU, "frontier");
    public static final DeferredBlock<DispatchBlock> BOARD = BLOCKS.register(KEY, DispatchBlock::new);
    static final Supplier<BlockEntityType<DispatchBoard>> TYPE = ENTITIES.register(KEY,
        () -> BlockEntityType.Builder.of(DispatchBoard::new, BOARD.get()).build(null));
    public static final Supplier<MenuType<DispatchMenu>> MENU = MENUS.register(KEY,
        () -> IMenuTypeExtension.create(DispatchMenu::client));

    private static final Map<ServerLevel, ArrayList<DispatchBoard>> DUE = new IdentityHashMap<>();

    private Dispatch() {}

    public static void init(IEventBus bus) {
        ITEMS.registerSimpleBlockItem(BOARD, new Item.Properties().stacksTo(1));
        BLOCKS.register(bus);
        ITEMS.register(bus);
        ENTITIES.register(bus);
        MENUS.register(bus);
        bus.addListener(Dispatch::ports);
        NeoForge.EVENT_BUS.addListener(EventPriority.LOWEST, Dispatch::closeRounds);
        NeoForge.EVENT_BUS.addListener(Dispatch::unload);
        NeoForge.EVENT_BUS.addListener(Dispatch::beforeBreak);
        // Attach the ticket before tools such as the recovery driver move drops to a backpack.
        NeoForge.EVENT_BUS.addListener(EventPriority.HIGH, Dispatch::packDrop);
    }

    private static void ports(RegisterCapabilitiesEvent event) {
        event.registerBlockEntity(Capabilities.ItemHandler.BLOCK, TYPE.get(),
            (be, side) -> TransferAccess.items(be, side, be.items));
        event.registerBlockEntity(Capabilities.FluidHandler.BLOCK, TYPE.get(),
            (be, side) -> TransferAccess.fluid(be, side, be.liquid));
        event.registerBlockEntity(Capabilities.EnergyStorage.BLOCK, TYPE.get(),
            (be, side) -> TransferAccess.power(be, side, be.power));
    }

    static void due(ServerLevel world, DispatchBoard board) {
        DUE.computeIfAbsent(world, ignored -> new ArrayList<>()).add(board);
    }

    private static void unload(LevelEvent.Unload event) {
        if (event.getLevel() instanceof ServerLevel world) DUE.remove(world);
    }

    private static void closeRounds(LevelTickEvent.Post event) {
        if (!(event.getLevel() instanceof ServerLevel world)) return;
        var list = DUE.get(world);
        if (list == null || list.isEmpty()) return;
        // All machine ticks and the belt timing wheel have now completed. Only
        // boards reaching the deadline or finishing a late batch are queued.
        try {
            for (int i = 0; i < list.size(); i++) list.get(i).settle(world);
        } finally {
            list.clear();
        }
    }

    private static void beforeBreak(BlockEvent.BreakEvent event) {
        if (!event.getState().is(BOARD.get()) || !(event.getLevel() instanceof ServerLevel world)) return;
        var player = event.getPlayer();
        var pos = event.getPos();
        if (!ClaimAccess.canEdit(player, pos)) {
            event.setCanceled(true);
        } else if (!player.isCreative() && world.getBlockEntity(pos) instanceof DispatchBoard board
                && board.hasRecords() && !event.getState().canHarvestBlock(world, pos, player)) {
            event.setCanceled(true);
            player.displayClientMessage(Component.literal("§e验收台里有合同记录。请用合适的镐拆下，进度会一起保存在拆下的方块里。"), true);
        }
    }

    private static void packDrop(BlockDropsEvent event) {
        if (!(event.getBlockEntity() instanceof DispatchBoard board) || !board.hasRecords()) return;
        for (var entity : event.getDrops()) {
            var stack = entity.getItem();
            if (stack.is(BOARD.get().asItem())) {
                board.seal(event.getLevel(), stack);
                break;
            }
        }
    }
}
