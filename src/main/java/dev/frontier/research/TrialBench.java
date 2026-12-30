package dev.frontier.research;

import dev.frontier.core.IndustryLedger;
import dev.frontier.grid.ClaimAccess;
import dev.frontier.remote.RemoteWorks;
import net.minecraft.core.*;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.*;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import net.neoforged.neoforge.energy.IEnergyStorage;
import net.neoforged.neoforge.items.IItemHandler;
import java.util.*;
import java.util.function.Supplier;

/** The physical shell stores a locator only. All inventory, work and FE live in the main account. */
public final class TrialBench extends BlockEntity {
    private UUID team,seal;
    TrialBench(BlockPos p,BlockState s){super(Research.TYPE.get(),p,s);}
    private String address(){return Long.toString(worldPosition.asLong());}
    private boolean here(ServerLevel l){
        return !isRemoved() && l.dimension()==Level.OVERWORLD && l.getServer().isSameThread() &&
                l.hasChunkAt(worldPosition) && l.shouldTickBlocksAt(worldPosition) && l.getBlockEntity(worldPosition)==this;
    }
    static boolean valid(ServerLevel l,BlockPos pos,ResearchBook b,CompoundTag t){
        if(t.getLong("epoch")!=IndustryLedger.epoch(b.server,b.team))return false;
        UUID claim=IndustryLedger.claim(l,pos);
        if(claim==null)return t.getBoolean("wild");
        return b.team.equals(claim)&&!t.getBoolean("wild")&&t.getLong("claim")>0&&t.getLong("claim")==IndustryLedger.claimEpoch(l,pos);
    }
    static boolean stamp(ServerLevel l,BlockPos p,ResearchBook b,CompoundTag t){
        UUID claim=IndustryLedger.claim(l,p);
        if(claim!=null&&!b.team.equals(claim))return false;
        long revision=claim==null?0:IndustryLedger.claimEpoch(l,p);
        if(claim!=null && revision<=0)return false;
        t.putBoolean("wild",claim==null);
        t.putLong("claim",revision);
        t.putLong("epoch",IndustryLedger.epoch(b.server,b.team));
        b.dirty();return true;
    }
    private BenchWork lookup(){
        if(team==null||seal==null||!(level instanceof ServerLevel l)||!here(l))return null;
        var b=new ResearchBook(l.getServer(),team);
        var tag=b.benches().getCompound(address());
        if(!tag.hasUUID("seal")||!seal.equals(tag.getUUID("seal"))||tag.getLong("epoch")!=IndustryLedger.epoch(b.server,team))return null;
        return new BenchWork(b,worldPosition,tag);
    }
    BenchWork live(){
        var w=lookup();
        if(w==null||w.t.getBoolean("remote"))return null;
        var l=(ServerLevel)level;
        if(!valid(l,worldPosition,w.book,w.t))return null;
        if(w.t.getBoolean("wild")){
            for(var p:l.players())
                if(p.isAlive()&&worldPosition.closerToCenterThan(p.position(),8.001)&&IndustryLedger.member(p,team)
                        &&ClaimAccess.canEdit(p,worldPosition))return w;
            return null;
        }
        return IndustryLedger.online(l.getServer(),team)?w:null;
    }
    boolean near(ServerPlayer p){
        return level==p.level()&&here(p.serverLevel())&&p.isAlive()&&p.canInteractWithBlock(worldPosition,2.0)
                &&ClaimAccess.canEdit(p,worldPosition);
    }
    BenchWork access(ServerPlayer p){
        if(!near(p)||!IndustryLedger.member(p,team))return null;
        var w=lookup();
        return w!=null&&valid(p.serverLevel(),worldPosition,w.book,w.t)?w:null;
    }
    void open(ServerPlayer p){
        if(!near(p)){p.displayClientMessage(Component.literal("请在主世界的可操作位置使用试验台"),true);return;}
        var l=p.serverLevel();UUID current=IndustryLedger.team(p);
        if(current==null)return;
        if(team==null){
            var book=new ResearchBook(l.getServer(),current);
            var list=book.benches();
            boolean exists=list.contains(address());
            if(!IndustryLedger.manager(p,current)||!exists&&list.size()>=8){
                p.displayClientMessage(Component.literal("需队伍管理员登记，每队最多 8 台。"),true);return;
            }
            var state=list.getCompound(address());
            if(exists&&(state.getBoolean("remote")||state.getLong("epoch")!=IndustryLedger.epoch(book.server,current)))return;
            if(!stamp(l,worldPosition,book,state))return;
            team=current;seal=UUID.randomUUID();
            state.putUUID("seal",seal);state.putInt("face",getBlockState().getValue(TrialBlock.FACE).get3DDataValue());
            list.put(address(),state);setChanged();book.dirty();
        }
        if(access(p)==null){
            if(IndustryLedger.manager(p,team)&&p.isShiftKeyDown()&&p.getMainHandItem().isEmpty()){
                var w=lookup();
                if(w!=null&&w.t.getBoolean("remote")&&(!current.equals(IndustryLedger.claim(l,worldPosition))||
                        !RemoteWorks.managed(l,worldPosition)||!RemoteWorks.setManaged(p,worldPosition,true)))return;
                if(w!=null&&stamp(l,worldPosition,w.book,w.t)){
                    w.pause(true);p.displayClientMessage(Component.literal("已重新授权，核对存料后再继续"),true);return;
                }
            }
            p.displayClientMessage(Component.literal("未获原队授权。领地改变后，原队管理员可潜行空手重新登记。"),true);return;
        }
        ResearchMenu.show(p,this,null);
    }
    boolean removable(ServerPlayer p){return team==null&&near(p);}
    boolean release(ServerPlayer p){
        var w=access(p);
        if(w==null||!w.blank()||!IndustryLedger.manager(p,team))return false;
        w.stopVault();w.book.benches().remove(address());w.book.dirty();team=null;seal=null;setChanged();
        return true;
    }
    void tick(ServerLevel l){if(team!=null&&l.dimension()==Level.OVERWORLD)BenchScheduler.schedule(l,this);}
    void light(boolean on){
        if(!isRemoved()&&level instanceof ServerLevel l&&here(l)&&getBlockState().getValue(TrialBlock.LIT)!=on)
            l.setBlock(worldPosition,getBlockState().setValue(TrialBlock.LIT,on),Block.UPDATE_CLIENTS);
    }
    private BenchWork port(Direction side){
        if(side==null)return null;
        var w=live();if(w==null)return null;
        var l=(ServerLevel)level;BlockPos neighbor=worldPosition.relative(side);
        if(!l.hasChunkAt(neighbor)||!l.shouldTickBlocksAt(neighbor))return null;
        UUID claim=IndustryLedger.claim(l,neighbor);
        if(w.t.getBoolean("wild")?claim!=null:!team.equals(claim))return null;
        return w;
    }
    IItemHandler items(Direction side){
        if(side==null||side.getAxis()!=getBlockState().getValue(TrialBlock.FACE).getClockWise().getAxis())return null;
        return new IItemHandler(){
            public int getSlots(){return 1;}
            public int getSlotLimit(int i){return i==0?64:0;}
            public ItemStack getStackInSlot(int i){
                var w=port(side);if(w==null||i!=0)return ItemStack.EMPTY;
                int j=w.side(side);
                return j<0||w.count(j)==0?ItemStack.EMPTY:new ItemStack(Research.item(w.stocked(j)),w.count(j));
            }
            public ItemStack insertItem(int i,ItemStack s,boolean sim){
                if(i!=0||!Research.plain(s))return s;
                var w=port(side);if(w==null)return s;
                int n=w.insert(w.side(side),Research.key(s),s.getCount(),sim);
                return n==0?s:s.copyWithCount(s.getCount()-n);
            }
            public ItemStack extractItem(int i,int n,boolean sim){return ItemStack.EMPTY;}
            public boolean isItemValid(int i,ItemStack s){return !s.isEmpty()&&insertItem(i,s,true).getCount()<s.getCount();}
        };
    }
    IEnergyStorage energy(Direction side){
        return side!=null&&side==getBlockState().getValue(TrialBlock.FACE).getOpposite()?new PortPower(()->port(side)):null;
    }
    record PortPower(Supplier<BenchWork> view) implements IEnergyStorage {
        public int receiveEnergy(int n,boolean sim){var w=view.get();return w==null?0:w.receive(n,sim);}
        public int extractEnergy(int n,boolean sim){return 0;}
        public int getEnergyStored(){var w=view.get();return w==null?0:w.t.getInt("fe");}
        public int getMaxEnergyStored(){return 16384;}
        public boolean canExtract(){return false;}
        public boolean canReceive(){return true;}
    }
    @Override protected void saveAdditional(CompoundTag tag,HolderLookup.Provider lookup){
        super.saveAdditional(tag,lookup);
        if(team!=null&&seal!=null){tag.putUUID("team",team);tag.putUUID("seal",seal);}
    }
    @Override protected void loadAdditional(CompoundTag tag,HolderLookup.Provider lookup){
        super.loadAdditional(tag,lookup);
        team=tag.hasUUID("team")?tag.getUUID("team"):null;
        seal=tag.hasUUID("seal")?tag.getUUID("seal"):null;
    }
}
