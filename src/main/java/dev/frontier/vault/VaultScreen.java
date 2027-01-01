package dev.frontier.vault;

import dev.frontier.client.FrontierUi;
import dev.frontier.client.FrontierWidgets;
import dev.frontier.client.InventoryScroll;
import dev.frontier.industry.FieldPlan;
import java.util.*;
import java.util.function.Consumer;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.EditBox;
import net.minecraft.client.gui.components.Tooltip;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.MutableComponent;
import net.minecraft.world.inventory.AbstractContainerMenu;
import net.minecraft.world.item.ItemStack;
import net.neoforged.neoforge.network.PacketDistributor;
import org.lwjgl.glfw.GLFW;

import static dev.frontier.vault.VaultRules.*;
import static dev.frontier.vault.VaultSync.*;

/** A modal layer. The source container remains open and all changes go through its server identity. */
final class VaultScreen extends Screen {
    private static final int W=316,H=234,ROWS=7,LIST_Y=69,RAIL_X=142;
    private static final int WHITE=0xffedfaf9,GREY=0xffb8cdd5,MINT=0xff70e7bf,AMBER=0xffffc673;
    private static final int GOODS=0,QUOTAS=1,PEOPLE=2,INTAKE=3;
    private static final String[] FILTER={"common","build","raw","parts","all"};
    private static final String[] SOURCES={"bag","private","team"};
    private final AbstractContainerMenu menu;
    private final InventoryScroll scroll=new InventoryScroll(RAIL_X,LIST_Y,ROWS*18,ROWS);
    private final String[] shown=new String[ROWS];
    private final List<String> rows=new ArrayList<>();
    private final Map<String,ItemStack> icons=new HashMap<>();
    private final Map<String,String> names=new HashMap<>();
    private Map<String,Integer> plan=Map.of(),mainBag=Map.of(),fullBag=Map.of();
    private CompoundTag data;
    private Stage tier;
    private int x,y,src=1,mode,filter,mask,orderQuantity;
    private String selected="",member="",query="",message="",confirm="";
    private String inputProblem="";
    private boolean hotbar,waiting,searchChanged,chooseFirst=true;
    private EditBox search,amount,second,category;
    private final EditBox[] quantities=new EditBox[3];
    private int form=-1,formSource;
    private String formItem="";

    VaultScreen(CompoundTag initial,AbstractContainerMenu menu){
        super(Component.translatable("screen.frontier.vault"));
        this.menu=menu;this.data=initial;this.tier=tier(initial);
        if(initial.getInt("craftSource")==2&&tier.team().total()>0&&initial.getBoolean("main"))src=2;
        if(initial.contains("port")){
            mode=INTAKE;src=2;filter=4;selected=initial.getCompound("port").getString("item");
        }
    }
    /** A task link only prepares the form. The player still authorizes any transfer. */
    void focusOrder(String id,int missing,boolean shared){
        if(mode!=GOODS||missing<=0||id==null||!IDS.containsKey(id)||icon(id).isEmpty())return;
        int source=shared?2:1;
        var target=data.getCompound("s"+source);
        if((target.getInt("rights")&TAKE)==0||shared&&(!data.getBoolean("main")||tier.team().total()==0))return;
        if(!shared&&tier.mine().total()==0&&!target.getCompound("stock").contains(id))return;
        src=source;selected=id;filter=4;chooseFirst=false;
        orderQuantity=missing;
    }
    private static Stage tier(CompoundTag snapshot){
        for(var t:TIERS)if(t.name().equals(snapshot.getString("tier")))return t;
        return TIERS[0];
    }
    private CompoundTag page(){return data.getCompound("s"+src);}
    private boolean allowed(int right){return (page().getInt("rights")&right)==right;}
    private boolean studyOnly(){return mode==GOODS&&src==2&&allowed(STUDY)&&!allowed(CONSTRUCT);}
    private boolean publicStudySelected(){return data.getInt("selected")==0&&data.getInt("studySelected")==2;}
    private int value(String field){return page().getCompound(field).getInt(selected);}
    private boolean quickTake(String id){return mode==GOODS&&allowed(TAKE)&&page().getCompound("available").getInt(id)>0;}
    private boolean canDonate(CompoundTag snapshot){
        return src==2&&snapshot.getCompound("s1").getCompound("available").getInt(selected)>0;
    }
    private static MutableComponent text(String s){return Component.literal(s);}
    private static String tr(String key,Object... args){
        return Component.translatable("screen.frontier.vault."+key,args).getString();
    }
    private FrontierWidgets.Action button(String title,int dx,int dy,int width,boolean enabled,Runnable task){
        var b=FrontierWidgets.button(x+dx,y+dy,width,17,text(title),btn->{
            if(btn.active&&minecraft.screen==this&&children().contains(btn))task.run();
        });
        b.active=enabled;return addRenderableWidget(b);
    }
    private void section(String label,int dx,int width,int next,int source){
        boolean current=mode==next&&src==source;
        button(tr(label),dx,27,width,!current,()->tab(next,source))
            .style(current?FrontierWidgets.SELECTED:FrontierWidgets.NORMAL);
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
    private void clearInputProblem(){
        if(message.equals(inputProblem))message="";
        inputProblem="";
    }
    private EditBox number(EditBox existing,int dx,int dy,int n){return number(existing,dx,dy,n,false);}
    private EditBox number(EditBox existing,int dx,int dy,int n,boolean limit){
        if(existing!=null){
            existing.setPosition(x+dx,y+dy);
            return addRenderableWidget(existing);
        }
        var field=FrontierWidgets.field(font,x+dx,y+dy,70,15,text(tr("quantity")));
        // Leave a spare input position so an oversized paste is rejected, never silently truncated.
        field.setMaxLength(11);
        field.setFilter(s->s.matches("[0-9]{0,10}"));
        if(limit){
            field.setHint(text(tr("unlimited")));
            field.setTooltip(Tooltip.create(text(tr(mode==INTAKE?"port.clear_target":"clear_limit"))));
        }
        field.setValue(limit&&n==Integer.MAX_VALUE?"":Integer.toString(n));
        onTextEdit(field,value->{
            forgetConfirmation();
            boolean invalid=VaultCounts.input(value,0)<0;
            field.setTextColor(invalid?AMBER:WHITE);
            if(invalid)message=inputProblem=tr("too_large");
            else clearInputProblem();
        });
        return addRenderableWidget(field);
    }
    private int number(EditBox field){return VaultCounts.input(field.getValue(),-1);}
    private int limit(EditBox field){return VaultCounts.input(field.getValue(),Integer.MAX_VALUE);}
    private void tab(int next,int source){
        mode=next;src=source;filter=mode==INTAKE?4:0;resetList();
        selected=mode==INTAKE?data.getCompound("port").getString("item"):"";
        member="";message=confirm=query="";search=null;rebuildWidgets();
    }
    private boolean valid(int action,int n,int extra){
        String problem=null;
        if(action==LIMITS||action==CATEGORY){
            if(n<0||action==LIMITS&&extra<0)problem="too_large";
            else if(action==LIMITS&&extra>n)problem="keep_range";
        }else if(action==PORT&&(n<=0||extra<0))problem="port.check_limit";
        else if((action==WITHDRAW||action==BOX||action==DEPOSIT||action==DONATE)&&n<1)problem="amount_range";
        if(problem==null)return true;
        confirm="";message=inputProblem=tr(problem);return false;
    }
    private void submit(int action,int source,String item,int n,int extra){
        if(waiting||searchChanged||!valid(action,n,extra))return;
        if(n==Integer.MAX_VALUE){
            if(action==LIMITS||action==PORT)amount.setValue("");
            if(action==CATEGORY)category.setValue("");
        }
        confirm=inputProblem="";waiting=true;message=tr("waiting");
        PacketDistributor.sendToServer(new Request(data.getLong("token"),action,source,item,n,extra));
    }
    private void confirm(int action,int source,String item,int n,int extra,String warning){
        if(waiting||searchChanged||!valid(action,n,extra))return;
        String key=action+"/"+source+"/"+item+"/"+n+"/"+extra;
        if(!confirm.equals(key)){confirm=key;message=tr("confirm",warning);return;}
        submit(action,source,item,n,extra);
    }
    void refresh(CompoundTag snapshot){
        boolean reply=snapshot.getLong("token")!=data.getLong("token");
        boolean reset=tier!=tier(snapshot)||data.contains("people")!=snapshot.contains("people")
            ||data.contains("box")!=snapshot.contains("box")||data.getBoolean("main")!=snapshot.getBoolean("main")
            ||data.getInt("selected")!=snapshot.getInt("selected")||data.getInt("studySelected")!=snapshot.getInt("studySelected")
            ||canDonate(data)!=canDonate(snapshot)
            ||page().getInt("rights")!=snapshot.getCompound("s"+src).getInt("rights");
        data=snapshot;tier=tier(data);
        if(reply){
            waiting=false;
            message=data.getString("message");
            if(message.startsWith(UploadPort.TEXT))message=Component.translatable(message,data.getCompound("port").getInt("left")).getString();
        }
        if(mode==PEOPLE&&!data.contains("people")||src==2&&(!data.getBoolean("main")||tier.team().total()==0)){
            tab(GOODS,1);
            return;
        }
        if(mode==PEOPLE){
            var people=data.getCompound("people");
            if(!people.contains(member))member="";
            else if(reply)mask=people.getCompound(member).getInt("rights");
        }
        if(reset||reply||member.isEmpty()&&mode==PEOPLE)rebuildWidgets();
        else{
            int count=rows.size();
            updateList(false);
            // A teammate can add the first item or remove the selected one with our page open.
            if(count!=rows.size()||mode!=PEOPLE&&!selected.isEmpty()&&!rows.contains(selected))rebuildWidgets();
        }
    }
    private boolean scanBag(){
        Map<String,Integer> main=new HashMap<>(),all=new HashMap<>();
        for(int i=0;i<36;i++){
            var s=minecraft.player.getInventory().getItem(i);
            if(!Vault.accepts(s))continue;
            String id=Vault.key(s.getItem());
            all.merge(id,s.getCount(),Integer::sum);
            if(i>=9)main.merge(id,s.getCount(),Integer::sum);
        }
        if(mainBag.equals(main)&&fullBag.equals(all))return false;
        mainBag=main;fullBag=all;return true;
    }
    private int bag(String id){return (hotbar?fullBag:mainBag).getOrDefault(id,0);}
    private Set<String> common(){
        var ids=new HashSet<>(fullBag.keySet());
        ids.addAll(plan.keySet());
        for(String field:List.of("stock","available")){
            var counts=page().getCompound(field);
            for(String id:counts.getAllKeys())if(counts.getInt(id)>0)ids.add(id);
        }
        ids.addAll(data.getCompound("box").getAllKeys());
        if(src==2)ids.addAll(data.getCompound("s1").getCompound("available").getAllKeys());
        return ids;
    }
    private ItemStack icon(String id){
        return icons.computeIfAbsent(id,key->{
            var stack=Vault.item(key).getDefaultInstance();
            return Vault.accepts(stack)?stack:ItemStack.EMPTY;
        });
    }
    private void updateList(boolean choose){
        rows.clear();
        if(mode==PEOPLE){
            var people=data.getCompound("people");
            rows.addAll(people.getAllKeys());rows.sort(String::compareTo);
            if(choose&&chooseFirst&&!people.contains(member)&&!rows.isEmpty()){
                member=rows.get(0);mask=people.getCompound(member).getInt("rights");
            }
        }else{
            scanBag();
            plan=FieldPlan.materials();
            var term=VaultSearch.query(query);
            var present=filter==0&&term.isEmpty()?common():null;
            for(var row:IDS.entrySet()){
                String id=row.getKey();
                if(present!=null&&!present.contains(id))continue;
                if(filter>0&&filter<4&&row.getValue()!=filter-1)continue;
                if(src==1&&tier.mine().total()==0&&!page().getCompound("stock").contains(id))continue;
                if(src==2&&page().getInt("rights")==0)continue;
                if(!term.isEmpty()&&!term.matches(id,names.computeIfAbsent(id,k->Vault.item(k).getDescription().getString())))continue;
                if(icon(id).isEmpty())continue;
                rows.add(id);
            }
            if(!term.isEmpty())rows.sort(Comparator.comparingInt(term::rank));
            if(!plan.isEmpty())rows.sort(Comparator.comparing(id->!plan.containsKey(id)));
            // Keep empty catalogue entries searchable, behind stock and items we can actually deposit.
            if(mode==GOODS||mode==QUOTAS){
                var stock=page().getCompound("stock");
                var available=page().getCompound("available");
                var box=data.getCompound("box");
                rows.sort(Comparator.comparingInt(id->stock.getInt(id)>0||available.getInt(id)>0?0:
                    fullBag.containsKey(id)||box.getInt(id)>0?1:2));
            }
            // Don't let a teammate removing the last stack silently retarget the next action.
            if(choose&&!rows.contains(selected))selected=chooseFirst&&!rows.isEmpty()?rows.get(0):"";
        }
        if(choose&&!rows.isEmpty())chooseFirst=false;
        scroll.rows(rows.size());
    }
    private void resetList(){
        scroll.reset(0);
        chooseFirst=true;
    }
    // Open without a keyboard target. Tab and direct clicks still use vanilla navigation.
    @Override protected void setInitialFocus(){}
    @Override protected void rebuildWidgets(){
        var editing=getFocused() instanceof EditBox field&&field.canConsumeInput()?field:null;
        super.rebuildWidgets();
        // Retain the same editing object, including its caret, selection and horizontal scroll.
        if(editing!=null&&children().contains(editing)&&getFocused()==null)setFocused(editing);
    }
    @Override protected void init(){
        x=(width-W)/2;y=(height-H)/2;
        searchChanged=false;
        updateList(true);
        int initialQuantity=64;
        if(orderQuantity>0){
            int target=rows.indexOf(selected);
            if(target>=0){
                scroll.reset(target-ROWS/2);
                initialQuantity=orderQuantity;
            }
            orderQuantity=0;
        }
        if(form!=mode||formSource!=src||!selected.isEmpty()&&!formItem.equals(selected)){
            amount=second=category=null;
            form=mode;formSource=src;formItem=selected;
            forgetConfirmation();clearInputProblem();
        }
        boolean unlocked=tier.mine().total()>0;
        // Opening the real menu replaces the whole modal stack via Minecraft.setScreen.
        // Popping it ourselves would also close the container the server is validating.
        int craftX=VaultClient.quests!=null?187:231;
        button(tr(unlocked?"craft":"craft.locked"),craftX,6,55,unlocked&&allowed(TAKE),()->submit(OPEN_CRAFT,src,"",0,0))
            .style(FrontierWidgets.PRIMARY)
            .setTooltip(Tooltip.create(text(tr(!unlocked?"craft.unlock":allowed(TAKE)?"craft.open":"craft.denied"))));
        if(data.getInt("selected")!=0||publicStudySelected())
            button(tr("use_bag"),craftX-52,6,49,true,()->submit(BUILD_FROM,0,"",0,0));
        if(VaultClient.quests!=null)button(tr("quests"),245,6,41,true,()->{onClose();VaultClient.quests.run();});
        button("×",289,6,19,true,this::onClose);
        section("private",8,68,GOODS,1);
        if(tier.team().total()>0&&data.getBoolean("main")){
            section("team",79,68,GOODS,2);
            if(data.contains("people"))section("members",150,75,PEOPLE,2);
            if(data.contains("port"))section("port.tab",228,80,INTAKE,2);
        }
        if(mode==PEOPLE){permissions();return;}
        if(search==null){
            search=FrontierWidgets.field(font,x+10,y+52,92,15,text(tr("search")));
            search.setMaxLength(80);search.setHint(text(tr("hint")));search.setValue(query);
            onTextEdit(search,s->{
                if(query.equals(s))return;
                query=s;resetList();forgetConfirmation();
                // Avoid changing the widgets while EditBox is processing the keystroke.
                searchChanged=true;
            });
        }
        search.setPosition(x+10,y+52);
        addRenderableWidget(search);
        button(tr("filter."+FILTER[filter]),106,51,43,true,()->{resetList();filter=(filter+1)%FILTER.length;rebuildWidgets();});
        // Choosing a source does not require selecting an item or having VIEW rights.
        if(mode==GOODS&&allowed(CONSTRUCT)&&data.getInt("selected")!=src){
            var build=button("用此仓施工",163,177,140,true,()->submit(BUILD_FROM,src,"",0,0));
            if(allowed(STUDY)&&(src==1||tier.pay()>0))
                build.setTooltip(Tooltip.create(text(tr("study.also"))));
        }else if(studyOnly()&&tier.pay()>0&&!publicStudySelected()){
            button(tr("study.use"),163,177,140,true,()->submit(STUDY_FROM,2,"",0,0))
                .style(FrontierWidgets.PRIMARY).setTooltip(Tooltip.create(text(tr("study.hint"))));
        }
        if(mode==QUOTAS)button("返回存取",163,191,140,true,()->{mode=GOODS;rebuildWidgets();});
        if(selected.isEmpty())return;
        var size=tier.size(src);
        if(mode==QUOTAS){
            int cap=page().getCompound("cap").contains(selected)?Math.min(value("cap"),size.each()):size.each();
            amount=number(amount,233,86,cap,true);second=number(second,233,105,value("keep"));
            button("保存此项",163,124,140,true,()->submit(LIMITS,src,selected,limit(amount),VaultCounts.input(second.getValue(),0)))
                .style(FrontierWidgets.PRIMARY);
            category=number(category,233,146,page().getInt("limit"+IDS.get(selected)),true);
            button("应用分类上限",163,164,140,true,()->submit(CATEGORY,src,selected,limit(category),0))
                .style(FrontierWidgets.PRIMARY);
        }else if(mode==INTAKE){
            var port=data.getCompound("port");
            amount=number(amount,233,80,port.contains("target")?port.getInt("target"):Integer.MAX_VALUE,true);
            // A zero in the editor requests continuous restocking. Never suggest that for a spent grant.
            int initial=UploadPort.spent(port)?Math.clamp(port.getLong("received"),1,Integer.MAX_VALUE):Math.max(0,port.getInt("left"));
            second=number(second,233,99,initial);
            boolean bound=port.contains("item");
            button(tr("port.apply"),163,150,bound?70:140,true,()->confirm(PORT,2,selected,limit(amount),number(second),
                number(second)==0?tr("port.warn_auto"):tr("port.warn_limit",second.getValue())))
                .style(FrontierWidgets.PRIMARY);
            if(bound)button(tr("port.pause"),236,150,67,true,()->submit(PAUSE,2,"",0,0));
            if(bound&&data.contains("people")){
                button(tr(port.getBoolean("managed")?"port.exit":"port.manage"),163,190,70,
                    port.contains("item"),()->submit(MANAGED,2,"",port.getBoolean("managed")?0:1,0));
                button(tr("port.release"),236,190,67,port.contains("item")&&!port.getBoolean("managed"),
                    ()->confirm(RELEASE,2,"",0,0,tr("port.warn_release"))).style(FrontierWidgets.DANGER);
            }
        }else{
            boolean store=allowed(STORE),take=allowed(TAKE);
            if(store||take){
                amount=quantities[src]=number(quantities[src],184,99,initialQuantity);
                button("1",256,98,12,true,()->amount.setValue("1"));
                int needed=Math.max(0,plan.getOrDefault(selected,0)-fullBag.getOrDefault(selected,0));
                var stack=button(needed>0?"缺":"64",270,98,16,true,
                    ()->amount.setValue(Integer.toString(needed>0?needed:64)));
                if(needed>0)stack.setTooltip(Tooltip.create(text(tr("needed_hint",VaultCounts.exact(needed)))));
                button(tr("all_amount"),288,98,15,true,()->{
                    int count=Math.max(value("available"),Math.max(bag(selected),data.getCompound("box").getInt(selected)));
                    if(canDonate(data))count=Math.max(count,data.getCompound("s1").getCompound("available").getInt(selected));
                    if(count<=0){forgetConfirmation();message=inputProblem=tr("none_available");return;}
                    amount.setValue(Integer.toString(count));
                    clearInputProblem();
                }).setTooltip(Tooltip.create(text(tr("all_hint"))));
            }
            if(store){
                boolean box=data.contains("box");
                button("背包存入",163,118,box?70:140,true,()->store(hasShiftDown()?DEPOSIT_ALL:DEPOSIT,hotbar?1:0))
                    .style(FrontierWidgets.PRIMARY).setTooltip(Tooltip.create(text(tr(hotbar?"deposit_hotbar":"deposit_all"))));
                if(box)button("从箱子存",236,118,67,true,()->store(BOX,data.getInt("state")))
                    .setTooltip(Tooltip.create(text(tr("deposit_box"))));
                button(hotbar?"含快捷栏":"跳过快捷栏",take?236:163,137,take?67:140,true,()->{
                    hotbar=!hotbar;forgetConfirmation();rebuildWidgets();
                }).style(hotbar?FrontierWidgets.ACCENT:FrontierWidgets.NORMAL);
                boolean donate=canDonate(data),limits=src==1||data.contains("people");
                if(donate)button("从储备捐入",163,157,limits?75:140,true,
                    ()->confirm(DONATE,2,selected,number(amount),0,"捐入公仓后不可撤回")).style(FrontierWidgets.ACCENT);
                if(limits)button("限量设置",donate?241:163,157,donate?62:140,true,()->{mode=QUOTAS;rebuildWidgets();});
            }
            if(take)button("取到背包",163,store?137:118,store?70:140,true,()->submit(WITHDRAW,src,selected,number(amount),0))
                .style(FrontierWidgets.PRIMARY);
            if(src==1&&tier.mine().total()==0&&value("keep")>0)
                button("清除旧保留",163,157,140,true,()->submit(LIMITS,1,selected,0,0));
        }
    }
    private void store(int action,int extra){
        boolean all=action==DEPOSIT_ALL;
        int n=all?0:action==BOX&&hasShiftDown()?Integer.MAX_VALUE:number(amount);
        String id=all?"":selected;
        if(src==2)confirm(action,src,id,n,extra,all?tr(hotbar?"confirm_hotbar":"confirm_all"):"存进公仓后归全队所有");
        else submit(action,src,id,n,extra);
    }
    private void permissions(){
        if(member.isEmpty())return;
        for(int i=0;i<RIGHTS.length;i++){
            int bit=1<<i;
            button(((mask&bit)==0?"－ ":"＋ ")+RIGHTS[i],163+i%2*72,74+i/2*19,70,true,()->{
                mask^=bit;confirm="";rebuildWidgets();
            }).style((mask&bit)==0?FrontierWidgets.NORMAL:FrontierWidgets.PRIMARY);
        }
        button("保存授权",163,173,70,true,()->confirm(GRANT,2,member,mask,0,"改权限后，此人原有的代交会暂停"))
            .style(FrontierWidgets.PRIMARY);
        button("撤销全部",236,173,67,true,()->confirm(GRANT,2,member,0,0,"撤销此人全部权限"))
            .style(FrontierWidgets.DANGER);
    }
    @Override public void tick(){
        if(minecraft.player==null||minecraft.player.containerMenu!=menu){onClose();return;}
        if(searchChanged||mode!=PEOPLE&&minecraft.player.tickCount%5==0&&scanBag())rebuildWidgets();
    }
    @Override public boolean mouseScrolled(double mx,double my,double dx,double dy){
        if(mx>=x+8&&mx<x+151&&my>=y+LIST_Y&&my<y+LIST_Y+ROWS*18&&dy!=0){
            scroll.wheel(dy);return true;
        }
        return super.mouseScrolled(mx,my,dx,dy);
    }
    @Override public boolean mouseDragged(double mx,double my,int button,double dx,double dy){
        if(button==0&&scroll.dragging()){scroll.drag(my-y);return true;}
        return super.mouseDragged(mx,my,button,dx,dy);
    }
    @Override public boolean mouseReleased(double mx,double my,int button){
        if(button==0&&scroll.dragging()){scroll.release();return true;}
        return super.mouseReleased(mx,my,button);
    }
    private int hit(double mx,double my){
        if(scroll.dragging()||mx<x+8||mx>=x+RAIL_X-1||my<y+LIST_Y||my>=y+LIST_Y+ROWS*18)return -1;
        int row=scroll.first()+(int)(my-y-LIST_Y)/18;
        return row<rows.size()?row:-1;
    }
    @Override public boolean keyPressed(int key,int scan,int mods){
        if(!(getFocused() instanceof EditBox field)||!field.canConsumeInput())
            return VaultClient.closeKey(this,key,scan,mods)||super.keyPressed(key,scan,mods);
        if(key==GLFW.GLFW_KEY_TAB){
            field.setHighlightPos(field.getCursorPosition());
            return super.keyPressed(key,scan,mods);
        }
        if(key==GLFW.GLFW_KEY_ESCAPE||key==GLFW.GLFW_KEY_ENTER||key==GLFW.GLFW_KEY_KP_ENTER){
            field.setHighlightPos(field.getCursorPosition());
            setFocused(null);
        }else field.keyPressed(key,scan,mods);
        return true;
    }
    @Override public boolean mouseClicked(double mx,double my,int button){
        if(VaultClient.closeMouse(this,button))return true;
        if(button==0&&scroll.press(mx-x,my-y))return true;
        if(scroll.dragging())return true;
        boolean blurred=false;
        if(getFocused() instanceof EditBox field&&!field.isMouseOver(mx,my)){
            field.setHighlightPos(field.getCursorPosition());
            setFocused(null);blurred=true;
        }
        if(button==1&&search!=null&&search.isMouseOver(mx,my)){
            search.setValue("");setFocused(search);return true;
        }
        if(button==1&&(mode==QUOTAS||mode==INTAKE)&&!selected.isEmpty()){
            var field=mode==QUOTAS&&category!=null&&category.isMouseOver(mx,my)?category:amount;
            if(field!=null&&children().contains(field)&&field.isMouseOver(mx,my)){
                field.setValue("");setFocused(field);return true;
            }
        }
        int row=hit(mx,my);
        if(row<0||button!=0){
            boolean used=super.mouseClicked(mx,my,button);
            if(getFocused()!=null&&!children().contains(getFocused()))setFocused(null);
            return used||blurred;
        }
        if(searchChanged)return true;
        String id=rows.get(row);
        if(hasShiftDown()&&mode==GOODS){
            // Only quick-take moves materials, so require its row to have been drawn after scrolling.
            if(waiting||!id.equals(shown[row-scroll.first()]))return true;
            if(quickTake(id)){
                selected=id;
                submit(WITHDRAW,src,id,64,0);
                rebuildWidgets();
                return true;
            }
        }
        if(mode==PEOPLE){member=rows.get(row);mask=data.getCompound("people").getCompound(member).getInt("rights");}
        else selected=rows.get(row);
        message=confirm="";rebuildWidgets();return true;
    }
    private void line(GuiGraphics g,String value,int dx,int dy,int max,int color){
        g.drawString(font,font.plainSubstrByWidth(value,max),x+dx,y+dy,color,false);
    }
    private void pair(GuiGraphics g,String left,String right,int dy,int color){
        int full=font.width(left)+font.width(right)+3;
        if(dy!=54&&full>140){
            float scale=140f/full;
            g.pose().pushPose();
            g.pose().translate(x+164,y+dy,0);g.pose().scale(scale,scale,1);
            g.drawString(font,left,0,0,color,false);
            g.drawString(font,right,full-font.width(right),0,color,false);
            g.pose().popPose();
            return;
        }
        int edge=304-font.width(right);
        line(g,left,164,dy,Math.max(0,edge-167),color);
        g.drawString(font,right,x+edge,y+dy,color,false);
    }
    private boolean canSeeStock(){
        return mode==GOODS&&allowed(VIEW)&&page().contains("used")&&page().contains("types")
            &&(tier.size(src).total()>0||page().getLong("used")>0);
    }
    private String summary(boolean exact){
        long n=page().getLong("used");
        String total=tr("summary",page().getInt("types"),VaultCounts.exact(n));
        if(exact||font.width(total)<=139)return total;
        total=tr("summary",page().getInt("types"),VaultCounts.inline(n));
        return font.width(total)<=139?total:tr("summary",page().getInt("types"),VaultCounts.compact(n));
    }
    private void inventoryTip(List<Component> tip,String id){
        var stock=page();
        tip.add(text(tr("stock",VaultCounts.exact(stock.getCompound("stock").getInt(id)))+" · "+
            tr("takeable",VaultCounts.exact(stock.getCompound("available").getInt(id)))).withColor(MINT&0xffffff));
        int keep=stock.getCompound("keep").getInt(id),held=stock.getCompound("held").getInt(id);
        if(keep>0||held>0)tip.add(text(tr("keep",VaultCounts.exact(keep))+" · "+tr("held",VaultCounts.exact(held))).withColor(GREY&0xffffff));
    }
    private String progress(CompoundTag port,boolean exact){
        long received=port.getLong("received");
        int left=port.getInt("left");
        String a=exact?VaultCounts.exact(received):VaultCounts.compact(received);
        String b=exact?VaultCounts.exact(left):VaultCounts.compact(left);
        return left==-1?tr("port.ongoing",a):tr("port.progress",a,b);
    }
    private void renderPort(GuiGraphics g){
        var port=data.getCompound("port");
        String current=port.getString("item");
        boolean bound=!current.isEmpty()&&port.contains("left");
        line(g,selected.isEmpty()?tr("empty"):Vault.item(selected).getDescription().getString(),164,54,139,WHITE);
        line(g,tr("port.summary",port.getInt("used"),port.getInt("max"),port.getInt("energy")),164,67,139,MINT);
        if(!selected.isEmpty()){
            line(g,tr("port.target"),164,83,67,WHITE);
            line(g,tr("port.limit"),164,102,67,WHITE);
        }
        // The draft can target a different item. Progress always refers to the active server grant.
        String hint=bound&&!current.equals(selected)&&IDS.containsKey(current)
            ?tr("port.current",Vault.item(current).getDescription().getString()):tr("port.zero");
        line(g,hint,164,119,139,AMBER);
        String progress=!bound?tr("port.unbound"):progress(port,false);
        line(g,progress,164,134,139,UploadPort.spent(port)?AMBER:WHITE);
        String status=port.contains("status")?Component.translatable(port.getString("status")).getString():tr("port.connect");
        line(g,status,164,173,139,port.getBoolean("paused")||UploadPort.spent(port)?AMBER:MINT);
    }
    @Override public void render(GuiGraphics g,int mx,int my,float partial){
        g.fill(0,0,width,height,0xb0061119);
        FrontierUi.panel(g,x,y,W,H);FrontierUi.header(g,x+4,y+4,W-8,21);
        String heading=publicStudySelected()?tr("study.header",tier.name()):tr("header",tier.name(),tr(SOURCES[data.getInt("selected")]));
        line(g,heading,13,10,119,WHITE);
        FrontierUi.well(g,x+6,y+47,147,168);FrontierUi.card(g,x+156,y+47,154,168);
        if(mode==PEOPLE)line(g,"队伍 "+data.getString("team"),12,55,134,AMBER);
        int first=scroll.first(),hover=hit(mx,my);
        Arrays.fill(shown,null);
        for(int i=first;i<first+ROWS&&i<rows.size();i++){
            String id=rows.get(i);
            if(mode==GOODS)shown[i-first]=id;
            int dy=LIST_Y+18*(i-first);
            if(id.equals(mode==PEOPLE?member:selected)||hover==i)
                g.fill(x+9,y+dy,x+RAIL_X-1,y+dy+17,i==hover?0xff385964:0xff28615e);
            if(mode==PEOPLE)line(g,data.getCompound("people").getCompound(id).getString("name"),13,dy+4,126,WHITE);
            else{
                var stack=icon(id);g.renderItem(stack,x+10,y+dy);
                int stored=page().getCompound("stock").getInt(id);
                String count=allowed(VIEW)&&stored>0?VaultCounts.inline(stored):"";
                int right=RAIL_X-3-font.width(count);
                line(g,stack.getHoverName().getString(),29,dy+4,right-31,plan.containsKey(id)?AMBER:WHITE);
                line(g,count,right,dy+4,font.width(count),MINT);
            }
        }
        g.pose().pushPose();g.pose().translate(x,y,0);
        scroll.draw(g,mx-x,my-y);
        g.pose().popPose();
        String range=rows.isEmpty()?"":tr("range",first+1,Math.min(first+ROWS,rows.size()),rows.size());
        line(g,range,79-font.width(range)/2,201,134,GREY);
        if(mode==PEOPLE){
            line(g,member.isEmpty()?(rows.isEmpty()?"暂无可授权成员":"请从左侧选择成员"):data.getCompound("people").getCompound(member).getString("name"),164,55,139,WHITE);
            line(g,"有施工或取出权限就能拿走东西",164,154,139,AMBER);
            line(g,"＋ 已授权    － 未授权",164,196,139,GREY);
        }else if(mode==INTAKE){
            renderPort(g);
        }else if(studyOnly()&&selected.isEmpty()&&!allowed(VIEW)){
            line(g,tr("study.right"),164,66,139,MINT);
            line(g,tr("study.hint"),164,87,139,GREY);
        }else if(selected.isEmpty()&&!rows.isEmpty()){
            line(g,tr("select"),164,66,139,WHITE);
        }else if(selected.isEmpty()){
            boolean common=filter==0&&query.isBlank();
            line(g,tier.mine().total()==0?"完成 D01 解锁我的储备":tr(common?"no_common":"empty"),164,66,139,AMBER);
            line(g,tier.mine().total()==0?"在试验台手交或用传送带交":tr(common?"common_tip":"empty_tip"),164,87,139,WHITE);
            if(src==2&&!allowed(VIEW))line(g,"要队长授权才能看库存",164,110,139,GREY);
        }else{
            String name=Vault.item(selected).getDescription().getString();
            if(canSeeStock())pair(g,name,tr("stock",VaultCounts.inline(value("stock"))),54,WHITE);
            else line(g,name,164,54,139,WHITE);
            if(mode==QUOTAS){
                line(g,tr("limit_hint"),164,69,139,GREY);
                int labelWidth=67;
                line(g,"单项上限",164,90,labelWidth,WHITE);line(g,"保留件数",164,109,labelWidth,WHITE);
                line(g,GROUPS[IDS.get(selected)]+"分类",164,149,labelWidth,WHITE);
            }else{
                String box=data.contains("box")?" 箱子 "+data.getCompound("box").getInt(selected):"";
                if(allowed(VIEW)){
                    pair(g,tr("takeable",VaultCounts.inline(value("available"))),tr("keep",VaultCounts.inline(value("keep"))),68,MINT);
                    String held=value("held")>0?tr("held",VaultCounts.compact(value("held"))):"";
                    pair(g,"背包 "+bag(selected)+box,held,82,GREY);
                }else{
                    line(g,"未获库存查看权限",164,68,140,MINT);
                    line(g,"背包 "+bag(selected)+box,164,82,140,GREY);
                }
                if(allowed(STORE)||allowed(TAKE))line(g,"件数",163,102,20,WHITE);
                else line(g,tr(studyOnly()?"study.right":"read_only"),164,102,139,GREY);
            }
        }
        if(canSeeStock())line(g,summary(false),164,199,139,WHITE);
        if(studyOnly()&&tier.pay()==0)line(g,tr("study.unlock"),164,181,139,AMBER);
        String footer=message.isBlank()?(src==2?tr("ownership",data.getString("team")):tr("unlock_hint")):message;
        if(message.isBlank()&&mode==GOODS&&src==1&&allowed(STORE))footer=tr(hotbar?"deposit_hotbar":"deposit_all");
        if(message.isBlank()&&mode==QUOTAS)footer=tr("keep_hint");
        if(message.isBlank()&&mode==GOODS&&plan.containsKey(selected))
            footer="投影这步要 "+plan.get(selected)+" 件 · 背包含快捷栏还缺 "+Math.max(0,plan.get(selected)-fullBag.getOrDefault(selected,0));
        line(g,footer,11,218,295,confirm.isEmpty()&&(inputProblem.isEmpty()||!inputProblem.equals(message))?MINT:AMBER);
        super.render(g,mx,my,partial);
        if(hover>=0&&mode!=PEOPLE){
            var id=rows.get(hover);
            var stack=icon(id);
            if(quickTake(id)||allowed(VIEW)){
                var tip=new ArrayList<>(getTooltipFromItem(minecraft,stack));
                if(allowed(VIEW))inventoryTip(tip,id);
                if(quickTake(id))tip.add(Component.translatable("screen.frontier.vault.take_stack").withColor(MINT&0xffffff));
                g.renderComponentTooltip(font,tip,mx,my);
            }else g.renderTooltip(font,stack,mx,my);
        }else if(mode==INTAKE&&mx>=x+163&&mx<x+305&&my>=y+130&&my<y+145&&data.getCompound("port").contains("left")){
            g.renderTooltip(font,text(progress(data.getCompound("port"),true)),mx,my);
        }else if(canSeeStock()&&mx>=x+163&&mx<x+305){
            if(my>=y+196&&my<y+214){
                var tip=text(summary(true));
                g.renderTooltip(font,font.split(tip,Math.min(220,width-30)),mx,my);
            }else if(!selected.isEmpty()&&my>=y+52&&my<y+94){
                var tip=new ArrayList<>(getTooltipFromItem(minecraft,icon(selected)));
                inventoryTip(tip,selected);
                g.renderComponentTooltip(font,tip,mx,my);
            }
        }
    }
    @Override public boolean isPauseScreen(){return false;}
    @Override public void renderBackground(GuiGraphics g,int mx,int my,float partial){}
    @Override public void onClose(){
        if(minecraft.player!=null)PacketDistributor.sendToServer(new Request(data.getLong("token"),CLOSE,0,"",0,0));
        if(minecraft.screen==this)minecraft.popGuiLayer();
    }
}
