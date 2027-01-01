package dev.frontier.industry;

import java.util.Arrays;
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
    static final int COLUMNS=9,VISIBLE=PAGE/COLUMNS;
    private final DataSlot first=DataSlot.standalone(),used=DataSlot.standalone(),rows=DataSlot.standalone();
    @Nullable private final IntSupplier count;
    private final Predicate<Player> access;
    private static final int STATE_MASK=0x7fff, CHECK=1<<22;
    private final ItemStack[] last=new ItemStack[PAGE];
    private final int[] changeState=new int[PAGE];
    private int expected=-1;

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
        Container view=all==null?new SimpleContainer(PAGE):new Window(all,first);
        for(int i=0;i<PAGE;i++)addSlot(new Slot(view,i,8+i%9*18,33+i/9*18));
        for(int i=0;i<27;i++)addSlot(new Slot(player,i+9,8+i%9*18,156+i/9*18));
        for(int i=0;i<9;i++)addSlot(new Slot(player,i,8+i*18,213));
        if(all!=null)rows.set(all.getContainerSize()/COLUMNS);
        if(count!=null)used.set(count.getAsInt());
        addDataSlot(used);addDataSlot(rows);addDataSlot(first);
        Arrays.fill(last,ItemStack.EMPTY);
        remember();
    }
    int first(){return first.get();}
    int rows(){return Math.max(VISIBLE,rows.get());}
    int capacity(){return rows()*COLUMNS;}
    int used(){return used.get();}
    @Override public void broadcastChanges(){
        if(count!=null)used.set(count.getAsInt());
        super.broadcastChanges();
        remember();
    }
    @Override public void broadcastFullState(){
        super.broadcastFullState();
        remember();
    }
    private void remember(){
        if(count==null)return;
        for(int i=0;i<PAGE;i++){
            var current=getSlot(i).getItem();
            if(!ItemStack.isSameItemSameComponents(last[i],current)){
                last[i]=current.copy();
                changeState[i]=getStateId();
            }
        }
    }
    // Vanilla detects stale state IDs *after* it has already applied a click. Prefix a
    // storage click with its visible row and revision, using the same ordered connection.
    // Changes to other slots (e.g. a running belt) must not block the entire window.
    int checkButton(){return CHECK|first()<<15|getStateId();}
    @Override public void clicked(int index,int button,ClickType kind,Player player){
        int check=expected;expected=-1;
        if(check>=0&&index>=0&&index<PAGE){
            int age=(getStateId()-check)&STATE_MASK;
            int changed=(getStateId()-changeState[index])&STATE_MASK;
            if((check>>>15)!=first()||age>changed||
                    !ItemStack.isSameItemSameComponents(last[index],getSlot(index).getItem())){
                resetQuickCraft();
                broadcastFullState();
                return;
            }
        }
        super.clicked(index,button,kind,player);
    }
    @Override public boolean stillValid(Player player){return access.test(player);}
    @Override public boolean clickMenuButton(Player player,int target){
        if(count==null||player.isSpectator()||!stillValid(player))return false;
        if(target>=CHECK&&target<2*CHECK){
            expected=target-CHECK;
            return false; // The subsequent vanilla click does the sync.
        }
        if(target<0||target>rows()-VISIBLE||target==first())return false;
        resetQuickCraft();expected=-1;
        first.set(target);
        // The vanilla button handler sends changed slots before the first-row acknowledgement.
        return true;
    }
    @Override public ItemStack quickMoveStack(Player player,int index){
        if(index<0||index>=slots.size()||!stillValid(player))return ItemStack.EMPTY;
        var source=slots.get(index);
        if(!source.hasItem())return ItemStack.EMPTY;
        var moving=source.getItem();
        var copy=moving.copy();
        boolean moved=index<PAGE?moveItemStackTo(moving,PAGE,slots.size(),true):moveItemStackTo(moving,0,PAGE,false);
        // Prefer visible slots. A full window should not make Shift-click silently fail
        // when the rest of this same crate is empty. Only the server owns those slots.
        if(index>=PAGE&&!moving.isEmpty()&&getSlot(0).container instanceof Window window)
            moved|=window.storeRemainder(moving);
        if(!moved)return ItemStack.EMPTY;
        if(moving.isEmpty())source.setByPlayer(ItemStack.EMPTY);else source.setChanged();
        source.onTake(player,moving);
        return copy;
    }

    private record Window(Container all,DataSlot first) implements Container {
        boolean storeRemainder(ItemStack moving){
            int before=moving.getCount(),limit=all.getMaxStackSize(moving),start=slot(0),empty=-1;
            for(int i=0;i<all.getContainerSize()&&!moving.isEmpty();i++){
                if(i>=start&&i<start+PAGE||!all.canPlaceItem(i,moving))continue;
                var stored=all.getItem(i);
                if(stored.isEmpty()){
                    if(empty<0)empty=i;
                }else if(stored.getCount()<limit&&ItemStack.isSameItemSameComponents(stored,moving)){
                    int n=Math.min(moving.getCount(),limit-stored.getCount());
                    stored.grow(n);moving.shrink(n);
                }
            }
            // A merge may have touched the other half of a double crate.
            if(moving.getCount()<before)all.setChanged();
            if(empty>=0&&!moving.isEmpty())all.setItem(empty,moving.split(limit));
            return moving.getCount()<before;
        }
        private int slot(int index){
            if(index<0||index>=PAGE)throw new IndexOutOfBoundsException(index);
            return first.get()*COLUMNS+index;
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
