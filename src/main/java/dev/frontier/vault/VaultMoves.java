package dev.frontier.vault;

import dev.frontier.core.IndustryLedger;
import dev.frontier.grid.ClaimAccess;
import java.util.*;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.CompoundContainer;
import net.minecraft.world.Container;
import net.minecraft.world.inventory.AbstractContainerMenu;
import net.minecraft.world.inventory.ChestMenu;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.neoforged.neoforge.event.entity.player.PlayerInteractEvent;

import static dev.frontier.vault.VaultRules.*;
import static dev.frontier.vault.VaultSync.*;

/** Handoffs are limited to the inventory or the current, still valid physical window. */
final class VaultMoves {
    private VaultMoves(){}
    private static final Map<ServerPlayer,BlockPos> lastBox=new WeakHashMap<>();
    static void touched(PlayerInteractEvent.RightClickBlock event){
        if(event.getEntity() instanceof ServerPlayer p)lastBox.put(p,event.getPos().immutable());
    }
    private static boolean permitted(ServerPlayer p,BlockPos pos){
        var w=p.serverLevel();
        return pos!=null&&w.hasChunkAt(pos)&&w.shouldTickBlocksAt(pos)&&ClaimAccess.canEdit(p,pos)
            &&!IndustryLedger.UNKNOWN_CLAIM.equals(IndustryLedger.claim(w,pos));
    }
    static boolean freight(AbstractContainerMenu menu){
        return menu!=null&&menu.slots.size()==90&&
            "frontier:freight_container".equals(String.valueOf(BuiltInRegistries.MENU.getKey(menu.getType())));
    }
    static Container box(ServerPlayer p){
        var menu=p.containerMenu;
        if(!Vault.main(p)||menu==p.inventoryMenu||!menu.getCarried().isEmpty()||!menu.stillValid(p))return null;
        // FreightMenu.stillValid checks both industrial halves or all twelve cells.
        // Its first slot exposes exactly the 54 visible slots, including the scroll offset.
        if(freight(menu))return menu.getSlot(0).container;
        if(!(menu instanceof ChestMenu chest))return null;
        var box=chest.getContainer();
        var level=p.serverLevel();
        if(box instanceof BlockEntity be){
            BlockPos pos=be.getBlockPos();
            if(!permitted(p,pos)||level.getBlockEntity(pos)!=be)return null;
            var state=be.getBlockState();
            if(!state.is(Blocks.BARREL)&&!state.is(Blocks.CHEST)&&!state.is(Blocks.TRAPPED_CHEST)
                    &&!"frontier:industrial_crate".equals(BuiltInRegistries.BLOCK.getKey(state.getBlock()).toString()))return null;
            return ClaimAccess.chestHalf(pos,state)==null?box:null;
        }
        if(!(box instanceof CompoundContainer pair))return null;
        BlockPos x=lastBox.get(p);
        if(!permitted(p,x))return null;
        var state=level.getBlockState(x);
        if(!state.is(Blocks.CHEST)&&!state.is(Blocks.TRAPPED_CHEST))return null;
        BlockPos y=ClaimAccess.chestHalf(x,state);
        if(!permitted(p,y)||!x.equals(ClaimAccess.chestHalf(y,level.getBlockState(y)))||!ClaimAccess.sameClaim(level,x,y))return null;
        return level.getBlockEntity(x) instanceof Container first&&level.getBlockEntity(y) instanceof Container second
            &&pair.contains(first)&&pair.contains(second)?pair:null;
    }
    static CompoundTag contents(Container box){
        CompoundTag keys=new CompoundTag();
        if(box!=null)for(int i=0;i<box.getContainerSize();i++){
            var stack=box.getItem(i);
            if(Vault.accepts(stack)){
                String id=Vault.key(stack.getItem());
                keys.putInt(id,keys.getInt(id)+stack.getCount());
            }
        }
        return keys;
    }
    static String apply(Vault.Access a,Request r,int state){
        int src=r.source(),n=r.n(),action=r.action();
        String id=r.item();
        if(src!=1&&src!=2)return "请选择材料仓";
        if(action==DEPOSIT_ALL){
            if(n!=0||!id.isEmpty()||r.extra()<0||r.extra()>1)return "存入选项无效";
            if(!a.allow(src,STORE))return "还没解锁，或没有存入权限";
            return depositAll(a,src,r.extra()==1);
        }
        if(!IDS.containsKey(id)||!Vault.accepts(Vault.item(id).getDefaultInstance()))return "材料仓不收这种物品";
        var stock=a.stock(src);
        if(action==LIMITS||action==CATEGORY){
            if(src==1&&stock.size.total()==0&&action==LIMITS&&n==0&&r.extra()==0){
                stock.set("keep",id,0);a.dirty();return "旧的保留数量已清除，现在只能取回原有的东西";
            }
            if(!a.allow(src,STORE)||src==2&&!a.manager())return "你没有权限调整";
            if(action==CATEGORY){
                if(n<0||n>stock.size.total())return "分类上限超过了总容量";
                String key="limit"+IDS.get(id);
                if(n==Integer.MAX_VALUE)stock.data.remove(key);else stock.data.putInt(key,n);
            }else{
                if(n<0||n>stock.size.each()||r.extra()<0||r.extra()>n)return "单项上限或保留件数填得不对";
                if(stock.held(id)>0&&r.extra()>stock.count(id)-stock.held(id))return "有些材料正被占用（施工或代交中），结束后再提高保留数量";
                if(n==Integer.MAX_VALUE)stock.data.getCompound("cap").remove(id);
                else Stock.child(stock.data,"cap").putInt(id,n);
                stock.set("keep",id,r.extra());
            }
            a.dirty();return "限量已改，原有库存不会丢";
        }
        if(n<=0)return "请填写大于零的件数";
        if(action==WITHDRAW){
            if(!a.allow(src,TAKE))return "你没有取出权限";
            int count=withdraw(a,src,id,Math.min(n,a.available(src,id,TAKE)));
            if(count>0)return "已取出 "+count+" 件";
            return "没有可取库存或背包空间不足";
        }
        if(!a.allow(src,STORE))return "还没解锁，或没有存入权限";
        int room=Math.min(n,stock.room(id));
        if(room<=0)return "无法再存入，请检查该物品和分类的配额";
        int moved;
        if(action==DONATE){
            if(src!=2||!a.allow(1,STORE))return "只能从我的储备捐给本队公仓";
            moved=Math.min(room,a.mine().spendable(id));
            if(moved>0&&!a.mine().remove(id,moved))return "库存有变化，请重试";
        }else if(action==DEPOSIT||action==BOX){
            if(action==DEPOSIT&&(r.extra()<0||r.extra()>1))return "存入选项无效";
            var p=a.player();
            var inv=action==BOX?box(p):p.getInventory();
            if(inv==null||action==BOX&&state!=p.containerMenu.getStateId())return "箱子内容变了，请重新确认";
            int start=action==DEPOSIT&&r.extra()!=1?9:0;
            // Even a request for the entire warehouse visits each physical slot just once.
            // Only the current chest window or the player's 36 storage slots are eligible.
            int end=action==BOX?Math.min(54,inv.getContainerSize()):36;
            var item=Vault.item(id);
            room=Math.min(room,(end-start)*item.getDefaultInstance().getMaxStackSize());
            moved=0;
            for(int i=start;i<end&&moved<room;i++){
                var stack=inv.getItem(i);
                if(!stack.is(item)||!Vault.accepts(stack)||stack.getCount()>stack.getMaxStackSize())continue;
                int take=Math.min(room-moved,stack.getCount());
                if(action==BOX&&!p.containerMenu.getSlot(i).mayPickup(p))continue;
                var actual=inv.removeItem(i,take);
                if(!actual.isEmpty())moved+=actual.getCount();
            }
            if(moved>0)inv.setChanged();
        }else return "操作无效";
        if(moved==0)return action==DONATE?"我的储备里没有能捐的材料":"没有能存的普通物品";
        if(!stock.add(id,moved))throw new IllegalStateException("Changed material reservation");
        a.player().containerMenu.broadcastChanges();a.dirty();
        return (action==DONATE?"已捐入公仓 ":src==1?"已存入我的储备 ":"已存入公仓 ")+moved+" 件";
    }
    /** The client chooses a destination, never a list of stacks or quantities. Recheck
     * room after every slot because several items may share one explicit category cap. */
    private static String depositAll(Vault.Access a,int src,boolean hotbar){
        var inv=a.player().getInventory();
        var stock=a.stock(src);
        int moved=0;
        for(int i=hotbar?0:9;i<36;i++){
            var stack=inv.getItem(i);
            if(!Vault.accepts(stack)||stack.getCount()>stack.getMaxStackSize())continue;
            String id=Vault.key(stack.getItem());
            int n=Math.min(stack.getCount(),stock.room(id));
            if(n<=0||!stock.add(id,n))continue;
            stack.shrink(n);
            moved+=n;
        }
        if(moved==0)return "背包里没有可存入的材料，或已达到配额";
        inv.setChanged();
        a.player().containerMenu.broadcastChanges();a.dirty();
        return (src==1?"已存入我的储备 ":"已存入公仓 ")+moved+" 件";
    }
    private static int withdraw(Vault.Access a,int src,String key,int amount){
        if(amount<=0)return 0;
        var inv=a.player().getInventory();
        var item=Vault.item(key);
        int capacity=Math.min(inv.getMaxStackSize(),item.getDefaultInstance().getMaxStackSize());
        amount=Math.min(amount,36*capacity);
        int left=amount;
        // Only default stacks and empty main/hotbar slots. Never drop a remainder.
        Map<Integer,ItemStack> changes=new LinkedHashMap<>();
        for(int pass=0;pass<2;pass++)for(int i=0;i<36&&left>0;i++){
            var s=inv.getItem(i);
            if(pass==0?(!Vault.accepts(s)||!s.is(item)):!s.isEmpty())continue;
            int n=Math.min(left,capacity-s.getCount());
            if(n>0){changes.put(i,new ItemStack(item,n+s.getCount()));left-=n;}
        }
        int moved=amount-left;
        if(moved<=0||!a.stock(src).remove(key,moved))return 0;
        changes.forEach(inv::setItem);inv.setChanged();
        a.player().containerMenu.broadcastChanges();a.dirty();
        return moved;
    }
}
