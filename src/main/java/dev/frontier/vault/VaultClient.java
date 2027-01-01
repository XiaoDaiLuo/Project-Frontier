package dev.frontier.vault;

import com.mojang.blaze3d.platform.InputConstants;
import dev.frontier.client.FrontierWidgets;
import java.lang.ref.WeakReference;
import net.minecraft.client.KeyMapping;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.components.EditBox;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.gui.screens.inventory.AbstractContainerScreen;
import net.minecraft.client.gui.screens.inventory.InventoryScreen;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.network.chat.Component;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.inventory.ChestMenu;
import net.neoforged.api.distmarker.Dist;
import net.neoforged.bus.api.EventPriority;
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
    private static InputConstants.Key openingKey,closingKey;
    private static WeakReference<Screen> returnedTo;
    private record OrderTarget(String item,int missing,boolean shared,Screen parent,long expires){}
    private static OrderTarget orderTarget;
    public static void questButton(Runnable open){quests=open;}
    public static void open(){openOrder("",0,false);}
    /** Navigation only. The server rechecks every withdrawal when the user requests it. */
    public static void openOrder(String item,int missing,boolean shared){
        var mc=Minecraft.getInstance();
        orderTarget=null;
        if(mc.player!=null&&mc.player.containerMenu.getCarried().isEmpty()&&!(mc.screen instanceof VaultScreen)
            &&!(mc.player.containerMenu instanceof VaultCraftMenu)){
            if(missing>0&&!item.isEmpty())orderTarget=new OrderTarget(item,missing,shared,mc.screen,mc.player.tickCount+100L);
            PacketDistributor.sendToServer(new VaultSync.Request(0,VaultSync.OPEN,0,"",0,0));
        }
    }
    @SubscribeEvent public static void register(RegisterKeyMappingsEvent e){e.register(KEY);}
    @SubscribeEvent public static void menus(RegisterMenuScreensEvent e){
        VaultSync.clientReceiver=VaultClient::receive;
        e.register(VaultCraftMenu.type(),VaultCraftScreen::new);
    }
    @SubscribeEvent public static void key(ClientTickEvent.Post e){
        if(orderTarget!=null){
            var mc=Minecraft.getInstance();
            if(mc.player==null||mc.player.tickCount>orderTarget.expires||mc.screen!=orderTarget.parent)orderTarget=null;
        }
        if(!KEY.consumeClick())return;
        while(KEY.consumeClick()){} // One request per tick, even when multiple repeats were queued.
        if(Minecraft.getInstance().screen==null){
            openingKey=KEY.isDown()&&KEY.getKey().getType()!=InputConstants.Type.MOUSE?KEY.getKey():null;
            open();
        }
    }
    // The vault binding is IN_GAME, so check its actual input and modifier without requiring
    // that conflict context to remain active after a screen has opened.
    static boolean matches(KeyMapping binding,int key,int scan,int mods){
        if(binding.isUnbound()||!binding.matches(key,scan))return false;
        return switch(binding.getKeyModifier()){
            case NONE->true;
            case SHIFT->(mods&GLFW.GLFW_MOD_SHIFT)!=0;
            case ALT->(mods&GLFW.GLFW_MOD_ALT)!=0;
            case CONTROL->(mods&(Minecraft.ON_OSX?GLFW.GLFW_MOD_SUPER:GLFW.GLFW_MOD_CONTROL))!=0;
        };
    }
    public static boolean closeKey(Screen screen,int key,int scan,int mods){
        var mc=Minecraft.getInstance();
        if(mc.screen!=screen||!(matches(mc.options.keyInventory,key,scan,mods)||matches(KEY,key,scan,mods)))return false;
        var input=InputConstants.getKey(key,scan);
        if(input.equals(openingKey))return true;
        screen.onClose();
        closingKey=input;
        returnedTo=mc.screen==null?null:new WeakReference<>(mc.screen);
        return true;
    }
    private static boolean sideButton(KeyMapping binding,int button){
        return binding.matchesMouse(button)&&binding.getKeyModifier().isActive(KeyConflictContext.IN_GAME);
    }
    public static boolean closeMouse(Screen screen,int button){
        if(button<GLFW.GLFW_MOUSE_BUTTON_4||screen.getFocused() instanceof EditBox field&&field.canConsumeInput())return false;
        var mc=Minecraft.getInstance();
        if(mc.screen!=screen||!(sideButton(mc.options.keyInventory,button)||sideButton(KEY,button)))return false;
        screen.onClose();
        return true;
    }
    private static void released(InputConstants.Key input){
        if(input.equals(openingKey))openingKey=null;
        if(input.equals(closingKey)){closingKey=null;returnedTo=null;}
    }
    @SubscribeEvent(receiveCanceled=true) public static void keyUp(ScreenEvent.KeyReleased.Pre e){
        released(InputConstants.getKey(e.getKeyCode(),e.getScanCode()));
    }
    @SubscribeEvent(priority=EventPriority.HIGHEST) public static void parentRepeat(ScreenEvent.KeyPressed.Pre e){
        // Holding the closing key must not also close the inventory underneath.
        if(returnedTo!=null&&returnedTo.get()==e.getScreen()&&closingKey.equals(InputConstants.getKey(e.getKeyCode(),e.getScanCode())))
            e.setCanceled(true);
    }
    @SubscribeEvent public static void keyInput(InputEvent.Key e){
        var input=InputConstants.getKey(e.getKey(),e.getScanCode());
        if(e.getAction()!=GLFW.GLFW_REPEAT){released(input);return;}
        var mc=Minecraft.getInstance();
        if(mc.screen!=null)return;
        // KeyboardHandler enqueues each world repeat as a click before it posts this event.
        if(input.equals(KEY.getKey()))KEY.consumeClick();
        if(input.equals(closingKey)&&input.equals(mc.options.keyInventory.getKey()))mc.options.keyInventory.consumeClick();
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
        openingKey=closingKey=null;returnedTo=null;
        inventoryButton=null;orderTarget=null;VaultSync.receive(null,new CompoundTag());
    }
    static void receive(Player p,CompoundTag tag){
        tag=VaultSync.receive(p,tag);
        var mc=Minecraft.getInstance();
        if(mc.screen instanceof VaultScreen screen){
            if(!tag.contains("token"))screen.onClose();
            else screen.refresh(tag);
        }else if(tag.getBoolean("open")&&p==mc.player&&!(p.containerMenu instanceof VaultCraftMenu)){
            var vault=new VaultScreen(tag,p.containerMenu);
            var target=orderTarget;
            orderTarget=null;
            if(target!=null&&mc.screen==target.parent&&p.tickCount<=target.expires)
                vault.focusOrder(target.item,target.missing,target.shared);
            // Resolve the parent when the reply arrives. A hotkey or a closed container can
            // leave us in-world, where pushGuiLayer alone would keep mouse look enabled.
            if(mc.screen==null)mc.setScreen(vault);
            else{
                mc.pushGuiLayer(vault);
                if(mc.screen==vault&&mc.mouseHandler.isMouseGrabbed())mc.mouseHandler.releaseMouse();
            }
        }
    }
}
