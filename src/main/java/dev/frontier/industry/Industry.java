package dev.frontier.industry;

import java.util.*;
import dev.frontier.grid.TransferAccess;
import java.util.function.Supplier;
import net.minecraft.core.registries.*;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.inventory.MenuType;
import net.minecraft.world.item.*;
import net.minecraft.world.level.block.*;
import net.minecraft.world.level.block.entity.BlockEntityType;
import net.minecraft.world.level.material.Fluid;
import net.neoforged.bus.api.IEventBus;
import net.neoforged.fml.event.lifecycle.FMLCommonSetupEvent;
import net.neoforged.neoforge.capabilities.*;
import net.neoforged.neoforge.common.NeoForge;
import net.neoforged.neoforge.common.extensions.IMenuTypeExtension;
import net.neoforged.neoforge.event.entity.player.PlayerEvent;
import net.neoforged.neoforge.fluids.*;
import net.neoforged.neoforge.registries.*;

public final class Industry {
    public static final String ID="frontier";
    public static ResourceLocation id(String path) {return ResourceLocation.fromNamespaceAndPath(ID,path);}
    public static Item item(String key) {return BuiltInRegistries.ITEM.get(id(key));}
    public static final Map<String,DeferredBlock<PlantBlock>> PLANTS=new LinkedHashMap<>();
    public static final Map<String,DeferredBlock<LineBlock>> LINES=new LinkedHashMap<>();
    public static final Map<String,DeferredHolder<FluidType,FluidType>> TYPES=new LinkedHashMap<>();
    private static final DeferredRegister.DataComponents COMPONENTS=DeferredRegister.createDataComponents(Registries.DATA_COMPONENT_TYPE,ID);
    static final Supplier<net.minecraft.core.component.DataComponentType<SimpleFluidContent>> CONTENTS=
        COMPONENTS.<SimpleFluidContent>registerComponentType("fluid",b->b.persistent(SimpleFluidContent.CODEC).networkSynchronized(SimpleFluidContent.STREAM_CODEC));
    private static final DeferredRegister.Blocks BLOCKS=DeferredRegister.createBlocks(ID);
    private static final DeferredRegister.Items ITEMS=DeferredRegister.createItems(ID);
    private static final DeferredRegister<FluidType> FLUID_TYPES=DeferredRegister.create(NeoForgeRegistries.FLUID_TYPES,ID);
    private static final DeferredRegister<Fluid> FLUIDS=DeferredRegister.create(BuiltInRegistries.FLUID,ID);
    private static final DeferredRegister<BlockEntityType<?>> ENTITIES=DeferredRegister.create(BuiltInRegistries.BLOCK_ENTITY_TYPE,ID);
    private static final DeferredRegister<MenuType<?>> MENUS=DeferredRegister.create(BuiltInRegistries.MENU,ID);
    private static final DeferredRegister<CreativeModeTab> TABS=DeferredRegister.create(Registries.CREATIVE_MODE_TAB,ID);
    static final DeferredBlock<FreightContainer> FREIGHT=BLOCKS.register("freight_container",FreightContainer::new);
    static final Supplier<BlockEntityType<FreightInventory>> CARGO=ENTITIES.register("freight_container",
        ()->BlockEntityType.Builder.of(FreightInventory::new,FREIGHT.get()).build(null));
    static final Supplier<MenuType<FreightMenu>> BAYS=MENUS.register("freight_container",()->IMenuTypeExtension.create(FreightMenu::client));
    static final DeferredBlock<IndustrialCrate> CRATE=BLOCKS.register("industrial_crate",IndustrialCrate::new);
    static final Supplier<BlockEntityType<IndustrialCrate.Storage>> STORAGE=ENTITIES.register("industrial_crate",
        ()->BlockEntityType.Builder.of(IndustrialCrate.Storage::new,CRATE.get()).build(null));
    static final Supplier<BlockEntityType<PlantEntity>> PLANT=ENTITIES.register("plant",
        ()->BlockEntityType.Builder.of(PlantEntity::new,PLANTS.values().stream().map(Supplier::get).toArray(Block[]::new)).build(null));
    static final Supplier<BlockEntityType<LineEntity>> LINE=ENTITIES.register("line",
        ()->BlockEntityType.Builder.of(LineEntity::new,LINES.values().stream().map(Supplier::get).toArray(Block[]::new)).build(null));
    public static final Supplier<MenuType<FlowMenu>> FLOW=MENUS.register("flow",()->IMenuTypeExtension.create(FlowMenu::client));
    public static final Supplier<MenuType<SurveyMenu>> SURVEY=MENUS.register("survey",()->IMenuTypeExtension.create(SurveyMenu::client));
    public static final Supplier<MenuType<PanelMenu>> PANEL=MENUS.register("controls",()->IMenuTypeExtension.create(PanelMenu::client));

    public static void init(IEventBus bus) {
        ITEMS.registerSimpleBlockItem(CRATE);
        ITEMS.register("freight_container",()->new FreightContainer.CrateItem(FREIGHT.get()));
        Catalog data=Catalog.DATA;
        data.parts.forEach(k->{
            if(k.equals("fluid_canister"))ITEMS.registerItem(k,Canister::new,new Item.Properties().stacksTo(1));
            else if(k.equals("sensor"))ITEMS.registerItem(k,Telemetry::new);
            else if(k.equals("fertilizer")) ITEMS.registerItem(k,BoneMealItem::new);
            else if(Set.of("wrench","process_card","dispatch_chip").contains(k))ITEMS.registerItem(k,properties->new Item(properties){
                @Override public boolean doesSneakBypassUse(ItemStack stack,net.minecraft.world.level.LevelReader w,net.minecraft.core.BlockPos p,Player player){return true;}
            },new Item.Properties().stacksTo(1));
            else ITEMS.registerSimpleItem(k,new Item.Properties().stacksTo(k.equals("ark")?1:64));
        });
        data.machines.forEach((k,v)->{
            var b=BLOCKS.register(k,()->new PlantBlock(k));
            PLANTS.put(k,b);ITEMS.register(k,()->new MillItem(b.get()));
        });
        data.transport.forEach(k->{
            var b=BLOCKS.register(k,()->k.equals("pipe")?new PipeBlock():k.endsWith("belt")?new BeltBlock(k):new LineBlock(k));
            LINES.put(k,b);ITEMS.registerSimpleBlockItem(b);
        });
        data.liquids.forEach(k->{
            DeferredHolder<FluidType,FluidType> type=FLUID_TYPES.register(k,()->new FluidType(FluidType.Properties.create().canSwim(false).canDrown(false)) {});
            TYPES.put(k,type);
            Supplier<BaseFlowingFluid.Properties> properties=()->new BaseFlowingFluid.Properties(type,
                ()->BuiltInRegistries.FLUID.get(id(k)),()->BuiltInRegistries.FLUID.get(id("flowing_"+k)));
            FLUIDS.register(k,()->new BaseFlowingFluid.Source(properties.get()));
            FLUIDS.register("flowing_"+k,()->new BaseFlowingFluid.Flowing(properties.get()));
        });
        TABS.register("workshop",()->CreativeModeTab.builder()
            .icon(()->new ItemStack(item("roller"))).title(Component.translatable("itemGroup.frontier"))
            .displayItems((p,out)-> {
                Set<Item> shown=new LinkedHashSet<>();
                for(String key : List.of("scanner","surveyor","blueprint","drill","turbo_drill","hearth_generator","wire_spool","line_tap","utility_pole","pylon","industrial_crate","freight_container","wrench")) shown.add(item(key));
                PLANTS.values().forEach(b->shown.add(b.get().asItem()));
                LINES.values().forEach(b->shown.add(b.get().asItem()));
                for(Item i:BuiltInRegistries.ITEM) if(BuiltInRegistries.ITEM.getKey(i).getNamespace().equals(ID)) shown.add(i);
                shown.remove(Items.AIR);shown.forEach(out::accept);
            }).build());
        Mill.init(BLOCKS,bus);
        COMPONENTS.register(bus);BLOCKS.register(bus); ITEMS.register(bus); FLUID_TYPES.register(bus); FLUIDS.register(bus);
        ENTITIES.register(bus); MENUS.register(bus); TABS.register(bus);
        bus.addListener(Industry::ports);
        bus.addListener(Industry::validate);
        NeoForge.EVENT_BUS.addListener(Industry::login);
        NeoForge.EVENT_BUS.addListener(Industry::guardFluid);
        NeoForge.EVENT_BUS.addListener(FreightContainer::protect);
        Transit.init();
        CargoStream.init(bus);
    }
    private static void guardFluid(net.neoforged.neoforge.event.level.BlockEvent.BreakEvent event){
        if(!(event.getPlayer() instanceof ServerPlayer sp)||sp.isCreative()||sp.isShiftKeyDown())return;
        if(Mill.formed(event.getState()))return;
        if(!(event.getState().getBlock() instanceof LineBlock||event.getState().getBlock() instanceof PlantBlock))return;
        var be=event.getLevel().getBlockEntity(event.getPos());
        int n=be instanceof PlantEntity machine?machine.storedLiquid():be instanceof LineEntity line?line.storedLiquid():0;
        if(n<=0)return;
        event.setCanceled(true);
        sp.displayClientMessage(be instanceof PlantEntity machine ? machine.liquidWarning() :
                Component.literal("§e机器里还剩 "+n+" mB 液体。请先用便携液罐抽走，或潜行拆除（液体会丢掉）。"),true);
    }
    private static void validate(FMLCommonSetupEvent event) {
        event.enqueueWork(()->Catalog.DATA.recipes.forEach(Catalog.Process::validate));
    }
    private static void ports(RegisterCapabilitiesEvent event){
        event.registerBlockEntity(Capabilities.ItemHandler.BLOCK,STORAGE.get(),IndustrialCrate.Storage::items);
        event.registerBlock(Capabilities.ItemHandler.BLOCK,FreightInventory::port,FREIGHT.get());
        event.registerItem(Capabilities.FluidHandler.ITEM,(stack,ctx)->Canister.tank(stack),item("fluid_canister"));
        event.registerBlockEntity(Capabilities.ItemHandler.BLOCK,PLANT.get(),(be,side)->Mill.formed(be.getBlockState())?null:TransferAccess.items(be,side,be.automation));
        event.registerBlockEntity(Capabilities.EnergyStorage.BLOCK,PLANT.get(),(be,side)->Mill.formed(be.getBlockState())?null:TransferAccess.power(be,side,be.power));
        event.registerBlockEntity(Capabilities.FluidHandler.BLOCK,PLANT.get(),(be,side)->Mill.formed(be.getBlockState())?null:TransferAccess.fluid(be,side,be.fluidPort()));
        event.registerBlockEntity(Capabilities.ItemHandler.BLOCK,LINE.get(),(be,side)->TransferAccess.items(be,side,be.items(side)));
        event.registerBlockEntity(Capabilities.FluidHandler.BLOCK,LINE.get(),(be,side)->TransferAccess.fluid(be,side,be.fluid(side)));
        event.registerBlockEntity(Capabilities.EnergyStorage.BLOCK,LINE.get(),(be,side)->TransferAccess.power(be,side,be.power));
    }
    private static void login(PlayerEvent.PlayerLoggedInEvent e){
        if(!(e.getEntity() instanceof ServerPlayer p))return;
        var tag=p.getPersistentData().getCompound(Player.PERSISTED_NBT_TAG);
        if(tag.getBoolean("frontier:intro"))return;
        BuiltInRegistries.ITEM.getOptional(ResourceLocation.parse("ftbquests:book")).ifPresent(book->{
            var stack=new ItemStack(book);
            if(!p.getInventory().contains(stack)&&!p.addItem(stack))p.drop(stack,false);
            p.sendSystemMessage(Component.literal("§6拓境工业 §f右击任务书或按 ")
                .append(Component.keybind("key.ftbquests.quests").withColor(0xffdd55))
                .append("§f，点「开局必读」的勾，领取面包、火把和树苗。"));
        });
        p.sendSystemMessage(Component.literal("§7先做工作台和石镐，再做勘探仪找矿。按 ")
            .append(Component.keybind("key.frontier.guide").withColor(0xffdd55))
            .append(" §7看装配，按 ").append(Component.keybind("key.frontier.plan").withColor(0xffdd55))
            .append(" §7查用料和科研。"));
        if(p.serverLevel().getServer().isDedicatedServer()||p.serverLevel().getServer().getPlayerCount()>1)
            p.sendSystemMessage(Component.literal("§7一起建厂可先组队，再用 §e/frontier site §7查看营地。详见任务书「联机先选营地」。"));
        tag.putBoolean("frontier:intro",true);p.getPersistentData().put(Player.PERSISTED_NBT_TAG,tag);
    }
}
