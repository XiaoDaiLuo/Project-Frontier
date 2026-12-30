package dev.frontier.industry;

import net.minecraft.core.BlockPos;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.world.entity.player.*;
import net.minecraft.world.inventory.*;
import net.minecraft.world.item.ItemStack;
import net.neoforged.neoforge.items.SlotItemHandler;
import net.neoforged.neoforge.items.ItemStackHandler;

public final class PanelMenu extends AbstractContainerMenu {
    public final String key;
    public final ContainerData data;
    private final BlockPos pos;
    private final PlantEntity owner;
    final DataSlot response=DataSlot.standalone();
    private int expires;
    private class PlantSlot extends SlotItemHandler{
        PlantSlot(ItemStackHandler inventory,int i,int x,int y){super(inventory,i,x,y);}
        @Override public void setChanged(){
            super.setChanged();
            // Vanilla shift-click may mutate the existing stack in-place.
            if(owner!=null)owner.inputChanged();
        }
    }
    public static PanelMenu client(int id,Inventory inv,RegistryFriendlyByteBuf buf){
        var pos=buf.readBlockPos();
        String key=buf.readUtf(32);
        if(!Catalog.DATA.machines.containsKey(key))throw new IllegalArgumentException("Unknown station");
        return new PanelMenu(id,inv,null,pos,key);
    }
    PanelMenu(int id,Inventory inv,PlantEntity be){
        this(id,inv,be,be.getBlockPos(),be.key);
    }
    private PanelMenu(int id,Inventory inv,PlantEntity be,BlockPos pos,String key){
        super(Industry.PANEL.get(),id);
        owner=be;this.pos=pos;this.key=key;
        boolean client=be==null;
        data=client?new SimpleContainerData(PlantEntity.DATA_SIZE):be.data;
        ItemStackHandler slots=client?new ItemStackHandler(9){
            @Override public int getSlotLimit(int i){return i==8?1:64;}
            @Override public boolean isItemValid(int i,ItemStack s){
                if(i==8)return PlantEntity.isModule(s);
                if(i>5)return false;
                var jobs=Catalog.list(key);
                int lock=data.get(0);
                if(lock>=0&&lock<jobs.size())return jobs.get(lock).accepts(s);
                for(var job:jobs)if(job.accepts(s))return true;
                return false;
            }
        }:be.inventory;
        for(int i=0;i<6;i++)addSlot(new PlantSlot(slots,i,13+i%3*19,49+i/3*19));
        for(int i=0;i<2;i++)addSlot(new PlantSlot(slots,6+i,148+i*19,58){
            @Override public boolean mayPlace(ItemStack stack){return false;}
        });
        addSlot(new PlantSlot(slots,8,199,58));
        for(int y=0;y<3;y++)for(int x=0;x<9;x++)addSlot(new Slot(inv,9+y*9+x,34+x*18,141+y*18));
        for(int x=0;x<9;x++)addSlot(new Slot(inv,x,34+x*18,199));
        addDataSlots(data);addDataSlot(response);
    }
    @Override public void broadcastChanges(){
        if(owner!=null&&expires>0&&--expires==0)response.set(0);
        super.broadcastChanges();
    }
    @Override public boolean stillValid(Player p){
        return owner==null||!owner.isRemoved()&&owner.getLevel()==p.level()&&p.level().hasChunkAt(pos)
            &&p.level().getBlockEntity(pos)==owner&&Mill.near(p,pos,owner.getBlockState(),4.0)&&Mill.permits(p,pos,owner.getBlockState());
    }
    @Override public boolean clickMenuButton(Player p,int id){
        if(!stillValid(p)||p.isSpectator()||p.level().isClientSide)return false;
        if(owner==null)return false;
        response.set(0);
        if(id==0)owner.pause();
        else if(id==1)owner.select(-1);
        else if(id==2||id==3){
            if(!getCarried().isEmpty())return false;
            owner.clearTank(id==3);
        }
        else if(id==4||id==5){response.set(owner.supply(p.getInventory(),id==5?8:1));expires=50;}
        else if(id>=6&&id<=8){
            int moved=owner.serviceCanister(getCarried(),id);
            if(moved<0)return false;
            response.set(moved==0?-5:9000+moved);expires=45;
        }
        else if(id>=200){
            int index=(id-200)/2;
            if(index>=owner.recipes.size()||!owner.select(index))return false;
            response.set(owner.supply(p.getInventory(),(id&1)!=0?8:1));expires=55;
        }
        else if(id>=10)return owner.select(id-10);
        else return false;
        return true;
    }
    @Override public ItemStack quickMoveStack(Player p,int i){
        if(i<0||i>=slots.size()||!stillValid(p))return ItemStack.EMPTY;
        Slot slot=slots.get(i);
        if(!slot.hasItem())return ItemStack.EMPTY;
        ItemStack stack=slot.getItem(),before=stack.copy();
        if(i<9){
            if(!moveItemStackTo(stack,9,45,true))return ItemStack.EMPTY;
        }else if(PlantEntity.isModule(stack)){
            if(!moveItemStackTo(stack,8,9,false))return ItemStack.EMPTY;
        }else if(!slots.get(0).mayPlace(stack)||!moveItemStackTo(stack,0,6,false)){
            if(i<36?!moveItemStackTo(stack,36,45,false):!moveItemStackTo(stack,9,36,false))return ItemStack.EMPTY;
        }
        if(stack.isEmpty())slot.setByPlayer(ItemStack.EMPTY);else slot.setChanged();
        slot.onTake(p,stack);
        return before;
    }
}
