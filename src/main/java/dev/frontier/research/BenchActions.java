package dev.frontier.research;

import dev.frontier.core.IndustryLedger;
import dev.frontier.vault.Vault;
import dev.frontier.research.ResearchRules.*;
import java.util.*;
import net.minecraft.nbt.*;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.item.*;

import static dev.frontier.research.ResearchRules.*;

/** All amounts, owners and input rows are resolved again when the click is executed. */
final class BenchActions {
    enum Command { OPEN, PICK, PAY, PORT, AUTO, MARK, RUN, FILL, STOCK, RETURN, CHUCK, HEAD, MODE, PAUSE,
        CANCEL, QUEUE, CLEAR_QUEUE, PACK, UNPACK, RECALL, OFFSITE, RELEASE, DISCONNECT, SUBMIT }
    static final String NO="项目状态已变化，请重新选择", DONE="已更新", FULL="背包空间不足，物品仍在试验台";
    private static final String PAID="团队已交齐，本次未扣料";
    private static final String BUSY="这台正在检测其他项目，完成本批后可切换";
    final ServerPlayer p;
    final TrialBench bench;
    final BenchWork w;
    final ResearchBook book;
    final Node node;
    final boolean manager;
    BenchActions(ServerPlayer player,TrialBench bench,BenchWork work,Node selected){
        this.p=player;this.bench=bench;this.w=work;this.book=work.book;node=selected;
        manager=IndustryLedger.manager(player,book.team);
        w.migrateBatch();
    }
    static int count(ServerPlayer player,Item item){
        int qty=0;
        for(ItemStack s:player.getInventory().items)if(s.is(item)&&Research.plain(s))qty+=s.getCount();
        return qty;
    }
    static boolean take(ServerPlayer player,Item item,int amount){
        if(amount<=0||count(player,item)<amount)return false;
        int left=amount;
        for(ItemStack s:player.getInventory().items)if(s.is(item)&&Research.plain(s)){
            int n=Math.min(left,s.getCount());s.shrink(n);left-=n;if(left==0)break;
        }
        player.getInventory().setChanged();
        return true;
    }
    /** No Inventory.add creative overflow, dropping at feet or partial hand-back. */
    private boolean give(ItemStack stack){
        var inv=p.getInventory();
        int room=0;
        for(ItemStack s:inv.items){
            if(s.isEmpty())room+=stack.getMaxStackSize();
            else if(ItemStack.isSameItemSameComponents(s,stack))room+=s.getMaxStackSize()-s.getCount();
        }
        if(room<stack.getCount())return false;
        for(int pass=0;pass<2;pass++)for(int i=0;i<inv.items.size()&&!stack.isEmpty();i++){
            var s=inv.items.get(i);
            if(pass==0&&ItemStack.isSameItemSameComponents(s,stack)){
                int n=Math.min(stack.getCount(),s.getMaxStackSize()-s.getCount());
                s.grow(n);stack.shrink(n);
            }else if(pass==1&&s.isEmpty())inv.setItem(i,stack.split(Math.min(stack.getCount(),stack.getMaxStackSize())));
        }
        inv.setChanged();return stack.isEmpty();
    }
    private static final String BUSY_LIMIT="团队同时进行的项目已满，请在已有试验台上切换";
    private int source(){
        int s=Vault.researchSource(p);
        if(s==1&&book.has("D01"))return 1;
        if(s==2&&book.has("A1")&&book.has("D03")&&Vault.researchAcl(p)>=0)return 2;
        return 0;
    }
    static CompoundTag preview(ResearchBook b,Node n){
        var quote=new CompoundTag();
        quote.putString("project",n.code());quote.put("rows",ResearchInputs.rows(b,n));
        return quote;
    }
    CompoundTag preview(){
        var quote=preview(book,node);
        quote.putUUID("actor",p.getUUID());quote.putUUID("team",book.team);
        int source=source();
        quote.putInt("source",source);
        if(source==2)quote.putLong("acl",Vault.researchAcl(p));
        quote.putLong("serial",w.t.getLong("orderSerial"));
        if(!ResearchInputs.eligible(book,node))return quote;
        var rows=quote.getList("rows",Tag.TAG_COMPOUND);
        for(int i=0;i<rows.size();i++){
            var row=rows.getCompound(i);
            var item=Research.item(row.getString("id"));
            int need=row.getInt("need")-row.getInt("paid");
            int bag=Math.min(need,count(p,item));
            row.putInt("bag",bag);
            if(source>0&&bag<need)row.putInt(source==1?"mine":"public",
                    Math.min(need-bag,Vault.available(p,source,item,"research")));
        }
        return quote;
    }
    private record Payment(String id,Item item,int bag,int vault,Vault.Hold hold) {}
    /** Only server-side previews from this menu are accepted. Never substitute
     * a second source or increase a quoted withdrawal after inventory changes. */
    String submit(CompoundTag quote){
        if(quote==null||!node.code().equals(quote.getString("project"))||
                !quote.hasUUID("actor")||!p.getUUID().equals(quote.getUUID("actor"))||
                !quote.hasUUID("team")||!book.team.equals(quote.getUUID("team"))||!p.isAlive()||
                !book.server.isSameThread()||!book.team.equals(IndustryLedger.holder(IndustryLedger.team(p))))return NO;
        var live=bench.access(p);
        if(live==null||live.t!=w.t||!book.team.equals(live.book.team))return NO;
        if(book.has(node.code()))return PAID;
        if(!ResearchInputs.eligible(book,node))return NO;
        var rows=quote.getList("rows",Tag.TAG_COMPOUND);
        boolean offered=false,needed=false;
        for(int i=0;i<rows.size();i++){
            var row=rows.getCompound(i);
            offered|=row.getInt("bag")+row.getInt("mine")+row.getInt("public")>0;
            needed|=ResearchInputs.need(book,node,row.getString("id"))>0;
        }
        if(offered&&!needed)return PAID;
        if(quote.getLong("serial")!=w.t.getLong("orderSerial"))return NO;
        if(w.batch()>0&&w.target()!=node)return BUSY;
        if(node.scale()&&!manager&&w.target()!=node)return "规模项目请先让队伍管理员选定";
        if(!book.capacity(w.t,node.code()))return BUSY_LIMIT;
        int source=source();
        if(source!=quote.getInt("source")||source==2&&Vault.researchAcl(p)!=quote.getLong("acl"))
            return "供料来源已变化，请按新清单提交";
        var pending=new ArrayList<Payment>();
        var seen=new HashSet<String>();
        int sum=0;
        try{
            for(int i=0;i<rows.size();i++){
                var row=rows.getCompound(i);
                String id=row.getString("id");
                if(!seen.add(id))return NO;
                int need=ResearchInputs.need(book,node,id);
                if(need<=0)continue;
                Item item=Research.item(id);
                int bag=Math.min(need,Math.min(count(p,item),row.getInt("bag")));
                int shelf=source==0?0:Math.min(need-bag,Math.min(row.getInt(source==1?"mine":"public"),
                        Vault.available(p,source,item,"research")));
                if(bag<0||shelf<0)return NO;
                if(bag+shelf==0)continue;
                Vault.Hold hold=shelf==0?null:Vault.reserve(p,source,item,shelf,"research");
                if(shelf>0&&hold==null)return NO;
                pending.add(new Payment(id,item,bag,shelf,hold));
            }
            // No checkpoint, callbacks or server tick can interleave this section.
            if(!w.activate(node))return NO;
            for(var row:pending){
                if(row.bag>0&&!take(p,row.item,row.bag))throw new IllegalStateException("Research inventory changed");
                if(row.hold!=null)row.hold.commit();
                ResearchInputs.pay(book,node,row.id,row.bag+row.vault);
                sum+=row.bag+row.vault;
            }
        }finally{
            for(var row:pending)if(row.hold!=null)row.hold.close();
        }
        String legacy=restoreLegacy();
        if(node.code().equals("M0"))w.step();
        book.settle();
        if(book.has(node.code()))return node.code()+" 已完成"+legacy;
        return (sum>0?"已投入 "+sum+" 件":"已选定 "+node.code())+" · "+w.status()+legacy;
    }
    /** Only loose, uncommitted 1.2.5 leftovers can ever be returned.
     * Paid ingredients live under prepaid: and are never represented by slots. */
    private String restoreLegacy(){
        if(!manager)return "";
        int n=0;
        for(int side=0;side<2;side++)if(w.count(side)>0){
            String id=w.stocked(side);int count=w.count(side);
            if(!give(new ItemStack(Research.item(id),count)))return " · 旧版余料还在台内，请留背包空间";
            w.adjust(side,id,-count);n+=count;
        }
        return n==0?"":" · 已取回旧版余料 "+n+" 件";
    }
    private String mark(){
        String id=node.witness();
        if(!book.open(node)||id.isEmpty()||book.witnessed(node))return NO;
        for(ItemStack s:p.getInventory().items){
            if(!s.is(Research.item(id)))continue;
            if(id.equals("frontier:flight_record")){
                if(Research.flight(book.server,book.team,s))return "飞行记录已登记，物品不收走";
            }else{
                book.observe(id);
                return "出示成功，物品不收走";
            }
        }
        return id.equals("frontier:flight_record")?"请出示本队可用的飞行记录":"请把要出示的物品放进主背包";
    }
    private String fixture(boolean head){
        if(w.batch()>0)return "本批还在使用设备，完成后可更换";
        String k=head?"head":"chuck";
        Item item=Research.item(head?Research.HEAD:Research.CHUCK);
        if(w.t.getBoolean(k)){
            if(!give(new ItemStack(item)))return FULL;
            w.t.remove(k);
        }else{
            if(!take(p,item,1))return "请先在背包备好"+item.getDescription().getString();
            w.t.putBoolean(k,true);
        }
        book.dirty();return DONE;
    }
    private String enqueue(){
        if(!manager||!book.has("M1")||!ResearchInputs.eligible(book,node)||w.target()==node)return NO;
        int total=0;var stations=book.benches();
        for(String id:stations.getAllKeys())total+=stations.getCompound(id).getList("next",Tag.TAG_STRING).size();
        if(total>=4)return "全队排队已满（最多 4 项）";
        var jobs=w.t.getList("next",Tag.TAG_STRING);
        for(int i=0;i<jobs.size();i++)if(jobs.getString(i).split("/",2)[0].equals(node.code()))
            return "这台已经排过这一项了";
        jobs.add(StringTag.valueOf(node.code()));w.t.put("next",jobs);book.dirty();
        if(w.target()==null)w.advanceQueue();
        return "已加入排队";
    }
    String execute(Command op,int row,int amount,int aux){
        return switch(op){
            case MARK->mark();
            case HEAD,CHUCK->fixture(op==Command.HEAD);
            case MODE->{
                if(w.batch()>0||aux<0||aux>2||aux==1&&!book.has("KB1")||aux==2&&!book.has("B4"))yield NO;
                w.t.putInt("mode",aux);book.dirty();yield DONE;
            }
            case QUEUE->enqueue();
            case CLEAR_QUEUE->{if(!manager)yield NO;w.t.remove("next");book.dirty();yield DONE;}
            case OFFSITE->BenchScheduler.toggle(p,w,!w.t.getBoolean("remote"))?DONE:"请确认试验台在本队领地，且还有托管名额";
            case RELEASE->{
                if(!manager)yield NO;
                restoreLegacy();
                yield bench.release(p)?"已解除绑定":"请等本批完成，拆下夹具并停止托管";
            }
            default->NO;
        };
    }
}
