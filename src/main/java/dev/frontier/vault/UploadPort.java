package dev.frontier.vault;

import dev.frontier.core.IndustryLedger;
import dev.frontier.grid.ClaimAccess;
import dev.frontier.industry.LineEntity;
import dev.frontier.remote.RemoteWorks;
import java.util.*;
import java.util.function.Supplier;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.HolderLookup;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.context.BlockPlaceContext;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.*;
import net.minecraft.world.level.block.entity.*;
import net.minecraft.world.level.block.state.*;
import net.minecraft.world.level.block.state.properties.*;
import net.minecraft.world.level.material.PushReaction;
import net.minecraft.world.phys.BlockHitResult;
import net.neoforged.bus.api.IEventBus;
import net.neoforged.bus.api.EventPriority;
import net.neoforged.neoforge.common.NeoForge;
import net.neoforged.neoforge.event.tick.ServerTickEvent;
import net.neoforged.neoforge.event.level.BlockEvent;
import net.minecraft.network.chat.Component;
import net.neoforged.neoforge.event.server.ServerStoppedEvent;
import net.neoforged.neoforge.capabilities.Capabilities;
import net.neoforged.neoforge.capabilities.RegisterCapabilitiesEvent;
import net.neoforged.neoforge.energy.IEnergyStorage;
import net.neoforged.neoforge.items.IItemHandler;
import net.neoforged.neoforge.registries.DeferredBlock;
import net.neoforged.neoforge.registries.DeferredRegister;

import static dev.frontier.vault.VaultRules.*;

/** A one-way intake. No item capability, inventory or transferable warehouse key on the block. */
final class UploadPort extends BlockEntity {
    private static final String NAME="upload_port";
    static final String TEXT="screen.frontier.vault.port.";
    private static final DirectionProperty FACE=BlockStateProperties.HORIZONTAL_FACING;
    private static final DeferredRegister.Blocks BLOCKS=DeferredRegister.createBlocks("frontier");
    private static final DeferredRegister.Items ITEMS=DeferredRegister.createItems("frontier");
    private static final DeferredRegister<BlockEntityType<?>> TYPES=DeferredRegister.create(BuiltInRegistries.BLOCK_ENTITY_TYPE,"frontier");
    private static final DeferredBlock<PortBlock> BLOCK=BLOCKS.register(NAME,PortBlock::new);
    private static final Supplier<BlockEntityType<UploadPort>> TYPE=TYPES.register(NAME,
        ()->BlockEntityType.Builder.of(UploadPort::new,BLOCK.get()).build(null));
    private static final Set<String> BELTS=Set.of("frontier:belt","frontier:fast_belt","frontier:express_belt");
    private static final class PortBlock extends Block implements EntityBlock {
        PortBlock(){
            super(Properties.of().strength(3.5f,1200f).sound(SoundType.METAL).requiresCorrectToolForDrops()
                .pushReaction(PushReaction.BLOCK).noOcclusion());
            registerDefaultState(defaultBlockState().setValue(FACE,Direction.NORTH));
        }
        @Override protected void createBlockStateDefinition(StateDefinition.Builder<Block,BlockState> builder){builder.add(FACE);}
        @Override public BlockState getStateForPlacement(BlockPlaceContext context){
            if(context.getLevel() instanceof ServerLevel&&!ClaimAccess.canEdit(context.getPlayer(),context.getClickedPos()))return null;
            return defaultBlockState().setValue(FACE,context.getHorizontalDirection().getOpposite());
        }
        @Override public BlockEntity newBlockEntity(BlockPos p,BlockState s){return new UploadPort(p,s);}
        @Override public <T extends BlockEntity> BlockEntityTicker<T> getTicker(Level l,BlockState s,BlockEntityType<T> type){
            if(l.isClientSide||type!=TYPE.get())return null;
            return (w,p,state,entity)->{
                var port=(UploadPort)entity;
                if(port.serial!=null&&round(((ServerLevel)w).getServer()).allowed.contains(port.serial))
                    round(((ServerLevel)w).getServer()).local.add(port);
            };
        }
        @Override protected InteractionResult useWithoutItem(BlockState state,Level world,BlockPos pos,Player player,BlockHitResult hit){
            if(player instanceof ServerPlayer p)VaultSync.open(p,pos);
            return InteractionResult.sidedSuccess(world.isClientSide);
        }
        @Override protected void onRemove(BlockState state,Level level,BlockPos pos,BlockState after,boolean moving){
            if(!state.is(after.getBlock())&&level instanceof ServerLevel w&&level.getBlockEntity(pos) instanceof UploadPort port)
                port.release(w);
            super.onRemove(state,level,pos,after,moving);
        }
    }
    static void init(IEventBus bus){
        ITEMS.registerSimpleBlockItem(BLOCK);
        BLOCKS.register(bus);ITEMS.register(bus);TYPES.register(bus);
        bus.addListener(UploadPort::capabilities);
        NeoForge.EVENT_BUS.addListener(EventPriority.LOWEST,UploadPort::afterResearch);
        NeoForge.EVENT_BUS.addListener(UploadPort::beforeBreak);
        NeoForge.EVENT_BUS.addListener((ServerStoppedEvent e)->ROUNDS.remove(e.getServer()));
    }
    private static void beforeBreak(BlockEvent.BreakEvent event){
        if(event.getLevel() instanceof ServerLevel world&&event.getState().is(BLOCK.get())
                &&world.getBlockEntity(event.getPos()) instanceof UploadPort port&&port.serial!=null){
            event.setCanceled(true);
            event.getPlayer().displayClientMessage(Component.literal("请原队管理员先暂停、退出托管并解除绑定"),true);
        }
    }
    private static final Map<MinecraftServer,Round> ROUNDS=new IdentityHashMap<>();
    private static final class Round {
        final Map<UUID,List<UUID>> candidates=new TreeMap<>();
        final Set<UUID> allowed=new HashSet<>();
        final List<UploadPort> local=new ArrayList<>();
        int cursor;
    }
    private static Round round(MinecraftServer s){return ROUNDS.computeIfAbsent(s,k->new Round());}
    static void register(Vault.Access a){
        var w=a.server().overworld();
        var rows=a.shared().data.getCompound("ports");
        if(rows.isEmpty()||a.stage().ports()==0)return;
        List<UUID> ids=new ArrayList<>();
        for(String key:rows.getAllKeys()){
            var row=rows.getCompound(key);
            if(row.getBoolean("paused")||!row.hasUUID("serial"))continue;
            BlockPos pos;
            try{pos=BlockPos.of(Long.parseLong(key));}catch(NumberFormatException invalid){continue;}
            if(row.getBoolean("managed")?RemoteWorks.active(w,a.team(),pos):w.hasChunkAt(pos)&&w.shouldTickBlocksAt(pos))
                ids.add(row.getUUID("serial"));
        }
        if(!ids.isEmpty()){ids.sort(UUID::compareTo);round(a.server()).candidates.put(a.team(),ids);}
    }
    static void admit(MinecraftServer server){
        var round=round(server);
        List<UUID> order=new ArrayList<>();
        for(int n=0;n<4;n++)for(var team:round.candidates.values())if(team.size()>n)order.add(team.get(n));
        round.candidates.clear();round.allowed.clear();
        if(order.isEmpty())return;
        for(int i=0;i<Math.min(order.size(),32);i++){
            round.cursor%=order.size();
            round.allowed.add(order.get(round.cursor++));
        }
    }
    private static void afterResearch(ServerTickEvent.Post event){
        var jobs=round(event.getServer()).local;
        try{for(var port:jobs)port.step();}finally{jobs.clear();}
    }
    private static void capabilities(RegisterCapabilitiesEvent e){
        e.registerBlockEntity(Capabilities.EnergyStorage.BLOCK,TYPE.get(),(be,side)->side==Direction.UP?be.power:null);
    }

    private UUID owner,serial;
    private UploadPort(BlockPos pos,BlockState state){super(TYPE.get(),pos,state);}
    @Override protected void saveAdditional(CompoundTag n,HolderLookup.Provider lookup){
        super.saveAdditional(n,lookup);
        if(owner!=null&&serial!=null){n.putUUID("Team",owner);n.putUUID("Serial",serial);}
    }
    @Override protected void loadAdditional(CompoundTag n,HolderLookup.Provider lookup){
        super.loadAdditional(n,lookup);
        owner=n.hasUUID("Team")?n.getUUID("Team"):null;
        serial=n.hasUUID("Serial")?n.getUUID("Serial"):null;
    }
    private static String key(BlockPos p){return Long.toString(p.asLong());}
    /** A claim is required to operate a port, but does not grant its original
     * account, receipt or energy to a stranger. A party change may follow the
     * current owner, including an M4 handoff already verified by the ledger. */
    private boolean belongs(ServerLevel w,UUID team){
        if(!IndustryLedger.same(team,IndustryLedger.deviceOwner(w,worldPosition)))return false;
        if(RemoteWorks.managed(w,worldPosition))
            return RemoteWorks.ownsExternal(w,team,worldPosition,serial);
        UUID registered=owner!=null?owner:IndustryLedger.placer(this);
        return registered==null||IndustryLedger.same(team,registered);
    }
    private void adopt(ServerLevel w){
        if(owner==null||serial==null)return;
        UUID land=IndustryLedger.claim(w,worldPosition);
        if(land==null||IndustryLedger.UNKNOWN_CLAIM.equals(land)||!belongs(w,land))return;
        // Keep the stable private or party ID across joins and captain changes.
        // Only a verified M4 receipt can justify following a different holder.
        if(!IndustryLedger.same(owner,land)){owner=land;setChanged();}
        if(!bound(Vault.publicPage(w.getServer(),owner).getCompound("ports").getCompound(key(worldPosition))))
            IndustryLedger.fetch(w.getServer(),owner,"vault","ports",key(worldPosition),"serial",serial);
    }
    private boolean bound(CompoundTag row){
        return serial!=null&&row.hasUUID("serial")&&serial.equals(row.getUUID("serial"));
    }
    private void release(ServerLevel level){
        if(owner==null||serial==null||!IndustryLedger.active(level.getServer(),owner))return;
        var page=Vault.publicPage(level.getServer(),owner);
        var rows=page.getCompound("ports");
        var row=rows.getCompound(key(worldPosition));
        if(bound(row)&&!row.getBoolean("managed")){
            page.putLong("loss",page.getLong("loss")+row.getInt("energy"));
            rows.remove(key(worldPosition));IndustryLedger.dirty(level.getServer());
        }
    }
    static UploadPort at(ServerPlayer player,BlockPos pos){
        var w=player.serverLevel();
        if(!Vault.main(player)||!w.hasChunkAt(pos)||!w.shouldTickBlocksAt(pos)||!player.canInteractWithBlock(pos,1)
            ||!ClaimAccess.canEdit(player,pos)||!(w.getBlockEntity(pos) instanceof UploadPort port)||port.isRemoved()
            ||!IndustryLedger.owns(w,pos,IndustryLedger.team(player))
            ||!port.belongs(w,IndustryLedger.team(player)))return null;
        port.adopt(w);
        return port;
    }
    static boolean spent(CompoundTag row){
        return row.contains("item")&&row.contains("left")&&row.getInt("left")==0;
    }
    static CompoundTag describe(Vault.Access a,BlockPos pos){
        var out=new CompoundTag();
        var port=at(a.player(),pos);
        if(port==null)return out;
        var rows=a.shared().data.getCompound("ports");
        out.putInt("used",rows.size());out.putInt("max",a.stage().ports());
        var row=rows.getCompound(key(pos));
        if(!port.bound(row)||!IndustryLedger.same(a.team(),port.owner))return out;
        for(String name:List.of("item","target","energy","left","paused","managed","received"))
            if(row.contains(name))out.put(name,row.get(name).copy());
        var active=resolve(a.player().serverLevel(),a.team(),pos,row.getBoolean("managed"));
        // A spent finite grant also sets paused. Show the reason before the generic flag.
        String status=spent(row)?"spent":
            row.getBoolean("paused")?"paused":active==null?"access":
            active.stock.count(active.id)>=row.getInt("target")?"target":
            active.stock.room(active.id)<=0?"full":
            !row.getBoolean("managed")&&port.incoming(active)==null?"belt":
            row.getInt("energy")<20?"power":"running";
        out.putString("status",TEXT+"state."+status);
        return out;
    }
    static String configure(Vault.Access a,BlockPos pos,VaultSync.Request r){
        var p=a.player();
        var port=at(p,pos);
        if(r.source()!=2||port==null||!a.allow(2,AUTO)||a.stage().ports()==0)return TEXT+"denied";
        var rows=Stock.child(a.shared().data,"ports");
        var row=rows.getCompound(key(pos));
        boolean bound=IndustryLedger.same(a.team(),port.owner)&&port.bound(row);
        if(r.action()==VaultSync.RELEASE){
            if(!a.manager()||!bound||row.getBoolean("managed")||RemoteWorks.managed(p.serverLevel(),pos))
                return TEXT+"exit_first";
            if(!row.getBoolean("paused"))return TEXT+"pause_first";
            port.release(p.serverLevel());
            if(rows.contains(key(pos)))return TEXT+"pending";
            port.owner=port.serial=null;port.setChanged();
            p.serverLevel().invalidateCapabilities(pos);
            return TEXT+"released";
        }
        if(r.action()==VaultSync.MANAGED){
            if(r.n()!=0&&r.n()!=1)return TEXT+"denied";
            boolean on=r.n()==1;
            if(!a.manager()||!bound||!RemoteWorks.setManaged(p,pos,on))return TEXT+"check_m4";
            if(on){
                port.owner=Objects.requireNonNullElse(IndustryLedger.ftbTeam(p),a.team());
                port.setChanged();
            }
            row.putBoolean("managed",on);
            row.remove("seen");
            p.serverLevel().invalidateCapabilities(pos);
            a.dirty();return TEXT+(on?"managed":"local");
        }
        if(r.action()==VaultSync.PAUSE){
            if(!bound)return TEXT+"unbound";
            row.putBoolean("paused",true);a.dirty();return TEXT+"paused";
        }
        String id=r.item();
        // A blank destination is unlimited. The current per-item and category
        // quotas are enforced at delivery as well, even if they change later.
        if(r.action()!=VaultSync.PORT||!IDS.containsKey(id)||!Vault.accepts(Vault.item(id).getDefaultInstance())
            ||r.n()<=0||r.n()!=Integer.MAX_VALUE&&r.n()>a.shared().cap(id)||r.extra()<0)return TEXT+"check_limit";
        if(!bound){
            if(rows.contains(key(pos))||rows.size()>=a.stage().ports()||RemoteWorks.managed(p.serverLevel(),pos))
                return TEXT+"no_slot";
            if(port.owner!=null&&!IndustryLedger.same(a.team(),port.owner))return TEXT+"foreign";
            port.owner=Objects.requireNonNullElse(IndustryLedger.ftbTeam(p),a.team());port.serial=UUID.randomUUID();
            row.putUUID("serial",port.serial);
            row.putInt("face",port.getBlockState().getValue(FACE).get3DDataValue());
            rows.put(key(pos),row);port.setChanged();
        }
        row.putUUID("by",p.getUUID());row.putLong("revision",a.revision());
        row.putLong("claim",IndustryLedger.claimEpoch(p.serverLevel(),pos));
        row.putString("item",id);row.putInt("target",r.n());
        row.putInt("left",r.extra()==0?-1:r.extra());row.putInt("received",0);
        row.remove("seen");row.putBoolean("paused",false);
        a.dirty();return TEXT+(r.extra()==0?"saved_auto":"saved_limit");
    }

    private record Intake(ServerLevel world,UUID team,Stock stock,CompoundTag row,String id,int batch,Direction face){
        int space(){
            int left=row.getInt("left"),target=row.getInt("target"),stored=stock.count(id);
            if(batch<=0||left==0||left< -1||stored<0||target<=stored)return 0;
            return VaultRules.intake(batch,stock.room(id),batch,batch*20,target,stored,left==-1?batch:left);
        }
        int charge(int requested,int offered,boolean simulate){
            if(requested<=0||offered<=0)return 0;
            long now=world.getGameTime();
            int used=row.getLong("powerTime")==now?row.getInt("rate"):0;
            int target=Math.min(space(),offered)*20;
            int paid=Math.max(0,Math.min(requested,Math.min(batch-used,target-row.getInt("energy"))));
            if(!simulate&&paid>0){
                row.putLong("powerTime",now);row.putInt("rate",used+paid);
                row.putInt("energy",row.getInt("energy")+paid);IndustryLedger.dirty(world.getServer());
            }
            return paid;
        }
        void advance(){
            long time=world.getGameTime();
            if(time==row.getLong("time")||space()==0||row.getInt("step")>=20)return;
            row.putLong("time",time);row.putInt("step",row.getInt("step")+1);
            IndustryLedger.dirty(world.getServer());
        }
        int payable(int offer){
            if(row.getInt("step")<20)return 0;
            return Math.min(space(),Math.min(offer,row.getInt("energy")/20));
        }
        int receive(int count){
            if(count<=0||payable(count)!=count||!stock.add(id,count))return 0;
            row.putInt("energy",row.getInt("energy")-20*count);
            row.putInt("step",0);row.putLong("time",world.getGameTime());
            long delivered=Math.max(0L,row.getLong("received"));
            row.putLong("received",Math.min(Long.MAX_VALUE-count,delivered)+count);
            int left=row.getInt("left");
            if(left>0){
                row.putInt("left",left-count);
                if(left==count)row.putBoolean("paused",true);
            }
            IndustryLedger.dirty(world.getServer());return count;
        }
    }
    private static Intake resolve(ServerLevel w,UUID team,BlockPos pos,boolean managed){
        if(w==null||team==null||pos==null||w.dimension()!=Level.OVERWORLD||!w.getServer().isSameThread())return null;
        if(managed?!RemoteWorks.active(w,team,pos):
            !w.hasChunkAt(pos)||!w.shouldTickBlocksAt(pos)||RemoteWorks.managed(w,pos))return null;
        var s=w.getServer();
        if(!IndustryLedger.online(s,team)||!IndustryLedger.owns(w,pos,team))return null;
        var page=Vault.publicPage(s,team);
        var row=page.getCompound("ports").getCompound(key(pos));
        if(row.getBoolean("managed")!=managed||row.getBoolean("paused")||!Vault.authorized(s,team,row,AUTO))return null;
        if(managed&&(!row.hasUUID("serial")||!RemoteWorks.ownsExternal(w,team,pos,row.getUUID("serial"))))return null;
        var stage=Vault.stage(s,team);
        String id=row.getString("item");
        if(stage.batch()==0||!IDS.containsKey(id)||!Vault.accepts(Vault.item(id).getDefaultInstance()))return null;
        Direction face=Direction.from3DDataValue(row.getInt("face"));
        if(!managed&&(!(w.getBlockEntity(pos) instanceof UploadPort be)||!be.bound(row)||!IndustryLedger.same(team,be.owner)
            ||!be.belongs(w,team)
            ||be.getBlockState().getValue(FACE)!=face))return null;
        return new Intake(w,team,new Stock(page,stage.team()),row,id,stage.batch(),face);
    }

    private IItemHandler incoming(Intake in){
        BlockPos src=worldPosition.relative(in.face.getOpposite());
        var world=in.world;
        if(!world.hasChunkAt(src)||!world.shouldTickBlocksAt(src)||!ClaimAccess.sameClaim(world,worldPosition,src)
            ||RemoteWorks.managed(world,src)||!(world.getBlockEntity(src) instanceof LineEntity be)||be.face()!=in.face
            ||!BELTS.contains(BuiltInRegistries.BLOCK.getKey(be.getBlockState().getBlock()).toString()))return null;
        var h=world.getCapability(Capabilities.ItemHandler.BLOCK,src,in.face);
        if(h==null||h.getSlots()!=1)return null;
        var stack=h.getStackInSlot(0);
        return Vault.accepts(stack)&&stack.is(Vault.item(in.id))?h:null;
    }
    private Intake local(){
        return !isRemoved()&&level instanceof ServerLevel w&&owner!=null&&serial!=null
            &&w.getServer().isSameThread()&&w.hasChunkAt(worldPosition)&&w.getBlockEntity(worldPosition)==this
            ?resolve(w,owner,worldPosition,false):null;
    }
    private void step(){
        if(level instanceof ServerLevel w)adopt(w);
        var in=local();
        if(in==null)return;
        var belt=incoming(in);
        if(belt==null)return;
        in.advance();
        int available=in.payable(in.batch);
        if(available==0)return;
        var preview=belt.extractItem(0,available,true);
        if(!Vault.accepts(preview)||!preview.is(Vault.item(in.id)))return;
        // Exact native one-slot belt. A real removal is the only source of credit.
        var actual=belt.extractItem(0,preview.getCount(),false);
        if(actual.isEmpty())return;
        if(!Vault.accepts(actual)||!actual.is(Vault.item(in.id))||in.receive(actual.getCount())!=actual.getCount())
            throw new IllegalStateException("Unexpected frontier belt result at "+worldPosition);
    }
    private final IEnergyStorage power=new IEnergyStorage(){
        public boolean canExtract(){return false;}
        public int extractEnergy(int n,boolean simulate){return 0;}
        public boolean canReceive(){return local()!=null;}
        public int getEnergyStored(){var in=local();return in==null?0:in.row.getInt("energy");}
        public int getMaxEnergyStored(){var in=local();return in==null?0:in.batch*20;}
        public int receiveEnergy(int n,boolean simulate){
            var in=local();
            if(in==null||n<=0||!ClaimAccess.sameClaim(in.world,worldPosition,worldPosition.above()))return 0;
            var h=incoming(in);
            return h==null?0:in.charge(n,h.getStackInSlot(0).getCount(),simulate);
        }
    };
    static void remoteTick(ServerLevel world,UUID team,BlockPos pos){
        var in=resolve(world,team,pos,true);
        if(in!=null&&admitted(in)&&in.row.contains("seen")&&in.row.getLong("seen")>=world.getGameTime()-1)in.advance();
    }
    private static boolean admitted(Intake in){
        return in.row.hasUUID("serial")&&round(in.world.getServer()).allowed.contains(in.row.getUUID("serial"));
    }
    static int transfer(ServerLevel world,UUID team,BlockPos pos,Direction side,String key,int amount,boolean simulate){
        if(amount<=0||side==null||key==null)return 0;
        var in=resolve(world,team,pos,true);
        if(in==null)return 0;
        if(side==Direction.UP&&(key.equals("FE")||key.equals("frontier:fe"))){
            if(!in.row.contains("seen")||in.row.getLong("seen")<world.getGameTime()-1)return 0;
            return in.charge(amount,in.row.getInt("offered"),simulate);
        }
        if(!key.equals(in.id)||side!=in.face.getOpposite()||in.space()==0)return 0;
        if(!simulate){
            in.row.putLong("seen",world.getGameTime());
            in.row.putInt("offered",Math.min(in.batch,amount));
            IndustryLedger.dirty(world.getServer());
        }
        if(!admitted(in))return 0;
        int n=in.payable(amount);
        return simulate?n:in.receive(n);
    }
}
