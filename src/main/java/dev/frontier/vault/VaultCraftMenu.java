package dev.frontier.vault;

import java.util.ArrayList;
import java.util.Set;
import java.util.concurrent.ThreadLocalRandom;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.chat.Component;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.SimpleMenuProvider;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.inventory.ContainerLevelAccess;
import net.minecraft.world.inventory.CraftingMenu;
import net.minecraft.world.inventory.MenuType;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.crafting.CraftingRecipe;
import net.minecraft.world.item.crafting.RecipeHolder;
import net.minecraft.world.item.crafting.RecipeManager;
import net.neoforged.neoforge.network.PacketDistributor;
import net.neoforged.neoforge.network.registration.PayloadRegistrar;

/** A portable vanilla workbench. Only explicit terminal actions can touch the ledger. */
public final class VaultCraftMenu extends CraftingMenu {
    public static final int PICK=1, ONE=2, TAKE=3, STORE=4, FILL=5, REFILL=6, CLEAR=7, SWITCH=8, BACK=9;
    private static final int MAX_ID=256;

    record Input(int window,long token,int state,int source,int action,String id,boolean max) implements CustomPacketPayload {
        static final Type<Input> ID=new Type<>(ResourceLocation.fromNamespaceAndPath("frontier","vault_craft_use"));
        static final StreamCodec<RegistryFriendlyByteBuf,Input> CODEC=StreamCodec.of((b,m)->{
            b.writeInt(m.window);b.writeLong(m.token);b.writeInt(m.state);b.writeByte(m.source);
            b.writeByte(m.action);b.writeUtf(m.id,MAX_ID);b.writeBoolean(m.max);
        },b->new Input(b.readInt(),b.readLong(),b.readInt(),b.readUnsignedByte(),b.readUnsignedByte(),
            b.readUtf(MAX_ID),b.readBoolean()));
        public Type<Input> type(){return ID;}
    }
    record View(int window,long opening,CompoundTag data) implements CustomPacketPayload {
        static final Type<View> ID=new Type<>(ResourceLocation.fromNamespaceAndPath("frontier","vault_craft_view"));
        static final StreamCodec<RegistryFriendlyByteBuf,View> CODEC=StreamCodec.of(
            (b,m)->{b.writeInt(m.window);b.writeLong(m.opening);b.writeNbt(m.data);},
            b->new View(b.readInt(),b.readLong(),b.readNbt()));
        public Type<View> type(){return ID;}
    }
    static void register(PayloadRegistrar registrar){
        registrar.playToServer(Input.ID,Input.CODEC,(m,ctx)->{
            if(ctx.player() instanceof ServerPlayer p&&p.containerMenu instanceof VaultCraftMenu menu)menu.handle(p,m);
        }).playToClient(View.ID,View.CODEC,(m,ctx)->{
            if(ctx.player().containerMenu instanceof VaultCraftMenu menu&&menu.containerId==m.window
                    &&menu.opening==m.opening&&m.data!=null){
                var next=VaultSync.applyDelta(menu.view,m.data);
                if(menu.responseToken()!=next.getLong("token"))menu.waiting=false;
                if(!menu.view.getCompound("available").equals(next.getCompound("available")))menu.ids=null;
                menu.view=next;
            }
        });
    }

    private final Player owner;
    private final VaultSync.Session session;
    private final RecipeManager recipes;
    private final long opening;
    private CompoundTag view;
    private Set<String> ids;
    private long token;
    private int lastActionTick=-1,actions;
    private boolean waiting,settled;

    public static MenuType<VaultCraftMenu> type(){return Vault.CRAFT.get();}
    @Override public MenuType<VaultCraftMenu> getType(){return type();}
    static VaultCraftMenu client(int id,Inventory inv,RegistryFriendlyByteBuf buf){
        var data=buf!=null&&buf.isReadable()?buf.readNbt():null;
        return new VaultCraftMenu(id,inv,null,data==null?new CompoundTag():VaultSync.applyDelta(null,data));
    }
    private VaultCraftMenu(int id,Inventory inv,VaultSync.Session session,CompoundTag initial){
        // A live server access keeps vanilla result updates and removed()'s return/drop handling.
        super(id,inv,session==null?ContainerLevelAccess.NULL:ContainerLevelAccess.create(session.level,inv.player.blockPosition()));
        owner=inv.player;this.session=session;view=initial;
        recipes=session==null?null:session.level.getRecipeManager();
        opening=token=responseToken();
    }
    private static long nextToken(){return ThreadLocalRandom.current().nextLong(1,Long.MAX_VALUE);}
    static boolean allowed(Vault.Access a,int src){
        return a!=null&&(src==1||src==2)&&a.stage().size(src).total()>0&&a.allow(src,VaultRules.TAKE);
    }
    // ServerPlayer.openMenu closes physical windows but skips the inventory's 2x2 grid.
    static boolean leaveInventory(ServerPlayer p){
        var grid=p.inventoryMenu.getCraftSlots();
        if(p.containerMenu!=p.inventoryMenu||grid.isEmpty())return true;
        var bag=new ArrayList<>(p.getInventory().items);
        for(var stack:grid.getItems())if(!stack.isEmpty()&&VaultLayout.put(bag,stack,stack.getCount())!=0)return false;
        p.inventoryMenu.removed(p);
        p.inventoryMenu.broadcastChanges();
        return true;
    }
    static void open(Vault.Access a,VaultSync.Session session,int src){
        var p=a.player();
        var initial=snapshot(a,src,nextToken(),"");
        // Bound the opening packet to one dictionary index or int per item
        // instead of resending the entire catalogue as resource identifiers.
        var header=VaultSync.delta(null,initial);
        p.openMenu(new SimpleMenuProvider((id,inv,player)->new VaultCraftMenu(id,inv,session,initial),
            Component.translatable("screen.frontier.vault.craft")),buf->buf.writeNbt(header));
    }
    private boolean valid(Vault.Access a){
        // Data-pack reloads replace the recipe manager. Never pay out a cached old result.
        return !settled&&session!=null&&session.current(a)&&recipes==a.server().getRecipeManager()&&allowed(a,source());
    }
    @Override public boolean stillValid(Player player){
        if(player!=owner||player.containerMenu!=this)return false;
        if(session==null)return player.level().isClientSide;
        return valid(Vault.access((ServerPlayer)player));
    }
    @Override public void handlePlacement(boolean all,RecipeHolder<?> recipe,ServerPlayer player){
        if(recipe.value() instanceof CraftingRecipe&&stillValid(player))super.handlePlacement(all,recipe,player);
    }
    /** Return real stacks before the final player save on logout or orderly shutdown. */
    void beforeLogout(ServerPlayer player){
        if(settled||player!=owner||player.containerMenu!=this||!player.isAlive())return;
        settled=true;
        // Detach everything before any overflow drop can call other hooks. Slot 0 is just a preview.
        var actual=new ItemStack[getSize()];
        actual[0]=getCarried();
        setCarried(ItemStack.EMPTY);
        getSlot(RESULT_SLOT).container.clearContent();
        for(int i=1;i<actual.length;i++){
            var slot=getSlot(i);
            actual[i]=slot.container.removeItemNoUpdate(slot.getContainerSlot());
        }
        var inv=player.getInventory();
        for(var stack:actual)inv.placeItemBackInInventory(stack,false);
        inv.setChanged();
    }
    void beginGridUpdate(){super.beginPlacingRecipe();}
    void endGridUpdate(){super.finishPlacingRecipe(null);}

    private static CompoundTag snapshot(Vault.Access a,int src,long token,String feedback){
        var t=VaultSync.page(a,src,false);
        t.putLong("token",token);t.putInt("source",src);t.putString("feedback",feedback);
        t.putBoolean("private",allowed(a,1));t.putBoolean("team",allowed(a,2));
        return t;
    }
    public int source(){return view.getInt("source");}
    public boolean canUse(int src){return src==1?view.getBoolean("private"):src==2&&view.getBoolean("team");}
    public boolean canStore(){return (view.getInt("rights")&VaultRules.STORE)!=0;}
    public Set<String> availableIds(){
        if(ids==null)ids=Set.copyOf(view.getCompound("available").getAllKeys());
        return ids;
    }
    public int available(String id){return view.getCompound("available").getInt(id);}
    public long usedItems(){return view.contains("used")?view.getLong("used"):-1L;}
    public int usedTypes(){return view.contains("types")?view.getInt("types"):-1;}
    public int credit(){return view.getInt("credit");}
    public String feedback(){return view.getString("feedback");}
    long responseToken(){return view.getLong("token");}
    public void send(int action,String id,boolean max){trySend(action,id,max);}
    public boolean trySend(int action,String id,boolean max){
        if(session!=null||opening==0||owner.containerMenu!=this||waiting||id==null||id.length()>MAX_ID
                ||action<PICK||action>BACK)return false;
        waiting=true;
        PacketDistributor.sendToServer(new Input(containerId,responseToken(),getStateId(),source(),action,id,max));
        return true;
    }
    void refresh(Vault.Access a){
        if(valid(a))sync(a,source(),feedback());
    }
    private void sync(Vault.Access a,int src,String message){
        var next=snapshot(a,src,token,message);
        if(next.equals(view))return;
        // Keep the separate construction/research preview current after a material transfer.
        if(src==source()&&!next.getCompound("available").equals(view.getCompound("available")))session.dirty=true;
        var sent=VaultSync.delta(src==source()?view:null,next);
        ids=null;
        view=next;
        PacketDistributor.sendToPlayer(a.player(),new View(containerId,opening,sent));
    }
    private void handle(ServerPlayer p,Input m){
        if(settled||p!=owner||p.containerMenu!=this||m.window!=containerId||m.token!=token)return;
        var a=Vault.access(p);
        int src=source();
        if(!valid(a)){p.closeContainer();return;}
        token=nextToken(); // consume the old request before any inventory or ledger mutation
        int tick=a.server().getTickCount();
        if(lastActionTick!=tick){lastActionTick=tick;actions=0;}
        var carried=getCarried().copy();
        boolean stale=m.state!=getStateId()||m.source!=src;
        String message;
        if(++actions>10)message="操作过快，请稍候";
        else if(stale)message="物品或来源已变化，请重试";
        else if(m.action<PICK||m.action>BACK||(m.action>=REFILL&&!m.id.isEmpty()))message="操作无效";
        else if(m.action==SWITCH||m.action==BACK){
            if(!carried.isEmpty())message="请先放下手中的物品";
            else if(m.action==BACK){
                var grid=getSlot(1).container;
                message=grid.isEmpty()?"":VaultCrafting.apply(this,a,CLEAR,"",false);
                if(p.containerMenu!=this)return;
                if(grid.isEmpty()&&getCarried().isEmpty()){VaultSync.back(p,src);return;}
            }else if(!allowed(a,3-src))message="另一个仓还没解锁，或你没有取出权限";
            else{src=3-src;message=src==1?"已切换到我的储备":"已切换到团队公仓";}
        }else if(m.action==STORE&&!a.allow(src,VaultRules.STORE))message="没有存入权限";
        else message=VaultCrafting.apply(this,a,m.action,m.id,m.max);
        if(p.containerMenu!=this)return;
        // Vanilla's carried-only update (-1) does not update the client's menu state ID.
        if(stale||!ItemStack.matches(carried,getCarried()))broadcastFullState();
        else broadcastChanges();
        // Inventory and advancement listeners can close the menu or change team membership.
        if(p.containerMenu!=this)return;
        var live=Vault.access(p);
        if(!valid(live)||!allowed(live,src)){p.closeContainer();return;}
        sync(live,src,message);
    }
}
