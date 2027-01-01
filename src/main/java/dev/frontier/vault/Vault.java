package dev.frontier.vault;

import dev.frontier.core.IndustryLedger;
import dev.frontier.grid.ClaimAccess;
import java.util.*;
import java.util.function.Supplier;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.inventory.MenuType;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.Level;
import net.neoforged.bus.api.IEventBus;
import net.neoforged.neoforge.common.extensions.IMenuTypeExtension;
import net.neoforged.neoforge.common.util.FakePlayer;
import net.neoforged.neoforge.registries.DeferredRegister;

import static dev.frontier.vault.VaultRules.*;

/** All requests originate from a real player or a previously authorized, bounded device. */
public final class Vault {
    private Vault(){}
    private static final DeferredRegister<MenuType<?>> MENUS=DeferredRegister.create(BuiltInRegistries.MENU,"frontier");
    static final Supplier<MenuType<VaultCraftMenu>> CRAFT=MENUS.register("vault_craft",
        ()->IMenuTypeExtension.create(VaultCraftMenu::client));
    public static void init(IEventBus bus){
        MENUS.register(bus);
        VaultSync.init(bus);
        UploadPort.init(bus);
    }
    static String key(Item item){
        return item==null||item==Items.AIR?"":BuiltInRegistries.ITEM.getKey(item).toString();
    }
    static Item item(String key){
        if(!IDS.containsKey(key))return Items.AIR;
        return BuiltInRegistries.ITEM.get(ResourceLocation.parse(key));
    }
    public static boolean accepts(ItemStack stack){
        return stack!=null&&!stack.isEmpty()&&stack.getComponentsPatch().isEmpty()&&stack.getMaxStackSize()==64
            &&ItemStack.isSameItemSameComponents(stack,stack.getItem().getDefaultInstance())&&IDS.containsKey(key(stack.getItem()));
    }
    static Stage stage(MinecraftServer server,UUID team){
        return VaultRules.stage(k->IndustryLedger.unlocked(server,team,k));
    }
    static CompoundTag publicPage(MinecraftServer server,UUID team){
        var page=IndustryLedger.account(server,team,"vault");
        if(Stock.migrateTeam(page))IndustryLedger.dirty(server);
        return page;
    }
    static boolean main(Player p){return p.level().dimension()==Level.OVERWORLD;}
    static boolean live(ServerPlayer p){
        return p!=null&&p.isAlive()&&!p.isRemoved()&&!p.isSpectator()&&!p.hasInfiniteMaterials()&&!(p instanceof FakePlayer)
            &&p.getServer()!=null&&p.getServer().isSameThread()
            &&(main(p)||p.level().dimension()==Level.NETHER||p.level().dimension()==Level.END);
    }
    record Access(ServerPlayer player,MinecraftServer server,UUID team,Stage stage,Stock mine,Stock shared,
                  int rights,boolean manager,long revision) {
        Stock stock(int source){return source==1?mine:shared;}
        boolean allow(int source,int right){
            return right!=0&&(source==1?mine.size.total()>0||right==TAKE||right==VIEW:
                source==2&&main(player)&&shared.size.total()>0&&(rights&right)==right);
        }
        int burst(int source){
            // Legacy client snapshots use this field as an upper bound on the available stack.
            return source==1||source==2?Integer.MAX_VALUE:0;
        }
        int available(int source,String id,int right){
            if(!allow(source,right)||!applicable(right,id)||!main(player)&&right!=CONSTRUCT&&right!=TAKE)return 0;
            return stock(source).spendable(id);
        }
        void dirty(){IndustryLedger.dirty(server);}
    }
    static Access access(ServerPlayer player){
        if(!live(player))return null;
        var server=player.serverLevel().getServer();
        UUID team=IndustryLedger.team(player);
        if(team==null)return null;
        var stage=stage(server,team);
        var personal=IndustryLedger.personal(player,"vault");
        if(Stock.migratePersonal(personal))IndustryLedger.dirty(server);
        var mine=new Stock(personal,stage.mine());
        var shared=new Stock(publicPage(server,team),stage.team());
        boolean manager=IndustryLedger.manager(player,team);
        long revision=IndustryLedger.revision(server,team);
        int rights=manager?ALL:granted(shared.data,player.getUUID(),revision);
        return new Access(player,server,team,stage,mine,shared,rights,manager,revision);
    }
    static int granted(CompoundTag page,UUID player,long revision){
        CompoundTag grant=page.getCompound("grants").getCompound(player.toString());
        return grant.getLong("revision")==revision?grant.getInt("rights")&ALL:0;
    }
    /** Rows written before a party was formed or joined. Every use still checks who signed them. */
    static void checkRevision(Access a){
        var data=a.shared.data;
        if(data.getLong("revision")==a.revision)return;
        for(String field:List.of("grants","auto","ports")){
            var rows=data.getCompound(field);
            for(String key:List.copyOf(rows.getAllKeys())){
                rows.getCompound(key).putLong("revision",a.revision);
            }
        }
        data.putLong("revision",a.revision);a.dirty();
    }
    static void revoke(CompoundTag page,UUID actor){
        page.getCompound("grants").remove(actor.toString());
        for(String type:List.of("auto","ports")){
            CompoundTag rows=page.getCompound(type);
            for(String k:List.copyOf(rows.getAllKeys())){
                var entry=rows.getCompound(k);
                if(entry.hasUUID("by")&&actor.equals(entry.getUUID("by"))){
                    if(type.equals("ports"))entry.putBoolean("paused",true);else rows.remove(k);
                }
            }
        }
        page.putLong("acl",page.getLong("acl")+1);
    }
    static boolean grant(Access a,UUID member,int rights){
        if(!a.manager||!main(a.player)||a.shared.size.total()==0||member==null||rights<0||rights>ALL)return false;
        if(!IndustryLedger.member(a.server,member,a.team)||IndustryLedger.manager(a.server,member,a.team))return false;
        revoke(a.shared.data,member);
        if(rights!=0){
            var row=Stock.child(Stock.child(a.shared.data,"grants"),member.toString());
            row.putLong("revision",a.revision);row.putInt("rights",rights);
        }
        var audit=Stock.child(a.shared.data,"changes");
        int entry=(audit.getInt("last")+1)%16;
        audit.putInt("last",entry);
        var change=new CompoundTag();
        change.putUUID("who",member);change.putUUID("by",a.player.getUUID());
        change.putInt("rights",rights);change.putLong("time",a.server.overworld().getGameTime());
        audit.put(String.valueOf(entry),change);
        a.dirty();return true;
    }

    public static boolean loaded(Player p){return p instanceof ServerPlayer sp?access(sp)!=null:VaultSync.loaded(p);}
    public static int source(Player p){return p==null?0:VaultSync.source(p);}
    public static int researchSource(ServerPlayer p){return p==null?0:VaultSync.researchSource(p);}
    /** A public-vault quote survives neither revocation nor regrant.
     * Study permission is independent of the right to build with items. */
    public static long researchAcl(ServerPlayer p){
        var a=access(p);
        return a!=null&&a.allow(2,STUDY)?a.shared.data.getLong("acl"):-1;
    }
    public static int buildAvailable(Player p,Item item){return preview(p,source(p),item,"build");}
    public static int preview(Player p,int source,Item item,String use){
        return p instanceof ServerPlayer sp?available(sp,source,item,use):VaultSync.preview(p,source,item,right(use));
    }
    public static int available(ServerPlayer p,int source,Item item,String use){
        Access a=access(p);
        return a==null?0:a.available(source,key(item),right(use));
    }

    /** Held items occupy their original capacity. No object returned here is valid for another operation. */
    public static final class Hold implements AutoCloseable {
        private final Access access;
        private final int source;
        private final UUID owner,id;
        private final long serial;
        private boolean closed;
        private Hold(Access a,int source,long serial){
            this.access=a;this.source=source;this.serial=serial;
            owner=source==1?a.player.getUUID():a.team;
            id=a.stock(source).identity();
        }
        public UUID owner(){return owner;}
        public UUID accountId(){return id;}
        public void commit(){end(true);}
        public void cancel(){end(false);}
        public void freeze(){closed=true;}
        @Override public void close(){cancel();}
        private void end(boolean paid){
            if(closed)return;
            if(!access.server.isSameThread())throw new IllegalStateException("Vault operation off main thread");
            closed=true;
            if(!access.stock(source).finish(serial,paid))throw new IllegalStateException("Unresolved vault hold "+serial);
            access.dirty();
        }
    }
    public static Hold reserve(ServerPlayer player,int source,Item item,int count,String use){
        if(count<=0||item==null||use==null)return null;
        Access a=access(player);
        String id=key(item);
        int right=right(use);
        // The six FTB rows expose a preview only. They have no durable cross-save receipt.
        if(right==QUEST||a==null||a.available(source,id,right)<count||!accepts(item.getDefaultInstance()))return null;
        if(right==CONSTRUCT&&source!=source(player))return null;
        long serial=a.stock(source).lock(id,count,use,player.getUUID());
        if(serial==0)return null;
        a.dirty();
        return new Hold(a,source,serial);
    }
    public static boolean take(ServerPlayer p,int source,Item item,int count,String use){
        var hold=reserve(p,source,item,count,use);
        if(hold==null)return false;
        hold.commit();
        return true;
    }
    /** Called only by the original, one-time payment record. Rejecting leaves the caller's receipt intact. */
    public static boolean refund(MinecraftServer server,int source,UUID owner,UUID accountId,Item item,int count){
        if(server==null||!server.isSameThread()||owner==null||accountId==null||count<=0||item==null||!accepts(item.getDefaultInstance()))return false;
        Stock stock;
        if(source==1){
            var a=access(server.getPlayerList().getPlayer(owner));
            if(a==null)return false;
            stock=a.mine;
        }else if(source==2&&IndustryLedger.active(server,owner)){
            stock=new Stock(publicPage(server,owner),stage(server,owner).team());
        }else return false;
        if(!stock.data.hasUUID("id")||!accountId.equals(stock.data.getUUID("id"))
            &&(source!=2||!stock.data.getCompound("former").getBoolean(accountId.toString()))||!stock.add(key(item),count))return false;
        IndustryLedger.dirty(server);
        return true;
    }

    private static boolean order(String code){return code!=null&&code.matches("D(0[2-9]|1[0-5])");}
    private static String line(BlockPos bench,String order,Item item){return bench.asLong()+"/"+order+"/"+key(item);}
    public static boolean authorize(ServerPlayer p,BlockPos bench,String code,Item item,int limit){
        Access a=access(p);
        if(a==null||bench==null||!order(code)||item==null||!applicable(STUDY,key(item))||!accepts(item.getDefaultInstance())||limit<0||limit>8192
            ||!a.allow(2,AUTO|STUDY)||a.stage.pay()==0||!p.canInteractWithBlock(bench,1)
            ||!ClaimAccess.canEdit(p,bench)||!p.serverLevel().shouldTickBlocksAt(bench))return false;
        UUID claim=IndustryLedger.claim(p.serverLevel(),bench);
        if(claim!=null&&!a.team.equals(claim))return false;
        var rows=Stock.child(a.shared.data,"auto");
        String k=line(bench,code,item);
        if(limit==0){rows.remove(k);a.dirty();return true;}
        if(!BuiltInRegistries.BLOCK.getKey(p.level().getBlockState(bench).getBlock()).toString().equals("frontier:trial_bench"))return false;
        if(rows.size()>=40&&!rows.contains(k))return false;
        String suffix="/"+code+"/"+key(item);
        for(String other:rows.getAllKeys())if(!other.equals(k)&&other.endsWith(suffix))return false;
        CompoundTag row=new CompoundTag();
        row.putUUID("by",p.getUUID());row.putInt("left",limit);row.putLong("revision",a.revision);
        row.putBoolean("wild",claim==null);
        if(claim!=null){
            long epoch=IndustryLedger.claimEpoch(p.serverLevel(),bench);
            if(epoch<=0)return false;
            row.putLong("claim",epoch);
        }
        rows.put(k,row);a.dirty();return true;
    }
    public static void stop(MinecraftServer s,UUID team,BlockPos bench){
        if(s==null||!s.isSameThread()||team==null||bench==null)return;
        var rows=publicPage(s,team).getCompound("auto");
        String prefix=bench.asLong()+"/";
        for(String k:List.copyOf(rows.getAllKeys()))if(k.startsWith(prefix)){rows.remove(k);IndustryLedger.dirty(s);}
    }
    public static int remaining(MinecraftServer s,UUID team,BlockPos bench,String code,Item item){
        if(s==null||team==null||bench==null||!order(code)||!s.isSameThread()||!IndustryLedger.active(s,team))return 0;
        return publicPage(s,team).getCompound("auto").getCompound(line(bench,code,item)).getInt("left");
    }
    static boolean authorized(MinecraftServer s,UUID team,CompoundTag row,int rights){
        if(!row.hasUUID("by"))return false;
        UUID by=row.getUUID("by");
        if(!IndustryLedger.member(s,by,team))return false;
        if(IndustryLedger.manager(s,by,team))return true;
        return (granted(publicPage(s,team),by,IndustryLedger.revision(s,team))&rights)==rights;
    }
    public static int autoPay(MinecraftServer s,UUID team,BlockPos bench,String code,Item item,int missing){
        if(missing<=0||item==null||!accepts(item.getDefaultInstance())||remaining(s,team,bench,code,item)<=0||!IndustryLedger.online(s,team))return 0;
        var stage=stage(s,team);
        if(stage.pay()==0||IndustryLedger.unlocked(s,team,code))return 0;
        var page=publicPage(s,team);
        String k=line(bench,code,item);
        var row=page.getCompound("auto").getCompound(k);
        if(!authorized(s,team,row,STUDY|AUTO))return 0;
        UUID claim=IndustryLedger.claim(s.overworld(),bench);
        if(claim!=null&&!IndustryLedger.same(team,claim))return 0;
        var stock=new Stock(page,stage.team());
        int n=Math.min(stock.automatic(s.overworld().getGameTime(),k,missing,stage.pay()),stock.spendable(key(item)));
        IndustryLedger.dirty(s);
        if(n<=0||!stock.remove(key(item),n))return 0;
        if(row.getInt("left")==n||missing==n)page.getCompound("auto").remove(k);else row.putInt("left",row.getInt("left")-n);
        IndustryLedger.dirty(s);
        return n;
    }
    public static int transfer(ServerLevel level,UUID team,BlockPos station,Direction side,String key,int amount,boolean input,boolean simulate){
        return input?UploadPort.transfer(level,team,station,side,key,amount,simulate):0;
    }
    public static List<String> offers(ServerLevel level,UUID team,BlockPos station,Direction side){return List.of();}
    /** The land under a delegated port has a new holder. Its settings come along. */
    public static void follow(MinecraftServer server,BlockPos pos,UUID team,UUID serial){
        String key=Long.toString(pos.asLong());
        if(!publicPage(server,team).getCompound("ports").contains(key))
            IndustryLedger.fetch(server,team,"vault","ports",key,"serial",serial);
    }
    public static void remoteTick(ServerLevel level,UUID team,BlockPos station){UploadPort.remoteTick(level,team,station);}
}
