package dev.frontier.vault;

import dev.frontier.client.FrontierUi;
import dev.frontier.client.FrontierWidgets;
import dev.frontier.client.FrontierWidgets.Action;
import dev.frontier.industry.PlannerScreen;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Set;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.EditBox;
import net.minecraft.client.gui.screens.inventory.AbstractContainerScreen;
import net.minecraft.client.renderer.Rect2i;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.MutableComponent;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.item.ItemStack;
import org.lwjgl.glfw.GLFW;

import static dev.frontier.vault.VaultCraftMenu.*;

/** A real crafting table on the left. The shelf on the right only issues server requests. */
public final class VaultCraftScreen extends AbstractContainerScreen<VaultCraftMenu> {
    private static final int GRID_X=181,GRID_Y=46,CELL=25,COLS=5,ROWS=5,PAGE=COLS*ROWS;
    private static final int WHITE=0xffedf7fa,GREY=0xffa4bdca,MINT=0xff77edc7,AMBER=0xffffc374;
    private record Material(String id,ItemStack icon){}
    private final List<Material> materials=new ArrayList<>();
    private Set<String> stock=Set.of();
    private String query="",notice="";
    private long response;
    private int source,page,captured,noticeTicks,lastAction;
    private EditBox search;
    private Action mine,team,prev,next,refill,clear,back;

    public VaultCraftScreen(VaultCraftMenu menu,Inventory inventory,Component title){
        super(menu,inventory,title);
        imageWidth=316;imageHeight=214;
    }

    private static MutableComponent tr(String key,Object... args){
        return Component.translatable("screen.frontier.vault."+key,args);
    }
    private static MutableComponent craft(String key,Object... args){return tr("craft."+key,args);}
    private Action button(int x,int y,int w,int h,Component title,Runnable action){
        return addRenderableWidget(FrontierWidgets.button(leftPos+x,topPos+y,w,h,title,button->{
            if(button.active&&minecraft.screen==this&&children().contains(button)
                &&minecraft.player!=null&&minecraft.player.containerMenu==menu)action.run();
        }));
    }
    private void submit(int action,String id,boolean max){
        if(minecraft.screen!=this||minecraft.player==null||minecraft.player.containerMenu!=menu)return;
        if(menu.trySend(action,id,max))lastAction=action;
        notice=tr("waiting").getString();noticeTicks=100;
    }
    // Open without a keyboard target. Tab and direct clicks still use vanilla navigation.
    @Override protected void setInitialFocus(){}
    @Override protected void rebuildWidgets(){
        // JEI can blur the box while the screen still remembers it as its last focused child.
        boolean editing=getFocused()==search&&searchFocused();
        super.rebuildWidgets();
        // init() reuses the field, so restoring focus also preserves its selection and scroll.
        if(editing&&children().contains(search)&&getFocused()==null)setFocused(search);
    }
    @Override protected void init(){
        super.init();
        // Preserve two JEI columns on narrow windows whenever the frame can still fit.
        if(PlannerScreen.lookup!=null)leftPos=Math.min(leftPos,Math.max(2,width-imageWidth-56));
        captured=0;
        button(148,3,20,13,Component.literal("×"),this::onClose);
        mine=button(181,7,61,16,tr("private"),()->switchTo(1));
        team=button(245,7,61,16,tr("team"),()->switchTo(2));
        if(search==null){
            search=FrontierWidgets.field(font,0,0,125,16,tr("search"));
            search.setMaxLength(64);
            search.setHint(tr("hint"));
            search.setResponder(value->{
                if(query.equals(value))return;
                query=value;page=0;filter();
            });
        }
        search.setPosition(leftPos+181,topPos+26);
        addRenderableWidget(search);
        refill=button(7,164,52,17,craft("refill"),()->submit(REFILL,"",hasShiftDown())).style(FrontierWidgets.PRIMARY);
        clear=button(61,164,52,17,craft("clear"),()->submit(CLEAR,"",false));
        back=button(115,164,53,17,craft("back"),()->submit(BACK,"",false));
        prev=button(181,175,37,16,tr("prev"),()->turn(-1));
        next=button(269,175,37,16,tr("next"),()->turn(1));
        updateStock();
        turn(0);
        updateButtons();
    }
    private void switchTo(int target){
        if(target!=menu.source()&&menu.canUse(target)&&menu.getCarried().isEmpty())submit(SWITCH,"",false);
    }
    private void updateStock(){
        var ids=menu.availableIds();
        if(source==menu.source()&&stock.equals(ids))return;
        if(source!=menu.source())page=0;
        source=menu.source();stock=ids;
        filter();
    }
    private void filter(){
        var term=VaultSearch.query(query);
        materials.clear();
        for(String id:stock){
            if(menu.available(id)<=0)continue;
            var item=Vault.item(id);
            if(!term.isEmpty()&&!term.matches(id,item.getDescription().getString()))continue;
            var icon=item.getDefaultInstance();
            if(Vault.accepts(icon))materials.add(new Material(id,icon));
        }
        // NBT keys are unordered. Keep the same layout when only counts change.
        materials.sort(Comparator.comparingInt((Material m)->term.rank(m.id())).thenComparing(Material::id));
        turn(0);
    }
    private int pages(){return Math.max(1,(materials.size()+PAGE-1)/PAGE);}
    private void turn(int change){
        page=Math.clamp(page+change,0,pages()-1);
        prev.active=page>0;next.active=page+1<pages();
    }
    private void updateButtons(){
        boolean free=menu.getCarried().isEmpty();
        mine.active=free&&menu.source()!=1&&menu.canUse(1);
        team.active=free&&menu.source()!=2&&menu.canUse(2);
        mine.style(menu.source()==1?FrontierWidgets.SELECTED:FrontierWidgets.NORMAL);
        team.style(menu.source()==2?FrontierWidgets.SELECTED:FrontierWidgets.NORMAL);
        boolean occupied=false;
        for(int i=1;i<=9;i++)if(menu.getSlot(i).hasItem()){occupied=true;break;}
        refill.active=free&&occupied&&menu.canUse(menu.source());
        clear.active=free&&occupied;
        back.active=free;
    }
    @Override protected void containerTick(){
        updateStock();updateButtons();
        if(response!=menu.responseToken()){
            response=menu.responseToken();
            notice=menu.feedback();noticeTicks=notice.isBlank()?0:100;
        }else if(noticeTicks>0)noticeTicks--;
    }
    private boolean inGrid(double x,double y){
        double dx=x-leftPos-GRID_X,dy=y-topPos-GRID_Y;
        return dx>=0&&dx<COLS*CELL&&dy>=0&&dy<ROWS*CELL;
    }
    private int hit(double x,double y){
        if(!inGrid(x,y))return -1;
        int i=page*PAGE+(int)(x-leftPos-GRID_X)/CELL+(int)(y-topPos-GRID_Y)/CELL*COLS;
        return i<materials.size()?i:-1;
    }
    /** Absolute screen coordinates, shared with the JEI handler. */
    public ItemStack materialAt(double x,double y){
        int i=hit(x,y);
        return i<0?ItemStack.EMPTY:materials.get(i).icon().copy();
    }
    public Rect2i materialBoundsAt(double x,double y){
        int i=hit(x,y);
        return i<0?null:new Rect2i(leftPos+GRID_X+i%COLS*CELL,topPos+GRID_Y+i%PAGE/COLS*CELL,CELL,CELL);
    }
    public boolean searchFocused(){return search!=null&&search.canConsumeInput();}
    @Override public boolean keyPressed(int key,int scan,int mods){
        if(!searchFocused()){
            // Keep vanilla slot shortcuts ahead of a conflicting custom vault binding.
            if(VaultClient.matches(minecraft.options.keyInventory,key,scan,mods))
                return VaultClient.closeKey(this,key,scan,mods);
            return super.keyPressed(key,scan,mods)||VaultClient.closeKey(this,key,scan,mods);
        }
        if(key==GLFW.GLFW_KEY_TAB){
            search.setHighlightPos(search.getCursorPosition());
            return super.keyPressed(key,scan,mods);
        }
        if(key==GLFW.GLFW_KEY_ESCAPE||key==GLFW.GLFW_KEY_ENTER||key==GLFW.GLFW_KEY_KP_ENTER){
            search.setHighlightPos(search.getCursorPosition());
            setFocused(null);
        }else search.keyPressed(key,scan,mods);
        // Printable characters arrive separately through charTyped. Don't also trigger E, Q, 1–9 or JEI.
        return true;
    }
    @Override public boolean mouseScrolled(double x,double y,double dx,double dy){
        if(dy!=0&&inGrid(x,y)){turn(dy>0?-1:1);return true;}
        return super.mouseScrolled(x,y,dx,dy);
    }
    @Override public boolean mouseClicked(double x,double y,int button){
        if(VaultClient.closeMouse(this,button))return true;
        captured&=~(1<<button);
        if(!search.isMouseOver(x,y)){
            if(getFocused()==search)search.setHighlightPos(search.getCursorPosition());
            setFocused(null);
        }
        if(hasClickedOutside(x,y,leftPos,topPos,button))return super.mouseClicked(x,y,button);
        for(var slot:menu.slots)if(isHovering(slot.x,slot.y,16,16,x,y)){
            noticeTicks=0;
            return super.mouseClicked(x,y,button);
        }
        // Pair every panel press with its own release, even if the mouse leaves the panel or
        // the server puts an item on the cursor between events. Vanilla owns all real slot drags.
        captured|=1<<button;
        if(isQuickCrafting)return true;
        if(inGrid(x,y)){
            if(button!=0&&button!=1)return true;
            if(!menu.getCarried().isEmpty()){
                if(menu.canStore()&&Vault.accepts(menu.getCarried()))submit(STORE,"",button==0);
            }else{
                int i=hit(x,y);
                if(i>=0&&source==menu.source())submit(hasShiftDown()?TAKE:button==1?ONE:PICK,materials.get(i).id(),false);
            }
        }else if(button==1&&search.isMouseOver(x,y)){
            search.setValue("");setFocused(search);
        }else if(button==0&&getChildAt(x,y).isPresent())super.mouseClicked(x,y,button);
        return true;
    }
    @Override public boolean mouseDragged(double x,double y,int button,double dx,double dy){
        return (captured&(1<<button))!=0||super.mouseDragged(x,y,button,dx,dy);
    }
    @Override public boolean mouseReleased(double x,double y,int button){
        if((captured&(1<<button))==0)return super.mouseReleased(x,y,button);
        captured&=~(1<<button);setDragging(false);
        return true;
    }

    private void label(GuiGraphics g,Component value,int x,int y,int width,int color){
        g.drawString(font,font.plainSubstrByWidth(value.getString(),width),x,y,color,false);
    }
    private void center(GuiGraphics g,String value,int x,int y,int color){
        g.drawString(font,value,x-font.width(value)/2,y,color,false);
    }
    private void bench(GuiGraphics g,int mx,int my){
        FrontierUi.header(g,5,3,141,12);
        label(g,title,13,5,130,WHITE);
        FrontierUi.card(g,5,15,166,56);
        for(var slot:menu.slots)FrontierUi.slot(g,slot.x-1,slot.y-1,slot.index==0?1:0);
        boolean jei=PlannerScreen.lookup!=null;
        boolean lookup=jei&&mx>=87&&mx<113&&my>=36&&my<64;
        int arrow=lookup?AMBER:menu.getSlot(0).hasItem()?MINT:GREY;
        g.fill(88,41,105,45,arrow);
        for(int i=0;i<7;i++)g.fill(105+i,36+i,106+i,50-i,arrow);
        if(jei)center(g,"JEI",100,53,lookup?AMBER:GREY);
        center(g,craft("result").getString(),132,21,MINT);
        label(g,playerInventoryTitle,8,73,76,WHITE);
        var credit=craft("credit",menu.credit());
        label(g,credit,Math.max(84,168-font.width(credit)),73,84,menu.credit()>0?MINT:AMBER);
        if(noticeTicks>0&&!menu.getCarried().isEmpty()){
            Component small=lastAction==STORE?craft("store_hint"):Component.literal(notice);
            label(g,small,8,185,161,AMBER);
        }else label(g,craft("shift"),8,185,161,GREY);
    }
    private void shelf(GuiGraphics g,int hover){
        FrontierUi.card(g,175,4,136,191);
        FrontierUi.well(g,178,43,131,131);
        boolean carrying=!menu.getCarried().isEmpty();
        if(materials.isEmpty()){
            String key=!query.isBlank()?"none":carrying&&menu.canStore()&&Vault.accepts(menu.getCarried())?"drop":"empty";
            center(g,craft(key).getString(),243,95,AMBER);
            center(g,craft(!query.isBlank()?"reset":menu.canStore()?"deposit":"read_only").getString(),243,110,GREY);
        }
        for(int i=page*PAGE;i<materials.size()&&i<(page+1)*PAGE;i++){
            var material=materials.get(i);
            int x=GRID_X+i%COLS*CELL,y=GRID_Y+i%PAGE/COLS*CELL;
            g.fill(x,y,x+CELL-1,y+CELL-1,i==hover?0xff35605e:0xff1b303c);
            g.renderItem(material.icon(),x+4,y);
            center(g,String.valueOf(menu.available(material.id())),x+12,y+16,MINT);
        }
        if(carrying){
            int color=menu.canStore()&&Vault.accepts(menu.getCarried())?MINT:AMBER;
            g.renderOutline(GRID_X-1,GRID_Y-1,COLS*CELL+2,ROWS*CELL+2,color);
        }
        center(g,(page+1)+" / "+pages(),243,179,GREY);
    }
    private Component status(){
        // A rejected/partial deposit leaves the stack on the cursor. Give its reason the
        // whole footer. After a pickup keep the deposit instructions here, with the receipt above.
        if(noticeTicks>0&&(menu.getCarried().isEmpty()||lastAction==STORE))return Component.literal(notice);
        if(!menu.getCarried().isEmpty()){
            if(!menu.canStore())return craft("no_store");
            if(!Vault.accepts(menu.getCarried()))return craft("invalid");
            return craft(menu.source()==2?"store_team":"store");
        }
        return craft("shortcuts");
    }
    @Override protected void renderBg(GuiGraphics g,float delta,int mx,int my){
        g.pose().pushPose();g.pose().translate(leftPos,topPos,0);
        FrontierUi.panel(g,0,0,imageWidth,imageHeight);
        bench(g,mx-leftPos,my-topPos);
        shelf(g,hit(mx,my));
        FrontierUi.divider(g,7,196,302);
        label(g,status(),9,200,298,menu.getCarried().isEmpty()&&noticeTicks==0?MINT:AMBER);
        g.pose().popPose();
    }
    @Override protected void renderLabels(GuiGraphics g,int mx,int my){}
    @Override public void render(GuiGraphics g,int mx,int my,float delta){
        updateButtons();
        super.render(g,mx,my,delta);
        renderTooltip(g,mx,my);
        if(!menu.getCarried().isEmpty())return;
        int i=hit(mx,my);
        if(i>=0){
            var material=materials.get(i);
            var tip=new ArrayList<>(getTooltipFromContainerItem(material.icon()));
            tip.add(craft("available",menu.available(material.id())).withColor(MINT&0xffffff));
            tip.add(craft("tip").withColor(GREY&0xffffff));
            g.renderComponentTooltip(font,tip,mx,my);
        }else{
            Component tip=null;
            if(isHovering(245,7,61,16,mx,my)&&!menu.canUse(2))tip=craft("team_lock");
            else if(isHovering(7,164,52,17,mx,my))tip=craft("refill_tip");
            else if(isHovering(61,164,52,17,mx,my))tip=craft("clear_tip");
            else if(isHovering(115,164,53,17,mx,my))tip=craft("back_tip");
            else if(isHovering(84,72,84,10,mx,my))tip=craft("credit_tip");
            else if(font.width(status())>298&&isHovering(9,199,298,10,mx,my))tip=status();
            if(tip!=null)g.renderTooltip(font,font.split(tip,Math.min(225,width-30)),mx,my);
        }
    }
}
