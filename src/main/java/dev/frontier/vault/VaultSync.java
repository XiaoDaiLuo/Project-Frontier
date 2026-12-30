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
        LIMITS=7, CATEGORY=8, GRANT=9, PORT=10, MANAGED=11, PAUSE=12, RELEASE=13, OPEN_CRAFT=14;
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
        NeoForge.EVENT_BUS.addListener(VaultSync::stopping);
        NeoForge.EVENT_BUS.addListener((ServerStoppedEvent e)->users.clear());
        NeoForge.EVENT_BUS.addListener(VaultMoves::touched);
    }
    private static void register(RegisterPayloadHandlersEvent event){
        var registrar=event.registrar("2");
        VaultCraftMenu.register(registrar);
        registrar.playToServer(Request.ID,Request.CODEC,(r,ctx)->{
            if(ctx.player() instanceof ServerPlayer p)request(p,r);
        }).playToClient(Snapshot.ID,Snapshot.CODEC,(s,ctx)->clientReceiver.accept(ctx.player(),s.tag));
    }
    // Client fields are keyed by the local player instance to avoid carrying data between saves.
    static BiConsumer<Player,CompoundTag> clientReceiver=VaultSync::receive;
    private static Player viewer;
    private static CompoundTag view=new CompoundTag();
    static void receive(Player player,CompoundTag data){viewer=player;view=data;}
    static boolean loaded(Player p){
        return p!=null&&p==viewer&&view.getBoolean("ready")&&p.level().dimension().location().toString().equals(view.getString("dimension"));
    }
    static int preview(Player p,int source,Item item,int right){
        if(!loaded(p)||!applicable(right,Vault.key(item))||source<1||source>2)return 0;
        var data=view.getCompound("s"+source);
        if((data.getInt("rights")&right)!=right)return 0;
        int n=data.getCompound("available").getInt(Vault.key(item));
        return right==CONSTRUCT?Math.min(data.getInt("credit"),n):n;
    }
    static int source(Player p){
        if(!(p instanceof ServerPlayer sp))return loaded(p)?view.getInt("selected"):0;
        var state=users.get(sp);
        if(state==null||state.selected==0)return 0;
        var a=Vault.access(sp);
        return state.valid(a)&&a.allow(state.selected,CONSTRUCT)?state.selected:0;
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
        void close(){pos=null;port=null;menu=null;token=0;}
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
    private static void invalidate(ServerPlayer p){
        if(users.remove(p)!=null)PacketDistributor.sendToPlayer(p,new Snapshot(new CompoundTag()));
    }
    private static Session session(Vault.Access a){
        var s=users.get(a.player());
        if(s==null||!s.valid(a)){s=new Session(a);users.put(a.player(),s);}
        return s;
    }
    private static boolean credit(CompoundTag data){
        if(Stock.credit(data)>=BURST)return false;
        int t=data.getInt("refill")+1;
        if(t>=5){Stock.restore(data,1);t=0;}
        data.putInt("refill",t);
        return true;
    }
    private static void tick(ServerTickEvent.Pre event){
        var server=event.getServer();
        if(!server.tickRateManager().runsNormally())return;
        Set<UUID> teams=new HashSet<>();
        for(var p:server.getPlayerList().getPlayers()){
            var a=Vault.access(p);
            if(a==null){invalidate(p);continue;}
            var s=session(a);
            var mine=a.mine().data;
            var shared=a.shared().data;
            boolean changed=credit(mine);
            if(mine.getInt("cool")>0){mine.putInt("cool",mine.getInt("cool")-1);changed=true;}
            if(teams.add(a.team())){
                changed|=credit(shared);
                Vault.checkRevision(a);
                UploadPort.register(a);
            }
            if(changed)a.dirty();
            boolean force=s.last==null;
            if(s.selected!=0&&!a.allow(s.selected,CONSTRUCT)){s.selected=0;force=true;}
            if(s.menu!=null&&!s.usable(p)){s.close();force=true;}
            if(p.containerMenu instanceof VaultCraftMenu craft&&server.getTickCount()%5==0)craft.refresh(a);
            if(force||server.getTickCount()%20==0)send(a,s,false,"",force);
        }
        UploadPort.admit(server);
    }
    static CompoundTag page(Vault.Access a,int src,boolean detail){
        var out=new CompoundTag();
        var stock=a.stock(src);
        int rights=src==1?(stock.size.total()>0?ALL:VIEW|TAKE):Vault.main(a.player())&&stock.size.total()>0?a.rights():0;
        if(!Vault.main(a.player()))rights&=~(STUDY|QUEST);
        out.putInt("rights",rights);
        if((rights&(TAKE|CONSTRUCT))!=0)out.putInt("credit",a.burst(src));
        if((rights&(TAKE|CONSTRUCT|STUDY|QUEST|VIEW))!=0){
            var available=new CompoundTag();
            for(String key:stock.data.getCompound("stock").getAllKeys())if(applicable(rights,key)){
                int n=stock.spendable(key);
                if(n>0)available.putInt(key,n);
            }
            out.put("available",available);
        }
        if(detail&&(rights&VIEW)!=0){
            for(String type:List.of("stock","keep","held","cap"))out.put(type,stock.data.getCompound(type).copy());
            for(int i=0;i<3;i++)out.putInt("limit"+i,stock.groupLimit(i));
            out.putInt("used",stock.total(-1));
        }
        return out;
    }
    private static void send(Vault.Access a,Session session,boolean open,String message,boolean force){
        var p=a.player();
        var tag=new CompoundTag();
        tag.putBoolean("ready",true);tag.putString("dimension",p.level().dimension().location().toString());
        tag.putInt("selected",session.selected);
        tag.putString("tier",a.stage().name());
        tag.put("s1",page(a,1,session.menu!=null));tag.put("s2",page(a,2,session.menu!=null));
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
        if(!force&&tag.equals(session.last))return;
        session.last=tag;
        var packet=tag.copy();
        if(open)packet.putBoolean("open",true);
        if(open&&session.craftSource!=0)packet.putInt("craftSource",session.craftSource);
        if(!message.isEmpty())packet.putString("message",message);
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
        if(a==null){p.displayClientMessage(Component.literal("材料仓需要可核验的生存玩家和团队"),true);return;}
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
            if(a.mine().size.total()==0)message="交清 D01 后解锁仓内合成";
            else if(!VaultCraftMenu.allowed(a,r.source))message="该仓尚未解锁或没有取包权限";
            else if(p.containerMenu!=p.inventoryMenu&&VaultMoves.box(p)==null)message="箱页已失效，请重新开仓";
            else if(!VaultCraftMenu.leaveInventory(p))message="背包空间不足，请先清空背包中的合成格";
            else{
                s.close();
                VaultCraftMenu.open(a,s,r.source);
                return;
            }
        }else if(r.action==BUILD_FROM){
            if(r.source==0||a.allow(r.source,CONSTRUCT)){s.selected=r.source;message="已选择施工来源";}
            else message="没有该来源的施工权限";
        }else if(r.action==GRANT){
            UUID who;
            try{who=UUID.fromString(r.item);}catch(IllegalArgumentException e){who=null;}
            message=Vault.grant(a,who,r.n)?"已更新权限，旧委托停用":"不可授权";
            if(!s.valid(a)){
                var next=session(a);
                next.menu=s.menu;next.renew(p);s=next;
            }
        }else if(r.action>=PORT){
            message=s.pos!=null?UploadPort.configure(a,s.pos,r):UploadPort.TEXT+"on_site";
        }else if(r.action==BOX&&r.extra!=s.state)message="箱页已更新，请再次确认";
        else message=VaultMoves.apply(a,r,s.state);
        send(a,s,false,message,true);
    }
    private VaultSync(){}
}
