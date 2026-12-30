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
        // Own FreightMenu.stillValid checks both industrial halves or all twelve cells.
        // Its first slot exposes exactly the selected 54-slot window.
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
        if((src!=1&&src!=2)||!IDS.containsKey(id)||!Vault.accepts(Vault.item(id).getDefaultInstance()))return "物品不在清单中";
        var stock=a.stock(src);
        if(action==LIMITS||action==CATEGORY){
            if(src==1&&stock.size.total()==0&&action==LIMITS&&n==0&&r.extra()==0){
                stock.set("keep",id,0);a.dirty();return "已解除旧保留，仅可取回原货";
            }
            if(!a.allow(src,STORE)||src==2&&!a.manager())return "无权调配";
            if(action==CATEGORY){
                if(n<0||n>stock.size.total())return "分类限额超出总量";
                stock.data.putInt("limit"+IDS.get(id),n);
            }else{
                if(n<0||n>stock.size.each()||r.extra()<0||r.extra()>n)return "请检查单项上限和保留量";
                if(stock.held(id)>0&&r.extra()>stock.count(id)-stock.held(id))return "有在途预约，请待其结清再提高保底";
                Stock.child(stock.data,"cap").putInt(id,n);
                stock.set("keep",id,r.extra());
            }
            a.dirty();return "已调整限额，原有库存不丢弃";
        }
        if(n<=0||n>1024)return "请填 1 至 1024 件";
        if(action==WITHDRAW){
            if(!a.allow(src,TAKE))return "无权取包";
            int count=withdraw(a,src,id,Math.min(n,a.available(src,id,TAKE)));
            return count==0?"无可取余量、周转额度或背包空间":"已取 "+count+" 件，其余留仓";
        }
        if(!a.allow(src,STORE))return "尚未解锁或无存入权限";
        if(a.mine().data.getInt("cool")>0)return "请稍候再存入";
        int room=Math.min(n,stock.room(id));
        if(room<=0)return "该物、分类、种数或仓容已满";
        int moved;
        if(action==DONATE){
            if(src!=2||!a.allow(1,STORE))return "只可从个人捐给本队";
            moved=Math.min(room,a.mine().spendable(id));
            if(moved>0&&!a.mine().remove(id,moved))return "储备已变动";
        }else if(action==DEPOSIT||action==BOX){
            var p=a.player();
            var inv=action==BOX?box(p):p.getInventory();
            if(inv==null||action==BOX&&state!=p.containerMenu.getStateId())return "箱页变化，请重新确认";
            int start=action==DEPOSIT&&r.extra()!=1?9:0;
            int end=action==BOX?inv.getContainerSize():36;
            moved=0;
            for(int i=start;i<end&&moved<room;i++){
                var stack=inv.getItem(i);
                if(!Vault.accepts(stack)||!stack.is(Vault.item(id)))continue;
                int take=Math.min(room-moved,stack.getCount());
                if(action==BOX&&!p.containerMenu.getSlot(i).mayPickup(p))continue;
                var actual=inv.removeItem(i,take);
                if(!actual.isEmpty())moved+=actual.getCount();
            }
            if(moved>0)inv.setChanged();
        }else return "操作无效";
        if(moved==0)return action==DONATE?"个人可捐余量为零":"没有可存的普通物品";
        if(!stock.add(id,moved))throw new IllegalStateException("Changed material reservation");
        a.mine().data.putInt("cool",5);
        a.player().containerMenu.broadcastChanges();a.dirty();
        return (action==DONATE?"已捐入公仓 ":src==1?"已存入个人储备 ":"已存入公仓 ")+moved+" 件";
    }
    private static int withdraw(Vault.Access a,int src,String key,int amount){
        if(amount<=0)return 0;
        var inv=a.player().getInventory();
        var item=Vault.item(key);
        int left=amount;
        // Only default stacks and empty main/hotbar slots. Never drop a remainder.
        Map<Integer,ItemStack> changes=new LinkedHashMap<>();
        for(int pass=0;pass<2;pass++)for(int i=0;i<36&&left>0;i++){
            var s=inv.getItem(i);
            if(pass==0?(!Vault.accepts(s)||!s.is(item)):!s.isEmpty())continue;
            int n=Math.min(left,64-s.getCount());
            if(n>0){changes.put(i,new ItemStack(item,n+s.getCount()));left-=n;}
        }
        int moved=amount-left;
        if(!a.stock(src).remove(key,moved))return 0;
        Stock.charge(a.mine().data,moved);
        if(src==2)Stock.charge(a.shared().data,moved);
        changes.forEach(inv::setItem);inv.setChanged();
        a.player().containerMenu.broadcastChanges();a.dirty();
        return moved;
    }
}
