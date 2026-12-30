package dev.frontier.vault;

import dev.frontier.client.FrontierUi;
import dev.frontier.industry.FieldPlan;
import dev.frontier.industry.GuideSearch;
import java.util.*;
import java.util.function.Consumer;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.components.EditBox;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.network.chat.Component;
import net.minecraft.world.inventory.AbstractContainerMenu;
import net.minecraft.world.item.ItemStack;
import net.neoforged.neoforge.network.PacketDistributor;

import static dev.frontier.vault.VaultRules.*;
import static dev.frontier.vault.VaultSync.*;

/** A modal layer. The source container remains open and all changes go through its server identity. */
final class VaultScreen extends Screen {
    private static final int W=316,H=234,ROWS=7;
    private static final int WHITE=0xffedfaf9,GREY=0xffb8cdd5,MINT=0xff70e7bf,AMBER=0xffffc673;
    private static final int GOODS=0,QUOTAS=1,PEOPLE=2,INTAKE=3;
    private static final String[] FILTER={"common","build","raw","parts","all"};
    private static final String[] SOURCES={"bag","private","team"};
    private final AbstractContainerMenu menu;
    private final List<String> rows=new ArrayList<>();
    private Map<String,Integer> plan=Map.of();
    private CompoundTag data;
    private Stage tier;
    private int x,y,src=1,mode,filter,first,mask;
    private String selected="",member="",query="",message="",confirm="";
    private boolean hotbar,waiting,searchChanged;
    private EditBox search,amount,second,category;
    private final EditBox[] quantities=new EditBox[3];
    private int form=-1,formSource;
    private String formItem="";

    VaultScreen(CompoundTag initial,AbstractContainerMenu menu){
        super(Component.translatable("screen.frontier.vault"));
        this.menu=menu;this.data=initial;this.tier=tier(initial);
        if(initial.contains("port")){
            mode=INTAKE;src=2;filter=4;selected=initial.getCompound("port").getString("item");
        }
    }
    private static Stage tier(CompoundTag snapshot){
        for(var t:TIERS)if(t.name().equals(snapshot.getString("tier")))return t;
        return TIERS[0];
    }
    private CompoundTag page(){return data.getCompound("s"+src);}
    private boolean allowed(int right){return (page().getInt("rights")&right)==right;}
    private int value(String field){return page().getCompound(field).getInt(selected);}
    private static Component text(String s){return Component.literal(s);}
    private static String tr(String key,Object... args){
        return Component.translatable("screen.frontier.vault."+key,args).getString();
    }
    private void button(String title,int dx,int dy,int width,boolean enabled,Runnable task){
        var b=Button.builder(text(title),btn->{
            if(btn.active&&minecraft.screen==this&&children().contains(btn))task.run();
        }).bounds(x+dx,y+dy,width,17).build();
        b.active=enabled;addRenderableWidget(b);
    }
    // EditBox also calls its responder for cursor movement and changes to a selection.
    private static void onTextEdit(EditBox field,Consumer<String> changed){
        field.setResponder(new Consumer<>(){
            String prior=field.getValue();
            public void accept(String value){
                if(prior.equals(value))return;
                prior=value;
                changed.accept(value);
            }
        });
    }
    private void forgetConfirmation(){
        if(!confirm.isEmpty()){message="";confirm="";}
    }
    private EditBox number(EditBox existing,int dx,int dy,int n){
        if(existing!=null){
            existing.setPosition(x+dx,y+dy);
            return addRenderableWidget(existing);
        }
        var field=new EditBox(font,x+dx,y+dy,48,15,text(tr("quantity")));
        field.setMaxLength(4);field.setFilter(s->s.matches("[0-9]{0,4}"));field.setValue(String.valueOf(n));
        onTextEdit(field,value->forgetConfirmation());
        return addRenderableWidget(field);
    }
    private int number(EditBox field){return field.getValue().isEmpty()?-1:Integer.parseInt(field.getValue());}
    private void tab(int next,int source){
        mode=next;src=source;filter=mode==INTAKE?4:0;first=0;
        selected=mode==INTAKE?data.getCompound("port").getString("item"):"";
        member="";message=confirm=query="";search=null;rebuildWidgets();
    }
    private void submit(int action,int source,String item,int n,int extra){
        if(waiting||searchChanged)return;
        confirm="";waiting=true;message=tr("waiting");
        PacketDistributor.sendToServer(new Request(data.getLong("token"),action,source,item,n,extra));
    }
    private void confirm(int action,int source,String item,int n,int extra,String warning){
        if(waiting||searchChanged)return;
        String key=action+"/"+source+"/"+item+"/"+n+"/"+extra;
        if(!confirm.equals(key)){confirm=key;message=tr("confirm",warning);return;}
        submit(action,source,item,n,extra);
    }
    void refresh(CompoundTag snapshot){
        boolean reply=snapshot.getLong("token")!=data.getLong("token");
        boolean reset=tier!=tier(snapshot)||data.contains("people")!=snapshot.contains("people");
        data=snapshot;tier=tier(data);
        if(reply){
            waiting=false;
            message=data.getString("message");
            if(message.startsWith(UploadPort.TEXT))message=Component.translatable(message,data.getCompound("port").getInt("left")).getString();
        }
        if(mode==PEOPLE){
            var people=data.getCompound("people");
            if(!people.contains(member))member="";
            else if(reply)mask=people.getCompound(member).getInt("rights");
        }
        if(reset||reply||member.isEmpty()&&mode==PEOPLE)rebuildWidgets();
        else updateList(false);
    }
    private int bag(String id){
        return bag(id,hotbar?0:9);
    }
    private int bag(String id,int start){
        int n=0;
        for(int i=start;i<36;i++){
            var s=minecraft.player.getInventory().getItem(i);
            if(!s.isEmpty()&&s.is(Vault.item(id))&&Vault.accepts(s))n+=s.getCount();
        }
        return n;
    }
    private boolean present(String id){
        return plan.containsKey(id)||page().getCompound("stock").contains(id)||page().getCompound("available").contains(id)
            ||data.getCompound("box").contains(id)||bag(id,0)>0
            ||src==2&&data.getCompound("s1").getCompound("available").contains(id);
    }
    private void updateList(boolean choose){
        rows.clear();
        if(mode==PEOPLE){
            var people=data.getCompound("people");
            rows.addAll(people.getAllKeys());rows.sort(String::compareTo);
            if(!people.contains(member)&&!rows.isEmpty()){
                member=rows.get(0);mask=people.getCompound(member).getInt("rights");
            }
        }else{
            plan=FieldPlan.materials();
            for(var row:IDS.entrySet()){
                String id=row.getKey();
                if(src==1&&tier.mine().total()==0&&!page().getCompound("stock").contains(id))continue;
                if(src==2&&page().getInt("rights")==0)continue;
                var s=Vault.item(id).getDefaultInstance();
                if(!Vault.accepts(s)||!GuideSearch.matches(id,s.getHoverName().getString(),query))continue;
                if(filter==0&&query.isBlank()&&!present(id))continue;
                if(filter>0&&filter<4&&row.getValue()!=filter-1)continue;
                rows.add(id);
            }
            if(!plan.isEmpty())rows.sort(Comparator.comparing(id->!plan.containsKey(id)));
            if(choose&&!rows.contains(selected))selected=rows.isEmpty()?"":rows.get(0);
        }
        first=Math.clamp(first,0,Math.max(0,rows.size()-ROWS));
    }
    @Override protected void rebuildWidgets(){
        var editing=getFocused();
        super.rebuildWidgets();
        // Retain the same editing object, including its caret, selection and horizontal scroll.
        if(editing instanceof EditBox)setFocused(children().contains(editing)?editing:null);
    }
    @Override protected void init(){
        x=(width-W)/2;y=(height-H)/2;
        searchChanged=false;
        updateList(true);
        if(form!=mode||formSource!=src||!selected.isEmpty()&&!formItem.equals(selected)){
            amount=second=category=null;
            form=mode;formSource=src;formItem=selected;
            forgetConfirmation();
        }
        button(tr("use_bag"),154,6,61,data.getInt("selected")!=0,()->submit(BUILD_FROM,0,"",0,0));
        if(VaultClient.quests!=null)button(tr("quests"),218,6,55,true,()->{onClose();VaultClient.quests.run();});
        button("×",277,6,31,true,this::onClose);
        button(tr("private"),8,27,68,src!=1||mode!=GOODS,()->tab(GOODS,1));
        if(tier.team().total()>0&&data.getBoolean("main")){
            button(tr("team"),79,27,68,src!=2||mode!=GOODS,()->tab(GOODS,2));
            if(data.contains("people"))button(tr("members"),150,27,75,mode!=PEOPLE,()->tab(PEOPLE,2));
            if(data.contains("port"))button(tr("port.tab"),228,27,80,mode!=INTAKE,()->tab(INTAKE,2));
        }
        button(tr("prev"),9,196,47,first>0,()->scroll(-ROWS));
        button(tr("next"),103,196,47,first+ROWS<rows.size(),()->scroll(ROWS));
        if(mode==PEOPLE){permissions();return;}
        if(search==null){
            search=new EditBox(font,x+10,y+52,92,15,text(tr("search")));
            search.setMaxLength(50);search.setHint(text(tr("hint")));search.setValue(query);
            onTextEdit(search,s->{
                if(query.equals(s))return;
                query=s;first=0;forgetConfirmation();
                // Avoid changing the widgets while EditBox is processing the keystroke.
                searchChanged=true;
            });
        }
        search.setPosition(x+10,y+52);
        addRenderableWidget(search);
        button(tr("filter."+FILTER[filter]),106,51,43,true,()->{first=0;filter=(filter+1)%FILTER.length;rebuildWidgets();});
        if(selected.isEmpty()){
            if(src==1&&tier.mine().total()==0)button("背包存入",163,118,140,false,()->{});
            return;
        }
        var size=tier.size(src);
        if(mode==QUOTAS){
            int cap=page().getCompound("cap").contains(selected)?Math.min(value("cap"),size.each()):size.each();
            amount=number(amount,255,86,cap);second=number(second,255,105,value("keep"));
            button("应用单项",163,124,140,true,()->submit(LIMITS,src,selected,number(amount),number(second)));
            category=number(category,255,146,page().getInt("limit"+IDS.get(selected)));
            button("应用分类上限",163,164,140,true,()->submit(CATEGORY,src,selected,number(category),0));
            button("返回存取",163,191,140,true,()->{mode=GOODS;rebuildWidgets();});
        }else if(mode==INTAKE){
            var port=data.getCompound("port");
            amount=number(amount,255,80,port.getInt("target"));
            // A zero in the editor requests continuous restocking. Never suggest that for a spent grant.
            int initial=UploadPort.spent(port)?Math.clamp(port.getInt("received"),1,8192):Math.max(0,port.getInt("left"));
            second=number(second,255,99,initial);
            button(tr("port.apply"),163,150,70,true,()->confirm(PORT,2,selected,number(amount),number(second),
                number(second)==0?tr("port.warn_auto"):tr("port.warn_limit",second.getValue())));
            button(tr("port.pause"),236,150,67,port.contains("item"),()->submit(PAUSE,2,"",0,0));
            if(data.contains("people")){
                button(tr(port.getBoolean("managed")?"port.exit":"port.manage"),163,190,70,
                    port.contains("item"),()->submit(MANAGED,2,"",port.getBoolean("managed")?0:1,0));
                button(tr("port.release"),236,190,67,port.contains("item")&&!port.getBoolean("managed"),
                    ()->confirm(RELEASE,2,"",0,0,tr("port.warn_release")));
            }
        }else{
            amount=quantities[src]=number(quantities[src],190,99,64);
            button("1",242,98,26,true,()->amount.setValue("1"));
            int needed=Math.max(0,plan.getOrDefault(selected,0)-bag(selected,0));
            button(needed>0?"缺口":"64",270,98,33,true,()->amount.setValue(""+(needed>0?Math.min(1024,needed):64)));
            button("背包存入",163,118,70,allowed(STORE),()->store(DEPOSIT,hotbar?1:0));
            button("箱页存入",236,118,67,allowed(STORE)&&data.contains("box"),()->store(BOX,data.getInt("state")));
            button("取到背包",163,137,70,allowed(TAKE),()->submit(WITHDRAW,src,selected,number(amount),0));
            button(hotbar?"含快捷栏":"跳过快捷",236,137,67,true,()->{
                hotbar=!hotbar;forgetConfirmation();rebuildWidgets();
            });
            if(src==2)button("从私仓捐入",163,157,75,allowed(STORE),
                ()->confirm(DONATE,2,selected,number(amount),0,"捐入公仓后不可撤回"));
            if(src==1&&tier.mine().total()==0)
                button("取消旧保留",163,157,140,value("keep")>0,()->submit(LIMITS,1,selected,0,0));
            else button("配额保底",src==2?241:163,157,src==2?62:140,allowed(STORE)&&(src==1||data.contains("people")),
                    ()->{mode=QUOTAS;rebuildWidgets();});
            button("用此仓施工",163,177,140,allowed(CONSTRUCT)&&data.getInt("selected")!=src,
                ()->submit(BUILD_FROM,src,"",0,0));
        }
    }
    private void store(int action,int extra){
        int n=number(amount);
        if(src==2)confirm(action,src,selected,n,extra,"入公仓后归本队所有");
        else submit(action,src,selected,n,extra);
    }
    private void permissions(){
        if(member.isEmpty())return;
        for(int i=0;i<RIGHTS.length;i++){
            int bit=1<<i;
            button(((mask&bit)==0?"－ ":"＋ ")+RIGHTS[i],163+i%2*72,74+i/2*19,70,true,()->{
                mask^=bit;confirm="";rebuildWidgets();
            });
        }
        button("保存授权",163,173,70,true,()->confirm(GRANT,2,member,mask,0,"变更会暂停此人旧委托"));
        button("全撤",236,173,67,true,()->confirm(GRANT,2,member,0,0,"撤销此人全部权限"));
    }
    @Override public void tick(){
        if(minecraft.player==null||minecraft.player.containerMenu!=menu){onClose();return;}
        if(searchChanged)rebuildWidgets();
    }
    private void scroll(int by){
        first=Math.clamp(first+by,0,Math.max(0,rows.size()-ROWS));rebuildWidgets();
    }
    @Override public boolean mouseScrolled(double mx,double my,double dx,double dy){
        if(mx>=x&&mx<x+156&&dy!=0){scroll(dy>0?-1:1);return true;}
        return super.mouseScrolled(mx,my,dx,dy);
    }
    private int hit(double mx,double my){
        if(mx<x+8||mx>=x+151||my<y+69||my>=y+69+ROWS*18)return -1;
        int row=first+(int)(my-y-69)/18;
        return row<rows.size()?row:-1;
    }
    @Override public boolean mouseClicked(double mx,double my,int button){
        int row=hit(mx,my);
        if(row<0||button!=0){
            boolean used=super.mouseClicked(mx,my,button);
            if(getFocused()!=null&&!children().contains(getFocused()))setFocused(null);
            return used;
        }
        if(searchChanged)return true;
        if(mode==PEOPLE){member=rows.get(row);mask=data.getCompound("people").getCompound(member).getInt("rights");}
        else selected=rows.get(row);
        message=confirm="";rebuildWidgets();return true;
    }
    private void line(GuiGraphics g,String value,int dx,int dy,int max,int color){
        g.drawString(font,font.plainSubstrByWidth(value,max),x+dx,y+dy,color,false);
    }
    private void renderPort(GuiGraphics g){
        var port=data.getCompound("port");
        String current=port.getString("item");
        boolean bound=!current.isEmpty()&&port.contains("left");
        line(g,selected.isEmpty()?tr("empty"):Vault.item(selected).getDescription().getString(),164,54,139,WHITE);
        line(g,tr("port.summary",port.getInt("used"),port.getInt("max"),port.getInt("energy")),164,67,139,MINT);
        if(!selected.isEmpty()){
            line(g,tr("port.target"),164,83,86,WHITE);
            line(g,tr("port.limit"),164,102,86,WHITE);
        }
        // The draft can target a different item. Progress always refers to the active server grant.
        String hint=bound&&!current.equals(selected)&&IDS.containsKey(current)
            ?tr("port.current",Vault.item(current).getDescription().getString()):tr("port.zero");
        line(g,hint,164,119,139,AMBER);
        int received=port.getInt("received"),left=port.getInt("left");
        String progress=!bound?tr("port.unbound"):left==-1?tr("port.ongoing",received):tr("port.progress",received,left);
        line(g,progress,164,134,139,UploadPort.spent(port)?AMBER:WHITE);
        String status=port.contains("status")?Component.translatable(port.getString("status")).getString():tr("port.connect");
        line(g,status,164,173,139,port.getBoolean("paused")||UploadPort.spent(port)?AMBER:MINT);
    }
    @Override public void render(GuiGraphics g,int mx,int my,float partial){
        g.fill(0,0,width,height,0xb0061119);
        FrontierUi.panel(g,x,y,W,H);FrontierUi.header(g,x+4,y+4,W-8,21);
        line(g,tr("header",tier.name(),tr(SOURCES[data.getInt("selected")])),13,10,138,WHITE);
        FrontierUi.well(g,x+6,y+47,147,168);FrontierUi.card(g,x+156,y+47,154,168);
        if(mode==PEOPLE)line(g,"队伍 "+data.getString("team"),12,55,134,AMBER);
        int hover=hit(mx,my);
        for(int i=first;i<first+ROWS&&i<rows.size();i++){
            String id=rows.get(i);
            int dy=69+18*(i-first);
            if(id.equals(mode==PEOPLE?member:selected)||hover==i)
                g.fill(x+9,y+dy,x+150,y+dy+17,i==hover?0xff385964:0xff28615e);
            if(mode==PEOPLE)line(g,data.getCompound("people").getCompound(id).getString("name"),13,dy+4,129,WHITE);
            else{
                var stack=Vault.item(id).getDefaultInstance();g.renderItem(stack,x+10,y+dy);
                line(g,stack.getHoverName().getString(),29,dy+4,87,plan.containsKey(id)?AMBER:WHITE);
                if(allowed(VIEW))line(g,String.valueOf(page().getCompound("stock").getInt(id)),119,dy+4,30,MINT);
            }
        }
        line(g,rows.isEmpty()?"0":(first+1)+"/"+rows.size(),59,201,43,GREY);
        if(mode==PEOPLE){
            line(g,member.isEmpty()?"暂无可授权成员":data.getCompound("people").getCompound(member).getString("name"),164,55,139,WHITE);
            line(g,"施工、取包可转出实物",164,154,139,AMBER);
            line(g,"＋ 已授权    － 未授权",164,196,139,GREY);
        }else if(mode==INTAKE){
            renderPort(g);
        }else if(selected.isEmpty()){
            line(g,tier.mine().total()==0?"交清 D01 开我的储备":tr("empty"),164,66,139,AMBER);
            line(g,tier.mine().total()==0?"试验台可投带或手交":"试试全部，或输入名称",164,87,139,WHITE);
            if(src==2&&!allowed(VIEW))line(g,"查看库存需领队授权",164,110,139,GREY);
        }else{
            line(g,Vault.item(selected).getDescription().getString(),164,54,139,WHITE);
            if(mode==QUOTAS){
                line(g,"超限只停新存，保底禁支",164,69,139,GREY);
                line(g,"单项上限",164,90,87,WHITE);line(g,"保留件数",164,109,87,WHITE);
                line(g,GROUPS[IDS.get(selected)]+"分类",164,149,87,WHITE);
            }else{
                line(g,allowed(VIEW)?"可用 "+value("available")+" 留 "+value("keep")+" 占 "+value("held"):"未获库存查看权限",164,68,140,MINT);
                line(g,"包 "+bag(selected)+" 箱 "+data.getCompound("box").getInt(selected)+" 周转 "+page().getInt("credit"),164,82,140,GREY);
                line(g,"件数",163,102,26,WHITE);
                if(allowed(VIEW))line(g,"共 "+page().getInt("used")+"/"+tier.size(src).total()+" · 单项 "+tier.size(src).each(),164,199,139,WHITE);
            }
        }
        String footer=message.isBlank()?(src==2?tr("ownership",data.getString("team")):"D01 开私仓，M1 开公仓，D03 可上传余料"):message;
        if(message.isBlank()&&mode==GOODS&&plan.containsKey(selected))
            footer="投影本步需 "+plan.get(selected)+" 件 · 背包含快捷栏还缺 "+Math.max(0,plan.get(selected)-bag(selected,0));
        line(g,footer,11,218,295,confirm.isEmpty()?MINT:AMBER);
        super.render(g,mx,my,partial);
        if(hover>=0&&mode!=PEOPLE)g.renderTooltip(font,new ItemStack(Vault.item(rows.get(hover))),mx,my);
    }
    @Override public boolean isPauseScreen(){return false;}
    @Override public void renderBackground(GuiGraphics g,int mx,int my,float partial){}
    @Override public void onClose(){
        if(minecraft.player!=null)PacketDistributor.sendToServer(new Request(data.getLong("token"),CLOSE,0,"",0,0));
        if(minecraft.screen==this)minecraft.popGuiLayer();
    }
}
