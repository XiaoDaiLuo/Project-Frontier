package dev.frontier.vault;

import com.mojang.blaze3d.platform.InputConstants;
import dev.frontier.client.FrontierWidgets;
import net.minecraft.client.KeyMapping;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.screens.inventory.AbstractContainerScreen;
import net.minecraft.client.gui.screens.inventory.InventoryScreen;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.network.chat.Component;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.inventory.ChestMenu;
import net.neoforged.api.distmarker.Dist;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.neoforge.client.event.*;
import net.neoforged.neoforge.client.settings.KeyConflictContext;
import net.neoforged.neoforge.network.PacketDistributor;
import org.lwjgl.glfw.GLFW;

@EventBusSubscriber(modid="frontier",value=Dist.CLIENT)
public final class VaultClient {
    private VaultClient(){}
    static Runnable quests;
    private static Button inventoryButton;
    private static final KeyMapping KEY=new KeyMapping("key.frontier.vault",KeyConflictContext.IN_GAME,
        InputConstants.Type.KEYSYM,GLFW.GLFW_KEY_UNKNOWN,"key.categories.frontier");
    public static void questButton(Runnable open){quests=open;}
    public static void open(){
        var mc=Minecraft.getInstance();
        if(mc.player!=null&&mc.player.containerMenu.getCarried().isEmpty()&&!(mc.screen instanceof VaultScreen)
            &&!(mc.player.containerMenu instanceof VaultCraftMenu))
            PacketDistributor.sendToServer(new VaultSync.Request(0,VaultSync.OPEN,0,"",0,0));
    }
    @SubscribeEvent public static void register(RegisterKeyMappingsEvent e){e.register(KEY);}
    @SubscribeEvent public static void menus(RegisterMenuScreensEvent e){
        VaultSync.clientReceiver=VaultClient::receive;
        e.register(VaultCraftMenu.type(),VaultCraftScreen::new);
    }
    @SubscribeEvent public static void key(ClientTickEvent.Post e){
        while(KEY.consumeClick())if(Minecraft.getInstance().screen==null)open();
    }
    @SubscribeEvent public static void attach(ScreenEvent.Init.Post e){
        if(!(e.getScreen() instanceof AbstractContainerScreen<?> screen))return;
        var menu=screen.getMenu();
        if(!(screen instanceof InventoryScreen)&&!(menu instanceof ChestMenu)&&!VaultMoves.freight(menu))return;
        // Keep every hit target inside the host panel, clear of FTB icons, JEI and the recipe book.
        if(screen instanceof InventoryScreen inventory){
            inventoryButton=entry(0,0,39,16);
            position(inventory);e.addListener(inventoryButton);
        }else{
            int x=screen.getGuiLeft(),y=screen.getGuiTop();
            if(menu instanceof ChestMenu)e.addListener(entry(x+123,y+screen.getYSize()-96,45,12));
            else e.addListener(entry(x+74,y+143,44,12));
        }
    }
    private static Button entry(int x,int y,int w,int h){
        return FrontierWidgets.button(x,y,w,h,Component.translatable("screen.frontier.vault"),b->open())
            .style(FrontierWidgets.PRIMARY);
    }
    private static void position(InventoryScreen inventory){
        inventoryButton.setPosition(inventory.getGuiLeft()+130,inventory.getGuiTop()+62);
        inventoryButton.visible=inventory.width>=379||!inventory.getRecipeBookComponent().isVisible();
    }
    @SubscribeEvent public static void before(ScreenEvent.Render.Pre e){
        if(e.getScreen() instanceof InventoryScreen screen&&inventoryButton!=null)position(screen);
    }
    @SubscribeEvent public static void disconnected(ClientPlayerNetworkEvent.LoggingOut e){
        inventoryButton=null;VaultSync.receive(null,new CompoundTag());
    }
    static void receive(Player p,CompoundTag tag){
        VaultSync.receive(p,tag);
        var mc=Minecraft.getInstance();
        if(mc.screen instanceof VaultScreen screen){
            if(!tag.contains("token"))screen.onClose();
            else screen.refresh(tag);
        }else if(tag.getBoolean("open")&&p==mc.player&&!(p.containerMenu instanceof VaultCraftMenu)){
            mc.pushGuiLayer(new VaultScreen(tag,p.containerMenu));
        }
    }
}
