package dev.frontier.industry;

import dev.frontier.grid.ClaimAccess;
import java.util.*;
import net.minecraft.core.*;
import net.minecraft.core.component.DataComponents;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.*;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.*;
import net.minecraft.world.item.component.CustomData;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.material.Fluids;
import net.neoforged.neoforge.capabilities.*;
import net.neoforged.neoforge.fluids.FluidStack;
import net.neoforged.neoforge.fluids.capability.*;
import net.neoforged.neoforge.fluids.capability.templates.FluidTank;
import net.neoforged.neoforge.items.*;
import static net.neoforged.neoforge.fluids.capability.IFluidHandler.FluidAction.*;

/** One bounded packet per link, pushed on a timing wheel. All world access is server-thread only. */
public final class LineEntity extends BlockEntity {
    final LineBlock kind;
    final Power power;
    private final FluidTank reservoir;
    private ItemStack packet=ItemStack.EMPTY;
    private Item filter=Items.AIR;
    private Direction incoming=Direction.NORTH;
    private int roundRobin, backOff, signal=-1, quota=1;
    private boolean dispensing;
    private long waterWait;
    private FlowTrace trace;
    FlowTrace trace(){
        if(trace==null)trace=new FlowTrace(time());
        return trace;
    }
    private void delivered(int n){if(trace!=null)trace.add(time(),n);}
    private boolean powered, updating=true, awaiting;
    private long ready, lastVisualReady, token, targetToken;
    private long frame=-1,displayedAt;
    private BlockPos destination;
    private Item lastShown=Items.AIR;
    private int lastQuantity,resumeDelay;
    private boolean parked;
    private LineEntity forward,rear;
    private int notifyFaces=-1;
    private static final Direction[] NEIGHBOURS=Direction.values();
    private CargoStream.Section cargo;
    long due=Long.MAX_VALUE;
    private final EnumMap<Direction,Port> ports=new EnumMap<>(Direction.class);

    LineEntity(BlockPos pos,BlockState state){
        super(Industry.LINE.get(),pos,state);
        kind=(LineBlock)state.getBlock();
        power=kind.pump||kind.depot?new Power(kind.pump?16000:200000,4096,this::dirty):null;
        reservoir=!kind.wet?null:new FluidTank(kind.tank?64000:kind.pump?4000:1000){
            @Override protected void onContentsChanged(){changed();}
        };
    }
    // The state is immutable. Any rotation invalidates this hint by identity.
    private Direction flowDirection;
    private BlockState flowState;
    public Direction face(){
        var state=getBlockState();
        if(state!=flowState){
            flowDirection=state.getValue(LineBlock.FACE);
            flowState=state;
        }
        return flowDirection;
    }
    private Direction right(){return face().getAxis().isHorizontal()?face().getClockWise():Direction.EAST;}
    private Direction left(){return right().getOpposite();}
    public ItemStack display(){return packet;}
    public int period(){return kind.speed;}
    public boolean visible(){
        if(packet.isEmpty()||kind.depot)return false;
        return level!=null&&(!level.isClientSide||(frame==CargoStream.picture&&time()-displayedAt<45));
    }
    Direction arrival(){return incoming;}
    int remaining(long tick){return powered||parked||kind.meter&&!dispensing?0:Math.clamp(ready-tick,0,kind.speed);}
    void picture(long index,long tick,int state,int left){
        if(level==null||!level.isClientSide)return;
        var item=Item.byId(state>>>9);
        if(item==null||item==Items.AIR)return;
        if(packet.isEmpty()||packet.getItem()!=item)packet=new ItemStack(item);
        packet.setCount(((state>>>3)&63)+1);
        incoming=Direction.from3DDataValue(state&7);
        frame=index;displayedAt=tick;ready=tick+Math.min(left,kind.speed);
    }
    private void forget(){
        if(cargo!=null)cargo.detach(this,lastShown!=Items.AIR);
        cargo=null;
        forward=rear=null;
        notifyFaces=-1;
        lastShown=Items.AIR;
    }
    private long time(){return level!=null?level.getGameTime():0L;}
    private void dirty(){if(level instanceof ServerLevel world)Transit.dirty(world,worldPosition);}
    private void changed(){dirty();if(!awaiting)Transit.wake(this,1);}
    @Override public void onLoad(){
        super.onLoad();
        if(level instanceof ServerLevel w){
            if(kind.depot&&token==0){token=w.getRandom().nextLong()|1L;dirty();}
            int delay=resumeDelay>0?resumeDelay:kind.speed;
            resumeDelay=0;
            updating=true;ready=time()+delay;
            if(kind.basic){
                BeltBlock.wakeAcrossBorder(w,worldPosition);
                if(sloped()){
                    w.invalidateCapabilities(worldPosition.above());
                    BeltBlock.wakeAcrossBorder(w,worldPosition.above());
                }
            }
            if(!packet.isEmpty()&&!kind.depot)show(w);
            Transit.wake(this,Math.min(delay,1+Math.floorMod(worldPosition.hashCode(),kind.speed)));
        }
    }
    @Override public void onChunkUnloaded(){due=Long.MAX_VALUE;ports.clear();trace=null;forget();super.onChunkUnloaded();}
    @Override public void setRemoved(){
        due=Long.MAX_VALUE;ports.clear();trace=null;forget();super.setRemoved();
        if(level instanceof ServerLevel w&&sloped())w.invalidateCapabilities(worldPosition.above());
    }
    void changedNeighbours(){updating=true;backOff=0;Transit.wake(this,1);}
    void reorient(){
        ports.clear();forward=rear=null;
        if(sloped()){incoming=face().getOpposite();lastVisualReady=Long.MIN_VALUE;}
        changedNeighbours();
    }
    private boolean sloped(){return kind.basic&&BeltSlope.rise(getBlockState())!=0;}
    private BlockPos neighbour(Direction side){
        if(!sloped())return worldPosition.relative(side);
        return (side==face()?BeltSlope.output(worldPosition,getBlockState()):BeltSlope.input(worldPosition,getBlockState())).relative(side);
    }
    private boolean completeSlope(){
        return level!=null&&!isRemoved()&&BeltSlope.loaded(level,worldPosition)
            &&BeltSlope.paired(getBlockState(),level.getBlockState(worldPosition.above()));
    }

    private boolean local(BlockPos p){
        return (((worldPosition.getX()^p.getX())|(worldPosition.getZ()^p.getZ()))>>4)==0;
    }
    // Direct handoff is intentionally limited to plain belts within a single
    // ticking chunk. Every machine, junction, container and chunk seam retains
    // its sided capability, including the live claim and double-chest checks.
    private void refreshBelt(ServerLevel world){
        BeltBlock.refresh(world,worldPosition,getBlockState());
        var out=neighbour(face());
        var in=neighbour(face().getOpposite());
        // Both ends of every slope go through the sided handlers, even in this chunk.
        forward=!sloped()&&local(out)&&world.getBlockEntity(out) instanceof LineEntity next&&next.kind.basic&&!next.sloped()?next:null;
        rear=!sloped()&&local(in)&&world.getBlockEntity(in) instanceof LineEntity prior&&prior.kind.basic&&!prior.sloped()?prior:null;
        // Bare air and other transport links have no comparator/weak-change
        // callback. Keep vanilla notifications for every other neighbour and
        // any chunk edge. Placement/removal invalidates this hint.
        notifyFaces=0;
        for(var d:NEIGHBOURS){
            var p=worldPosition.relative(d);
            if(!local(p)){notifyFaces|=1<<d.ordinal();continue;}
            var state=world.getBlockState(p);
            if(!state.isAir()&&!(state.getBlock() instanceof LineBlock))notifyFaces|=1<<d.ordinal();
        }
    }

    // A plain support has no onNeighborChange hook. Skip the two BlockPos
    // allocations only if the block beyond it also has no getWeakChanges
    // hook. Use exact classes, never a subclass, and read both states live
    // so a newly fitted receiver above or below a deck is observed at once.
    private boolean quietColumn(LevelChunk chunk,Direction d){
        int dy=d.getStepY();
        int x=worldPosition.getX()&15,z=worldPosition.getZ()&15;
        int mid=worldPosition.getY()+dy,far=mid+dy;
        if(chunk.isOutsideBuildHeight(far))return false;
        var surface=chunk.getSection(chunk.getSectionIndex(mid)).getBlockState(x,mid&15,z);
        if(surface.getBlock().getClass()!=Block.class)return false;
        var outer=chunk.getSection(chunk.getSectionIndex(far)).getBlockState(x,far&15,z);
        var type=outer.getBlock().getClass();
        return type==LineBlock.class || type==BeltBlock.class || type==Block.class ||
            outer.is(Blocks.AIR);
    }
    // Preserve direct and through-solid notifications at every chunk seam.
    private void notifyObservers(ServerLevel world){
        if((updating||notifyFaces<0)&&!sloped()){world.updateNeighbourForOutputSignal(worldPosition,kind);return;}
        var chunk=Transit.adjacent(world,worldPosition);
        for(int mask=updating||notifyFaces<0?63:notifyFaces;mask!=0;mask&=mask-1){
            Direction d=NEIGHBOURS[Integer.numberOfTrailingZeros(mask)];
            if(d.getStepY()!=0&&chunk!=null&&!world.isDebug()&&quietColumn(chunk,d))continue;
            BlockPos p=worldPosition.relative(d);
            boolean here=local(p);
            if(!here&&!BeltSlope.loaded(world,p))continue;
            BlockState state=here&&chunk!=null&&!world.isOutsideBuildHeight(p)?chunk.getBlockState(p):world.getBlockState(p);
            state.onNeighborChange(world,p,worldPosition);
            if(state.isRedstoneConductor(world,p)){
                BlockPos far=p.relative(d);
                boolean through=local(far);
                if(!through&&!BeltSlope.loaded(world,far))continue;
                BlockState other=through&&chunk!=null&&!world.isOutsideBuildHeight(far)?chunk.getBlockState(far):world.getBlockState(far);
                if(other.getWeakChanges(world,far))world.neighborChanged(other,far,kind,worldPosition,false);
            }
        }
    }

    private final class Port {
        final BlockPos pos;
        final boolean crossing;
        private boolean checkChest;
        // 58 = stopped chunk, 59 = different owners. Neither is a permanent
        // lack of storage. Poll again even if no block updates have fired.
        private int deferred;
        private BlockCapabilityCache<IItemHandler,Direction> items;
        private BlockCapabilityCache<IFluidHandler,Direction> liquid;
        Port(Direction d){
            pos=neighbour(d);ServerLevel w=(ServerLevel)level;
            crossing=(((pos.getX()^worldPosition.getX())|(pos.getZ()^worldPosition.getZ()))>>4)!=0;
            if(kind.wet)liquid=BlockCapabilityCache.create(Capabilities.FluidHandler.BLOCK,w,pos,d.getOpposite(),
                ()->!isRemoved(),LineEntity.this::changedNeighbours);
            else {
                checkChest=boundary();
                items=BlockCapabilityCache.create(Capabilities.ItemHandler.BLOCK,w,pos,d.getOpposite(),
                    ()->!isRemoved(),this::invalidated);
            }
        }
        private boolean boundary(){
            int x=pos.getX()&15,z=pos.getZ()&15;
            return x==0||x==15||z==0||z==15;
        }
        private void invalidated(){
            checkChest=boundary();
            LineEntity.this.changedNeighbours();
        }
        boolean valid(){
            return (!crossing||BeltSlope.loaded(level,pos)&&((ServerLevel)level).shouldTickBlocksAt(pos))
                    &&ClaimAccess.sameClaim((ServerLevel)level,worldPosition,pos);
        }
        IItemHandler inventory(){
            deferred=0;
            if(!valid())return null;
            if(checkChest){
                var world=(ServerLevel)level;
                var state=world.getBlockState(pos);
                var mate=ClaimAccess.remoteChestHalf(pos,state);
                if(mate!=null){
                    // NeoForge invalidates the near block when its chest type
                    // changes. Reloading the far chunk need not change that
                    // type. Never retain a combined inventory across this seam.
                    if(!world.shouldTickBlocksAt(mate)||world.getChunkSource().getChunkNow(mate.getX()>>4,mate.getZ()>>4)==null){
                        deferred=58;return null;
                    }
                    if(!ClaimAccess.sameClaim(world,pos,mate)){deferred=59;return null;}
                    var far=world.getBlockState(mate);
                    if(far.getBlock()!=state.getBlock()||!pos.equals(ClaimAccess.remoteChestHalf(mate,far))){
                        deferred=58;return null;
                    }
                    return world.getCapability(Capabilities.ItemHandler.BLOCK,pos,items.context());
                }
                checkChest=false;
            }
            return items.getCapability();
        }
        IFluidHandler fluid(){return valid()?liquid.getCapability():null;}
        boolean line(){
            if(crossing&&!BeltSlope.loaded(level,pos))return false;
            var state=level.getBlockState(pos);
            return state.getBlock() instanceof LineBlock||BeltSlope.isCap(state);
        }
        LineEntity upstream(Direction output){
            if(!valid())return null;
            var cell=level.getBlockState(pos);
            if(BeltSlope.rise(cell)!=0&&!BeltSlope.port(cell,output,true))return null;
            return level.getBlockEntity(BeltSlope.root(pos,cell)) instanceof LineEntity line?line:null;
        }
    }
    private Port port(Direction d){
        Port p=ports.get(d);if(p==null){p=new Port(d);ports.put(d,p);}return p;
    }
    private boolean canReceive(Direction side){
        if(kind.basic)return sloped()?side==face().getOpposite():side!=face();
        if(kind.meter)return filter!=Items.AIR&&!dispensing&&(side==null||side==face().getOpposite());
        if(kind.depot&&destination==null)return false; // receiving depot: only the bound shipment port may insert
        if(side==null)return true;
        if(kind.key.equals("sorter")&&side==right())return false;
        if(kind.key.equals("splitter")&&(side==right()||side==left()))return false;
        return side!=face();
    }
    private boolean canOfferTo(Direction output){
        if(kind.wet||packet.isEmpty()||powered||ready>time()||destination!=null||kind.meter&&!dispensing)return false;
        if(kind.key.equals("sorter")&&filter!=Items.AIR&&packet.is(filter))return right()==output;
        if(kind.key.equals("splitter"))return output==branch(roundRobin,false)&&(output!=incoming||output==face());
        return face()==output;
    }
    private boolean mergerTurn(Direction side){
        if(!kind.key.equals("merger")||side==null||level==null)return true;
        for(int i=0;i<3;i++){
            Direction d=branch((roundRobin+i)%3,true);
            if(d==side)return true;
            var p=port(d);
            var other=p.upstream(d.getOpposite());
            if(other!=null&&other.canOfferTo(d.getOpposite()))return false;
        }
        return true;
    }
    private int indexOf(Direction d,boolean input){return d==(input?face().getOpposite():face())?0:d==right()?1:2;}
    private Direction branch(int index,boolean input) {
        return switch(index){case 1->right();case 2->left();default->input?face().getOpposite():face();};
    }
    private void receive(ItemStack stack,Direction from){
        packet=stack;ready=time()+kind.speed;incoming=from==null?face().getOpposite():from;
        parked=false;
        if(kind.key.equals("merger"))roundRobin=(indexOf(incoming,true)+1)%3;
        backOff=0;dirty();sync();
        Transit.wake(this,kind.speed);
    }
    IItemHandler items(Direction side){return items(side,false);}
    IItemHandler items(Direction side,boolean upper){
        if(kind.wet)return null;
        if(sloped()&&side!=((BeltSlope.rise(getBlockState())>0)==upper?face():face().getOpposite()))return null;
        return new IItemHandler(){
            private boolean open(boolean output){
                if(SlopeTransaction.pending(level,worldPosition))return false;
                if(!sloped())return !upper;
                if(!completeSlope()||level.captureBlockSnapshots||level.restoringBlockSnapshots)return false;
                return upper==(output?BeltSlope.rise(getBlockState())>0:BeltSlope.rise(getBlockState())<0)
                    &&side==(output?face():face().getOpposite());
            }
            public int getSlots(){return 1;}
            public ItemStack getStackInSlot(int i){return open(false)||open(true)?packet:ItemStack.EMPTY;}
            public int getSlotLimit(int i){return kind.meter?quota:kind.batch;}
            public boolean isItemValid(int i,ItemStack s){return open(false)&&canReceive(side)&&(!kind.meter||s.is(filter));}
            public ItemStack insertItem(int i,ItemStack s,boolean sim){
                if(isRemoved()||s.isEmpty()||powered||!isItemValid(i,s))return s;
                if(kind.meter)return accumulate(s,side,sim);
                if(!packet.isEmpty()||!mergerTurn(side))return s;
                int n=Math.min(kind.batch,s.getCount());
                if(!sim)receive(s.copyWithCount(n),side);
                return s.getCount()==n?ItemStack.EMPTY:s.copyWithCount(s.getCount()-n);
            }
            public ItemStack extractItem(int i,int n,boolean sim){
                if(n<=0||isRemoved()||!open(true)||powered||packet.isEmpty()||ready>time()||(side!=null&&side!=face())||destination!=null||(kind.meter&&!dispensing))return ItemStack.EMPTY;
                if(kind.key.equals("sorter")&&filter!=Items.AIR&&packet.is(filter))return ItemStack.EMPTY;
                ItemStack result=packet.copyWithCount(Math.min(n,packet.getCount()));
                if(!sim){delivered(result.getCount());packet.shrink(result.getCount());parked=!packet.isEmpty();if(packet.isEmpty())dispensing=false;changed();}
                return result;
            }
        };
    }
    IFluidHandler fluid(Direction side){
        if(!kind.wet)return null;
        return new IFluidHandler(){
            public int getTanks(){return 1;}
            public FluidStack getFluidInTank(int i){return reservoir.getFluid();}
            public int getTankCapacity(int i){return reservoir.getCapacity();}
            public boolean isFluidValid(int i,FluidStack x){return !kind.pump&&(side==null||(kind.manifold?side==face().getOpposite():side!=face()));}
            public int fill(FluidStack x,FluidAction a){
                if(powered||isRemoved()||!isFluidValid(0,x))return 0;
                boolean empty=reservoir.isEmpty();int filled=reservoir.fill(x,a);
                if(empty&&filled>0&&a.execute())ready=time()+kind.speed;
                return filled;
            }
            private FluidStack account(FluidStack drained,FluidAction a){
                if(a.execute()&&!drained.isEmpty())delivered(drained.getAmount());
                return drained;
            }
            public FluidStack drain(FluidStack x,FluidAction a){return !isRemoved()&&!powered&&(side==null||side==face())?account(reservoir.drain(x,a),a):FluidStack.EMPTY;}
            public FluidStack drain(int n,FluidAction a){return !isRemoved()&&!powered&&(side==null||side==face())?account(reservoir.drain(n,a),a):FluidStack.EMPTY;}
        };
    }

    // A measured lot is held in escrow until complete. A narrow downstream belt
    // can drain it over several cycles, but the next lot cannot mix into that tail.
    private ItemStack accumulate(ItemStack s,Direction side,boolean simulate){
        if(!packet.isEmpty()&&!ItemStack.isSameItemSameComponents(packet,s))return s;
        int n=Math.min(s.getCount(),Math.min(quota,s.getMaxStackSize())-packet.getCount());
        if(n<=0)return s;
        if(!simulate){
            dispensing=packet.getCount()+n>=Math.min(quota,s.getMaxStackSize());
            receive(s.copyWithCount(packet.getCount()+n),side);
        }
        return n==s.getCount()?ItemStack.EMPTY:s.copyWithCount(s.getCount()-n);
    }
    // Only an endpoint may pull. Other links receive pushes, so no packet can move twice in a tick.
    private boolean fetch(Direction side,IItemHandler src){
        src=FreightInventory.forBelt(src,true);
        if(src==null)return false;
        for(int i=0;i<src.getSlots();i++){
            if(src.getStackInSlot(i).isEmpty())continue;
            if(kind.meter){
                ItemStack offer=src.extractItem(i,quota-packet.getCount(),true);
                if(offer.isEmpty()||!offer.is(filter))continue;
                int need=offer.getCount()-accumulate(offer,side,true).getCount();
                if(need<=0)continue;
                ItemStack extracted=src.extractItem(i,need,false);
                if(extracted.isEmpty())continue;
                ItemStack surplus=accumulate(extracted,side,false);
                // A third-party store can violate its own simulation contract.
                if(!surplus.isEmpty())Containers.dropItemStack(level,worldPosition.getX()+.5,worldPosition.getY()+.75,worldPosition.getZ()+.5,surplus);
                return true;
            }
            ItemStack taken=src.extractItem(i,kind.batch,false);
            if(!taken.isEmpty()){receive(taken,side);return true;}
        }
        return false;
    }
    private boolean push(Direction side){
        if(side==incoming&&kind.key.equals("splitter")&&side!=face())return false;
        var dst=FreightInventory.forBelt(port(side).inventory(),false);if(dst==null)return false;
        int before=packet.getCount();
        var result=ItemHandlerHelper.insertItemStacked(dst,packet,false);
        if(result.getCount()==before)return false;
        delivered(before-result.getCount());
        packet=result;
        if(packet.isEmpty())dispensing=false;
        if(!packet.isEmpty()){ready=time()+kind.speed;parked=true;}
        dirty();
        return true;
    }
    private boolean advance(LineEntity next){
        Direction input=face().getOpposite();
        if(next.powered||!next.packet.isEmpty()||!next.canReceive(input)
                ||!ClaimAccess.sameClaim((ServerLevel)level,worldPosition,next.worldPosition))return false;
        int moved=Math.min(packet.getCount(),next.kind.batch);
        ItemStack load;
        if(moved==packet.getCount()){
            load=packet;
            packet=ItemStack.EMPTY;
        }else{
            load=packet.split(moved);
            ready=time()+kind.speed;
            parked=true;
        }
        next.receive(load,input);
        delivered(moved);
        dirty();
        return true;
    }
    private boolean route(){
        if(forward!=null&&!forward.isRemoved()&&!forward.sloped())return advance(forward);
        if(kind.depot&&destination!=null){
            if(!ClaimAccess.sameClaim((ServerLevel)level,worldPosition,destination))return false;
            if(!BeltSlope.loaded(level,destination)||!((ServerLevel)level).shouldTickBlocksAt(destination))return false;
            if(!(level.getBlockEntity(destination) instanceof LineEntity other)||!other.kind.depot||
                other.token!=targetToken||other.destination!=null||!other.packet.isEmpty()||other.powered)return false;
            if(!power.spend(800+packet.getCount()*40))return false;
            other.receive(packet,null);delivered(packet.getCount());packet=ItemStack.EMPTY;dirty();return true;
        }
        if(kind.key.equals("splitter")){
            for(int i=0;i<3;i++){
                int index=(roundRobin+i)%3;
                if(push(branch(index,false))){roundRobin=(index+1)%3;return true;}
            }
            // A junction can also pull from a chest as soon as its slot clears.
            // Advertise exactly one real, unpowered input when all arms have
            // stalled. Cycle reservations instead of letting one blocked
            // merger suppress traffic on the other two. No recursive probes.
            for(int i=1;i<=3;i++){
                int index=(roundRobin+i)%3;
                var side=branch(index,false);
                if(side==incoming&&side!=face())continue;
                var port=port(side);
                if(port.valid()&&level.getBlockEntity(port.pos) instanceof LineEntity next&&
                        next.kind.key.equals("merger")&&!next.powered&&next.canReceive(side.getOpposite())){
                    roundRobin=index;break;
                }
            }
            return false;
        }
        if(kind.key.equals("sorter")&&filter!=Items.AIR&&packet.is(filter))return push(right());
        return push(face());
    }
    private void dry(long tick){
        if(kind.meter&&filter==Items.AIR)return;
        if(!packet.isEmpty()&&tick>=ready&&(!kind.meter||dispensing)){
            if(!route()){
                backOff=Math.min(12,backOff+2);Transit.wake(this,backOff);return;
            }
            backOff=0;
        }
        if(!packet.isEmpty()&&(!kind.meter||dispensing)){Transit.wake(this,(int)Math.max(1,ready-tick));return;}
        if(rear!=null&&!rear.isRemoved())return;
        if(kind.depot&&destination==null)return;
        boolean end=false;
        int count=kind.key.equals("merger")?3:1;
        for(int i=0;i<count;i++){
            Direction d=count==1?face().getOpposite():branch((roundRobin+i)%3,true);
            var p=port(d);
            if(p.crossing&&!p.valid()){end=true;continue;}
            if(p.line()){
                // A directly attached chest must not refill the junction before a ready
                // side belt has had its turn. Let that belt perform the actual transfer.
                var other=count>1?p.upstream(d.getOpposite()):null;
                if(other!=null&&other.canOfferTo(d.getOpposite())){
                    Transit.wake(other,1);Transit.wake(this,2);return;
                }
                continue;
            }
            IItemHandler source=p.inventory();
            if(source!=null&&fetch(d,source))return;
            if(source!=null||p.deferred!=0)end=true;
        }
        // A missing endpoint sleeps until neighbour placement or capability invalidation.
        if(end){backOff=Math.min(20,backOff+2);Transit.wake(this,backOff);}
    }
    // Split each pulse across all unblocked outputs. Rotate the remainder;
    // recalculate the share after a partial fill so a blocked arm cannot stall the line.
    private boolean distribute(){
        int mask=0,open=0;
        var sample=reservoir.drain(1000,SIMULATE);
        for(int i=0;i<3;i++){
            var dst=port(branch(i,false)).fluid();
            if(dst!=null&&dst.fill(sample,SIMULATE)>0){mask|=1<<i;open++;}
        }
        int left=sample.getAmount();
        if(open==0)return false;
        for(int i=0;i<3&&left>0;i++){
            int arm=(roundRobin+i)%3;
            if((mask&(1<<arm))==0)continue;
            var dst=port(branch(arm,false)).fluid();
            int share=(left+open-1)/open--;
            if(dst==null)continue;
            int moved=dst.fill(sample.copyWithAmount(share),EXECUTE);
            if(moved>0){reservoir.drain(moved,EXECUTE);delivered(moved);left-=moved;}
        }
        roundRobin=(roundRobin+1)%3;
        return left<sample.getAmount();
    }
    private void wet(long tick){
        if(kind.pump&&tick>=waterWait&&reservoir.getSpace()>=1000){
            if(level.getFluidState(worldPosition.below()).is(Fluids.WATER)&&level.getFluidState(worldPosition.below()).isSource()&&power.spend(240))
                reservoir.fill(new FluidStack(Fluids.WATER,1000),EXECUTE);
            waterWait=tick+20;
        }
        boolean flow=false;
        if(!reservoir.isEmpty()&&tick>=ready){
            if(kind.manifold)flow=distribute();
            IFluidHandler dst=kind.manifold?null:port(face()).fluid();
            if(dst!=null){
                var out=reservoir.drain(1000,SIMULATE);
                int amount=dst.fill(out,EXECUTE);
                if(amount>0){reservoir.drain(amount,EXECUTE);delivered(amount);flow=true;}
            }
        }
        boolean poll=kind.pump;
        if(!kind.pump&&reservoir.getSpace()>0){
            Port p=port(face().getOpposite());
            if(p.crossing&&!p.valid())poll=true;
            else if(!p.line()){
                var src=p.fluid();
                if(src!=null){
                    poll=true;
                    FluidStack test=src.drain(Math.min(1000,reservoir.getSpace()),SIMULATE);
                    int wanted=reservoir.fill(test,SIMULATE);
                    if(wanted>0){
                        var extracted=src.drain(test.copyWithAmount(wanted),EXECUTE);
                        reservoir.fill(extracted,EXECUTE);flow=true;
                    }
                }
            }
        }
        if(flow){ready=tick+kind.speed;backOff=0;}
        else backOff=Math.min(backOff+1,12);
        int delay=kind.speed+backOff;
        if(kind.pump&&tick<waterWait&&reservoir.getSpace()>=1000)delay=Math.min(delay,(int)(waterWait-tick));
        if(poll||!reservoir.isEmpty())Transit.wake(this,delay);
    }
    void pulse(ServerLevel world,long tick){
        if(updating){
            if(sloped()&&(!completeSlope()||!BeltSlope.signalAreaLoaded(world,worldPosition))){
                Transit.wake(this,20);return;
            }
            if(kind.basic)refreshBelt(world);
            if(kind instanceof PipeBlock)PipeBlock.refresh(world,worldPosition,getBlockState());
            powered=world.hasNeighborSignal(worldPosition)||sloped()&&world.hasNeighborSignal(worldPosition.above());
            updating=false;backOff=0;
        }
        if(!powered){
            awaiting=true;
            if(kind.wet)wet(tick);else dry(tick);
            awaiting=false;
        }
        sync();
    }
    int signal(){
        return kind.wet?(int)Math.ceil(15.0*reservoir.getFluidAmount()/reservoir.getCapacity()):packet.isEmpty()?0:15;
    }
    private void sync(){
        if(!(level instanceof ServerLevel w))return;
        int next=signal();
        if(next!=signal){
            signal=next;
            if(notifyFaces!=0||updating)notifyObservers(w);
        }
        if(!kind.wet&&!kind.depot)show(w);
    }
    private void show(ServerLevel w){
        Item item=packet.isEmpty()?Items.AIR:packet.getItem();
        long phase=powered||parked||kind.meter&&!dispensing?0:ready;
        if(item==lastShown&&(item==Items.AIR||lastVisualReady==phase&&lastQuantity==packet.getCount()))return;
        if(cargo==null)cargo=CargoStream.attach(w,this);
        cargo.update(lastShown!=Items.AIR,item!=Items.AIR);
        if(item!=Items.AIR)cargo.movingUntil=Math.max(cargo.movingUntil,phase);
        lastShown=item;lastVisualReady=phase;lastQuantity=packet.getCount();
    }
    private String direction(){
        return switch(face()){case NORTH->"北";case SOUTH->"南";case WEST->"西";case EAST->"东";case UP->"上";case DOWN->"下";};
    }
    public Component status(){
        var text=Component.literal("§b→ "+direction()+"  §f");
        if(sloped())text.append(Component.translatable(BeltSlope.rise(getBlockState())>0?"frontier.slope.up":"frontier.slope.down")).append(" ");
        if(kind.wet)text.append(reservoir.isEmpty()?Component.literal("空"):reservoir.getFluid().getHoverName())
            .append(" "+reservoir.getFluidAmount()+"/"+reservoir.getCapacity()+" mB");
        else if(packet.isEmpty())text.append("空闲");
        else text.append(packet.getHoverName()).append(" ×"+packet.getCount());
        if(kind.meter){
            text.append("  §6");
            if(filter==Items.AIR)text.append("拿着物品右击，设定每批数量");
            else text.append(filter.getDescription()).append(" ×"+quota+(dispensing?" 正在送出":" 等待凑齐"));
        }
        if(kind.key.equals("sorter"))text.append("  §6右侧分出 ").append(filter==Items.AIR?Component.literal("未设定"):filter.getDescription());
        String detail=kind.manifold?"  §6前、左、右平均分":"";
        if(kind.depot)detail+=destination!=null?"  §b→ "+destination.toShortString():"  §b收货站";
        if(kind.depot&&destination!=null&&level instanceof ServerLevel world){
            if(!BeltSlope.loaded(world,destination)||!world.shouldTickBlocksAt(destination))detail+=" §6收货站区块未加载";
            else if(!ClaimAccess.sameClaim(world,worldPosition,destination))detail+=" §c收货站不属于本队或被其他队伍圈地";
            else if(!(world.getBlockEntity(destination) instanceof LineEntity sink)||!sink.kind.depot||sink.token!=targetToken||sink.destination!=null)detail+=" §c收货站失效，请重新绑定";
            else if(!sink.packet.isEmpty())detail+=" §6等待收货站腾空";
        }
        if(kind.pump&&level!=null){
            var below=level.getFluidState(worldPosition.below());
            if(!below.is(Fluids.WATER)||!below.isSource())detail+=" §c抽不到水：正下方要有静止水源";
        }
        if(power!=null)detail+="  §e"+power.getEnergyStored()+" FE";
        if(powered)detail+="  §c红石停机";
        return text.append(detail);
    }
    void configure(ItemStack held,Player player,InteractionHand hand){
        if(kind.meter){
            if(!packet.isEmpty()){player.displayClientMessage(Component.literal("§e供料器里还有货。请先潜行空手右击取回，再改设定。"),true);return;}
            quota=Math.max(1,Math.min(held.getCount(),held.getMaxStackSize()));
            dispensing=false;filter=held.getItem();changed();
        }else if(kind.key.equals("sorter")){filter=held.getItem();changed();}
        else if(kind.depot){
            var tag=held.getOrDefault(DataComponents.CUSTOM_DATA,CustomData.EMPTY).copyTag();
            if(!tag.contains("targetToken")||player.isShiftKeyDown()){
                if(token==0)token=level.getRandom().nextLong()|1;
                tag.putString("dimension",level.dimension().location().toString());
                tag.putLong("receiver",worldPosition.asLong());tag.putLong("targetToken",token);
                held.set(DataComponents.CUSTOM_DATA,CustomData.of(tag));
                held.set(DataComponents.CUSTOM_NAME,Component.literal("§b卸货点 · "+worldPosition.toShortString()));
                player.displayClientMessage(Component.literal("§b已记下收货站。拿这张芯片去右击发货站。想换收货站，就潜行右击那一个。"),true);dirty();return;
            }
            BlockPos target=BlockPos.of(tag.getLong("receiver"));
            if(!level.dimension().location().toString().equals(tag.getString("dimension"))||target.equals(worldPosition)){
                player.displayClientMessage(Component.literal("§c请选同一维度的另一个中继站"),true);return;
            }
            // A remote chip records a destination only. Recheck both live owners before sending any cargo.
            if(!(level instanceof ServerLevel w)||BeltSlope.loaded(w,target)&&!ClaimAccess.sameClaim(w,worldPosition,target)){
                player.displayClientMessage(Component.literal("§e请连接本队的收货站，允许跨越本队领地边界。"),true);return;
            }
            destination=target;targetToken=tag.getLong("targetToken");changed();
        }else if(kind.tank){
            if(held.is(Items.WATER_BUCKET)&&reservoir.fill(new FluidStack(Fluids.WATER,1000),SIMULATE)==1000){
                reservoir.fill(new FluidStack(Fluids.WATER,1000),EXECUTE);
                if(!player.isCreative())player.setItemInHand(hand,new ItemStack(Items.BUCKET));
            }else if(held.is(Items.BUCKET)&&reservoir.getFluid().getFluid()==Fluids.WATER&&reservoir.getFluidAmount()>=1000){
                reservoir.drain(1000,EXECUTE);
                player.setItemInHand(hand,ItemUtils.createFilledResult(held,player,new ItemStack(Items.WATER_BUCKET)));
            }
        }
        player.displayClientMessage(status(),true);
    }
    void reset(Player player){
        if(sloped()&&!packet.isEmpty()){
            if(!SlopeRecovery.unload(player,packet))return;
            packet=ItemStack.EMPTY;
        }
        if(kind.key.equals("sorter")||kind.meter){filter=Items.AIR;quota=1;dispensing=false;}
        if(kind.depot){destination=null;targetToken=0;}
        if(!packet.isEmpty()){ItemHandlerHelper.giveItemToPlayer(player,packet.copy());packet=ItemStack.EMPTY;}
        changed();player.displayClientMessage(status(),true);
    }
    // Report endpoints and redstone locks only. A full backbone need not list
    // hundreds of identical backs of the same queue.
    int surveyCode(){
        if(powered)return 55;
        if(kind.depot&&destination!=null){
            var w=(ServerLevel)level;
            if(!BeltSlope.loaded(w,destination)||!w.shouldTickBlocksAt(destination))return 58;
            if(!ClaimAccess.sameClaim(w,worldPosition,destination))return 59;
            if(!(w.getBlockEntity(destination) instanceof LineEntity other)||!other.kind.depot||other.token!=targetToken||other.destination!=null)return 57;
            if(!packet.isEmpty()&&power.getEnergyStored()<800+packet.getCount()*40)return 50;
        }
        if(kind.pump){
            var floor=level.getFluidState(worldPosition.below());
            if(!floor.is(Fluids.WATER)||!floor.isSource())return 49;
            if(power.getEnergyStored()<240&&reservoir.getSpace()>=1000)return 50;
        }
        if(kind.meter&&filter==Items.AIR)return 51;
        if(kind.meter&&!dispensing)return 52;
        if(kind.tank)return reservoir.getSpace()==0?53:54;
        if(!kind.wet&&backOff>=6){
            // Only report the active end. A free branch should not raise a
            // stale warning about a chest on a previously used output.
            if(packet.isEmpty()||kind.meter&&!dispensing){
                var inlet=ports.get(face().getOpposite());
                if(inlet!=null&&inlet.deferred!=0)return inlet.deferred;
            }else if(!kind.depot&&!kind.key.equals("splitter")){
                var outlet=ports.get(kind.key.equals("sorter")&&filter!=Items.AIR&&packet.is(filter)?right():face());
                if(outlet!=null&&outlet.deferred!=0)return outlet.deferred;
            }
        }
        if(backOff>=6&&(kind.wet?!reservoir.isEmpty():!packet.isEmpty())){
            var outlet=face();
            if(kind.key.equals("sorter")&&filter!=Items.AIR&&packet.is(filter))outlet=right();
            var at=neighbour(outlet);
            if(!kind.depot&&(!BeltSlope.loaded(level,at)||!((ServerLevel)level).shouldTickBlocksAt(at)))return 58;
            if(!kind.depot&&!ClaimAccess.sameClaim((ServerLevel)level,worldPosition,at))return 59;
            if(kind.basic||kind.key.equals("pipe")){
                var cell=level.getBlockState(at);
                if(BeltSlope.rise(cell)!=0)return kind.basic&&BeltSlope.port(cell,outlet.getOpposite(),false)?-1:48;
                if(cell.getBlock() instanceof LineBlock next&&(next.basic||next.key.equals("pipe"))
                        &&cell.getValue(LineBlock.FACE)!=outlet.getOpposite())return -1;
            }
            return 48;
        }
        return kind.pump||kind.depot?56:-1;
    }
    int surveyAmount(){return kind.wet?reservoir.getFluidAmount():packet.getCount();}
    int storedLiquid(){return kind.tank?reservoir.getFluidAmount():0;}
    void spill(){
        if(!packet.isEmpty())Containers.dropItemStack(level,worldPosition.getX()+.5,worldPosition.getY()+.5,worldPosition.getZ()+.5,packet);
        packet=ItemStack.EMPTY;
    }
    @Override protected void saveAdditional(CompoundTag tag,HolderLookup.Provider registry){
        super.saveAdditional(tag,registry);
        if(!packet.isEmpty()){
            tag.put("packet",packet.save(registry));
            // A relative remaining trip avoids re-synchronising all occupied
            // belts on load and gives no transport credit for offline time.
            if(kind.basic)tag.putByte("Travel",(byte)Math.clamp(ready-time(),1,kind.speed));
        }
        if(power!=null)tag.putInt("energy",power.getEnergyStored());
        if(reservoir!=null)tag.put("reservoir",reservoir.writeToNBT(registry,new CompoundTag()));
        if(filter!=Items.AIR)tag.putString("filter",BuiltInRegistries.ITEM.getKey(filter).toString());
        if(kind.meter){tag.putInt("quota",quota);tag.putBoolean("dispense",dispensing);}
        tag.putInt("cursor",roundRobin);tag.putInt("from",incoming.ordinal());
        if(kind.depot){
            tag.putLong("token",token);
            if(destination!=null){tag.putLong("target",destination.asLong());tag.putLong("targetToken",targetToken);}
        }
    }
    @Override protected void loadAdditional(CompoundTag tag,HolderLookup.Provider registry){
        super.loadAdditional(tag,registry);
        packet=tag.contains("packet")?ItemStack.parseOptional(registry,tag.getCompound("packet")):ItemStack.EMPTY;
        resumeDelay=kind.basic&&!packet.isEmpty()&&tag.contains("Travel")?Math.clamp(tag.getByte("Travel"),1,kind.speed):0;
        if(power!=null)power.load(tag.getInt("energy"));
        if(reservoir!=null)reservoir.readFromNBT(registry,tag.getCompound("reservoir"));
        filter=tag.contains("filter")?BuiltInRegistries.ITEM.get(ResourceLocation.parse(tag.getString("filter"))):Items.AIR;
        if(kind.meter){
            quota=Math.clamp(tag.getInt("quota"),1,64);
            dispensing=!packet.isEmpty()&&(tag.getBoolean("dispense")||packet.getCount()>=quota);
        }
        roundRobin=Math.floorMod(tag.getInt("cursor"),3);incoming=Direction.from3DDataValue(tag.getInt("from"));
        token=tag.getLong("token");targetToken=tag.getLong("targetToken");
        destination=tag.contains("target")?BlockPos.of(tag.getLong("target")):null;
        updating=true;
    }
}
