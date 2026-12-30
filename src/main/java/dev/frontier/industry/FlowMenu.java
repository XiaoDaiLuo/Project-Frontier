package dev.frontier.industry;

import dev.frontier.grid.ClaimAccess;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.SimpleMenuProvider;
import net.minecraft.world.entity.player.*;
import net.minecraft.world.inventory.*;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.block.Block;

/** Passive view of an individual pipe or belt. The server sends deltas to this viewer only. */
public final class FlowMenu extends AbstractContainerMenu {
    public static final int SECONDS=FlowTrace.WIDTH;
    private static final int STOCK=SECONDS*2,STATE=STOCK+2,SIZE=STATE+1,END=SIZE+1;
    private final SimpleContainerData fields=new SimpleContainerData(END+1);
    public final LineBlock kind;
    public final BlockPos pos;
    private final LineEntity source;
    private final ServerPlayer viewer;
    private long last=-1;

    static void open(ServerPlayer player,BlockPos pos){
        if(!ClaimAccess.canEdit(player,pos)||!player.serverLevel().shouldTickBlocksAt(pos)||
            !player.canInteractWithBlock(pos,1.0)||!(player.level().getBlockEntity(pos) instanceof LineEntity line)||line.isRemoved())return;
        player.openMenu(new SimpleMenuProvider((id,bag,p)->new FlowMenu(id,line.kind,line.getBlockPos(),line,player),
            Component.literal("流量记录")),buf->{buf.writeBlockPos(pos);buf.writeVarInt(BuiltInRegistries.BLOCK.getId(line.kind));});
    }
    static FlowMenu client(int id,Inventory inventory,RegistryFriendlyByteBuf buf){
        var pos=buf.readBlockPos();
        Block block=BuiltInRegistries.BLOCK.byId(buf.readVarInt());
        if(!(block instanceof LineBlock line))throw new IllegalArgumentException("Expected a Frontier transport block");
        return new FlowMenu(id,line,pos,null,null);
    }
    private FlowMenu(int id,LineBlock kind,BlockPos pos,LineEntity line,ServerPlayer viewer){
        super(Industry.FLOW.get(),id);this.kind=kind;this.pos=pos.immutable();source=line;this.viewer=viewer;
        addDataSlots(fields);
        if(source!=null)sample();
    }
    @Override public boolean stillValid(Player p){
        return source==null||(!source.isRemoved()&&p.isAlive()&&p.level()==source.getLevel()&&
            p.canInteractWithBlock(pos,1.0)&&ClaimAccess.canEdit(p,pos)&&
            p instanceof ServerPlayer sp&&sp.serverLevel().shouldTickBlocksAt(pos)&&p.level().getBlockEntity(pos)==source);
    }
    @Override public ItemStack quickMoveStack(Player p,int index){return ItemStack.EMPTY;}
    @Override public void broadcastChanges(){
        if(source!=null){
            if(!stillValid(viewer))return;
            sample();
        }
        super.broadcastChanges();
    }
    // Two unsigned half words work on both the vanilla and NeoForge data-slot protocols.
    private void put(int i,int n){fields.set(i,n&65535);fields.set(i+1,n>>>16);}
    private int get(int i){return (fields.get(i)&65535)|(fields.get(i+1)<<16);}
    private void sample(){
        FlowTrace history=source.trace();
        long end=history.advance(source.getLevel().getGameTime());
        if(end==last)return;
        // Physical indices do not shift when the time window slides one second.
        for(long n=Math.max(Math.max(0,last),end-SECONDS);n<end;n++)put((int)(n%SECONDS)*2,history.value(n));
        put(STOCK,source.surveyAmount());fields.set(STATE,source.surveyCode()+1);
        fields.set(SIZE,(int)Math.min(SECONDS,end));fields.set(END,(int)(end%SECONDS));
        last=end;
    }
    public int stock(){return get(STOCK);}
    public int status(){return fields.get(STATE)-1;}
    public int size(){return fields.get(SIZE);}
    /** Zero is the most recently completed second. */
    public int amount(int age){
        return age<0||age>=size()?0:get(2*Math.floorMod(fields.get(END)-1-age,SECONDS));
    }
    public long total(int limit){
        long sum=0;
        for(int i=0;i<Math.min(limit,size());i++)sum+=amount(i);
        return sum;
    }
    public long rate(int limit){
        int n=Math.min(limit,size());
        return n<=0?0:Math.round(total(n)*60d/n);
    }
}
