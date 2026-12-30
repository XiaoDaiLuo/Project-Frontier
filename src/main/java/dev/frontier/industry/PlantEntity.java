package dev.frontier.industry;

import java.util.List;
import dev.frontier.tech.Binding;
import dev.frontier.tech.BatchReading;
import dev.frontier.tech.Technology;
import dev.frontier.tech.Production;
import dev.frontier.tech.Commissioning;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.core.*;
import net.minecraft.core.component.DataComponents;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.network.chat.Component;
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
public final class PlantEntity extends BlockEntity implements MenuProvider,dev.frontier.field.ProcessPreset,MillUnit,Technology.Device {
    private final Binding binding = new Binding(this);
    private final Production production = new Production(binding);
    @Override public Binding binding(){return binding;}
    @Override public boolean onlyOpCanSetNbt(){return true;}
    private final dev.frontier.industry.MillGuard casing=new dev.frontier.industry.MillGuard(this);
    @Override public dev.frontier.industry.MillGuard integrity(){return casing;}
    @Override public void onLoad(){super.onLoad();casing.invalidateHatches(false);}
    @Override public void onChunkUnloaded(){casing.invalidateHatches(true);super.onChunkUnloaded();}
    @Override public void setRemoved(){casing.invalidateHatches(true);super.setRemoved();}

    @Override public net.neoforged.neoforge.energy.IEnergyStorage internalPower(){return power;}
    @Override public net.neoforged.neoforge.items.IItemHandler internalItems(){return automation;}
    @Override public net.neoforged.neoforge.fluids.capability.IFluidHandler internalFluid(){return fluidPort();}

    public static final String[] STATES={"等待原料","生产中","供电不足","输出已满","暂停","红石锁定","缺少流体","底部缺熔岩源","检查机身与领地","等待投产许可","请原队到场","工艺版本不符"};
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
            if(i==8)return !production.locked()&&isModule(stack);
            if(i>=6)return false;
            if(locked>=0)return recipes.get(locked).accepts(stack)&&problem(recipes.get(locked)).isEmpty();
            for(var job:recipes)if(!Technology.fixedOnly(job)&&job.accepts(stack)&&problem(job).isEmpty())return true;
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
        public ItemStack extractItem(int i,int n,boolean sim){return i>=6&&i<=7&&n>0&&binding.transfer()?inventory.extractItem(i,n,sim):ItemStack.EMPTY;}
    };
    private boolean acceptsLiquid(FluidStack s){
        if(locked>=0){var a=recipes.get(locked).consume;return a.length>0&&a[0].fluid()==s.getFluid()&&problem(recipes.get(locked)).isEmpty();}
        for(var r:recipes)if(!Technology.fixedOnly(r)&&r.consume.length>0&&r.consume[0].fluid()==s.getFluid()&&problem(r).isEmpty())return true;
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
        public FluidStack drain(FluidStack s,FluidAction a){return binding.transfer()?output.drain(s,a):FluidStack.EMPTY;}
        public FluidStack drain(int amount,FluidAction a){return binding.transfer()?output.drain(amount,a):FluidStack.EMPTY;}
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
            return;
        }
        int n=tag.contains("process")?resolveProcess(tag.getString("process")):tag.contains("job")?tag.getInt("job"):-1;
        if(!key.equals(tag.getString("plant"))||n<0||n>=recipes.size()){
            p.displayClientMessage(Component.literal("§e机器类型不同或工艺已更改，潜行右击可重写"),true);
        }else if(select(p,n)){
            String why=problem();
            p.displayClientMessage(why.isEmpty()?Component.literal("§a已同步工艺"):Technology.reason(why),true);
        }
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
    private Catalog.Process selected(){
        int n=surveyProcess();
        return n<0?null:recipes.get(n);
    }
    private String problem(Catalog.Process job){
        if(!(level instanceof ServerLevel server))return "";
        return production.denied(server.getServer(),key,job,module,locked>=0);
    }
    String problem(){return problem(selected());}
    private int target(){
        var job=selected();
        return job==null?0:production.rates(job,module).ticks();
    }
    boolean configure(ServerPlayer player,int action){
        if(!production.configure(player,locked<0?null:recipes.get(locked),action))return false;
        if(action==Production.ABORT){
            progress=0;
            paused=true;
            current=locked=-1;
        }
        rescan=true;
        dirty();
        return true;
    }
    /**
     * Commit only if every requested ingredient fits. Take plain materials
     * from the 36 player slots, never armor, named keepsakes or off-hand tools.
     * Existing machine contents count toward the requested minimum.
     */
    int supply(Inventory player,int batches){
        if(locked<0)return -1;
        if(!problem(recipes.get(locked)).isEmpty())return -7;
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
        else if(!production.locked()&&(current<0||progress==0||!enoughItems(recipes.get(current))||!hasLiquid(recipes.get(current)))) {
            // With all ingredients present, prefer a compound recipe to one
            // which would consume just its solvent or a single input. Once
            // started, never redirect a paid batch to a different process.
            int best=-1;
            current=-1;
            for(int i=0;i<recipes.size();i++){
                var r=recipes.get(i);
                if(Technology.fixedOnly(r))continue;
                int specificity=r.inputs.length+r.consume.length;
                if(specificity>best&&enoughItems(r)&&hasLiquid(r)){
                    current=i;
                    best=specificity;
                }
            }
        }
        if(current!=old){progress=0;dirty();}
        hasInputs=current>=0&&enoughItems(recipes.get(current));
        if(!hasInputs&&!production.locked())progress=0;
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
        if(production.complete())paused=true;
        progress=0;batches++;rescan=true;dirty();
    }
    private int work(){
        if(redstone)return 5;
        if(paused)return 4;
        if(rescan)refresh();
        String denied=problem();
        if(!denied.isEmpty())return switch(denied){case "binding"->10;case "version"->11;default->9;};
        if(key.equals("quench")){
            var heat=level.getFluidState(worldPosition.below());
            if(!heat.is(Fluids.LAVA)||!heat.isSource())return 7;
        }
        if(!hasInputs)return 0;
        var op=recipes.get(current);
        if(!hasLiquid(op))return 6;
        if(!room(op))return 3;
        var rate=production.rates(op,module);
        if(!enoughItems(op)){rescan=true;return 0;}
        if(!power.spend(rate.watts()))return 2;
        production.begin(op,module,rate);
        progress+=rate.step();
        if(progress>=rate.ticks()){
            // Recheck before committing even when a neighbouring handler was modified in place.
            if(enoughItems(op))commit(op);
            else {progress=rate.ticks()-1;rescan=true;}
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
    boolean select(Player player,int n){
        if(select(n))return true;
        if(production.locked()){
            int ticks=target();
            var hint=ticks<=0||"version".equals(problem())?Technology.reason("version"):
                    Component.translatable("tech.frontier.paid",progress*100/ticks+"%");
            player.displayClientMessage(hint,true);
        }
        return false;
    }
    boolean select(int n){
        if(n< -1||n>=recipes.size())return false;
        if(n!=locked){
            if(production.locked()&&!(locked<0&&n==current))return false;
            if(!production.locked())production.clear();
            locked=n;rescan=true;
            if(n>=0&&n!=current)progress=0;
            dirty();
        }
        return true;
    }
    void pause(){paused=!paused;rescan=true;dirty();}
    int surveyState(){return state>=9?4:state;}
    int surveyProcess(){return locked>=0?locked:current;}
    int surveyDemand(){return selected()==null?watts:production.rates(selected(),module).watts();}
    public Commissioning.Reading reading(){
        var job=selected();
        String why=problem();
        boolean running=why.isEmpty()&&state==1&&job!=null;
        String detail=why.isEmpty()?STATES[state]:Technology.reason(why).getString();
        if(state==0&&job!=null&&why.isEmpty()&&surveyGap()>0)detail+=" "+Item.byId(surveyGap()).getDescription().getString();
        return new Commissioning.Reading(job==null?"自动":job.title(),detail,surveyDemand(),
                running?1200.0/production.rates(job,module).duration():0,running);
    }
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
        return state==1?progress*100/target():0;
    }
    int storedLiquid(){return input.getFluidAmount()+output.getFluidAmount();}
    // Only the validated, server-owned menu can recover upstream fluid.
    // Pipes remain output-only so a recirculation loop cannot empty the feed.
    int serviceCanister(ItemStack carried,int action){
        if(action==6&&production.locked())return -1;
        if(carried.getCount()!=1||!(carried.getItem() instanceof Canister)||fluidPort()==null)return -1;
        var can=Canister.tank(carried);
        return switch(action){
            case 6,7->net.neoforged.neoforge.fluids.FluidUtil.tryFluidTransfer(can,action==6?input:output,Canister.CAPACITY,true).getAmount();
            case 8->net.neoforged.neoforge.fluids.FluidUtil.tryFluidTransfer(input,can,Canister.CAPACITY,true).getAmount();
            default->-1;
        };
    }
    void clearTank(boolean out){if(out||!production.locked())(out?output:input).drain(VOLUME,EXECUTE);}
    void spill(){
        for(int i=0;i<9;i++){
            var s=inventory.extractItem(i,64,false);
            if(!s.isEmpty())Containers.dropItemStack(level,worldPosition.getX()+.5,worldPosition.getY()+.5,worldPosition.getZ()+.5,s);
        }
    }
    public Component status(){
        String denied=problem();
        if(!denied.isEmpty())return Technology.reason(denied);
        var job=selected();
        var text=Component.literal("§b"+STATES[state]+" §7· §f");
        if(job!=null)text.append(job.name()).append(" "+progress*100/target()+"%  ");
        return text.append(power.getEnergyStored()+" FE");
    }
    @Override public Component getDisplayName(){return getBlockState().getBlock().getName();}
    @Override public AbstractContainerMenu createMenu(int id,Inventory inv,Player player){return new PanelMenu(id,inv,this);}
    static final int DATA_SIZE=BatchReading.QUOTE+1;
    final ContainerData data=new ContainerData(){
        public int getCount(){return DATA_SIZE;}
        public int get(int i){
            return switch(i){
                case 0->locked; case 1->current;case 2->state;case 3->progress;
                case 4->power.getEnergyStored()&0xffff;case 5->power.getEnergyStored()>>>16;
                case 6->surveyDemand();case 7->input.getFluidAmount();case 8->output.getFluidAmount();
                case 9->BuiltInRegistries.FLUID.getId(input.getFluid().getFluid());
                case 10->BuiltInRegistries.FLUID.getId(output.getFluid().getFluid());
                case 11->(int)batches&0xffff;case 12->(int)(batches>>>16)&0xffff;
                case 13->paused?1:0;case 14->module;
                case 15->target();
                case BatchReading.QUOTE->BatchReading.quoteKey(surveyProcess(),module);
                case 16,17,18,19,20,22,23,24->production.data(level.getServer(),key,selected(),i);
                case 21->{
                    String why=problem();
                    yield why.isEmpty()?0:why.matches("D[01][0-9]")?Integer.parseInt(why.substring(1)):
                            "version".equals(why)?-2:"binding".equals(why)?-1:-3;
                }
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
        binding.save(tag);
        production.save(tag,locked>=0?recipes.get(locked):null);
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
        power.load(tag.getInt("energy"));
        // Never reinterpret a missing local index as the last job, or a corrupt counter as almost finished.
        current=tag.contains("current")?tag.getInt("current"):-1;
        locked=tag.contains("locked")?tag.getInt("locked"):-1;
        boolean badIndex=current < -1 || current>=recipes.size() || locked < -1 || locked>=recipes.size();
        if(badIndex)current=locked=-1;
        int saved=tag.getInt("progress");
        progress=current>=0&&saved>0&&saved<recipes.get(current).ticks?saved:0;
        paused=tag.getBoolean("paused");batches=tag.getLong("batches");
        input.readFromNBT(provider,tag.getCompound("input"));output.readFromNBT(provider,tag.getCompound("output"));
        binding.load(tag);
        readModule();
        production.load(tag,locked>=0?recipes.get(locked):null,current>=0?recipes.get(current):null,module,badIndex?-1:saved);
        rescan=true;
    }
}
