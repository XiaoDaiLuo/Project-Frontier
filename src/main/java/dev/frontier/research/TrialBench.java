package dev.frontier.research;

import dev.frontier.core.IndustryLedger;
import dev.frontier.grid.ClaimAccess;
import dev.frontier.grid.Wiring;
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
        UUID claim=IndustryLedger.claim(l,pos);
        if(claim!=null&&!IndustryLedger.same(b.team,claim))return false;
        return t.getBoolean("wild")==(claim==null)||stamp(l,pos,b,t);
    }
    static boolean stamp(ServerLevel l,BlockPos p,ResearchBook b,CompoundTag t){
        UUID claim=IndustryLedger.claim(l,p);
        if(claim!=null&&!IndustryLedger.same(b.team,claim))return false;
        long revision=claim==null?0:IndustryLedger.claimEpoch(l,p);
        if(claim!=null && revision<=0)return false;
        t.putBoolean("wild",claim==null);
        t.putLong("claim",revision);
        t.putLong("epoch",IndustryLedger.epoch(b.server,b.team));
        b.dirty();return true;
    }
    private BenchWork lookup(){
        if(team==null||seal==null||!(level instanceof ServerLevel l)||!here(l))return null;
        // An M4 site follows the remote register, never a new claimant.
        // Losing the land freezes its row in place until the owner reclaims it.
        var sites=BenchScheduler.index(l);
        if(sites.contains(address())){
            if(!sites.hasUUID(address()))return null;
            UUID owner=sites.getUUID(address());
            if(!IndustryLedger.owns(l,worldPosition,owner)||!RemoteWorks.ownsExternal(l,owner,worldPosition,seal))return null;
            var book=new ResearchBook(l.getServer(),owner);
            var row=book.benches().getCompound(address());
            if(!sealed(row)||!row.getBoolean("remote"))return null;
            if(!IndustryLedger.same(team,owner)){team=owner;setChanged();}
            return new BenchWork(book,worldPosition,row);
        }
        UUID land=IndustryLedger.deviceOwner(l,worldPosition);
        if(IndustryLedger.UNKNOWN_CLAIM.equals(land))return null;
        UUID destination=team;
        if(land!=null&&!IndustryLedger.same(team,land)){
            // A pre-1.2.6 bench may have no builder tag. Never move a sealed wilderness row to a claimant.
            var old=new ResearchBook(l.getServer(),team).benches().getCompound(address());
            if(sealed(old)&&old.getBoolean("remote"))return null;
            boolean original=IndustryLedger.same(IndustryLedger.placer(this),land);
            if(!original&&(IndustryLedger.personal(this)||sealed(old)&&old.getBoolean("wild")))return null;
            destination=land;
        }
        var b=new ResearchBook(l.getServer(),destination);
        var tag=b.benches().getCompound(address());
        if(!sealed(tag)){
            if(!IndustryLedger.fetch(b.server,b.team,"research","benches",address(),"seal",seal,(previous,row)->{
                if(row.getBoolean("remote"))return false;
                if(!IndustryLedger.same(previous,b.team))
                    new BenchWork(new ResearchBook(b.server,previous),worldPosition,row).detach();
                return true;
            }))return null;
            tag=b.benches().getCompound(address());
        }
        if(!team.equals(destination)){team=destination;setChanged();}
        UUID builder=IndustryLedger.placer(this);
        if(builder!=null&&!tag.hasUUID("builder")){
            tag.putUUID("builder",builder);
            tag.putBoolean("fieldBuilt",IndustryLedger.personal(this));
            b.dirty();
        }
        return new BenchWork(b,worldPosition,tag);
    }
    private boolean sealed(CompoundTag tag){
        return tag.hasUUID("seal")&&seal.equals(tag.getUUID("seal"));
    }
    void managedBy(UUID holder){team=holder;setChanged();}
    BenchWork live(){
        var w=lookup();
        if(w==null||w.t.getBoolean("remote"))return null;
        var l=(ServerLevel)level;
        if(!valid(l,worldPosition,w.book,w.t))return null;
        return IndustryLedger.online(l.getServer(),team)?w:null;
    }
    boolean near(ServerPlayer p){
        return level==p.level()&&here(p.serverLevel())&&p.isAlive()&&p.canInteractWithBlock(worldPosition,2.0)
                &&ClaimAccess.canEdit(p,worldPosition);
    }
    BenchWork access(ServerPlayer p){
        if(!near(p))return null;
        var w=lookup();
        return w!=null&&IndustryLedger.member(p,team)&&valid(p.serverLevel(),worldPosition,w.book,w.t)?w:null;
    }
    void open(ServerPlayer p){
        if(!near(p)){p.displayClientMessage(Component.literal("请在主世界、靠近试验台时使用"),true);return;}
        var l=p.serverLevel();UUID current=IndustryLedger.team(p);
        if(current==null)return;
        if(BenchScheduler.index(l).contains(address())&&lookup()==null){
            p.displayClientMessage(Component.literal("托管已冻结，请由原队伍恢复领地"),true);return;
        }
        // No account holds this bench any more, so there is nothing left to hand back twice.
        if(team!=null&&lookup()==null&&IndustryLedger.manager(p,team)){team=null;seal=null;}
        if(team==null){
            var book=new ResearchBook(l.getServer(),current);
            var list=book.benches();
            boolean exists=list.contains(address());
            if(!IndustryLedger.manager(p,current)||!exists&&book.atLimit()){
                p.displayClientMessage(Component.literal("第一次使用要由队伍管理员右击登记，每队最多 8 台。"),true);return;
            }
            var state=list.getCompound(address());
            if(exists&&state.getBoolean("remote"))return;
            if(!stamp(l,worldPosition,book,state))return;
            IndustryLedger.stamp(this,p);
            team=IndustryLedger.personal(this)?IndustryLedger.placer(this):current;seal=UUID.randomUUID();
            state.putUUID("seal",seal);state.putInt("face",getBlockState().getValue(TrialBlock.FACE).get3DDataValue());
            list.put(address(),state);setChanged();book.dirty();
        }
        if(access(p)==null){
            p.displayClientMessage(Component.literal("这台试验台属于别的队伍，你不能用。"),true);return;
        }
        ResearchMenu.show(p,this,null);
    }
    boolean removable(ServerPlayer p){return team==null&&near(p);}
    boolean release(ServerPlayer p){
        var w=access(p);
        if(w==null||!w.blank()||!IndustryLedger.manager(p,team))return false;
        w.stopVault();w.book.keepSamples(w.t);w.book.benches().remove(address());w.book.dirty();team=null;seal=null;setChanged();
        return true;
    }
    void tick(ServerLevel l){if(team!=null&&l.dimension()==Level.OVERWORLD)BenchScheduler.schedule(l,this);}
    void light(boolean on){
        if(!isRemoved()&&level instanceof ServerLevel l&&here(l)&&getBlockState().getValue(TrialBlock.LIT)!=on)
            l.setBlock(worldPosition,getBlockState().setValue(TrialBlock.LIT,on),Block.UPDATE_CLIENTS);
    }
    private BenchWork port(Direction side,boolean power){
        if(side==null)return null;
        var w=live();if(w==null)return null;
        var l=(ServerLevel)level;BlockPos neighbor=worldPosition.relative(side);
        if(power&&Wiring.liveTap(l,worldPosition,neighbor))return w;
        return l.hasChunkAt(neighbor)&&l.shouldTickBlocksAt(neighbor)
                &&ClaimAccess.sameClaim(l,worldPosition,neighbor)?w:null;
    }
    IItemHandler items(Direction side){
        if(side==null||side.getAxis()!=getBlockState().getValue(TrialBlock.FACE).getClockWise().getAxis())return null;
        return new IItemHandler(){
            public int getSlots(){return 1;}
            public int getSlotLimit(int i){return i==0?64:0;}
            public ItemStack getStackInSlot(int i){
                var w=port(side,false);if(w==null||i!=0)return ItemStack.EMPTY;
                int j=w.side(side);
                return j<0||w.count(j)==0?ItemStack.EMPTY:new ItemStack(Research.item(w.stocked(j)),w.count(j));
            }
            public ItemStack insertItem(int i,ItemStack s,boolean sim){
                if(i!=0||!Research.plain(s))return s;
                var w=port(side,false);if(w==null)return s;
                int n=w.insert(w.side(side),Research.key(s),s.getCount(),sim);
                return n==0?s:s.copyWithCount(s.getCount()-n);
            }
            public ItemStack extractItem(int i,int n,boolean sim){return ItemStack.EMPTY;}
            public boolean isItemValid(int i,ItemStack s){return !s.isEmpty()&&insertItem(i,s,true).getCount()<s.getCount();}
        };
    }
    IEnergyStorage energy(Direction side){
        return side!=null&&side==getBlockState().getValue(TrialBlock.FACE).getOpposite()?new PortPower(()->port(side,true)):null;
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
