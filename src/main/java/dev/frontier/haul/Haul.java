package dev.frontier.haul;

import java.util.List;
import java.util.UUID;
import java.util.function.Supplier;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.network.chat.Component;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.TooltipFlag;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.entity.BlockEntityType;
import net.neoforged.bus.api.EventPriority;
import net.neoforged.bus.api.IEventBus;
import net.neoforged.neoforge.common.NeoForge;
import net.neoforged.neoforge.energy.IEnergyStorage;
import net.neoforged.neoforge.registries.DeferredBlock;
import net.neoforged.neoforge.registries.DeferredRegister;

/** Frontier freight has no entities, chunk tickets or public automation capabilities. */
public final class Haul {
    private static final DeferredRegister.Blocks BLOCKS = DeferredRegister.createBlocks("frontier");
    private static final DeferredRegister.Items ITEMS = DeferredRegister.createItems("frontier");
    private static final DeferredRegister<BlockEntityType<?>> TYPES =
            DeferredRegister.create(BuiltInRegistries.BLOCK_ENTITY_TYPE,"frontier");
    static final DeferredBlock<Beam> BEAM = BLOCKS.register("haul_beam",Beam::new);
    static final DeferredBlock<Station.Head> HEAD = BLOCKS.register("haul_head",Station.Head::new);
    static final DeferredBlock<Station.Bay> BAY = BLOCKS.register("haul_bay",Station.Bay::new);
    static final Supplier<BlockEntityType<Station.Shell>> SHELL = TYPES.register("haul_station",
            ()->BlockEntityType.Builder.of(Station.Shell::new,HEAD.get(),BAY.get()).build(null));

    private Haul() {}

    public static void init(IEventBus bus) {
        ITEMS.register("haul_beam",()->new Beam.Spanner(BEAM.get()));
        ITEMS.registerSimpleBlockItem(HEAD);
        ITEMS.registerSimpleBlockItem(BAY);
        for (String key : List.of("motor","tank","power","dry","cell"))
            ITEMS.registerItem("haul_"+key,properties->new Item(properties) {
                @Override public void appendHoverText(ItemStack stack, TooltipContext ctx, List<Component> lines, TooltipFlag flag) {
                    lines.add(Component.translatable(key.equals("cell")?"haul.tip.cell":"haul.tip.vehicle"));
                }
            });
        BLOCKS.register(bus);
        ITEMS.register(bus);
        TYPES.register(bus);
        bus.addListener(HaulView::register);
        bus.addListener(Panel::register);
        var events = NeoForge.EVENT_BUS;
        events.addListener(Yard::load);
        events.addListener(Yard::login);
        events.addListener(EventPriority.LOW, Yard::prepare);
        events.addListener(EventPriority.NORMAL, Yard::run);
        events.addListener(EventPriority.LOWEST, Yard::report);
        events.addListener(Yard::unload);
        events.addListener(Yard::chunk);
        events.addListener(Yard::depart);
        events.addListener(Yard::stopping);
        events.addListener(Yard::protect);
        events.addListener(Yard::explosion);
        events.addListener(Yard::place);
        events.addListener(Yard::piston);
        events.addListener(Yard::logout);
    }

    public static boolean protectedAt(ServerLevel level, BlockPos pos) {
        return level.dimension()==Level.OVERWORLD && level.getServer().isSameThread()
                && Yard.protectedAt(level,pos);
    }

    /** Only the ledger's internal, authenticated transport paths call these methods.
     * Position names the actual bay (or home head), side points OUT of the station. */
    public static int transfer(ServerLevel level, UUID team, BlockPos station, Direction side,
                               String key, int amount, boolean input, boolean simulate) {
        if (amount<=0 || key==null) return 0;
        var port = port(level,team,station,side);
        return port==null ? 0 : port.move(key,amount,input,simulate);
    }

    public static List<String> offers(ServerLevel level, UUID team, BlockPos station, Direction side) {
        var port = port(level,team,station,side);
        return port==null ? List.of() : port.offers();
    }

    public static IEnergyStorage power(ServerLevel level, UUID team, BlockPos station, Direction side) {
        var port = port(level,team,station,side);
        return port!=null && port.energy() ? port : null;
    }

    private static FreightPort port(ServerLevel level, UUID team, BlockPos pos, Direction side) {
        if (team==null || pos==null || side==null || level.dimension()!=Level.OVERWORLD
                || !level.getServer().isSameThread()) return null;
        var port = Yard.of(level).ports.get(pos);
        return port!=null && port.valid(team,side) ? port : null;
    }
}
