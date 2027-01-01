package dev.frontier.industry;

import java.util.*;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.player.*;
import net.minecraft.world.inventory.AbstractContainerMenu;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.block.entity.BlockEntity;
import dev.frontier.grid.ClaimAccess;
import dev.frontier.grid.GridEntity;
import dev.frontier.field.DrillEntity;

/** A bounded snapshot. Uses no chunk tickets, ticking listeners or open-container inventory. */
public final class SurveyMenu extends AbstractContainerMenu {
    static final int RANGE=48, LIMIT=64, BUDGET=6144;
    public record Row(BlockPos pos,int block,int code,int recipe,int a,int b){
        Row(BlockEntity be,int code,int recipe,int a,int b){
            this(be.getBlockPos(),BuiltInRegistries.BLOCK.getId(be.getBlockState().getBlock()),code,recipe,a,b);
        }
        int group(){return switch(code){
            case 2,3,6,7,8,9,10,11,16,17,20,21,32,33,37,38,44,46,48,49,50,51,57,58,59,60,
                 65,66,67,68,69,70,71,72,73,74,75->0;
            case 0,41,52->1;
            case 1,22,35,40,56->2;
            default->3;
        };}
        void write(RegistryFriendlyByteBuf buf){
            buf.writeBlockPos(pos);buf.writeVarInt(block);buf.writeByte(code);buf.writeShort(recipe);buf.writeInt(a);buf.writeInt(b);
        }
        static Row read(RegistryFriendlyByteBuf buf){
            return new Row(buf.readBlockPos(),buf.readVarInt(),buf.readUnsignedByte(),buf.readShort(),buf.readInt(),buf.readInt());
        }
    }
    public record Report(BlockPos origin,boolean partial,int links,int[] totals,List<Row> rows){
        void write(RegistryFriendlyByteBuf buf){
            buf.writeBlockPos(origin);buf.writeBoolean(partial);buf.writeVarInt(links);
            for(int i:totals)buf.writeVarInt(i);
            buf.writeVarInt(rows.size());for(var row:rows)row.write(buf);
        }
    }
    public final Report report;
    SurveyMenu(int id,Report report){super(Industry.SURVEY.get(),id);this.report=report;}
    static SurveyMenu client(int id,Inventory bag,RegistryFriendlyByteBuf buf){
        var origin=buf.readBlockPos();boolean partial=buf.readBoolean();int links=buf.readVarInt();
        var totals=new int[4];for(int i=0;i<4;i++)totals[i]=buf.readVarInt();
        int size=buf.readVarInt();
        if(size<0||size>LIMIT*4)throw new IllegalArgumentException("Invalid survey size");
        var rows=new ArrayList<Row>(size);for(int i=0;i<size;i++)rows.add(Row.read(buf));
        return new SurveyMenu(id,new Report(origin,partial,links,totals,rows));
    }
    @Override public boolean stillValid(Player p){return !p.isSpectator()&&p.isAlive();}
    @Override public ItemStack quickMoveStack(Player p,int id){return ItemStack.EMPTY;}
    private static Row describe(BlockEntity entity){
        if(entity instanceof PlantEntity p)return new Row(entity,p.surveyState(),p.surveyProcess(),p.surveyDemand(),p.surveyGap());
        if(entity instanceof DrillEntity d){
            int code=switch(d.stateKey()){case "missing"->16;case "weak"->17;case "paused"->18;case "signal"->19;case "full"->20;case "low"->21;default->22;};
            return new Row(d,code,-1,d.watts(),d.buffered());
        }
        if(entity instanceof GridEntity g)return new Row(g,g.meterCode(),-1,g.meterValue(),g.meterExtra());
        if(entity instanceof LineEntity l){
            int code=l.surveyCode();
            if(code>=0)return new Row(l,code,-1,l.surveyAmount(),l.face().ordinal());
        }
        return null;
    }
    public static Report take(ServerPlayer viewer){
        var origin=viewer.blockPosition();
        var world=viewer.serverLevel();
        var order=Comparator.<Row>comparingDouble(r->origin.distSqr(r.pos)).thenComparingLong(r->r.pos.asLong());
        var nearest=new ArrayList<PriorityQueue<Row>>();
        for(int i=0;i<4;i++)nearest.add(new PriorityQueue<>(LIMIT,order.reversed()));
        int[] totals=new int[4];int visited=0,links=0;
        boolean partial=false;
        chunks:for(int ring=0;ring<=3;ring++)for(int x=-ring;x<=ring;x++)for(int z=-ring;z<=ring;z++){
            if(Math.max(Math.abs(x),Math.abs(z))!=ring)continue;
            var chunk=world.getChunkSource().getChunkNow((origin.getX()>>4)+x,(origin.getZ()>>4)+z);
            if(chunk==null)continue;
            boolean permitted=false;
            for(var be:chunk.getBlockEntities().values()){
                if(++visited>BUDGET){partial=true;break chunks;}
                var pos=be.getBlockPos();
                if(be.isRemoved()||pos.distSqr(origin)>RANGE*RANGE||!world.shouldTickBlocksAt(pos))continue;
                // Chunk-level protection is uniform, vanilla spawn and border rules need a per-block check.
                if(!world.getWorldBorder().isWithinBounds(pos)||!world.mayInteract(viewer,pos))continue;
                if(!permitted){if(!ClaimAccess.canEdit(viewer,pos))break;permitted=true;}
                if(be instanceof LineEntity)links++;
                var row=describe(be);
                if(row==null)continue;
                int group=row.group();
                totals[group]++;
                var q=nearest.get(group);
                if(q.size()==LIMIT){
                    if(order.compare(row,q.peek())>=0)continue;
                    q.remove();
                }
                q.add(row);
            }
        }
        var rows=new ArrayList<Row>();
        for(var queue:nearest){var group=new ArrayList<>(queue);group.sort(order);rows.addAll(group);}
        return new Report(origin,partial,links,totals,rows);
    }
}
