package dev.frontier.haul;

import dev.frontier.client.FrontierWidgets;
import java.util.*;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.*;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.nbt.*;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.item.*;
import net.neoforged.neoforge.network.PacketDistributor;

/** A non-pausing, slotless station board. Inputs are manifest instructions, never inventory writes. */
final class StationScreen extends Screen {
    private static final int BG=0xff0e1d26, EDGE=0xff476676, PLATE=0xff203846, TEXT=0xffe3eef3,
            FAINT=0xffa1bfca, CYAN=0xff62ead1, GOLD=0xffffbf69, ALERT=0xffff8069;
    private static final int W=314, H=230;
    private final UUID id;
    private Panel.Page page;
    private CompoundTag view;
    private int x,y,tab,car=1,group,slot,reviewCar;
    private final EditBox[] fields = new EditBox[6];
    private EditBox name;
    private Button pending;
    private Component original;

    private StationScreen(Panel.Page page) {
        super(tr("title"));
        id = page.session();
        this.page = page;
        view = page.state();
    }
    static void receive(Panel.Page packet) {
        Minecraft mc = Minecraft.getInstance();
        if (packet.open()) { mc.setScreen(new StationScreen(packet)); return; }
        if (!(mc.screen instanceof StationScreen board) || !packet.session().equals(board.id)) return;
        if (packet.state().isEmpty()) {
            if (mc.player!=null) mc.player.displayClientMessage(packet.hint(),true);
            board.onClose();
            return;
        }
        boolean reviewChanged = !Objects.equals(board.view.getCompound("Review").get("Ticket"),
                packet.state().getCompound("Review").get("Ticket"));
        if (reviewChanged) { board.tab=1; board.reviewCar=0; }
        boolean changes = reviewChanged || board.view.getLong("Version")!=packet.state().getLong("Version")
                || board.view.getBoolean("Paused")!=packet.state().getBoolean("Paused")
                || board.view.getBoolean("Running")!=packet.state().getBoolean("Running")
                || board.view.getBoolean("Manager")!=packet.state().getBoolean("Manager");
        board.page = packet;
        board.view = packet.state();
        if (changes) board.rebuild();
    }
    @Override public boolean isPauseScreen() { return false; }
    @Override public void onClose() {
        if (minecraft!=null && minecraft.getConnection()!=null) send("close","");
        super.onClose();
    }
    private static Component tr(String key,Object... args) { return Component.translatable("haul."+key,args); }
    private void send(String action, String arg) {
        PacketDistributor.sendToServer(new Panel.Request(id,view.getInt("Seq"),view.getLong("Version"),action,
                car,Set.of("save","apply","reviewSave","reviewApply").contains(action) ? slot : group,arg));
    }
    private ListTag cars() { return view.getList("Cars",Tag.TAG_COMPOUND); }
    private CompoundTag wagon() { return cars().getCompound(car-1); }
    private ListTag groups() { return wagon().getList("Groups",Tag.TAG_COMPOUND); }
    private boolean linked() { return view.hasUUID("Line"); }
    private boolean home() { return view.getBoolean("Home"); }
    private boolean draft() { return home() && !linked() && view.hasUUID("Motor"); }
    private boolean manage() { return view.getBoolean("Manager"); }
    private void rebuild() { clearWidgets(); pending=null; init(); }
    private FrontierWidgets.Action button(int dx,int dy,int width,Component title,boolean enabled,Runnable run) {
        var b = FrontierWidgets.button(x+dx,y+dy,width,17,title,z->run.run());
        b.active = enabled;
        return addRenderableWidget(b);
    }
    private void command(int dx,int dy,int width,String op,boolean enabled) {
        boolean doubleClick = Set.of("detach","release","remove","drain","register").contains(op);
        int style = switch (op) {
            case "register","start","resume" -> FrontierWidgets.PRIMARY;
            case "end","next","seal","drain","repair" -> FrontierWidgets.ACCENT;
            case "detach","release","remove","pause" -> FrontierWidgets.DANGER;
            default -> FrontierWidgets.NORMAL;
        };
        var b = FrontierWidgets.button(x+dx,y+dy,width,17,tr("btn."+op),clicked->{
            boolean confirmed = pending==clicked;
            if (pending!=null) pending.setMessage(original);
            pending = null;
            if (doubleClick && !confirmed) {
                pending = clicked;
                original = clicked.getMessage();
                clicked.setMessage(tr("confirm"));
            } else send(op,"");
        }).style(style);
        b.active = enabled && manage();
        if (doubleClick) b.setTooltip(Tooltip.create(tr("double")));
        if ("ks".equals(op)) b.setTooltip(Tooltip.create(tr("coast")));
        addRenderableWidget(b);
    }
    private EditBox field(int dx,int dy,int width,String value,int max) {
        EditBox box = FrontierWidgets.field(font,x+dx,y+dy,width,15,Component.literal(value));
        box.setMaxLength(max);
        box.setValue(value);
        box.setTextColor(CYAN);
        box.setEditable(draft() && manage());
        return addRenderableWidget(box);
    }
    @Override protected void init() {
        x=(width-W)/2;
        y=(height-H)/2;
        if (view.contains("Review")) { reviewButtons(view.getCompound("Review")); return; }
        car = Math.clamp(car,cars().isEmpty()?0:1,cars().size());
        group = Math.clamp(group,0,Math.min(3,groups().size()));
        for (int i=0;i<4;i++) {
            int dest = i;
            button(7+i*75,23,74,tr("tab."+i),tab!=i,()->{tab=dest; group=0; rebuild();})
                    .style(tab==i ? FrontierWidgets.SELECTED : FrontierWidgets.NORMAL);
        }
        if (tab==0) {
            name = field(9,126,144,"",18);
            name.setHint(tr("namehint"));
            name.setEditable(view.getBoolean("Head") && manage());
            button(157,125,70,tr("btn.rename"),view.getBoolean("Head") && manage(),()->send("rename",name.getValue()));
            command(231,125,75,"resign",true);
            command(8,148,95,"preview",draft());
            command(107,148,95,"register",draft());
            command(206,148,100,"release",home() && linked());
            command(8,170,73,"deadline",draft());
            command(84,170,71,"ks",draft());
            command(158,170,71,"boost",draft());
            command(232,170,74,"empty",draft());
        } else if (tab==1) {
            carButtons();
            command(8,111,96,"left",draft() && car>1);
            command(108,111,96,"right",draft() && car!=0 && car<cars().size());
            command(208,111,98,"detach",draft());
            name = field(9,151,103,view.getString("Plan"+(slot+1)),18);
            name.setHint(tr("preset"));
            button(116,150,49,Component.literal("KS "+(slot+1)),true,()->{slot=(slot+1)%3; rebuild();});
            button(169,150,66,tr("btn.save"),draft() && manage(),()->send("reviewSave",name.getValue()));
            button(239,150,67,tr("btn.apply"),draft() && manage() && view.contains("Plan"+(slot+1)),
                    ()->send("reviewApply","")).style(FrontierWidgets.PRIMARY);
        } else if (tab==2) {
            carButtons();
            if (car==0) return;
            boolean dry = "DRY".equals(wagon().getString("Kind"));
            var groupData = groups().getCompound(group);
            for (int j=0;j<4;j++) {
                int dest = j;
                String label = j<groups().size() ? String.valueOf(j+1) : "+";
                boolean available = j<groups().size() || j==groups().size() && draft() && dry;
                button(8+27*j,71,25,Component.literal(label),j!=group && available,()->{group=dest; rebuild();})
                        .style(j==group && available ? FrontierWidgets.SELECTED : FrontierWidgets.NORMAL);
            }
            String key = groupData.getString("Key");
            fields[0] = field(9,94,208,key,72);
            fields[0].setEditable(draft() && manage() && dry);
            if (dry) {
                fields[0].setHint(tr("sample"));
                button(221,93,85,tr("btn.sample"),draft() && manage(),()->{
                    String value = fields[0].getValue();
                    int index = value.matches("#[1-9]") ? Integer.parseInt(value.substring(1))%9 : 0;
                    fields[0].setValue("#"+(index+1));
                });
            } else if ("TANK".equals(wagon().getString("Kind"))) {
                button(221,93,85,tr("btn.liquid"),draft() && manage(),()->{
                    int next = (Consist.FLUIDS.indexOf(fields[0].getValue())+1)%Consist.FLUIDS.size();
                    fields[0].setValue(Consist.FLUIDS.get(next));
                });
            }
            String[] keys={"From","To","Target","Reserve","Slots"};
            int[] widths={36,36,80,80,50};
            int dx=9;
            for(int i=0;i<keys.length;i++) {
                int v = groupData.isEmpty() ? (i==0 || i==3 ? 0 : 1) : groupData.getInt(keys[i]);
                fields[i+1] = field(dx,125,widths[i],Integer.toString(v),7);
                fields[i+1].setFilter(text->text.matches("[0-9]{0,7}"));
                if (!dry && i==4) fields[i+1].setEditable(false);
                dx+=widths[i]+4;
            }
            if (!linked()) {
                button(8,146,147,tr("btn.group"),draft() && manage(),()->{
                    var values = new StringJoiner(",");
                    for (var f : fields) values.add(f.getValue().strip());
                    send("group",values.toString());
                }).style(FrontierWidgets.PRIMARY);
                command(159,146,147,"remove",draft() && groups().size()>1 && group<groups().size());
            }
        } else {
            boolean running = view.getBoolean("Running");
            boolean local = linked() && home();
            command(8,128,96,"single",local && !running);
            command(108,128,96,"start",local && !running);
            command(208,128,98,"end",local && running);
            command(8,149,96,"next",local && running);
            command(108,149,96,"seal",local && running);
            command(208,149,98,view.getBoolean("Paused")?"resume":"pause",linked() && running);
            command(8,170,147,"drain",local && !running);
            command(159,170,147,"repair",linked() && !view.getBoolean("Head") && view.getString("Port").equals("tank"));
        }
    }
    private void carButtons() {
        for (int i=1;i<=6;i++) {
            int choice=i;
            String type = cars().getCompound(i-1).getString("Kind").toLowerCase(Locale.ROOT);
            var label = Component.literal(i+" ");
            if (!type.isEmpty()) label.append(tr("short."+type));
            button(8+(i-1)*50,48,48,label,i!=car && i<=cars().size(),()->{car=choice; group=0; rebuild();})
                    .style(i==car ? FrontierWidgets.SELECTED : FrontierWidgets.NORMAL);
        }
    }

    private void reviewButtons(CompoundTag plan) {
        slot = plan.getInt("Slot")-1;
        int count = plan.getList("Cars",Tag.TAG_COMPOUND).size();
        button(8,76,46,tr("prevcar"),reviewCar>0,()->{reviewCar--; rebuild();});
        button(260,76,46,tr("nextcar"),reviewCar+1<count,()->{reviewCar++; rebuild();});
        boolean write = plan.getBoolean("Write");
        button(8,201,104,tr("back"),true,()->send("dismiss",""));
        button(121,201,185,tr(write ? plan.contains("Replace")?"overwrite":"accept_save" : "accept_apply"),
                draft() && manage(),()->send(write?"save":"apply",plan.getUUID("Ticket").toString()))
                .style(write && plan.contains("Replace") ? FrontierWidgets.DANGER : FrontierWidgets.PRIMARY);
    }

    private static String visit(int index, int count) {
        return index+stop(Consist.physical(index,count));
    }

    private void review(GuiGraphics g,int mx,int my,CompoundTag plan) {
        boolean write = plan.getBoolean("Write");
        line(g,8,6,tr(write?"review_save":"review_apply",plan.getInt("Slot")),CYAN,130);
        String label = plan.getString("Name");
        line(g,143,6,label.isBlank()?tr("unnamed"):Component.literal(label),GOLD,163);
        var stops = plan.getList("Stops",Tag.TAG_STRING);
        for (int i=0;i<stops.size();i++) {
            line(g,9+(i%2)*150,25+(i/2)*12,Component.literal(stop(i)+"   "+stops.getString(i)),TEXT,146);
        }
        row(g,49,CYAN,"review_trip",id(plan,"Motor"),plan.getInt("Length"),plan.getInt("Cost"));
        row(g,62,TEXT,"settings",plan.getInt("Deadline"),plan.getInt("KS"),
                tr(plan.getBoolean("Boost")?"yes":"no"),tr(plan.getBoolean("Empty")?"yes":"no"));
        var cars = plan.getList("Cars",Tag.TAG_COMPOUND);
        var wagon = cars.getCompound(reviewCar);
        var groups = wagon.getList("Groups",Tag.TAG_COMPOUND);
        line(g,61,81,tr("review_car",reviewCar+1,cars.size(),
                tr("socket."+wagon.getString("Kind").toLowerCase(Locale.ROOT)),id(wagon,"Id")),GOLD,195);
        line(g,9,98,tr("route_col"),FAINT,57);
        line(g,67,98,tr("goods_col"),FAINT,125);
        line(g,195,98,tr("quota_col"),FAINT,112);
        for (int i=0;i<groups.size();i++) {
            var lane = groups.getCompound(i);
            int dy = 111+13*i;
            String key = lane.getString("Key");
            line(g,9,dy,Component.literal(visit(lane.getInt("From"),stops.size())+" → "
                    +visit(lane.getInt("To"),stops.size())),CYAN,56);
            line(g,67,dy,Component.literal(key),TEXT,125);
            line(g,195,dy,Component.literal(lane.getInt("Target")+"/"+lane.getInt("Reserve")+"/"+lane.getInt("Slots")),TEXT,112);
            if (mx>=x+67 && mx<x+194 && my>=y+dy && my<y+dy+12) setTooltipForNextRenderPass(Component.literal(key));
        }
        g.fill(x+7,y+163,x+W-7,y+164,EDGE);
        if (plan.contains("Replace")) {
            String old = plan.getString("Replace");
            row(g,170,ALERT,"replace_plan",old.isBlank()?tr("unnamed"):Component.literal(old));
            row(g,183,GOLD,"old_plan",plan.getInt("OldCount"),plan.getInt("OldDeadline"));
        } else {
            row(g,170,GOLD,write?"save_help":"apply_help");
            row(g,183,FAINT,"check_help");
        }
    }

    private void line(GuiGraphics g, int dx,int dy,Component value,int color,int available) {
        String s = value.getString();
        if (font.width(s)>available) {
            if (s.length()>0) s = font.plainSubstrByWidth(s,available-9)+"…";
        }
        g.drawString(font,s,x+dx,y+dy,color,false);
    }
    private void row(GuiGraphics g,int dy,int color,String key,Object... args) {
        line(g,9,dy,tr(key,args),color,W-18);
    }
    private String yes(String key) { return tr(view.getBoolean(key)?"yes":"no").getString(); }
    private static String stop(int i) { return Character.toString((char)('A'+i)); }
    private String id(CompoundTag n,String key) { return n.hasUUID(key)?n.getUUID(key).toString().substring(0,8):"—"; }

    @Override public void renderBackground(GuiGraphics g,int mx,int my,float tick) {
        g.fill(0,0,width,height,0x80061116);
        g.fill(x,y,x+W,y+H,EDGE);
        g.fill(x+1,y+1,x+W-1,y+H-1,BG);
        g.fill(x+1,y+1,x+W-1,y+20,PLATE);
        if (view.contains("Review")) { review(g,mx,my,view.getCompound("Review")); return; }
        line(g,8,6,tr("title"),CYAN,107);
        line(g,118,6,Component.literal(view.getString("Name")),TEXT,134);
        line(g,254,6,tr(manage()?"edit":"read"),GOLD,52);
        if (tab==0) {
            row(g,49,TEXT,"align",tr("direction."+view.getString("Face")),
                    tr("socket."+(view.getBoolean("Head")?"head":view.getString("Port"))),id(view,"Motor"),cars().size());
            if (linked()) {
                row(g,64,CYAN,"registered",id(view,"Line"),view.getInt("Length"),view.getInt("Rails"),view.getInt("Chunks"));
                var stops = view.getList("Stops",Tag.TAG_STRING);
                for (int i=0;i<stops.size();i++) {
                    line(g,9+(i%2)*150,78+(i/2)*13,Component.literal(stop(i)+"   "+stops.getString(i)),TEXT,146);
                }
            } else {
                row(g,64,CYAN,view.getBoolean("Head")?"build1":"buildbay");
                row(g,79,FAINT,"build2");
                row(g,93,FAINT,"build3");
            }
            row(g,110,GOLD,"settings",view.getInt("Deadline"),view.getInt("KS"),yes("Boost"),yes("Empty"));
        } else if (tab==1) {
            if (car!=0) {
                var type = wagon().getString("Kind").toLowerCase(Locale.ROOT);
                var stack = new ItemStack(BuiltInRegistries.ITEM.get(ResourceLocation.fromNamespaceAndPath("frontier","haul_"+type)));
                g.renderItem(stack,x+9,y+73);
                line(g,32,74,stack.getHoverName(),CYAN,142);
                line(g,175,74,Component.literal("#"+id(wagon(),"Id")),GOLD,127);
                row(g,94,TEXT,"position",car,6*car,groups().size());
            } else row(g,77,GOLD,view.hasUUID("Motor")?"addcar":"addmotor");
            row(g,135,FAINT,"reform");
            row(g,175,FAINT,"presethelp");
        } else if (tab==2) {
            if (car==0) row(g,79,GOLD,"addcar");
            else {
                var lane = groups().getCompound(group);
                int count = view.getList("Stops",Tag.TAG_STRING).size();
                var visits = new StringJoiner(" · ");
                for (int i=0;i<2*count-2;i++) visits.add(i+" "+stop(Consist.physical(i,count)));
                line(g,121,76,linked()?tr("schedule",visits.toString()):tr("visits"),CYAN,184);
                int[] offsets={9,49,89,173,257};
                for(int i=0;i<5;i++) line(g,offsets[i],113,tr("field."+i),FAINT,i<2?37:68);
                if (linked()) {
                    row(g,147,TEXT,"cargo",lane.getInt("Aboard"),lane.getLong("Delivered"));
                    int[] buffer = lane.getIntArray("Buffer");
                    var labels = new StringJoiner("     ");
                    for (int i=0;i<buffer.length;i++) labels.add(stop(i)+"  "+buffer[i]);
                    line(g,9,162,Component.literal(labels.toString()),GOLD,W-18);
                    row(g,177,FAINT,"bound");
                } else {
                    row(g,168,GOLD,"samplehelp");
                    row(g,180,FAINT,"routehelp");
                }
            }
        } else if (linked()) {
            String phase = tr("phase."+view.getString("Phase")).getString();
            row(g,49,CYAN,"journey",phase,stop(view.getInt("Station")),stop(view.getInt("Next")),view.getInt("Mile"),view.getInt("Length"));
            g.fill(x+9,y+62,x+305,y+65,PLATE);
            g.fill(x+9,y+62,x+9+296*view.getInt("Mile")/Math.max(1,view.getInt("Length")),y+65,CYAN);
            row(g,70,TEXT,"power",view.getInt("FE"),view.getInt("Reserve"),view.getInt("Cost"));
            row(g,84,TEXT,"report",view.getLong("Loops"),view.getLong("Used"),view.getInt("Time"),view.getInt("Deadline"));
            if (!view.getString("Fault").isBlank()) line(g,9,99,Component.literal(view.getString("Fault")),ALERT,W-18);
            else if (view.getInt("Blocked")>0) row(g,99,ALERT,"blocked",view.getInt("Blocked"),view.getInt("Wait"));
            else if (view.getBoolean("Repair")) row(g,99,GOLD,"repairing");
            else if (view.getBoolean("Paused")) row(g,99,GOLD,"paused");
            else if (!view.getBoolean("Active")) row(g,99,GOLD,"inactive");
            else if (view.getBoolean("Drain")) row(g,99,GOLD,"draining");
            else if (view.getInt("Station")==0 && !view.getString("Phase").equals("MOVING")
                    && view.getInt("FE")+view.getInt("Reserve")<view.getInt("Cost")) {
                int need = view.getInt("Cost")-view.getInt("FE")-view.getInt("Reserve");
                if (!view.getBoolean("Running") && view.getLong("Loops")>0 && view.getString("Phase").equals("IDLE"))
                    row(g,99,CYAN,"finished",need);
                else row(g,99,GOLD,"supply",need);
            }
            else if (view.getBoolean("Running") && view.getString("Phase").equals("IDLE")) row(g,99,GOLD,"hold");
            else if (view.getBoolean("Sealed")) row(g,99,GOLD,"sealed");
            else row(g,99,FAINT,view.getBoolean("Running")?"running":"parked");
            row(g,113,FAINT,"terminal");
        } else row(g,76,GOLD,"first");
        g.fill(x+7,y+192,x+W-7,y+193,EDGE);
        var message = page.hint().getString().isEmpty()?tr("help."+tab):page.hint();
        int h=199;
        for (var piece : font.split(message,W-18)) {
            if (h>218) break;
            g.drawString(font,piece,x+9,y+h,page.hint().getString().isEmpty()?FAINT:GOLD,false);
            h+=10;
        }
    }
}
