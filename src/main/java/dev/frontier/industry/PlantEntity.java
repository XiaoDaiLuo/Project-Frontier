package dev.frontier.industry;

import java.util.List;
import net.minecraft.core.*;
import net.minecraft.core.component.DataComponents;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.network.chat.Component;
import net.minecraft.util.Mth;
import net.minecraft.world.*;
import net.minecraft.world.entity.player.*;
import net.minecraft.world.inventory.*;
import net.minecraft.world.item.*;
import net.minecraft.world.item.component.CustomData;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.material.Fluids;
import net.neoforged.neoforge.items.*;
import net.neoforged.neoforge.fluids.FluidStack;
import net.neoforged.neoforge.fluids.capability.IFluidHandler;
import net.neoforged.neoforge.fluids.capability.templates.FluidTank;

import static net.neoforged.neoforge.fluids.capability.IFluidHandler.FluidAction.EXECUTE;
import static net.neoforged.neoforge.fluids.capability.IFluidHandler.FluidAction.SIMULATE;

/** No hidden material escrow. Inputs remain visible until a full batch commits on the server thread. */
public final class PlantEntity extends BlockEntity implements MenuProvider,dev.frontier.field.ProcessPreset,MillUnit {
    private final dev.frontier.industry.MillGuard casing=new dev.frontier.industry.MillGuard(this);
    @Override public dev.frontier.industry.MillGuard integrity(){return casing;}
    @Override public void onLoad(){super.onLoad();casing.invalidateHatches(false);}
    @Override public void onChunkUnloaded(){casing.invalidateHatches(true);super.onChunkUnloaded();}
    @Override public void setRemoved(){casing.invalidateHatches(true);super.setRemoved();}

    @Override public net.neoforged.neoforge.energy.IEnergyStorage internalPower(){return power;}
    @Override public net.neoforged.neoforge.items.IItemHandler internalItems(){return automation;}
    @Override public net.neoforged.neoforge.fluids.capability.IFluidHandler internalFluid(){return fluidPort();}

    public static final String[] STATES={"等待原料","生产中","供电不足","输出已满","暂停","红石锁定","缺少流体","底部缺熔岩源","检查机身与领地"};
    public static final int VOLUME=16000;
    public final String key;
    final List<Catalog.Process> recipes;
    private int progress, current=-1, locked=-1, state, watts, phase;
    private long batches;
    private boolean paused, rescan=true, hasInputs, redstone;
    private int lampDelay, module, previousSignal=-1;
    private long marked=Long.MIN_VALUE;
    final Power power;

    final ItemStackHandler inventory=new ItemStackHandler(9){
        @Override public boolean isItemValid(int i,ItemStack stack){
            if(i==8)return isModule(stack);
            if(i>=6)return false;
            if(locked>=0)return recipes.get(locked).accepts(stack);
            for(var job:recipes)if(job.accepts(stack))return true;
            return false;
        }
        @Override public int getSlotLimit(int i){return i==8?1:64;}
        @Override protected void onContentsChanged(int i){
            rescan=true;
            if(i==8){
                int old=module;
                readModule();
                if(old!=module && level!=null && !level.isClientSide && Mill.formed(getBlockState()))
                    level.sendBlockUpdated(worldPosition,getBlockState(),getBlockState(),2);
            }
            dirty();
        }
    };
    static boolean isModule(ItemStack s){return s.is(Industry.item("drive_module"))||s.is(Industry.item("efficiency_module"));}
    private void readModule(){
        var s=inventory.getStackInSlot(8);
        module=s.is(Industry.item("drive_module"))?1:s.is(Industry.item("efficiency_module"))?2:0;
        int nominal=Catalog.DATA.machines.get(key);
        watts=module==1?nominal*3:module==2?nominal*3/5:nominal;
    }
    // External inserters see normal slots, but cannot fill all six with the same ingredient.
    final IItemHandler automation=new IItemHandler(){
        public int getSlots(){return 8;}
        public ItemStack getStackInSlot(int i){return inventory.getStackInSlot(i);}
        public int getSlotLimit(int i){return inventory.getSlotLimit(i);}
        public boolean isItemValid(int i,ItemStack s){return i<6&&inventory.isItemValid(i,s);}
        public ItemStack insertItem(int i,ItemStack s,boolean sim){
            if(i<0||i>=6||s.isEmpty())return s;
            if(inventory.getStackInSlot(i).isEmpty()){
                for(int k=0;k<6;k++)if(inventory.getStackInSlot(k).is(s.getItem()))return s;
            }
            return inventory.insertItem(i,s,sim);
        }
        public ItemStack extractItem(int i,int n,boolean sim){return i>=6&&i<=7&&n>0?inventory.extractItem(i,n,sim):ItemStack.EMPTY;}
    };
    private boolean acceptsLiquid(FluidStack s){
        if(locked>=0){var a=recipes.get(locked).consume;return a.length>0&&a[0].fluid()==s.getFluid();}
        for(var r:recipes)if(r.consume.length>0&&r.consume[0].fluid()==s.getFluid())return true;
        return false;
    }
    private final FluidTank input=new FluidTank(VOLUME,this::acceptsLiquid){
        @Override protected void onContentsChanged(){rescan=true;dirty();}
    };
    private final FluidTank output=new FluidTank(VOLUME){
        @Override protected void onContentsChanged(){rescan=true;dirty();}
    };
    private final IFluidHandler port=new IFluidHandler(){
        public int getTanks(){return 2;}
        public FluidStack getFluidInTank(int i){return (i==0?input:output).getFluid();}
        public int getTankCapacity(int i){return VOLUME;}
        public boolean isFluidValid(int i,FluidStack s){return i==0&&acceptsLiquid(s);}
        public int fill(FluidStack s,FluidAction a){return input.fill(s,a);}
        public FluidStack drain(FluidStack s,FluidAction a){return output.drain(s,a);}
        public FluidStack drain(int amount,FluidAction a){return output.drain(amount,a);}
    };
    IFluidHandler fluidPort(){return switch(key){case "roller","kiln","loom"->null;default->port;};}
    void bucket(Player p,InteractionHand hand){
        var water=new FluidStack(Fluids.WATER,1000);
        if(input.fill(water,SIMULATE)==1000){
            input.fill(water,EXECUTE);
            if(!p.isCreative())p.setItemInHand(hand,new ItemStack(Items.BUCKET));
            p.displayClientMessage(Component.literal("§b进液罐 ＋1,000 mB  水"),true);
        } else p.displayClientMessage(Component.literal("§c没有可用的进水空间，请检查固定工艺"),true);
    }
    void card(Player p,ItemStack card){
        var tag=card.getOrDefault(DataComponents.CUSTOM_DATA,CustomData.EMPTY).copyTag();
        if(p.isShiftKeyDown()||!tag.contains("plant")){
            int n=locked>=0?locked:current;
            if(n<0){p.displayClientMessage(Component.literal("§e先在控制面板选择工艺"),true);return;}
            tag.putString("plant",key);tag.putInt("job",n);tag.putString("process",recipes.get(n).presetKey());
            card.set(DataComponents.CUSTOM_DATA,CustomData.of(tag));
            card.set(DataComponents.CUSTOM_NAME,Component.literal("§b工艺卡 · ").append(recipes.get(n).name()));
            p.displayClientMessage(Component.literal("已记录 ").append(recipes.get(n).name()).append("，右击同类机器复制设置"),true);
        } else if(key.equals(tag.getString("plant"))&&loadCard(tag)){
            p.displayClientMessage(Component.literal("§a已同步工艺"),true);
        } else p.displayClientMessage(Component.literal("§e机器类型不同或工艺已更改，潜行右击可重写"),true);
    }
    private boolean loadCard(CompoundTag tag){
        int n=tag.contains("process")?resolveProcess(tag.getString("process")):tag.contains("job")?tag.getInt("job"):-1;
        return n>=0&&select(n);
    }
    PlantEntity(BlockPos pos,BlockState state){
        super(Industry.PLANT.get(),pos,state);
        key=((PlantBlock)state.getBlock()).key;
        recipes=Catalog.list(key);
        int nominal=Catalog.DATA.machines.get(key);
        power=new Power(Math.max(16000,nominal*300),Math.max(4096,nominal*6),this::dirty);
        phase=Math.floorMod(pos.hashCode(),20);
        readModule();
    }
    private void dirty(){
        if(level!=null&&!level.isClientSide&&marked!=level.getGameTime()){
            marked=level.getGameTime();
            level.blockEntityChanged(worldPosition);
        }
    }
    void inputChanged(){rescan=true;dirty();}
    /**
     * Commit only if every requested ingredient fits. Take plain materials
     * from the 36 player slots, never armor, named keepsakes or off-hand tools.
     * Existing machine contents count toward the requested minimum.
     */
    int supply(Inventory player,int batches){
        if(locked<0)return -1;
        if(recipes.get(locked).inputs.length==0)return -6;
        var recipe=recipes.get(locked);
        int result=-2;
        for(int requested=batches;requested>0;requested--){
            int[] draw=new int[36];
            ItemStack[] planned=new ItemStack[6];
            for(int k=0;k<6;k++)planned[k]=inventory.getStackInSlot(k).copy();
            int missing=0;
            boolean changed=false;
            for(var a:recipe.inputs){
                var standard=a.stack();
                int quantity=requested*a.count;
                for(var s:planned)if(s.is(a.item()))quantity-=s.getCount();
                if(quantity<=0)continue;
                changed=true;
                int count=quantity;
                for(int i=0;i<36&&count>0;i++){
                    var s=player.getItem(i);
                    if(!s.isEmpty()&&ItemStack.isSameItemSameComponents(standard,s)){
                        int n=Math.min(count,s.getCount()-draw[i]);
                        draw[i]+=n;count-=n;
                    }
                }
                if(count>0){missing=-2;break;}
                for(int i=0;i<6&&quantity>0;i++){
                    var s=planned[i];
                    if(s.isEmpty()||!ItemStack.isSameItemSameComponents(standard,s))continue;
                    int n=Math.min(s.getMaxStackSize()-s.getCount(),quantity);
                    if(n>0){s.grow(n);quantity-=n;}
                }
                for(int i=0;i<6&&quantity>0;i++)if(planned[i].isEmpty()){
                    int n=Math.min(standard.getMaxStackSize(),quantity);
                    planned[i]=standard.copyWithCount(n);quantity-=n;
                }
                if(quantity>0){missing=-3;break;}
            }
            if(missing<0){result=missing;continue;}
            if(!changed)return batches==requested?-4:result;
            for(int k=0;k<36;k++)if(draw[k]>0)player.removeItem(k,draw[k]);
            for(int k=0;k<6;k++)if(!ItemStack.matches(planned[k],inventory.getStackInSlot(k)))inventory.setStackInSlot(k,planned[k]);
            player.setChanged();return requested;
        }
        return result;
    }
    private boolean enoughItems(Catalog.Process r) {
        for(var part:r.inputs) {
            int left=part.count;
            for(int k=0;k<6&&left>0;k++){
                ItemStack seen=inventory.getStackInSlot(k);
                if(seen.is(part.item()))left-=seen.getCount();
            }
            if(left>0)return false;
        }
        return true;
    }
    private boolean hasLiquid(Catalog.Process r) {
        return r.consume.length==0||(input.getFluid().getFluid()==r.consume[0].fluid()&&input.getFluidAmount()>=r.consume[0].count);
    }
    private boolean room(Catalog.Process r) {
        for(int i=0;i<r.outputs.length;i++){
            ItemStack seen=inventory.getStackInSlot(6+i);
            var add=r.outputs[i];
            if(!seen.isEmpty()&&(!seen.is(add.item())||seen.getCount()+add.count>seen.getMaxStackSize()))return false;
        }
        return r.produce.length==0||output.fill(r.produce[0].volume(),SIMULATE)==r.produce[0].count;
    }
    private void refresh(){
        rescan=false;
        int old=current;
        if(locked>=0)current=locked;
        else if(current<0||progress==0||!enoughItems(recipes.get(current))||!hasLiquid(recipes.get(current))) {
            // With all ingredients present, prefer a compound recipe to one
            // which would consume just its solvent or a single input. Once
            // started, never redirect a paid batch to a different process.
            int best=-1;
            current=-1;
            for(int i=0;i<recipes.size();i++){
                var r=recipes.get(i);
                int specificity=r.inputs.length+r.consume.length;
                if(specificity>best&&enoughItems(r)&&hasLiquid(r)){
                    current=i;
                    best=specificity;
                }
            }
        }
        if(current!=old){progress=0;dirty();}
        hasInputs=current>=0&&enoughItems(recipes.get(current));
        if(!hasInputs)progress=0;
    }
    private void commit(Catalog.Process r) {
        for(var part:r.inputs){
            int left=part.count;
            for(int i=0;i<6&&left>0;i++) if(inventory.getStackInSlot(i).is(part.item()))
                left-=inventory.extractItem(i,left,false).getCount();
        }
        for(int i=0;i<r.outputs.length;i++){
            ItemStack old=inventory.getStackInSlot(i+6);
            var add=r.outputs[i];
            inventory.setStackInSlot(i+6,old.isEmpty()?add.stack():old.copyWithCount(old.getCount()+add.count));
        }
        if(r.consume.length!=0)input.drain(r.consume[0].count,EXECUTE);
        if(r.produce.length!=0)output.fill(r.produce[0].volume(),EXECUTE);
        progress=0;batches++;rescan=true;dirty();
    }
    private int work(){
        if(paused)return 4;
        if(redstone)return 5;
        if(rescan)refresh();
        if(key.equals("quench")){
            var heat=level.getFluidState(worldPosition.below());
            if(!heat.is(Fluids.LAVA)||!heat.isSource())return 7;
        }
        if(!hasInputs)return 0;
        var op=recipes.get(current);
        if(!hasLiquid(op))return 6;
        if(!room(op))return 3;
        if(!power.spend(watts))return 2;
        progress+=module==1?2:1;
        if(progress>=op.ticks){
            // Recheck before committing even when a neighbouring handler was modified in place.
            if(enoughItems(op))commit(op);
            else {progress=0;rescan=true;}
        }
        return 1;
    }
    void tick(){
        if(Mill.formed(getBlockState()) && !casing.tick((net.minecraft.server.level.ServerLevel)level)){state=8;return;}
        long t=level.getGameTime()+phase;
        if((t&15)==0||previousSignal<0||casing.signalPending()){
            boolean stop=casing.powered(level);
            if(redstone!=stop){redstone=stop;rescan=true;}
        }
        if(rescan||state==1||(t&7)==0)state=work();
        if(state==1)lampDelay=18;
        else if(lampDelay>0)lampDelay--;
        if(getBlockState().getValue(PlantBlock.LIT)!=(lampDelay>0))
            level.setBlock(worldPosition,getBlockState().setValue(PlantBlock.LIT,lampDelay>0),2);
        if((t&15)==0||previousSignal<0){
            int signal=signal();
            if(previousSignal!=signal){
                previousSignal=signal;level.updateNeighbourForOutputSignal(worldPosition,getBlockState().getBlock());
                casing.signalChanged();
            }
        }
    }
    int signal(){
        int count=inventory.getStackInSlot(6).getCount();
        return count==0?0:1+14*count/Math.max(1,inventory.getStackInSlot(6).getMaxStackSize());
    }
    @Override public String copyProcessKey(){
        return locked<0?"":recipes.get(locked).presetKey();
    }
    private int resolveProcess(String value){
        if(value==null||value.length()!=64)return -1;
        for(int n=0;n<recipes.size();n++)if(recipes.get(n).presetKey().equals(value))return n;
        return -1;
    }
    @Override public boolean restoreProcessKey(String value){
        if(level==null||level.isClientSide||isRemoved()||locked!=-1||current!=-1||paused||progress!=0||
                batches!=0||power.getEnergyStored()!=0||storedLiquid()!=0||level.getBlockEntity(worldPosition)!=this)return false;
        for(int i=0;i<inventory.getSlots();i++)if(!inventory.getStackInSlot(i).isEmpty())return false;
        int wanted=resolveProcess(value);
        return wanted>=0&&select(wanted);
    }
    boolean select(int n){
        if(n< -1||n>=recipes.size())return false;
        if(n!=locked){locked=n;rescan=true;if(n>=0&&n!=current)progress=0;dirty();}
        return true;
    }
    void pause(){paused=!paused;rescan=true;dirty();}
    int surveyState(){return state;}
    int surveyProcess(){return locked>=0?locked:current;}
    int surveyDemand(){return watts;}
    int surveyGap(){
        if(surveyProcess()<0)return 0;
        var r=recipes.get(surveyProcess());
        if(state==6&&r.consume.length>0)return input.getFluid().isEmpty()||r.consume[0].fluid()==input.getFluid().getFluid()?
                Math.max(0,r.consume[0].count-input.getFluidAmount()):-1;
        if(state==0)for(var a:r.inputs){
            int n=a.count;
            for(int i=0;i<6;i++)if(inventory.getStackInSlot(i).is(a.item()))n-=inventory.getStackInSlot(i).getCount();
            if(n>0)return Item.getId(a.item());
        }
        return state==1?progress*100/r.ticks:0;
    }
    int storedLiquid(){return input.getFluidAmount()+output.getFluidAmount();}
    // Only the validated, server-owned menu can recover upstream fluid.
    // Pipes remain output-only so a recirculation loop cannot empty the feed.
    int serviceCanister(ItemStack carried,int action){
        if(carried.getCount()!=1||!(carried.getItem() instanceof Canister)||fluidPort()==null)return -1;
        var can=Canister.tank(carried);
        return switch(action){
            case 6,7->net.neoforged.neoforge.fluids.FluidUtil.tryFluidTransfer(can,action==6?input:output,Canister.CAPACITY,true).getAmount();
            case 8->net.neoforged.neoforge.fluids.FluidUtil.tryFluidTransfer(input,can,Canister.CAPACITY,true).getAmount();
            default->-1;
        };
    }
    void clearTank(boolean out){(out?output:input).drain(VOLUME,EXECUTE);}
    void spill(){
        for(int i=0;i<9;i++){
            var s=inventory.extractItem(i,64,false);
            if(!s.isEmpty())Containers.dropItemStack(level,worldPosition.getX()+.5,worldPosition.getY()+.5,worldPosition.getZ()+.5,s);
        }
    }
    public Component status(){
        var job=current>=0?recipes.get(current):null;
        var text=Component.literal("§b"+STATES[state]+" §7· §f");
        if(job!=null)text.append(job.name()).append(" "+progress*100/job.ticks+"%  ");
        return text.append(power.getEnergyStored()+" FE");
    }
    @Override public Component getDisplayName(){return getBlockState().getBlock().getName();}
    @Override public AbstractContainerMenu createMenu(int id,Inventory inv,Player player){return new PanelMenu(id,inv,this);}
    static final int DATA_SIZE=15;
    final ContainerData data=new ContainerData(){
        public int getCount(){return DATA_SIZE;}
        public int get(int i){
            return switch(i){
                case 0->locked; case 1->current;case 2->state;case 3->progress;
                case 4->power.getEnergyStored()&0xffff;case 5->power.getEnergyStored()>>>16;
                case 6->watts;case 7->input.getFluidAmount();case 8->output.getFluidAmount();
                case 9->BuiltInRegistries.FLUID.getId(input.getFluid().getFluid());
                case 10->BuiltInRegistries.FLUID.getId(output.getFluid().getFluid());
                case 11->(int)batches&0xffff;case 12->(int)(batches>>>16)&0xffff;
                case 13->paused?1:0;case 14->module;
                default->0;
            };
        }
        public void set(int i,int v){}
    };
    boolean fastMotor(){return module==1;}
    @Override public CompoundTag getUpdateTag(HolderLookup.Provider provider) {
        var tag=new CompoundTag();
        if(Mill.formed(getBlockState()))tag.putBoolean("Motor",fastMotor());
        return tag;
    }
    @Override public net.minecraft.network.protocol.game.ClientboundBlockEntityDataPacket getUpdatePacket(){
        return Mill.formed(getBlockState())?net.minecraft.network.protocol.game.ClientboundBlockEntityDataPacket.create(this):null;
    }
    @Override protected void saveAdditional(CompoundTag tag,HolderLookup.Provider provider){
        super.saveAdditional(tag,provider);
        tag.put("inventory",inventory.serializeNBT(provider));
        tag.putInt("energy",power.getEnergyStored());tag.putInt("current",current);
        tag.putInt("locked",locked);tag.putInt("progress",progress);tag.putBoolean("paused",paused);
        tag.putLong("batches",batches);
        tag.put("input",input.writeToNBT(provider,new CompoundTag()));
        tag.put("output",output.writeToNBT(provider,new CompoundTag()));
    }
    @Override protected void loadAdditional(CompoundTag tag,HolderLookup.Provider provider){
        super.loadAdditional(tag,provider);
        if(tag.contains("Motor")&&!tag.contains("inventory")){module=tag.getBoolean("Motor")?1:0;return;}
        if(tag.contains("inventory"))inventory.deserializeNBT(provider,tag.getCompound("inventory"));
        power.load(tag.getInt("energy"));current=tag.contains("current")?Mth.clamp(tag.getInt("current"),-1,recipes.size()-1):-1;
        locked=tag.contains("locked")?Mth.clamp(tag.getInt("locked"),-1,recipes.size()-1):-1;
        progress=current<0?0:Mth.clamp(tag.getInt("progress"),0,recipes.get(current).ticks-1);
        paused=tag.getBoolean("paused");batches=tag.getLong("batches");
        input.readFromNBT(provider,tag.getCompound("input"));output.readFromNBT(provider,tag.getCompound("output"));
        readModule();rescan=true;
    }
}
