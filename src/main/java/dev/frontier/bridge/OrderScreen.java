package dev.frontier.bridge;

import dev.frontier.client.FrontierUi;
import dev.frontier.client.FrontierWidgets;
import dev.frontier.vault.VaultClient;
import dev.frontier.vault.VaultCounts;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.Component;
import net.neoforged.api.distmarker.Dist;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.fml.event.lifecycle.FMLClientSetupEvent;
import net.neoforged.fml.ModList;
import net.neoforged.neoforge.network.PacketDistributor;

/** Read-only list of the two verified chapter 16 templates. No automatic submission. */
@EventBusSubscriber(modid = "frontier", value = Dist.CLIENT)
public final class OrderScreen extends Screen {
    private static final int WHITE = 0xffedf3f5, BLUE = 0xff8fded7, MUTED = 0xffb0c5ca, GOLD = 0xffffcb75;
    private static int sequence;
    private final int nonce = ++sequence;
    private int age, updated, x, y, w, selected;
    private Button pick, book;
    private boolean layered;
    private List<OldOrders.Row> rows;

    private static Component text(String name,Object... args) { return Component.translatable("bridge.frontier." + name,args); }
    private OrderScreen() { super(text("title")); }

    @SubscribeEvent
    public static void clientSetup(FMLClientSetupEvent event) {
        event.enqueueWork(() -> {
            OrderPreview.receive = report -> {
                if (Minecraft.getInstance().screen instanceof OrderScreen screen && report.nonce()==screen.nonce) {
                    screen.rows = report.rows();
                    screen.updated = screen.age;
                }
            };
            VaultClient.questButton(() -> {
                var mc = Minecraft.getInstance();
                if (mc.screen instanceof OrderScreen current) {
                    current.refresh();
                    return;
                }
                var orders = new OrderScreen();
                orders.layered = mc.screen != null;
                if (orders.layered) mc.pushGuiLayer(orders);
                else mc.setScreen(orders);
            });
        });
    }

    @Override protected void init() {
        w = Math.min(width-8,400);
        x = (width-w)/2;
        y = (height-232)/2;
        addRenderableWidget(FrontierWidgets.button(x,y+208,76,18,text("back"),button -> onClose()));
        book = addRenderableWidget(FrontierWidgets.button(x+80,y+208,88,18,text("book"),button -> locate()));
        pick = addRenderableWidget(FrontierWidgets.button(x+172,y+208,w-172,18,text("pick"),button -> pick())
                .style(FrontierWidgets.PRIMARY));
        book.active = pick.active = false;
        refresh();
    }
    private void refresh() { PacketDistributor.sendToServer(new OrderPreview.Request(nonce)); }
    @Override public void tick() {
        if (++age%40==0) refresh();
        if (age-updated>80) rows = null;
    }
    @Override public boolean isPauseScreen() { return false; }
    @Override public boolean keyPressed(int key,int scan,int mods) {
        return VaultClient.closeKey(this,key,scan,mods) || super.keyPressed(key,scan,mods);
    }
    @Override public void renderBackground(GuiGraphics g,int mouseX,int mouseY,float partialTick) {
        g.fill(0,0,width,height,0xb0061119);
    }
    private void leave() {
        if (layered) minecraft.popGuiLayer();
        else super.onClose();
    }
    @Override public void onClose() {
        leave();
        VaultClient.open();
    }

    private void locate() {
        if (!ModList.get().isLoaded("ftbquests")) return;
        try {
            Class.forName("dev.ftb.mods.ftbquests.client.ClientQuestFile").getMethod("openBookToQuestObject",long.class)
                    .invoke(null,OldOrders.LINES.get(selected).quest());
        } catch (ReflectiveOperationException | LinkageError | RuntimeException failure) {
            minecraft.player.displayClientMessage(text("changed"),false);
        }
    }

    private void pick() {
        if (rows == null) return;
        var line = OldOrders.LINES.get(selected);
        int count = rows.get(selected).fetch(line);
        if (count <= 0) return;
        minecraft.player.displayClientMessage(text("manual",line.sample().getHoverName(),count),false);
        var choice=rows.get(selected);
        leave();
        VaultClient.openOrder("frontier:"+line.item(),count,choice.preferShared(line));
    }

    @Override public boolean mouseClicked(double mx,double my,int button) {
        if (VaultClient.closeMouse(this,button)) return true;
        if (button == 0 && mx>=x+4 && mx<x+w-4) {
            for (int i=0; i<6; i++) {
                int top = y+50+i/3*69+i%3*18;
                if (my>=top && my<top+18) {
                    selected=i;
                    return true;
                }
            }
        }
        return super.mouseClicked(mx,my,button);
    }

    @Override public void render(GuiGraphics g, int mouseX, int mouseY, float partialTick) {
        var choice = rows==null ? null : rows.get(selected);
        int need = choice==null ? 0 : choice.fetch(OldOrders.LINES.get(selected));
        pick.active = need>0;
        pick.setMessage(need>0 ? text("pick_count",need) : text("pick"));
        book.active = choice!=null && choice.status()!=OldOrders.Status.UNAVAILABLE;
        super.render(g,mouseX,mouseY,partialTick);
        FrontierUi.panel(g,x,y,w,206);
        FrontierUi.header(g,x+4,y+4,w-8,16);
        g.drawString(font,title,x+13,y+8,WHITE,false);
        int right = x+w;
        g.drawString(font,text("item"),x+8,y+24,MUTED,false);
        g.drawCenteredString(font,text("progress"),right-165,y+24,MUTED);
        g.drawCenteredString(font,text("gap"),right-104,y+24,MUTED);
        g.drawCenteredString(font,text("personal"),right-57,y+24,MUTED);
        g.drawCenteredString(font,text("shared"),right-20,y+24,MUTED);
        int hover = -1;
        for (int group=0; group<2; group++) {
            int top = y+36+group*69;
            g.fill(x+4,top,right-4,top+13,0xff274450);
            g.drawString(font,text(group==0 ? "pier" : "trunk"),x+8,top+2,BLUE,false);
            for (int n=0; n<3; n++) {
                int i = group*3+n;
                int at = top+14+n*18;
                var line = OldOrders.LINES.get(i);
                var stack = line.sample();
                if (selected==i) {
                    g.fill(x+4,at,right-4,at+18,0xff26434a);
                    g.fill(x+2,at,x+4,at+18,GOLD);
                }
                if (minecraft.screen==this && mouseX>=x+4 && mouseX<right-4 && mouseY>=at && mouseY<at+18) {
                    g.fill(x+4,at,right-4,at+18,0xff243744);
                    hover = i;
                }
                g.renderItem(stack,x+7,at+1);
                g.drawString(font,font.plainSubstrByWidth(stack.getHoverName().getString(),w-222),x+26,at+5,WHITE,false);
                var row = rows==null ? null : rows.get(i);
                if (row==null || row.status()==OldOrders.Status.UNAVAILABLE || row.status()==OldOrders.Status.CHANGED) {
                    g.drawCenteredString(font,text(row==null ? "waiting" : row.status().name().toLowerCase(Locale.ROOT)),
                            right-98,at+5,MUTED);
                    continue;
                }
                g.drawCenteredString(font,row.received()+"/"+line.amount(),right-165,at+5,WHITE);
                if (row.status()!=OldOrders.Status.OPEN) {
                    boolean done = row.status()==OldOrders.Status.COMPLETE;
                    g.drawCenteredString(font,text(done ? "complete" : "locked"),right-104,at+5,done?BLUE:MUTED);
                    continue;
                }
                int gap = line.amount()-row.received();
                g.drawCenteredString(font,Integer.toString(gap),right-104,at+5,GOLD);
                g.drawCenteredString(font,VaultCounts.compact(row.personal()),right-57,at+5,row.personal()>=gap?BLUE:MUTED);
                g.drawCenteredString(font,VaultCounts.compact(row.shared()),right-20,at+5,row.shared()>=gap?BLUE:MUTED);
            }
        }
        g.drawString(font,text("reason"),x+8,y+177,GOLD,false);
        g.drawString(font,choice!=null && choice.status()==OldOrders.Status.OPEN ?
                text("fetch",choice.inBag(),need) : text("path"),x+8,y+190,WHITE,false);
        if (hover>=0) {
            var tip=new ArrayList<Component>();
            tip.add(OldOrders.LINES.get(hover).sample().getHoverName());
            if(rows!=null&&rows.get(hover)!=null&&rows.get(hover).status()==OldOrders.Status.OPEN){
                var row=rows.get(hover);
                tip.add(text("personal").copy().append("  "+VaultCounts.exact(row.personal())).withColor(BLUE&0xffffff));
                tip.add(text("shared").copy().append("  "+VaultCounts.exact(row.shared())).withColor(BLUE&0xffffff));
            }
            tip.addAll(List.of(text("rights"),text("screen"),text("belt")));
            g.renderComponentTooltip(font,tip,mouseX,mouseY);
        }
    }
}
