package dev.frontier.vault;

import dev.frontier.core.IndustryLedger;
import java.util.*;
import java.util.concurrent.ThreadLocalRandom;
import java.util.function.BiConsumer;
import net.minecraft.core.BlockPos;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.chat.Component;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.inventory.AbstractContainerMenu;
import net.minecraft.world.item.Item;
import net.neoforged.bus.api.IEventBus;
import net.neoforged.neoforge.common.NeoForge;
import net.neoforged.neoforge.event.entity.player.PlayerEvent;
import net.neoforged.neoforge.event.tick.ServerTickEvent;
import net.neoforged.neoforge.event.server.ServerStoppedEvent;
import net.neoforged.neoforge.event.server.ServerStoppingEvent;
import net.neoforged.neoforge.network.PacketDistributor;
import net.neoforged.neoforge.network.event.RegisterPayloadHandlersEvent;

import static dev.frontier.vault.VaultRules.*;

final class VaultSync {
    static final int OPEN=0, CLOSE=1, BUILD_FROM=2, DEPOSIT=3, BOX=4, WITHDRAW=5, DONATE=6,
        LIMITS=7, CATEGORY=8, GRANT=9, PORT=10, MANAGED=11, PAUSE=12, RELEASE=13, OPEN_CRAFT=14, STUDY_FROM=15,
        DEPOSIT_ALL=16;
    record Request(long token,int action,int source,String item,int n,int extra) implements CustomPacketPayload {
        static final Type<Request> ID=new Type<>(ResourceLocation.fromNamespaceAndPath("frontier","vault_use"));
        static final StreamCodec<RegistryFriendlyByteBuf,Request> CODEC=StreamCodec.of(
            (b,p)->{b.writeLong(p.token);b.writeByte(p.action);b.writeByte(p.source);
                b.writeUtf(p.item,80);b.writeInt(p.n);b.writeInt(p.extra);},
            b->new Request(b.readLong(),b.readUnsignedByte(),b.readUnsignedByte(),b.readUtf(80),b.readInt(),b.readInt()));
        public Type<Request> type(){return ID;}
    }
    record Snapshot(CompoundTag tag) implements CustomPacketPayload {
        static final Type<Snapshot> ID=new Type<>(ResourceLocation.fromNamespaceAndPath("frontier","vault_state"));
        static final StreamCodec<RegistryFriendlyByteBuf,Snapshot> CODEC=StreamCodec.of(
            (b,p)->b.writeNbt(p.tag),b->new Snapshot(b.readNbt()));
        public Type<Snapshot> type(){return ID;}
    }
    static void init(IEventBus bus){
        bus.addListener(VaultSync::register);
        NeoForge.EVENT_BUS.addListener(VaultSync::tick);
        NeoForge.EVENT_BUS.addListener(VaultSync::logout);
        NeoForge.EVENT_BUS.addListener(VaultSync::dimension);
        NeoForge.EVENT_BUS.addListener(VaultSync::respawn);
        NeoForge.EVENT_BUS.addListener(VaultSync::stopping);
        NeoForge.EVENT_BUS.addListener((ServerStoppedEvent e)->users.clear());
        NeoForge.EVENT_BUS.addListener(VaultMoves::touched);
    }
    private static void register(RegisterPayloadHandlersEvent event){
        var registrar=event.registrar("3");
        VaultCraftMenu.register(registrar);
        registrar.playToServer(Request.ID,Request.CODEC,(r,ctx)->{
            if(ctx.player() instanceof ServerPlayer p)request(p,r);
        }).playToClient(Snapshot.ID,Snapshot.CODEC,(s,ctx)->clientReceiver.accept(ctx.player(),s.tag));
    }
    // Client fields are keyed by the local player instance to avoid carrying data between saves.
    static BiConsumer<Player,CompoundTag> clientReceiver=VaultSync::receive;
    private static Player viewer;
    private static CompoundTag view=new CompoundTag();
    static CompoundTag delta(CompoundTag previous,CompoundTag next){return VaultWire.delta(previous,next);}
    static CompoundTag applyDelta(CompoundTag previous,CompoundTag sent){return VaultWire.apply(previous,sent);}
    static CompoundTag receive(Player player,CompoundTag data){
        view=applyDelta(viewer==player?view:null,data);
        viewer=player;
        return view;
    }
    static boolean loaded(Player p){
        return p!=null&&p==viewer&&view.getBoolean("ready")&&p.level().dimension().location().toString().equals(view.getString("dimension"));
    }
    static int preview(Player p,int source,Item item,int right){
        if(!loaded(p)||!applicable(right,Vault.key(item))||source<1||source>2)return 0;
        var data=view.getCompound("s"+source);
        if((data.getInt("rights")&right)!=right)return 0;
        int n=data.getCompound("available").getInt(Vault.key(item));
        return n;
    }
    static int source(Player p){
        if(!(p instanceof ServerPlayer sp)){
            int src=loaded(p)?view.getInt("selected"):0;
            return (view.getCompound("s"+src).getInt("rights")&CONSTRUCT)!=0?src:0;
        }
        var state=users.get(sp);
        if(state==null||state.selected==0)return 0;
        var a=Vault.access(sp);
        return state.valid(a)&&a.allow(state.selected,CONSTRUCT)?state.selected:0;
    }
    // A shared selection is not a grant. Resolve each use independently against the live ACL.
    private static int researchSource(Vault.Access a,int src){
        if(src==0||!Vault.main(a.player())||!a.allow(src,STUDY))return 0;
        // Public research supply unlocks at A1 after D03.
        return src==2&&a.stage().pay()==0?0:src;
    }
    static int researchSource(ServerPlayer player){
        var state=users.get(player);
        if(state==null||state.selected==0)return 0;
        var a=Vault.access(player);
        return state.valid(a)?researchSource(a,state.selected):0;
    }

    private static final Map<ServerPlayer,Session> users=new WeakHashMap<>();
    static final class Session {
        final UUID team;
        final long epoch,revision,acl;
        final ServerLevel level;
        final int rights;
        AbstractContainerMenu menu;
        BlockPos pos;
        UploadPort port;
        long token;
        boolean dirty;
        int selected,expires,state,craftSource,opened=-1;
        CompoundTag last;
        Session(Vault.Access a){
            level=a.player().serverLevel();team=a.team();revision=a.revision();
            epoch=IndustryLedger.epoch(a.server(),team);
            acl=a.shared().data.getLong("acl");rights=a.rights();
        }
        boolean valid(Vault.Access a){
            return a!=null&&a.team().equals(team)&&a.revision()==revision&&a.player().serverLevel()==level
                &&epoch==IndustryLedger.epoch(a.server(),team)&&acl==a.shared().data.getLong("acl")&&a.rights()==rights;
        }
        boolean current(Vault.Access a){return valid(a)&&users.get(a.player())==this;}
        boolean usable(ServerPlayer p){
            return menu==p.containerMenu&&expires>p.getServer().getTickCount()&&menu.stillValid(p)
                &&menu.getCarried().isEmpty()&&(pos==null||port!=null&&UploadPort.at(p,pos)==port);
        }
        void close(){pos=null;port=null;menu=null;token=0;dirty=true;}
        void renew(ServerPlayer p){
            token=ThreadLocalRandom.current().nextLong(1,Long.MAX_VALUE);
            expires=p.getServer().getTickCount()+1200;
        }
    }
    private static void logout(PlayerEvent.PlayerLoggedOutEvent e){
        if(e.getEntity() instanceof ServerPlayer p)disconnect(p);
    }
    private static void stopping(ServerStoppingEvent e){
        // stopServer saves all players before disconnecting them.
        for(var p:List.copyOf(e.getServer().getPlayerList().getPlayers())){
            if(p.containerMenu instanceof VaultCraftMenu)disconnect(p);
        }
    }
    private static void disconnect(ServerPlayer p){
        users.remove(p);
        if(p.containerMenu instanceof VaultCraftMenu menu)menu.beforeLogout(p);
    }
    private static void dimension(PlayerEvent.PlayerChangedDimensionEvent e){if(e.getEntity() instanceof ServerPlayer p)invalidate(p);}
    private static void respawn(PlayerEvent.PlayerRespawnEvent e){
        // Vanilla may reuse the old entity id. The client's new player has no patch baseline.
        if(e.getEntity() instanceof ServerPlayer p)invalidate(p);
    }
    private static void invalidate(ServerPlayer p){
        if(users.remove(p)!=null)PacketDistributor.sendToPlayer(p,new Snapshot(new CompoundTag()));
    }
    private static Session session(Vault.Access a){
        var s=users.get(a.player());
        if(s==null||!s.valid(a)){s=new Session(a);users.put(a.player(),s);}
        return s;
    }
    private static void tick(ServerTickEvent.Pre event){
        var server=event.getServer();
        if(!server.tickRateManager().runsNormally())return;
        Set<UUID> teams=new HashSet<>();
        for(var p:server.getPlayerList().getPlayers()){
            var a=Vault.access(p);
            if(a==null){invalidate(p);continue;}
            var s=session(a);
            if(teams.add(a.team())){
                Vault.checkRevision(a);
                UploadPort.register(a);
            }
            boolean force=s.last==null;
            if(s.selected!=0&&!a.allow(s.selected,CONSTRUCT)&&researchSource(a,s.selected)==0){
                s.selected=0;force=true;
            }
            if(s.menu!=null&&!s.usable(p)){s.close();force=true;}
            if(p.containerMenu instanceof VaultCraftMenu craft&&server.getTickCount()%5==0)craft.refresh(a);
            if(force||s.dirty||server.getTickCount()%20==0)send(a,s,false,"",force);
        }
        UploadPort.admit(server);
    }
    static CompoundTag page(Vault.Access a,int src,boolean detail){
        return page(a,src,detail,false);
    }
    /** Outside a terminal only build, research and quest previews read this channel.
     * The crafting menu requests a separate non-detail page with the full available catalog. */
    private static CompoundTag page(Vault.Access a,int src,boolean detail,boolean preview){
        var out=new CompoundTag();
        var stock=a.stock(src);
        int rights=src==1?(stock.size.total()>0?ALL:VIEW|TAKE):Vault.main(a.player())&&stock.size.total()>0?a.rights():0;
        if(!Vault.main(a.player()))rights&=~(STUDY|QUEST);
        out.putInt("rights",rights);
        if((rights&(TAKE|CONSTRUCT))!=0)out.putInt("credit",a.burst(src));
        int allowed=preview?rights&(CONSTRUCT|STUDY|QUEST):rights;
        if((allowed&(TAKE|CONSTRUCT|STUDY|QUEST|VIEW))!=0)out.put("available",stock.available(allowed));
        if(!preview&&(rights&VIEW)!=0){
            out.putLong("used",stock.totalLong(-1));
            out.putInt("types",stock.data.getCompound("stock").size());
        }
        if(detail&&(rights&VIEW)!=0){
            for(String type:List.of("stock","keep","held","cap"))out.put(type,stock.data.getCompound(type).copy());
            for(int i=0;i<3;i++)out.putInt("limit"+i,stock.groupLimit(i));
        }
        return out;
    }
    private static void send(Vault.Access a,Session session,boolean open,String message,boolean force){
        var p=a.player();
        var tag=new CompoundTag();
        tag.putBoolean("ready",true);tag.putString("dimension",p.level().dimension().location().toString());
        tag.putInt("selected",a.allow(session.selected,CONSTRUCT)?session.selected:0);
        tag.putInt("studySelected",researchSource(a,session.selected));
        tag.putString("tier",a.stage().name());
        boolean detail=session.menu!=null;
        tag.put("s1",page(a,1,detail,!detail));tag.put("s2",page(a,2,detail,!detail));
        if(session.menu!=null){
            tag.putLong("token",session.token);
            tag.putBoolean("main",Vault.main(p));
            tag.putString("team",a.team().toString().substring(0,8));
            var box=VaultMoves.box(p);
            if(box!=null){
                tag.put("box",VaultMoves.contents(box));
                session.state=session.menu.getStateId();
                tag.putInt("state",session.state);
            }
            if(a.manager()&&a.allow(2,VIEW)){
                var people=new CompoundTag();
                for(var other:a.server().getPlayerList().getPlayers()){
                    if(people.size()>=64)break;
                    if(!IndustryLedger.member(other,a.team())||IndustryLedger.manager(other,a.team()))continue;
                    var member=new CompoundTag();
                    member.putString("name",other.getGameProfile().getName());
                    member.putInt("rights",Vault.granted(a.shared().data,other.getUUID(),a.revision()));
                    people.put(other.getUUID().toString(),member);
                }
                for(String id:a.shared().data.getCompound("grants").getAllKeys()){
                    if(people.size()>=64||people.contains(id))continue;
                    UUID who;
                    try{who=UUID.fromString(id);}catch(IllegalArgumentException e){continue;}
                    if(!IndustryLedger.member(a.server(),who,a.team())||IndustryLedger.manager(a.server(),who,a.team()))continue;
                    var member=new CompoundTag();
                    member.putString("name",id.substring(0,8));
                    member.putInt("rights",Vault.granted(a.shared().data,who,a.revision()));
                    people.put(id,member);
                }
                tag.put("people",people);
            }
            if(session.pos!=null)tag.put("port",UploadPort.describe(a,session.pos));
        }
        if(open)tag.putBoolean("open",true);
        if(open&&session.craftSource!=0)tag.putInt("craftSource",session.craftSource);
        if(!message.isEmpty())tag.putString("message",message);
        session.dirty=false;
        var previous=session.last;
        if(!force&&tag.equals(previous))return;
        // A changed ACL/team/dimension always gets a new Session. Switching views
        // also starts a clean baseline so an old public warehouse never leaks into it.
        boolean reset=open||previous==null||detail!=previous.contains("token")
            ||!tag.getString("tier").equals(previous.getString("tier"))
            ||tag.getInt("selected")!=previous.getInt("selected")
            ||tag.getInt("studySelected")!=previous.getInt("studySelected");
        var packet=delta(reset?null:previous,tag);
        session.last=tag;
        PacketDistributor.sendToPlayer(p,new Snapshot(packet));
    }
    static void open(ServerPlayer p,BlockPos pos){open(p,pos,0);}
    static void back(ServerPlayer p,int source){
        p.closeContainer();
        p.inventoryMenu.broadcastChanges();
        open(p,null,source);
    }
    private static void open(ServerPlayer p,BlockPos pos,int craftSource){
        var a=Vault.access(p);
        if(a==null){p.displayClientMessage(Component.literal("用材料仓要处于生存模式并加入 FTB 队伍"),true);return;}
        var s=session(a);
        if((craftSource==0&&s.opened==p.getServer().getTickCount())||!p.containerMenu.getCarried().isEmpty())return;
        if(pos!=null&&(UploadPort.at(p,pos)==null||!a.allow(2,AUTO)||a.stage().ports()==0)){
            p.displayClientMessage(Component.translatable(UploadPort.TEXT+"unlock"),true);return;
        }
        if(p.containerMenu!=p.inventoryMenu&&VaultMoves.box(p)==null){
            p.displayClientMessage(Component.literal("请在主世界打开有权使用的箱子或木桶"),true);
            return;
        }
        s.opened=p.getServer().getTickCount();s.menu=p.containerMenu;s.pos=pos;s.craftSource=craftSource;
        s.port=pos==null?null:UploadPort.at(p,pos);
        s.renew(p);send(a,s,true,"",true);
    }
    private static void request(ServerPlayer p,Request r){
        if(r.action==OPEN){open(p,null);return;}
        var s=users.get(p);
        if(s==null||s.menu==null||s.token!=r.token)return;
        if(r.action==CLOSE){s.close();return;}
        var a=Vault.access(p);
        if(!s.valid(a)||!s.usable(p)){invalidate(p);return;}
        s.renew(p); // consume before any external mutation
        String message;
        if(r.action==OPEN_CRAFT){
            if(a.mine().size.total()==0)message="完成 D01 后解锁仓内合成";
            else if(!VaultCraftMenu.allowed(a,r.source))message="这个仓还没解锁，或你没有取出权限";
            else if(p.containerMenu!=p.inventoryMenu&&VaultMoves.box(p)==null)message="箱子界面已失效，请重新打开材料仓";
            else if(!VaultCraftMenu.leaveInventory(p))message="背包空间不足，请先清空背包界面的合成格";
            else{
                s.close();
                VaultCraftMenu.open(a,s,r.source);
                return;
            }
        }else if(r.action==BUILD_FROM){
            if(r.source==0){s.selected=0;message="已改用背包";}
            else if(a.allow(r.source,CONSTRUCT)){
                s.selected=r.source;
                message=researchSource(a,s.selected)>0?"施工和科研都用此仓":"已选定施工用的仓";
            }
            else message="你没有这个仓的施工权限";
        }else if(r.action==STUDY_FROM){
            if(r.source==2&&researchSource(a,2)==2&&!a.allow(2,CONSTRUCT)){
                s.selected=2;
                message="科研可用公仓，施工仍用背包";
            }else message="未解锁或没有公仓科研权限";
        }else if(r.action==GRANT){
            UUID who;
            try{who=UUID.fromString(r.item);}catch(IllegalArgumentException e){who=null;}
            message=Vault.grant(a,who,r.n)?"权限已更新，原来的代交已停用":"不能授权给这个人";
            if(!s.valid(a)){
                var next=session(a);
                next.menu=s.menu;next.renew(p);s=next;
            }
        }else if(r.action>=PORT&&r.action<=RELEASE){
            message=s.pos!=null?UploadPort.configure(a,s.pos,r):UploadPort.TEXT+"on_site";
        }else if(r.action==BOX&&r.extra!=s.state)message="箱子内容变了，请再确认一次";
        else message=VaultMoves.apply(a,r,s.state);
        send(a,s,false,message,true);
    }
    private VaultSync(){}
}
