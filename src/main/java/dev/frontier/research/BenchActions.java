package dev.frontier.research;

import dev.frontier.core.IndustryLedger;
import dev.frontier.vault.Vault;
import dev.frontier.research.ResearchRules.*;
import java.util.*;
import net.minecraft.core.component.DataComponents;
import net.minecraft.nbt.*;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.item.*;
import net.minecraft.world.item.component.CustomData;

import static dev.frontier.research.ResearchRules.*;

/** All amounts, owners and input rows are resolved again when the click is executed. */
final class BenchActions {
    enum Command { OPEN, PICK, PAY, PORT, AUTO, MARK, RUN, FILL, STOCK, RETURN, CHUCK, HEAD, MODE, PAUSE,
        CANCEL, QUEUE, CLEAR_QUEUE, PACK, UNPACK, RECALL, OFFSITE, RELEASE, DISCONNECT }
    static final String NO="当前条件不允许，请复核进度和权限", DONE="已更新", FULL="背包或试验台没有足够的空位";
    final ServerPlayer p;
    final TrialBench bench;
    final BenchWork w;
    final ResearchBook book;
    final Node node;
    final boolean manager;
    BenchActions(ServerPlayer player,TrialBench bench,BenchWork work,Node selected){
        this.p=player;this.bench=bench;this.w=work;this.book=work.book;node=selected;
        manager=IndustryLedger.manager(player,book.team);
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
    private String pay(String id,int wanted,int source){
        if(id.isEmpty()||wanted<=0||source<0||source>2||!book.capacity(null,node.code()))return NO;
        if(source!=0&&node.code().equals("D01"))return "首笔请从背包或左口交货";
        Item item=Research.item(id);
        int available=source==0?count(p,item):Vault.available(p,source,item,"research");
        int n=Math.min(wanted,Math.min(available,book.goods(node,id)));
        if(n<=0)return "无可提交余量，或其他入口已交齐";
        if(source==0){
            if(!take(p,item,n))return NO;
            book.credit(node,id,n);
        }else{
            var hold=Vault.reserve(p,source,item,n,"research");
            if(hold==null)return NO;
            try{
                hold.commit();
                book.credit(node,id,n);
            }catch(RuntimeException failure){hold.freeze();throw failure;}
        }
        return "已交 "+n+" 件 · "+node.code();
    }
    private String mark(){
        String id=node.witness();
        if(id.isEmpty()||book.witnessed(node))return NO;
        for(ItemStack s:p.getInventory().items){
            if(!s.is(Research.item(id)))continue;
            if(id.equals("frontier:flight_record")){
                if(Research.flight(book.server,book.team,s))return "航次已登记，原件保留";
            }else{
                book.observe(id);
                return "设备见证已登记，原物保留";
            }
        }
        return "请把有效见证物放在主背包，航次只能签给一队";
    }
    private String fixture(boolean head){
        if(w.batch()>0)return "请等本批完成或取消";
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
    private String feed(Sample s,boolean stock,int wanted,boolean fill){
        if(s==null||!w.eligible(node,s)||node.scale()&&!manager&&!w.t.getString("target").equals(node.code()))return NO;
        if(!w.equipped(s))return "请先安装夹座及所需读头";
        if(stock&&("X".equals(s.code())||wanted<=0))return NO;
        if(w.batch()>0){
            if(w.target()!=node||w.sample()!=s||stock!=w.t.getBoolean("pre"))return "请先完成或取消现有批次";
        }else{
            for(int i=0;i<2;i++)if(w.count(i)>0&&!w.stocked(i).equals(s.item(i)))return "请先取回不匹配的原料";
            if(!w.select(node,s))return NO;
            w.clearPorts();
            w.t.putBoolean("pre",stock);
            if(stock)w.t.putInt("toMake",Math.min(wanted,64));
        }
        if(!fill)return "已选工艺，左、右口接配料带";
        int sum=0;
        for(int i=0;i<2;i++){
            Item item=Research.item(s.item(i));
            int n=Math.min(w.supplyNeed(i),count(p,item));
            if(n>0&&take(p,item,n)){w.adjust(i,s.item(i),n);sum+=n;}
        }
        if(s.code().equals("X")&&w.batch()==0&&w.step())return "线头压印完成 · M0";
        return sum>0?"已填 "+sum+" 件，满足条件后自动开工":"已选工艺，请补料或等待已有样件";
    }
    private String returned(int slot){
        if(slot<0||slot>1||w.batch()>0&&!w.reading()||w.count(slot)==0)return NO;
        String key=w.stocked(slot);int n=w.count(slot);
        if(!give(new ItemStack(Research.item(key),n)))return FULL;
        w.adjust(slot,key,-n);return DONE;
    }
    private String port(String id,int limit,int index){
        if(index<0||index>1||id.isEmpty()||book.goods(node,id)<=0||limit<=0)return NO;
        if(!book.has("M1")&&(index!=0||!Set.of("D01","D02").contains(node.code())))return NO;
        if(w.count(index)>0||w.batch()>0)return "请先清空该口并完成本批";
        if(!w.select(node,null))return NO;
        w.t.putString("port"+index,id);
        w.t.putInt("limit"+index,Math.min(book.goods(node,id),limit));
        book.dirty();return DONE;
    }
    private String auto(String id,int limit){
        if(id.isEmpty()||limit<0||!book.has("A1")||!book.has("D03")||limit>0&&book.goods(node,id)<=0)return NO;
        if(w.target()!=node || w.paused())return "请先接入此单并解除暂停";
        boolean ok=Vault.authorize(p,w.pos,node.code(),Research.item(id),Math.min(limit,book.goods(node,id)));
        if(ok&&limit>0){w.t.putBoolean("auto",true);book.dirty();}
        return ok?DONE:NO;
    }
    private String enqueue(Sample s){
        if(!manager||s==null||!book.has("M1")||book.need(node,s.code())<=0)return NO;
        int total=0;var stations=book.benches();
        for(String id:stations.getAllKeys())total+=stations.getCompound(id).getList("next",Tag.TAG_STRING).size();
        if(total>=4)return "全队接续清单已满";
        var jobs=w.t.getList("next",Tag.TAG_STRING);
        var key=StringTag.valueOf(node.code()+"/"+s.code());
        if(jobs.contains(key))return "本台已有这项接续";
        jobs.add(key);w.t.put("next",jobs);book.dirty();
        if(w.target()==null&&!w.paused())w.advanceQueue();
        return "已加入接续清单";
    }
    private String pack(Sample s){
        if(s==null||w.batch()>0)return NO;
        int q=w.t.getInt("tray"+s.code());
        var pool=ResearchBook.section(book.root,"cases");
        if(q==0||pool.size()>=32)return "没有可装样件或已有 32 份在途样匣";
        var id=UUID.randomUUID();
        var data=new CompoundTag();data.putUUID("trial",id);
        data.putUUID("world",IndustryLedger.world(book.server));
        data.putInt("samples",q);
        ItemStack token=new ItemStack(Research.item(s.id()));
        token.set(DataComponents.CUSTOM_DATA,CustomData.of(data));
        if(!give(token))return FULL;
        w.t.remove("tray"+s.code());
        var receipt=new CompoundTag();receipt.putInt("n",q);receipt.putString("kind",s.code());
        pool.put(id.toString(),receipt);book.dirty();return "已封装 "+q+" 份，原队试验台可接收";
    }
    private String unpack(Sample s,boolean recover){
        if(w.batch()>0||s==null||recover&&!manager)return NO;
        var pool=book.root.getCompound("cases");
        String ticket=null;ItemStack token=ItemStack.EMPTY;
        if(recover){
            for(String key:pool.getAllKeys())if(pool.getCompound(key).getString("kind").equals(s.code())){
                ticket=key;break;
            }
        }else{
            for(ItemStack item:p.getInventory().items){
                if(!item.is(Research.item(s.id())))continue;
                var custom=item.get(DataComponents.CUSTOM_DATA);
                if(custom==null)continue;
                var data=custom.copyTag();
                if(!data.hasUUID("trial")||!data.hasUUID("world")||!IndustryLedger.world(book.server).equals(data.getUUID("world")))continue;
                String key=data.getUUID("trial").toString();
                if(pool.getCompound(key).getString("kind").equals(s.code())){ticket=key;token=item;break;}
            }
        }
        if(ticket==null)return "未找到本队有效的同类样匣";
        int q=pool.getCompound(ticket).getInt("n");
        if(q<1||w.tray()+q>64)return FULL;
        pool.remove(ticket);
        if(!recover){token.shrink(1);p.getInventory().setChanged();}
        w.t.putInt("tray"+s.code(),w.t.getInt("tray"+s.code())+q);
        book.dirty();return "旧号已注销，收回 "+q+" 份";
    }
    String execute(Command op,int row,int amount,int aux){
        String id=node.item(row);
        Sample sample=SAMPLES.get(node.sample(row));
        return switch(op){
            case MARK->mark();
            case PAY->pay(id,amount,aux);
            case PORT->port(id,amount,aux);
            case AUTO->auto(id,amount);
            case RUN,FILL,STOCK->feed(sample,op==Command.STOCK,amount,op!=Command.RUN);
            case RETURN->returned(row);
            case HEAD,CHUCK->fixture(op==Command.HEAD);
            case MODE->{
                if(w.batch()>0||aux<0||aux>2||aux==1&&!book.has("KB1")||aux==2&&!book.has("B4"))yield NO;
                w.t.putInt("mode",aux);book.dirty();yield DONE;
            }
            case PAUSE->{
                if(w.paused()&&w.target()!=null&&!book.capacity(w.t,w.target().code()))yield NO;
                w.pause(!w.paused());yield DONE;
            }
            case CANCEL->{w.cancel();yield "未消耗原料与未读样件保留，已用电不退";}
            case QUEUE->enqueue(sample);
            case CLEAR_QUEUE->{if(!manager)yield NO;w.t.remove("next");book.dirty();yield DONE;}
            case PACK->pack(sample);
            case UNPACK,RECALL->unpack(sample,op==Command.RECALL);
            case OFFSITE->BenchScheduler.toggle(p,w,!w.t.getBoolean("remote"))?DONE:NO;
            case RELEASE->bench.release(p)?"已解除绑定":"请先清空存料、样件和夹具，并停用托管";
            case DISCONNECT->{
                if(w.batch()>0||!node.delivery()||!w.select(node,null))yield NO;
                w.stopVault();w.clearPorts();
                book.dirty();yield "已接单，旧直交口与公仓委托已清除";
            }
            default->NO;
        };
    }
}
