package dev.frontier.research;

import dev.frontier.core.IndustryLedger;
import dev.frontier.research.BenchActions.Command;
import dev.frontier.research.ResearchRules.*;
import java.util.*;
import net.minecraft.nbt.*;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.chat.Component;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.SimpleMenuProvider;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.inventory.AbstractContainerMenu;
import net.minecraft.world.item.ItemStack;
import net.neoforged.neoforge.network.PacketDistributor;
import net.neoforged.neoforge.network.event.RegisterPayloadHandlersEvent;
import static dev.frontier.research.ResearchRules.*;

/** No client-writable slots. A submission refers only to a server quote for this menu and project. */
final class ResearchMenu extends AbstractContainerMenu {
    record Input(int window,long token,int sequence,int command,int index,int row,int limit,int aux,long quote) implements CustomPacketPayload {
        static final Type<Input> ID=new Type<>(ResourceLocation.fromNamespaceAndPath("frontier","trial_click"));
        static final StreamCodec<RegistryFriendlyByteBuf,Input> CODEC=StreamCodec.of((b,m)->{
            b.writeInt(m.window);b.writeLong(m.token);b.writeInt(m.sequence);b.writeByte(m.command);
            b.writeByte(m.index);b.writeByte(m.row);b.writeInt(m.limit);b.writeInt(m.aux);b.writeLong(m.quote);
        },b->new Input(b.readInt(),b.readLong(),b.readInt(),b.readUnsignedByte(),b.readByte(),b.readByte(),b.readInt(),b.readInt(),b.readLong()));
        public Type<Input> type(){return ID;}
    }
    record View(int window,CompoundTag data) implements CustomPacketPayload {
        static final Type<View> ID=new Type<>(ResourceLocation.fromNamespaceAndPath("frontier","trial_view"));
        static final StreamCodec<RegistryFriendlyByteBuf,View> CODEC=StreamCodec.of(
            (b,m)->{b.writeInt(m.window);b.writeNbt(m.data);},b->new View(b.readInt(),b.readNbt()));
        public Type<View> type(){return ID;}
    }
    static void network(RegisterPayloadHandlersEvent e){
        var reg=e.registrar("2");
        reg.playToServer(Input.ID,Input.CODEC,(m,ctx)->{
            if(!(ctx.player() instanceof ServerPlayer p))return;
            if(m.command==Command.OPEN.ordinal()){
                if(p.containerMenu instanceof ResearchMenu||!p.containerMenu.getCarried().isEmpty()||!p.isAlive())return;
                long tick=p.serverLevel().getGameTime();
                var data=p.getPersistentData();
                if(data.getLong("frontier:researchOpen")==tick+1)return;
                data.putLong("frontier:researchOpen",tick+1);
                show(p,null,at(m.index));
            }else if(p.containerMenu instanceof ResearchMenu menu)menu.handle(p,m);
        });
        reg.playToClient(View.ID,View.CODEC,(m,ctx)->{
            if(m.data!=null&&ctx.player().containerMenu instanceof ResearchMenu menu&&menu.containerId==m.window)
                menu.snapshot=m.data;
        });
    }
    static void show(ServerPlayer p,TrialBench bench,Node focus){
        UUID team=IndustryLedger.team(p);
        if(team==null){p.displayClientMessage(Component.literal("要先有 FTB 队伍才能做科研"),true);return;}
        var book=new ResearchBook(p.serverLevel().getServer(),team);
        book.settle();
        book.checkFirst(p);
        BenchWork w=bench==null?null:bench.access(p);
        if(bench!=null&&w==null)return;
        Node chosen=focus!=null?focus:w==null?null:w.target();
        if(chosen==null||focus==null&&book.has(chosen.code()))chosen=suggest(book);
        Node selected=chosen;
        p.openMenu(new SimpleMenuProvider((id,inv,player)->new ResearchMenu(id,p,book,bench,selected),
                Component.literal("试验台")),buf->{});
    }
    private static Node suggest(ResearchBook b){
        if(!b.has("M0"))return NODES.get("M0");
        for(Node n:ALL)if(n.delivery()&&b.open(n))return n;
        for(Node n:ALL)if(b.open(n))return n;
        return NODES.get("D01");
    }
    private ServerPlayer player;
    private TrialBench bench;
    private UUID team;
    private Node selected;
    private long token,epoch,revision,step,noticeUntil,quoteId,consumed;
    // Keep a few recent previews so materials arriving by belt do not invalidate
    // a click already in transit. A successful click cannot be replayed.
    private final LinkedHashMap<Long,CompoundTag> quotes=new LinkedHashMap<>();
    private int sequence,sendIn,clicks;
    private String message="";
    private CompoundTag sent;
    CompoundTag snapshot=new CompoundTag();
    ResearchMenu(int id){super(Research.MENU.get(),id);}
    private ResearchMenu(int id,ServerPlayer p,ResearchBook book,TrialBench bench,Node n){
        this(id);player=p;this.bench=bench;selected=n;team=book.team;
        token=UUID.randomUUID().getLeastSignificantBits();
        epoch=IndustryLedger.epoch(book.server,team);revision=IndustryLedger.revision(book.server,team);
    }
    @Override public boolean stillValid(Player p){
        if(player==null)return p.level().isClientSide;
        var server=player.serverLevel().getServer();
        return p==player&&p.isAlive()&&team.equals(IndustryLedger.team(player))&&epoch==IndustryLedger.epoch(server,team)
                &&revision==IndustryLedger.revision(server,team)&&(bench==null||bench.access(player)!=null);
    }
    @Override public ItemStack quickMoveStack(Player p,int i){return ItemStack.EMPTY;}
    private void handle(ServerPlayer p,Input m){
        if(p!=player||m.window!=containerId||m.token!=token||m.sequence<=sequence||m.command>=Command.values().length||
                m.limit<0||m.limit>2048||!stillValid(p)||!getCarried().isEmpty())return;
        long now=p.serverLevel().getGameTime();
        if(step!=now){step=now;clicks=0;}
        if(++clicks>10)return;
        sequence=m.sequence;
        Node node=at(m.index);
        if(node==null)return;
        Command op=Command.values()[m.command];
        if(op==Command.PICK){selected=node;message="";quotes.clear();}
        else{
            if(bench==null||node!=selected)return;
            BenchWork w=bench.access(p);
            if(w==null)return;
            w.book.checkFirst(p);
            var actions=new BenchActions(p,bench,w,node);
            if(op==Command.SUBMIT){
                if(m.quote<=consumed)return;
                CompoundTag preview=quotes.get(m.quote);
                if(preview==null)message="清单已更新，请按新数量提交";
                else{
                    consumed=quoteId;
                    quotes.clear();
                    message=actions.submit(preview);
                }
            }else switch(op){
                case MARK,CHUCK,HEAD,MODE,QUEUE,CLEAR_QUEUE,OFFSITE,RELEASE->{
                    quotes.clear();
                    message=actions.execute(op,m.row,0,m.aux);
                    if(BenchActions.DONE.equals(message))message="";
                }
                default->{return;}
            }
            noticeUntil=now+80;
            if(op==Command.RELEASE&&bench.access(p)==null){p.closeContainer();return;}
        }
        send(true);
    }
    @Override public void broadcastChanges(){
        super.broadcastChanges();
        if(player!=null&&player.containerMenu==this&&--sendIn<=0)send(false);
    }
    private void send(boolean force){
        sendIn=10;
        if(!stillValid(player))return;
        var b=new ResearchBook(player.serverLevel().getServer(),team);
        if(!b.root.getBoolean("lot"))b.checkFirst(player);
        var w=bench==null?null:bench.access(player);
        if(w!=null)w.migrateBatch();
        if(player.serverLevel().getGameTime()>=noticeUntil)message="";
        CompoundTag t=new CompoundTag();
        t.putLong("token",token);t.putString("focus",selected.code());t.putString("notice",message);
        if(b.root.contains("pending"))t.putString("notice","已收下材料，正在保存团队进度");
        t.putBoolean("local",w!=null);t.putBoolean("manager",IndustryLedger.manager(player,team));
        byte[] flags=new byte[ALL.size()];
        for(int i=0;i<flags.length;i++){
            var n=ALL.get(i);
            flags[i]=(byte)(b.has(n.code())?2:b.missing(n).isEmpty()?1:0);
        }
        t.putByteArray("flags",flags);
        t.putBoolean("witness",b.witnessed(selected));t.putString("missing",b.missing(selected));
        t.putBoolean("lot",b.root.getBoolean("lot"));
        for(String k:selected.samples().keySet()){
            t.putInt("left"+k,b.need(selected,k));t.putInt("busy"+k,b.busy(selected.owner(k),k));
        }
        if(w!=null){
            var preview=new BenchActions(player,bench,w,selected).preview();
            if(!preview.equals(quotes.get(quoteId))){
                quotes.put(++quoteId,preview);
                while(quotes.size()>4)quotes.pollFirstEntry();
            }
            t.putLong("quoteId",quoteId);
            t.put("quote",preview);
            var details=new CompoundTag();
            for(String field:List.of("target","kind","batch","fe","elapsed","duration","read","intake","next",
                    "chuck","head","mode","remote")){
                Tag value=w.t.get(field);
                if(value!=null)details.put(field,value.copy());
            }
            details.putInt("inputW",w.watts());
            details.putString("status",w.status());
            t.put("bench",details);
        }else t.put("quote",BenchActions.preview(b,selected));
        if(force||!t.equals(sent)){
            sent=t;PacketDistributor.sendToPlayer(player,new View(containerId,t));
        }
    }
}
