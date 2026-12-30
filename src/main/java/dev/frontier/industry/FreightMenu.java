package dev.frontier.industry;

import java.util.function.IntSupplier;
import java.util.function.Predicate;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.world.*;
import net.minecraft.world.entity.player.*;
import net.minecraft.world.inventory.*;
import net.minecraft.world.item.ItemStack;
import org.jetbrains.annotations.Nullable;
import static dev.frontier.industry.FreightInventory.*;

/** Per-viewer cursor into a shared inventory. Send and sort only the 54 visible slots. */
final class FreightMenu extends AbstractContainerMenu {
    private final DataSlot page=DataSlot.standalone(),used=DataSlot.standalone(),pages=DataSlot.standalone();
    @Nullable private final IntSupplier count;
    private final Predicate<Player> access;

    static FreightMenu client(int id,Inventory player,RegistryFriendlyByteBuf data){
        return new FreightMenu(id,player,null,p->true,null);
    }
    FreightMenu(int id,Inventory player,CompoundContainer pair,Predicate<Player> access){
        this(id,player,pair,access,()->{
            int filled=0;
            for(int i=0;i<pair.getContainerSize();i++)if(!pair.getItem(i).isEmpty())filled++;
            return filled;
        });
    }
    FreightMenu(int id,Inventory player,@Nullable Container all,Predicate<Player> access,@Nullable IntSupplier count){
        super(Industry.BAYS.get(),id);
        this.count=count;
        this.access=access;
        Container view=all==null?new SimpleContainer(PAGE):new Window(all,page);
        for(int i=0;i<PAGE;i++)addSlot(new Slot(view,i,8+i%9*18,33+i/9*18));
        for(int i=0;i<27;i++)addSlot(new Slot(player,i+9,8+i%9*18,156+i/9*18));
        for(int i=0;i<9;i++)addSlot(new Slot(player,i,8+i*18,213));
        if(all!=null)pages.set(all.getContainerSize()/PAGE);
        if(count!=null)used.set(count.getAsInt());
        addDataSlot(page);addDataSlot(used);addDataSlot(pages);
    }
    int page(){return page.get();}
    int pages(){return Math.max(1,pages.get());}
    int capacity(){return pages()*PAGE;}
    int used(){return used.get();}
    @Override public void broadcastChanges(){
        if(count!=null)used.set(count.getAsInt());
        super.broadcastChanges();
    }
    @Override public boolean stillValid(Player player){return access.test(player);}
    @Override public boolean clickMenuButton(Player player,int target){
        if(count==null||target<0||target>=pages()||target==page()||!getCarried().isEmpty()||!stillValid(player))return false;
        page.set(target);
        used.set(count.getAsInt());
        broadcastFullState();
        return true;
    }
    @Override public ItemStack quickMoveStack(Player player,int index){
        if(index<0||index>=slots.size()||!stillValid(player))return ItemStack.EMPTY;
        var source=slots.get(index);
        if(!source.hasItem())return ItemStack.EMPTY;
        var moving=source.getItem();
        var copy=moving.copy();
        if(!(index<PAGE?moveItemStackTo(moving,PAGE,slots.size(),true):moveItemStackTo(moving,0,PAGE,false)))
            return ItemStack.EMPTY;
        if(moving.isEmpty())source.setByPlayer(ItemStack.EMPTY);else source.setChanged();
        source.onTake(player,moving);
        return copy;
    }

    private record Window(Container all,DataSlot page) implements Container {
        private int slot(int index){
            if(index<0||index>=PAGE)throw new IndexOutOfBoundsException(index);
            return page.get()*PAGE+index;
        }
        @Override public int getContainerSize(){return PAGE;}
        @Override public boolean isEmpty(){
            for(int i=0;i<PAGE;i++)if(!getItem(i).isEmpty())return false;
            return true;
        }
        @Override public ItemStack getItem(int index){return all.getItem(slot(index));}
        @Override public void setItem(int index,ItemStack stack){all.setItem(slot(index),stack);}
        @Override public ItemStack removeItem(int index,int count){return all.removeItem(slot(index),count);}
        @Override public ItemStack removeItemNoUpdate(int index){return all.removeItemNoUpdate(slot(index));}
        @Override public void setChanged(){all.setChanged();}
        @Override public boolean stillValid(Player player){return all.stillValid(player);}
        @Override public void clearContent(){
            for(int i=0;i<PAGE;i++)removeItemNoUpdate(i);
            setChanged();
        }
    }
}
