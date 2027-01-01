package dev.frontier.field;

import dev.frontier.industry.Mill;
import dev.frontier.industry.MillItem;
import dev.frontier.grid.TransferAccess;
import java.util.EnumMap;
import java.util.Map;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.core.registries.Registries;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.tags.TagKey;
import net.minecraft.world.item.BlockItem;
import net.minecraft.world.item.Item;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.RotatedPillarBlock;
import net.minecraft.world.level.block.SoundType;
import net.minecraft.world.level.block.entity.BlockEntityType;
import net.minecraft.world.level.block.state.BlockBehaviour;
import net.minecraft.world.level.levelgen.feature.Feature;
import net.minecraft.world.level.material.MapColor;
import net.minecraft.world.level.material.PushReaction;
import net.neoforged.bus.api.IEventBus;
import net.neoforged.fml.loading.FMLEnvironment;
import net.neoforged.neoforge.capabilities.Capabilities;
import net.neoforged.neoforge.capabilities.RegisterCapabilitiesEvent;
import net.neoforged.neoforge.registries.DeferredBlock;
import net.neoforged.neoforge.registries.DeferredHolder;
import net.neoforged.neoforge.registries.DeferredItem;
import net.neoforged.neoforge.registries.DeferredRegister;

public final class Field {
    private Field() {}
    private static final String ID = "frontier";
    private static final DeferredRegister.Blocks BLOCKS = DeferredRegister.createBlocks(ID);
    private static final DeferredRegister.Items ITEMS = DeferredRegister.createItems(ID);
    private static final DeferredRegister<BlockEntityType<?>> ENTITIES = DeferredRegister.create(Registries.BLOCK_ENTITY_TYPE, ID);
    private static final DeferredRegister<Feature<?>> FEATURES = DeferredRegister.create(Registries.FEATURE, ID);
    static final TagKey<Block> MATERIALS = TagKey.create(Registries.BLOCK, key("construction_materials"));
    static final TagKey<Block> PRINTABLE = TagKey.create(Registries.BLOCK, key("printable_machines"));
    static final TagKey<Block> TRACKS = TagKey.create(Registries.BLOCK, key("printable_tracks"));

    public static final Map<Seam, DeferredBlock<DepositBlock>> DEPOSITS = new EnumMap<>(Seam.class);
    public static final DeferredBlock<DrillBlock> DRILL = BLOCKS.register("drill", () -> new DrillBlock(false, drillProps()));
    public static final DeferredBlock<DrillBlock> TURBO_DRILL = BLOCKS.register("turbo_drill", () -> new DrillBlock(true, drillProps()));
    public static final DeferredHolder<BlockEntityType<?>, BlockEntityType<DrillEntity>> DRILL_ENTITY =
        ENTITIES.register("drill", () -> BlockEntityType.Builder.of(DrillEntity::new, DRILL.get(), TURBO_DRILL.get()).build(null));
    public static final DeferredItem<ScannerItem> SCANNER = ITEMS.register("scanner", () -> new ScannerItem(tool()));
    public static final DeferredItem<SurveyorItem> SURVEYOR = ITEMS.register("surveyor", () -> new SurveyorItem(false, tool()));
    public static final DeferredItem<SurveyorItem> BLUEPRINT = ITEMS.register("blueprint", () -> new SurveyorItem(true, tool()));
    public static final DeferredItem<RouterItem> ROUTER = ITEMS.register("router", () -> new RouterItem(tool()));

    static {
        for (Seam seam : Seam.values()) {
            String id = seam.id + "_deposit";
            DEPOSITS.put(seam, BLOCKS.register(id, () -> new DepositBlock(seam, BlockBehaviour.Properties.of()
                .mapColor(MapColor.STONE).sound(SoundType.DEEPSLATE).strength(-1F, 3600000F)
                .pushReaction(PushReaction.BLOCK).noLootTable().isValidSpawn((a,b,c,d) -> false)
                .lightLevel(s -> seam == Seam.PRISM ? 8 : 3))));
        }
        for (String id : new String[]{"prism_shard", "sulfur", "crude_oil", "bauxite"}) {
            ITEMS.registerSimpleItem(id);
        }
        FEATURES.register("ground", GroundFeature::new);
        FEATURES.register("seams", SeamFeature::new);
        BLOCKS.registerSimpleBlock("foundation", BlockBehaviour.Properties.of()
            .mapColor(MapColor.STONE).sound(SoundType.STONE).strength(1.8F, 8F));
        BLOCKS.registerSimpleBlock("steel_deck", metal());
        BLOCKS.register("girder", () -> new RotatedPillarBlock(airy()));
        BLOCKS.register("safety_rail", () -> new ServiceGateBlock.Rail(metal().noOcclusion()));
        BLOCKS.register("ramp", () -> new RampBlock(metal().noOcclusion()));
        BLOCKS.register("gantry", () -> new OpenworkBlock(airy()));
        BLOCKS.register("grating", () -> new OpenworkBlock(airy()));
        BLOCKS.registerSimpleBlock("panel", metal());
        BLOCKS.register("panel_window", () -> new OpenworkBlock(airy().sound(SoundType.GLASS)));
        BLOCKS.registerSimpleBlock("factory_lamp", metal().lightLevel(s -> 15));
        BLOCKS.registerSimpleBlock("stripe_tile", metal());
        BLOCKS.register("lift_pad", () -> new LiftPadBlock(metal().lightLevel(s -> 6).pushReaction(PushReaction.BLOCK)));
        BLOCKS.register("service_gate", () -> new ServiceGateBlock(metal().noOcclusion().pushReaction(PushReaction.BLOCK)));
        BLOCKS.register("guarded_ramp", () -> new GuardedRampBlock(metal().noOcclusion().pushReaction(PushReaction.BLOCK)));
        BLOCKS.register("brace", () -> new BraceBlock(airy()));
        for (DeferredHolder<Block, ? extends Block> block : BLOCKS.getEntries()) {
            ITEMS.register(block.getId().getPath(), () -> block.get() instanceof DrillBlock ? new MillItem(block.get()) : new BlockItem(block.get(), new Item.Properties()));
        }
    }

    private static BlockBehaviour.Properties metal() {
        return BlockBehaviour.Properties.of().mapColor(MapColor.METAL).sound(SoundType.METAL).strength(1.8F, 9F);
    }

    private static BlockBehaviour.Properties airy() {
        return metal().noOcclusion().isValidSpawn((s,b,p,t) -> false)
            .isViewBlocking((s,b,p) -> false).isSuffocating((s,b,p) -> false);
    }

    private static BlockBehaviour.Properties drillProps() {
        return metal().strength(3F, 8F).pushReaction(PushReaction.BLOCK).noOcclusion()
            .lightLevel(state -> state.getValue(DrillBlock.LIT) ? 7 : 0);
    }

    private static Item.Properties tool() { return new Item.Properties().stacksTo(1); }
    static ResourceLocation key(String path) { return ResourceLocation.fromNamespaceAndPath(ID, path); }
    public static Item product(Seam seam) { return BuiltInRegistries.ITEM.get(ResourceLocation.parse(seam.itemId)); }
    static Component text(String key, Object... args) { return Component.translatable("field.frontier." + key, args); }
    static Component grade(int i) { return text("grade." + i); }
    static Component material(Seam seam) { return product(seam).getDescription(); }

    public static void init(IEventBus modBus) {
        BLOCKS.register(modBus);
        ITEMS.register(modBus);
        ENTITIES.register(modBus);
        FEATURES.register(modBus);
        modBus.addListener(Field::capabilities);
        net.neoforged.neoforge.common.NeoForge.EVENT_BUS.addListener(net.neoforged.bus.api.EventPriority.LOWEST, SiteClearing::use);
        SiteRoutes.install();
        LiftPadBlock.install();
        if (FMLEnvironment.dist.isClient()) FieldClient.install();
    }

    private static void capabilities(RegisterCapabilitiesEvent event) {
        event.registerBlockEntity(Capabilities.EnergyStorage.BLOCK, DRILL_ENTITY.get(),
            (be, side) -> Mill.formed(be.getBlockState()) ? null : TransferAccess.power(be,side,be.power));
        event.registerBlockEntity(Capabilities.ItemHandler.BLOCK, DRILL_ENTITY.get(),
            (be, side) -> Mill.formed(be.getBlockState()) ? null : TransferAccess.items(be,side,be.outlet));
    }
}
