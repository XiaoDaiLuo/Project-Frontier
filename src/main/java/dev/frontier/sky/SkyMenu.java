package dev.frontier.sky;

import java.util.Objects;
import java.util.UUID;
import net.minecraft.core.BlockPos;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.inventory.AbstractContainerMenu;
import net.minecraft.world.inventory.ClickType;
import net.minecraft.world.inventory.SimpleContainerData;
import net.minecraft.world.item.ItemStack;
import org.jetbrains.annotations.Nullable;

/** Read-only telemetry with an authenticated, distance-limited action channel. */
public final class SkyMenu extends AbstractContainerMenu {
    static final int FLAGS=0,TIER=1,ROUNDS=2,WINDOW=3,PUNCTUAL=4,DONE=5,GIFTS=6,ACTIVE=7,CURSOR=8,
        PLACED=9,CODE=10,X=11,Y=12,Z=13,READY=14,STAMPS=15,RECEIVERS=16,ARMED=17,PAID=18;
    static final int CANCEL=25, CONFIRM=26, LOCATE=27;
    private final SimpleContainerData data=new SimpleContainerData((PAID+40)*2);
    private final Player player;
    @Nullable private final SkyCore core;
    private final UUID project;
    final BlockPos center;
    final int sector;
    private long until;
    private int requested=-1;
    @Nullable private UUID pendingTicket;

    public static SkyMenu client(int id,Inventory inv,RegistryFriendlyByteBuf b) {
        return new SkyMenu(id,inv,null,b.readBlockPos(),b.readByte());
    }
    SkyMenu(int id,Inventory inv,SkyCore core,int sector) {
        this(id,inv,core,core.getBlockPos(),sector);
    }
    private SkyMenu(int id,Inventory inv,@Nullable SkyCore core,BlockPos center,int sector) {
        super(Sky.MENU.get(),id);
        this.core=core;
        this.project=core==null?null:core.projectId();
        this.player=inv.player;
        this.center=center;
        this.sector=sector;
        snapshot();
        addDataSlots(data);
    }
    void set(int i,int n) { data.set(2*i,n&65535); data.set(2*i+1,n>>>16); }
    int read(int i) { return (data.get(2*i)&65535)|(data.get(2*i+1)<<16); }
    int paid(int i,int slot) { return read(PAID+i*5+slot); }
    boolean flag(int bit) { return (read(FLAGS)&bit)!=0; }
    boolean has(int field,int i) { return (read(field)&(1<<i))!=0; }
    int receiver(int i) { return (read(RECEIVERS)>>>(2*i))&3; }
    int armed() { return read(ARMED)-1; }

    private void snapshot() {
        if (core==null || !(player instanceof ServerPlayer sp)) return;
        core.snapshot(sp,this);
        if (sp.serverLevel().getGameTime()>until) { requested=-1; pendingTicket=null; }
        set(ARMED,requested+1);
    }
    @Override public void broadcastChanges() {
        if (core!=null && (player.level().getGameTime()%4==0 || core.tier()!=read(TIER) || core.rounds()!=read(ROUNDS))) snapshot();
        super.broadcastChanges();
    }
    @Override public boolean stillValid(Player actor) {
        return actor==player && (core==null || (actor instanceof ServerPlayer sp &&
            Objects.equals(project,core.projectId()) && core.near(sp,sector)));
    }
    @Override public boolean clickMenuButton(Player actor,int id) {
        if (core==null || !(actor instanceof ServerPlayer sp) || sector!=-1 || player.containerMenu!=this ||
            !stillValid(player) || project==null || !getCarried().isEmpty() || id<0 || id>=LOCATE+8) return false;
        if (id>=LOCATE) return core.tier()==5 && SkyReceiver.locate(sp,project,id-LOCATE);
        long now=sp.serverLevel().getGameTime();
        if (id==CANCEL) { requested=-1; pendingTicket=null; }
        else if (id>=16 && id<=24) {
            // Capture the exact ticket seen by this person. Overlapping
            // confirmation dialogs cannot invalidate a teammate's new issue.
            UUID current=id==24?null:SkyReceiver.portableId(sp.serverLevel(),project,id-16);
            if (id<24 && (core.tier()!=5 || current==null)) return false;
            pendingTicket=current;
            requested=id;
            until=now+120;
        } else {
            int action=id;
            if (id==CONFIRM) {
                if (requested<16 || now>until) return false;
                action=requested;
                if (action<24 && (pendingTicket==null || !pendingTicket.equals(SkyReceiver.portableId(sp.serverLevel(),project,action-16)))) {
                    requested=-1;
                    pendingTicket=null;
                    sp.displayClientMessage(net.minecraft.network.chat.Component.literal("§e这台受电器已经补领过或装好了，这次没有发。"),false);
                    snapshot();
                    super.broadcastChanges();
                    return true;
                }
            }
            requested=-1;
            pendingTicket=null;
            core.action(sp,action,sector);
        }
        snapshot();
        super.broadcastChanges();
        return true;
    }
    @Override public void clicked(int slot,int button,ClickType type,Player actor) {}
    @Override public ItemStack quickMoveStack(Player player,int index) { return ItemStack.EMPTY; }
}
