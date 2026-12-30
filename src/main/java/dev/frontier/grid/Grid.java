package dev.frontier.grid;

import dev.frontier.industry.Mill;
import dev.frontier.industry.MillItem;
import java.util.Arrays;
import java.util.EnumMap;
import java.util.Map;
import java.util.function.Supplier;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.inventory.MenuType;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.Rarity;
import net.minecraft.world.item.crafting.RecipeSerializer;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.entity.BlockEntityType;
import net.neoforged.bus.api.IEventBus;
import net.neoforged.fml.loading.FMLEnvironment;
import net.neoforged.neoforge.capabilities.Capabilities;
import net.neoforged.neoforge.capabilities.RegisterCapabilitiesEvent;
import net.neoforged.neoforge.common.extensions.IMenuTypeExtension;
import net.neoforged.neoforge.registries.DeferredBlock;
import net.neoforged.neoforge.registries.DeferredItem;
import net.neoforged.neoforge.registries.DeferredRegister;

/** Frontier electric infrastructure. The block ids double as translation and data keys. */
public final class Grid {
    private Grid() {}
    static final String ID = "frontier";
    private static final DeferredRegister.Blocks BLOCKS = DeferredRegister.createBlocks(ID);
    private static final DeferredRegister.Items ITEMS = DeferredRegister.createItems(ID);
    private static final DeferredRegister<BlockEntityType<?>> ENTITIES =
        DeferredRegister.create(BuiltInRegistries.BLOCK_ENTITY_TYPE, ID);
    private static final DeferredRegister<MenuType<?>> MENUS = DeferredRegister.create(BuiltInRegistries.MENU, ID);
    private static final DeferredRegister<RecipeSerializer<?>> RECIPES =
        DeferredRegister.create(BuiltInRegistries.RECIPE_SERIALIZER, ID);
    static final Supplier<MatrixUpgrade.Serializer> MATRIX_UPGRADE =
        RECIPES.register("crafting_shaped", MatrixUpgrade.Serializer::new);

    enum Kind {
        HEARTH("hearth_generator", 48, 96_000, 256),
        WIND("wind_rotor", 48, 24_000, 128),
        SUN("solar_array", 128, 64_000, 512),
        FUEL("fuel_turbine", 1_280, 640_000, 4_096),
        FUSION("fusion_core", 16_384, 8_192_000, 32_768),
        BATTERY("accumulator", 0, 4_000_000, 4_096),
        BANK("matrix_bank", 0, 64_000_000, 32_768),
        TAP("line_tap", 0, 1_024, 1_024),
        HV("resonant_tap", 0, 8_192, 8_192),
        TOWER("pylon", 0, 0, 8_192),
        POLE("utility_pole", 0, 0, 0);

        final String id;
        final int production, capacity, rate;
        Kind(String id, int production, int capacity, int rate) {
            this.id = id;
            this.production = production;
            this.capacity = capacity;
            this.rate = rate;
        }

        boolean terminal() { return this == TAP || this == HV; }
        boolean relay() { return this == TOWER || this == POLE; }
        int height() { return this == TOWER ? 4 : this == POLE ? 3 : 1; }
        PylonColumn column() { return this == POLE ? POLE_COLUMN.get() : COLUMN.get(); }
        boolean node() { return terminal() || relay(); }
        boolean storage() { return this == BATTERY || this == BANK; }
        boolean fueled() { return this == HEARTH || this == FUEL || this == FUSION; }
        boolean renewable() { return this == WIND || this == SUN; }
        int maxLinks() { return this == TOWER ? 8 : 4; }
        int range() { return this == TOWER ? 64 : this == HV ? 48 : 24; }
        Block block() { return TYPES.get(this).get(); }
    }

    static final Map<Kind, DeferredBlock<GridBlock>> TYPES = new EnumMap<>(Kind.class);
    static {
        for (Kind kind : Kind.values()) {
            DeferredBlock<GridBlock> block = BLOCKS.register(kind.id, () -> kind==Kind.FUSION||kind==Kind.FUEL ? new GridBlock.Generator(kind):new GridBlock(kind));
            TYPES.put(kind, block);
            if(kind==Kind.FUEL||kind==Kind.FUSION)ITEMS.register(kind.id,()->new MillItem(block.get()));
            else ITEMS.registerSimpleBlockItem(block);
        }
    }

    static final DeferredBlock<PylonColumn> COLUMN = BLOCKS.register("pylon_column", PylonColumn::new);
    static final DeferredBlock<PylonColumn> POLE_COLUMN = BLOCKS.register("pole_column", PylonColumn.Wood::new);
    static final DeferredItem<Spool> SPOOL = ITEMS.registerItem("wire_spool", Spool::new, new Item.Properties().stacksTo(1));
    static final DeferredBlock<LaunchControl> PAD = BLOCKS.register("launch_pad", LaunchControl::new);
    static final DeferredItem<FlightRecord> RECORD = ITEMS.registerItem("flight_record", FlightRecord::new,
        new Item.Properties().rarity(Rarity.EPIC).stacksTo(1).fireResistant());
    static { ITEMS.registerSimpleBlockItem(PAD); }
    static final Supplier<BlockEntityType<LaunchPad>> PAD_ENTITY = ENTITIES.register("launch_pad",
        () -> BlockEntityType.Builder.of(LaunchPad::new, PAD.get()).build(null));
    public static final Supplier<BlockEntityType<PowerUnit>> UNITS = ENTITIES.register("power_unit",
        () -> BlockEntityType.Builder.of(PowerUnit::new, blocks(false)).build(null));
    static final Supplier<BlockEntityType<WireNode>> NODES = ENTITIES.register("wire_node",
        () -> BlockEntityType.Builder.of(WireNode::new, blocks(true)).build(null));
    static final Supplier<MenuType<GridMenu>> PANEL = MENUS.register("grid_panel",
        () -> IMenuTypeExtension.create(GridMenu::client));

    private static Block[] blocks(boolean nodes) {
        return Arrays.stream(Kind.values()).filter(k -> k.node() == nodes).map(Kind::block).toArray(Block[]::new);
    }

    public static void init(IEventBus modBus) {
        BLOCKS.register(modBus);
        ITEMS.register(modBus);
        ENTITIES.register(modBus);
        MENUS.register(modBus);
        RECIPES.register(modBus);
        modBus.addListener(Grid::capabilities);
        PowerUnit.install();
        if (FMLEnvironment.dist.isClient()) GridClient.install(modBus);
    }

    private static void capabilities(RegisterCapabilitiesEvent event) {
        event.registerBlockEntity(Capabilities.EnergyStorage.BLOCK, UNITS.get(), (be,side)->Mill.formed(be.getBlockState())?null:be.electricFace(side));
        event.registerBlockEntity(Capabilities.ItemHandler.BLOCK, UNITS.get(), (be,side)->Mill.formed(be.getBlockState())?null:be.fuelFace(side));
        event.registerBlockEntity(Capabilities.EnergyStorage.BLOCK, NODES.get(), WireNode::capability);
        event.registerBlockEntity(Capabilities.EnergyStorage.BLOCK, PAD_ENTITY.get(), LaunchPad::capability);
    }

    static ResourceLocation id(String path) { return ResourceLocation.fromNamespaceAndPath(ID, path); }
}
