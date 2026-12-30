package dev.frontier.industry;

import dev.frontier.grid.ClaimAccess;
import java.util.*;
import net.minecraft.core.*;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.*;
import net.minecraft.world.entity.player.*;
import net.minecraft.world.inventory.AbstractContainerMenu;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.*;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import net.neoforged.neoforge.items.IItemHandler;
import net.neoforged.neoforge.items.wrapper.InvWrapper;
import org.jetbrains.annotations.Nullable;
import static dev.frontier.industry.FreightContainer.*;

/** Only cell zero owns data. Every visible surface exposes the same slot order. */
final class FreightInventory extends BlockEntity implements MenuProvider {
    static final int PAGE=54,SIZE=12*PAGE;
    // Vanilla stores Slot in one unsigned byte. Keep the original 216-slot Items
    // list intact and number each additional section locally, always below 256.
    private static final int SECTION=216;
    final SimpleContainer stock=new SimpleContainer(SIZE);
    private final InvWrapper items=new InvWrapper(stock);
    private final BlockPos[] corners;
    private int used=-1,lastSignal;
    private boolean retired,verified;
    private Object epoch=new Object();

    FreightInventory(BlockPos pos,BlockState state){
        super(Industry.CARGO.get(),pos,state);
        // The two-by-three base can intersect at most four chunks.
        var chunks=new LinkedHashMap<Long,BlockPos>();
        for(int i:new int[]{0,1,4,5}){
            var p=at(pos,state,i);
            chunks.put(ChunkPos.asLong(p),p);
        }
        corners=chunks.values().toArray(BlockPos[]::new);
        stock.addListener(ignored->changed());
    }
    @Override protected void saveAdditional(CompoundTag tag,HolderLookup.Provider registry){
        super.saveAdditional(tag,registry);
        for(int start=0;start<SIZE;start+=SECTION){
            var section=NonNullList.<ItemStack>create();
            section.addAll(stock.getItems().subList(start,start+SECTION));
            if(start==0)ContainerHelper.saveAllItems(tag,section,registry);
            else{
                var extra=ContainerHelper.saveAllItems(new CompoundTag(),section,false,registry);
                if(!extra.isEmpty())tag.put("Bay"+start,extra);
            }
        }
    }
    @Override protected void loadAdditional(CompoundTag tag,HolderLookup.Provider registry){
        super.loadAdditional(tag,registry);
        stock.getItems().clear();
        for(int start=0;start<SIZE;start+=SECTION){
            if(start!=0&&!tag.contains("Bay"+start))continue;
            var section=NonNullList.withSize(SECTION,ItemStack.EMPTY);
            ContainerHelper.loadAllItems(start==0?tag:tag.getCompound("Bay"+start),section,registry);
            Collections.copy(stock.getItems().subList(start,start+SECTION),section);
        }
        used=-1;
        lastSignal=signal();
    }
    int used(){
        if(used<0){
            used=0;
            for(var stack:stock.getItems())if(!stack.isEmpty())used++;
        }
        return used;
    }
    int signal(){return AbstractContainerMenu.getRedstoneSignalFromContainer(stock);}
    private void changed(){
        used=-1;
        if(!(level instanceof ServerLevel server)||retired||isRemoved())return;
        server.blockEntityChanged(worldPosition);
        int now=signal();
        if(now==lastSignal)return;
        lastSignal=now;
        for(int i=0;i<12;i++){
            var p=at(worldPosition,getBlockState(),i);
            if(server.hasChunksAt(p.offset(-2,0,-2),p.offset(2,0,2)))
                server.updateNeighbourForOutputSignal(p,getBlockState().getBlock());
        }
    }
    private void invalidate(){
        epoch=new Object();
        verified=false;
        if(level instanceof ServerLevel world)
            for(int i=0;i<12;i++)world.invalidateCapabilities(at(worldPosition,getBlockState(),i));
    }
    @Override public void onLoad(){super.onLoad();invalidate();}
    @Override public void onChunkUnloaded(){invalidate();super.onChunkUnloaded();}
    @Override public void setRemoved(){invalidate();super.setRemoved();}
    void spill(BlockPos pos){
        if(retired)return;
        retired=true;
        invalidate();
        Containers.dropContents(level,pos,stock);
        stock.clearContent();
    }

    // Check ownership and loaded chunks even for cached handlers. No force-load or shared tickers.
    boolean ready(ServerLevel world){
        if(retired||isRemoved()||level!=world||!world.getServer().isSameThread())return false;
        for(var p:corners){
            if(!world.hasChunkAt(p)||!world.shouldTickBlocksAt(p)||!ClaimAccess.sameClaim(world,worldPosition,p)){
                verified=false;
                return false;
            }
        }
        if(!verified)verified=assembled(world,worldPosition,getBlockState());
        return verified;
    }
    boolean usable(Player player){
        if(!(level instanceof ServerLevel world)||player.level()!=world||!ready(world)
            ||!permits(player,worldPosition,getBlockState()))return false;
        for(int i=0;i<12;i++)if(player.canInteractWithBlock(at(worldPosition,getBlockState(),i),1))return true;
        return false;
    }
    @Override public Component getDisplayName(){return getBlockState().getBlock().getName();}
    @Override public AbstractContainerMenu createMenu(int id,Inventory inventory,Player player){
        return new FreightMenu(id,inventory,stock,this::usable,this::used);
    }
    @Nullable static IItemHandler port(Level level,BlockPos pos,BlockState state,@Nullable BlockEntity block,@Nullable Direction side){
        if(!(level instanceof ServerLevel world))return null;
        var base=origin(pos,state);
        if(!world.hasChunkAt(base)||!(world.getBlockEntity(base) instanceof FreightInventory owner)
                ||!matches(owner.getBlockState(),state,0))return null;
        return new Port(owner,owner.epoch,side==null?pos.immutable():pos.relative(side));
    }
    // Only for a single synchronous belt operation. A cached capability still
    // checks access on every call, including immediately after a claim change.
    @Nullable static IItemHandler forBelt(@Nullable IItemHandler handler,boolean pulling){
        if(!(handler instanceof Port port))return handler;
        if(!port.open()||pulling&&port.owner.used()==0)return null;
        return port.owner.items;
    }
    private record Port(FreightInventory owner,Object epoch,BlockPos neighbor) implements IItemHandler {
        private boolean open(){
            return owner.epoch==epoch&&owner.getLevel() instanceof ServerLevel w&&owner.ready(w)
                &&w.hasChunkAt(neighbor)&&w.shouldTickBlocksAt(neighbor)&&ClaimAccess.sameClaim(w,owner.worldPosition,neighbor);
        }
        @Override public int getSlots(){return SIZE;}
        @Override public ItemStack getStackInSlot(int i){return open()?owner.stock.getItem(i):ItemStack.EMPTY;}
        @Override public int getSlotLimit(int i){return open()?owner.items.getSlotLimit(i):0;}
        @Override public boolean isItemValid(int i,ItemStack s){return open()&&owner.items.isItemValid(i,s);}
        @Override public ItemStack insertItem(int i,ItemStack s,boolean sim){return open()?owner.items.insertItem(i,s,sim):s;}
        @Override public ItemStack extractItem(int i,int n,boolean sim){return open()?owner.items.extractItem(i,n,sim):ItemStack.EMPTY;}
    }
}
