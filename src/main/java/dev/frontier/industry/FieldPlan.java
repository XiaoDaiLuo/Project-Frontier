package dev.frontier.industry;

import dev.frontier.sky.ClientChunks;
import java.util.*;
import com.mojang.blaze3d.vertex.*;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.renderer.*;
import net.minecraft.core.*;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceKey;
import net.minecraft.util.Mth;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.*;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.*;
import net.minecraft.world.level.material.Fluids;
import net.minecraft.world.phys.*;
import net.neoforged.api.distmarker.Dist;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.neoforge.client.event.*;

/** A purely local construction overlay. It reads loaded blocks, never edits the world or sends placement packets. */
@EventBusSubscriber(modid="frontier",value=Dist.CLIENT)
public final class FieldPlan {
    private static final int FIT=0x73d88f,FREE=0x59e6e1,TURN=0xffb754,BLOCKED=0xff6778,OTHER=0x98b2cc;
    private static FieldPlan active;
    private record Cell(Lesson.Part part,BlockPos pos,Direction facing,int color,String name,AABB hull,
                        List<Mill.Port> ports,BlockPos fault,String reason){}
    private final List<Mill.Port> references=new ArrayList<>();
    // Immutable per lesson. No region tickets and no additional server connection.
    private final Map<Lesson.Part,Map<BlockPos,BlockState>> ghosts=new IdentityHashMap<>();
    private Mill.Port focusPort;
    private final List<Cell> visible=new ArrayList<>();
    private final ResourceKey<Level> dimension;
    private final int page;
    private final Lesson diagram;
    private final BlockPos root;
    private final Rotation rotation;
    private final Direction ahead;
    private int step,correct,total,conflicts,turn,pending;
    private Cell focus;
    private long sampled=-1;
    private FieldPlan(Level level,Lesson d,int page,int step,BlockPos target,Direction look){
        dimension=level.dimension();diagram=d;this.page=page;this.step=step;ahead=look;
        rotation=rotationFor(look);
        root=target.subtract(d.blocks.getFirst().anchor().rotate(rotation));
    }
    private static Rotation rotationFor(Direction look){
        return switch(look){
            case SOUTH->Rotation.CLOCKWISE_90;case WEST->Rotation.CLOCKWISE_180;
            case NORTH->Rotation.COUNTERCLOCKWISE_90;default->Rotation.NONE;
        };
    }
    static boolean on(int n){return active!=null&&active.page==n;}
    static String title(){return active==null?"施工投影":active.diagram.name+(active.diagram.mirrored?"（镜像）":"")+" · "+active.diagram.steps.get(active.step).name();}
    static String researchCode(){
        if(active==null)return "";
        return switch(active.diagram.icon){
            case "trial_bench"->active.step<2?"M0":active.step==4?"D02":"D01";
            case "haul_head"->active.step==3||active.step==4?"M4":"M5";
            case "greenhouse"->"D03";
            default->"";
        };
    }
    /** Snapshot from the last loaded client sample, without any world access or construction. */
    public static Map<String,Integer> materials(){
        if(active==null||active.sampled<0||!active.near(Minecraft.getInstance()))return Map.of();
        var result=new LinkedHashMap<String,Integer>();
        for(var cell:active.visible)if(cell.color==FREE){
            String key=cell.part.material();
            if(!key.isEmpty())result.merge(key,1,Integer::sum);
        }
        for(var cable:active.diagram.cables)if(cable.step()==active.step)result.merge("frontier:wire",1,Integer::sum);
        return Collections.unmodifiableMap(result);
    }
    static void step(int n,int s){
        if(on(n)&&s!=active.step){active.step=s;active.sampled=-1;}
    }
    // The starter layout uses iron as its illustration. The resource is chosen on site.
    static boolean matchesDeposit(Lesson.Part part, BlockState state) {
        return part.key().equals("iron_deposit") ? state.getBlock() instanceof dev.frontier.field.DepositBlock
            : state.is(part.state().getBlock());
    }
    private static boolean crate(Lesson.Part p, BlockState state) {
        return p.key().equals("barrel") && (state.is(Industry.CRATE.get())||state.is(Industry.FREIGHT.get()));
    }

    private static String starterIssue(Level level,BlockPos ore){
        if(!ClientChunks.loaded(level,ore))return "";
        var drill=level.getBlockState(ore.above());
        if(Mill.key(drill).equals("turbo_drill")&&Mill.anchor(ore.above(),drill).equals(ore.above()))
            return "这台涡轮钻机留着用，电力接口要供 160 FE/t。本节只讲普通钻机，采星辉见第 15 节。";
        if(level.getBlockState(ore).getBlock() instanceof dev.frontier.field.DepositBlock deposit
                &&deposit.seam.ticks(false,1)==0)
            return "这个矿点要用涡轮钻机，耗电 160 FE/t。采星辉见第 15 节，本节请选铁、铜等普通矿。";
        return "";
    }
    // The first block is the normal pin. An unambiguous machine in a mill
    // layout can also align an existing line. Never guess between two kilns.
    private static int machinePin(Lesson d,BlockState state){
        if(!d.hasMills||!Mill.formed(state))return -1;
        String key=Mill.key(state);
        int found=-1;
        for(int i=0;i<d.blocks.size();i++){
            var p=d.blocks.get(i);
            if(!p.large()||!p.key().equals(key))continue;
            if(found!=-1)return -2;
            found=i;
        }
        return found;
    }
    static Lesson forBook(Lesson d,int page){
        if(on(page))return active.diagram;
        var mc=Minecraft.getInstance();
        if(!d.hasMills||mc.player==null||mc.level==null)return d;
        if(mc.player.pick(6.0,1f,d.blocks.getFirst().key().equals("lava")) instanceof BlockHitResult ray&&ray.getType()==HitResult.Type.BLOCK){
            var pos=ray.getBlockPos();
            var state=mc.level.getBlockState(pos);
            if(state.getBlock() instanceof dev.frontier.field.DepositBlock)state=mc.level.getBlockState(pos.above());
            if(machinePin(d,state)>=0)return d.version(Mill.mirrored(state));
        }
        return d.version(MillControls.mirrored(mc.player));
    }
    static String toggle(Lesson d,int n,int s){
        var mc=Minecraft.getInstance();
        var guide=IndustryClient.GUIDE.getTranslatedKeyMessage().getString();
        if(mc.level==null||mc.player==null)return "进入世界后，对准地面按 "+guide+" 打开图解。";
        if(on(n)){active=null;return "";}
        var first=d.blocks.getFirst();
        boolean liquid=first.key().equals("water")||first.key().equals("lava");
        var hit=mc.player.pick(6.0,1f,liquid);
        if(!(hit instanceof BlockHitResult ray)||hit.getType()!=HitResult.Type.BLOCK)
            return "靠近起点，对准第一格的地面或已有方块，再按 "+guide+"。";
        BlockPos target=ray.getBlockPos();
        var state=mc.level.getBlockState(target);
        Direction heading=mc.player.getDirection();
        int pin=machinePin(d,state);
        if(pin==-2)return "图里有几台同样的机器。请瞄准第一格，或图中只出现一次的机型来定位。";
        if(pin>=0){
            var anchor=Mill.anchor(target,state);
            if(!ClientChunks.loaded(mc.level,anchor)||!Mill.sameAssembly(state,mc.level.getBlockState(anchor)))
                return "请靠近机器，检查机身和底座是否完整。";
            d=d.version(Mill.mirrored(state));
            heading=Mill.facing(state).getClockWise();
            var delta=d.blocks.get(pin).anchor().subtract(d.blocks.getFirst().anchor());
            target=anchor.subtract(delta.rotate(rotationFor(heading)));
            if(first.key().endsWith("_deposit")&&(!ClientChunks.loaded(mc.level,target)
                    ||!matchesDeposit(first,mc.level.getBlockState(target))))return "眼前的矿和图里不一样，请对准一个露天资源点定位。";
        }else if(first.key().endsWith("_deposit")){
            if(Mill.key(state).endsWith("drill")){
                target=Mill.anchor(target,state).below();
                if(!ClientChunks.loaded(mc.level,target))return "请靠近钻机，等矿点加载后再投影。";
                state=mc.level.getBlockState(target);
            }
            if(!matchesDeposit(first,state))return "请对准露天资源点或已有钻机，再按 "+guide+"。";
            // The drill may have been targeted via a shell cell or the deposit below it.
            var drill=mc.level.getBlockState(target.above());
            if(Mill.key(drill).endsWith("drill")&&Mill.anchor(target.above(),drill).equals(target.above())){
                heading=Mill.facing(drill).getClockWise();
                d=d.version(Mill.mirrored(drill));
            }
        }else if(liquid){
            var f=state.getFluidState();
            if(!f.isSource()||!f.is(first.key().equals("lava")?Fluids.LAVA:Fluids.WATER))
                return "本节要先挖井。请瞄准"+first.label()+"再按 "+guide+"。";
        }else if(first.key().equals("matrix_bank")&&state.is(net.minecraft.core.registries.BuiltInRegistries.BLOCK.get(Industry.id("launch_pad")))){
            target=target.below();
        }else if(!crate(first,state)&&!(input(first)&&depot(state))&&!state.is(first.state().getBlock())&&!state.canBeReplaced()){
            target=target.relative(ray.getDirection());
        }
        if(first.key().equals("iron_deposit")){
            String issue=starterIssue(mc.level,target);
            if(!issue.isEmpty()){active=null;return issue;}
        }
        active=new FieldPlan(mc.level,d,n,s,target,heading);
        active.sample(mc);return "";
    }
    @SubscribeEvent public static void quit(ClientPlayerNetworkEvent.LoggingOut event){active=null;}
    @SubscribeEvent public static void wheel(InputEvent.MouseScrollingEvent e){
        var mc=Minecraft.getInstance();
        if(active==null||mc.screen!=null||mc.player==null||!Screen.hasAltDown()||e.getScrollDeltaY()==0)return;
        e.setCanceled(true);
        active.step=Mth.clamp(active.step-(int)Math.signum(e.getScrollDeltaY()),0,active.diagram.steps.size()-1);
        active.sampled=-1;
        WorkshopScreen.selected(active.page,active.step);
    }
    @SubscribeEvent public static void tick(ClientTickEvent.Post e){
        var mc=Minecraft.getInstance();
        if(active==null)return;
        if(mc.player==null||mc.level==null||mc.level.dimension()!=active.dimension){active=null;return;}
        if(!active.near(mc)||mc.screen!=null)return;
        if(active.sampled<0||mc.level.getGameTime()-active.sampled>=4){
            if(active.diagram.blocks.getFirst().key().equals("iron_deposit")){
                String issue=starterIssue(mc.level,active.root);
                if(!issue.isEmpty()){
                    active=null;
                    mc.player.displayClientMessage(Component.literal(issue),true);
                    return;
                }
            }
            active.sample(mc);
        }
        active.pick(mc);
    }
    private boolean near(Minecraft m){return m.player!=null&&m.level!=null&&m.level.dimension()==dimension&&m.player.blockPosition().distSqr(root)<=64*64;}
    private boolean display(Minecraft m){return near(m)&&m.screen==null&&!m.options.hideGui&&sampled>=0;}
    private Direction expected(Lesson.Part p){
        if(p.large())return rotation.rotate(Direction.NORTH);
        var state=p.state();
        if(state.getBlock() instanceof LineBlock||p.key().equals("resonant_tap")||p.key().equals("line_tap"))
            return rotation.rotate(state.getValue(BlockStateProperties.FACING));
        if(p.horizontal())return rotation.rotate(state.getValue(BlockStateProperties.HORIZONTAL_FACING));
        return null;
    }
    static boolean visible(){return active!=null&&active.display(Minecraft.getInstance());}
    static String alignment(Minecraft m,MillPlan plan,String rotate){
        if(active==null||!active.display(m))return "";
        Cell closest=null;
        int distance=11;
        for(Cell c:active.visible){
            if(!c.part.key().equals(plan.design.key)||c.color==FIT||c.color==OTHER)continue;
            int d=plan.origin.distManhattan(c.pos);
            if(d<distance){distance=d;closest=c;}
        }
        if(closest==null)return "";
        var v=closest.pos.subtract(plan.origin);
        var terms=new StringBuilder("图解  ");
        boolean wrongMirror=plan.mirrored!=active.diagram.mirrored;
        if(distance==0)terms.append(wrongMirror?"左右镜像不对":"白点已对上");
        else {
            if(v.getX()!=0)terms.append(v.getX()>0?"东":"西").append(Math.abs(v.getX())).append(" ");
            if(v.getZ()!=0)terms.append(v.getZ()>0?"南":"北").append(Math.abs(v.getZ())).append(" ");
            if(v.getY()!=0)terms.append(v.getY()>0?"上":"下").append(Math.abs(v.getY())).append(" ");
        }
        int turns=Math.floorMod(Mill.rotation(closest.facing)-Mill.rotation(plan.face),4);
        if(wrongMirror)terms.append("  ·  ").append(MillPreview.mirrorKeyName()).append(active.diagram.mirrored?" 开镜像":" 关镜像");
        if(turns>0)terms.append("  ·  ").append(rotate).append(" ×").append(turns).append(" 朝").append(Lesson.compass(closest.facing));
        else if(distance==0&&!wrongMirror&&plan.clear())terms.append("  ·  右击放置");
        else if(distance!=0)terms.append("  ·  潜行微调");
        return terms.toString();
    }
    private Map<BlockPos,BlockState> blocks(Cell c){
        if(c.part.large())return Mill.states(c.part.key(),c.pos,c.facing,false,diagram.mirrored);
        BlockState state=c.part.state();
        if(c.facing!=null&&state.hasProperty(BlockStateProperties.FACING))state=state.setValue(BlockStateProperties.FACING,c.facing);
        else if(c.facing!=null&&state.hasProperty(BlockStateProperties.HORIZONTAL_FACING))state=state.setValue(BlockStateProperties.HORIZONTAL_FACING,c.facing);
        else state=state.rotate(rotation);
        if(state.getBlock() instanceof PipeBlock){
            // Pipe elbows store absolute input faces in addition to the output.
            var ports=net.minecraft.world.level.block.PipeBlock.PROPERTY_BY_DIRECTION;
            for(var side:Direction.Plane.HORIZONTAL)
                state=state.setValue(ports.get(rotation.rotate(side)),c.part.state().getValue(ports.get(side)));
        }
        return Map.of(c.pos,state);
    }
    static void materialize(Minecraft mc,RenderLevelStageEvent event){
        if(active==null||!active.display(mc))return;
        var source=mc.renderBuffers().bufferSource();
        var pose=event.getPoseStack();
        var eye=event.getCamera().getPosition();
        var type=RenderType.entityTranslucentCull(net.minecraft.client.renderer.texture.TextureAtlas.LOCATION_BLOCKS);
        VertexConsumer translucent=null;
        pose.pushPose();
        pose.translate(-eye.x,-eye.y,-eye.z);
        // Show only free positions of the selected step. Skip previews inside the
        // camera and pass the foreground back to the real held-item preview.
        for(Cell c:active.visible){
            if(c.color!=FREE||c.hull.contains(eye)||c.hull.distanceToSqr(eye)>28*28||!event.getFrustum().isVisible(c.hull))continue;
            if(c.part.rise()!=0&&routing(mc))continue;
            if(!c.part.large()&&c.part.state().getRenderShape()!=RenderShape.MODEL)continue;
            if(translucent==null)translucent=source.getBuffer(type);
            var blocks=active.ghosts.computeIfAbsent(c.part,k->active.blocks(c));
            MillPreview.ghost(mc,pose,translucent,c.part.large()?Mill.DESIGNS.get(c.part.key()):null,
                c.pos,c.facing,blocks,Set.of(),true,0x6dfef2,c==active.focus?.40f:.26f);
        }
        pose.popPose();
        if(translucent!=null)source.endBatch(type);
    }
    private static boolean foundation(BlockState s){return s.is(net.minecraft.core.registries.BuiltInRegistries.BLOCK.get(Industry.id("foundation")));}
    private Direction feedSide(Lesson.Part p){
        for(var part:diagram.blocks){
            if(!(part.state().getBlock() instanceof LineBlock))continue;
            var direction=Direction.fromDelta(part.x()-p.x(),part.y()-p.y(),part.z()-p.z());
            if(direction!=null&&direction==part.state().getValue(LineBlock.FACE))return rotation.rotate(direction);
        }
        return null;
    }
    private static boolean depot(BlockState s){return s.is(Industry.LINES.get("depot").get());}
    private static boolean input(Lesson.Part p){return p.key().equals("barrel")&&!p.stock().isEmpty();}
    private static boolean outside(Level level,BlockPos pos){
        return level.isOutsideBuildHeight(pos)||!level.getWorldBorder().isWithinBounds(pos);
    }
    // Ordinary belts always see the first available stack of the entire inventory.
    // Compare all ingredient positions, including ones introduced on another step.
    private final Map<BlockPos,String> feeds=new HashMap<>();
    private final Set<BlockPos> mixed=new HashSet<>();
    private static BlockPos inventory(BlockPos at,BlockState state){
        if(state.is(Industry.FREIGHT.get()))return FreightContainer.origin(at,state);
        if(state.is(Industry.CRATE.get())&&state.getValue(ChestBlock.TYPE)==ChestType.RIGHT)
            return at.relative(ChestBlock.getConnectedDirection(state));
        return at;
    }
    private void findMixedFeeds(Level level){
        feeds.clear();mixed.clear();
        for(var part:diagram.blocks){
            if(!input(part))continue;
            var at=root.offset(part.anchor().rotate(rotation));
            if(!ClientChunks.loaded(level,at))continue;
            var state=level.getBlockState(at);
            if(!crate(part,state))continue;
            var id=inventory(at,state);
            var previous=feeds.putIfAbsent(id,part.stock());
            if(previous!=null&&!previous.equals(part.stock()))mixed.add(id);
        }
    }
    private record Check(int color,BlockPos fault,String reason){}
    private static Check judged(int color){return new Check(color,null,"");}

    // Never build a second world copy of the model. Compare the exact shell index
    // and rotated orientation while ignoring animation, fill and lighting changes.
    private Check large(Minecraft mc,BlockPos at,Lesson.Part part,Direction face){
        Level level=mc.level;
        if(outside(level,at))return new Check(BLOCKED,at,"超出范围");
        if(!ClientChunks.loaded(level,at))return judged(OTHER);
        var state=level.getBlockState(at);
        var design=Mill.design(part.state());
        boolean placed=state.is(part.state().getBlock());
        if(placed&&!Mill.formed(state))return new Check(TURN,at,"拆掉重放");
        boolean drill=part.key().endsWith("drill");
        if(placed&&Mill.mirrored(state)!=diagram.mirrored)
            return new Check(TURN,at,diagram.mirrored?"要放镜像版":"要放普通版");
        if(placed&&Mill.facing(state)!=face)return new Check(TURN,at,drill?"瞄准现有机器重开投影":"请转向后重放");
        BlockPos under=at.below();
        if(!ClientChunks.loaded(level,under))return judged(OTHER);
        BlockState base=level.getBlockState(under);
        if(drill){
            for(var source:diagram.blocks)if(source.anchor().equals(part.anchor().below())&&source.key().endsWith("_deposit")
                    &&!matchesDeposit(source,base))return new Check(BLOCKED,under,"需要露天资源点");
            if(part.key().equals("drill") && base.getBlock() instanceof dev.frontier.field.DepositBlock deposit
                    && deposit.seam.ticks(false,1)==0)return new Check(BLOCKED,under,"此矿种需要涡轮钻机");
        }else if(part.key().equals("quench")){
            if(!base.getFluidState().is(Fluids.LAVA)||!base.getFluidState().isSource())
                return new Check(BLOCKED,under,"下方要熔岩源");
        }else if(!placed&&!base.isFaceSturdy(level,under,Direction.UP)&&!(base.getBlock() instanceof dev.frontier.field.DepositBlock))
            return new Check(BLOCKED,under,"下方要垫实");
        if(!placed&&MillPlan.printable(mc.player,part.key(),at,face,diagram.mirrored))return judged(FREE);
        boolean unloaded=false;
        for(var c:design.cells){
            var cell=design.at(at,face,c,diagram.mirrored);
            if(outside(level,cell))return new Check(BLOCKED,cell,"超出建筑范围");
            if(!ClientChunks.loaded(level,cell)){unloaded=true;continue;}
            var actual=level.getBlockState(cell);
            if(placed){
                if(!design.matches(actual,c,face,diagram.mirrored))return new Check(BLOCKED,cell,"机身不完整");
            }else if(actual.hasBlockEntity()||!actual.canBeReplaced()||!actual.getFluidState().isEmpty()
                &&!(drill&&actual.getFluidState().is(Fluids.WATER)&&actual.getFluidState().isSource())){
                return new Check(BLOCKED,cell,"位置被占");
            }
        }
        if(unloaded)return judged(OTHER);
        return placed?judged(FIT):new Check(BLOCKED,at,"有人挡住或没权限");
    }
    private int single(Level level,BlockPos pos,Lesson.Part p,Direction face){
        if(outside(level,pos))return BLOCKED;
        if(!ClientChunks.loaded(level,pos))return OTHER;
        var s=level.getBlockState(pos);
        var key=p.key();
        if(key.equals("water")||key.equals("lava")){
            var f=s.getFluidState();
            if(f.isSource()&&f.is(key.equals("water")?Fluids.WATER:Fluids.LAVA))return FIT;
            return s.isAir()?FREE:BLOCKED;
        }
        if(key.endsWith("_deposit"))return matchesDeposit(p,s)?FIT:BLOCKED;
        if(crate(p,s)){
            var keyPos=inventory(pos,s);
            if(s.is(Industry.FREIGHT.get())&&!FreightContainer.assembled(level,keyPos,s))return OTHER;
            if(input(p)&&mixed.contains(keyPos))return BLOCKED;
            return FIT;
        }
        if(key.equals("steel_deck")&&diagram.name.equals("点火与首航")&&foundation(s))return FIT;
        if(input(p)&&depot(s))return face!=null&&s.getValue(LineBlock.FACE)==face?FIT:TURN;
        if(!s.is(p.state().getBlock()))return s.canBeReplaced()?FREE:BLOCKED;
        if(key.equals("industrial_crate")&&s.getValue(ChestBlock.TYPE)!=ChestType.SINGLE)return BLOCKED;
        if(face!=null){
            var facing=p.horizontal()?BlockStateProperties.HORIZONTAL_FACING:BlockStateProperties.FACING;
            if(s.getValue(facing)!=face)return TURN;
        }
        if(s.getBlock() instanceof BeltBlock&&BeltSlope.rise(s)!=p.rise())return TURN;
        if(key.equals("haul_beam")||key.equals("haul_bay")){
            var mode=s.getBlock().getStateDefinition().getProperty(key.equals("haul_beam")?"shape":"port");
            if(mode!=null&&!s.getValue(mode).equals(p.state().getValue(mode)))return TURN;
        }
        if(key.startsWith("rail_dock")&&s.getBlock().getStateDefinition().getProperty("unloading") instanceof BooleanProperty load
            &&s.getValue(load)!=p.state().getValue(load))return TURN;
        if(key.equals("rail")||key.equals("powered_rail")){
            var axis=ahead.getAxis()==Direction.Axis.X?RailShape.EAST_WEST:RailShape.NORTH_SOUTH;
            if(key.equals("rail")?s.getValue(RailBlock.SHAPE)!=axis:s.getValue(PoweredRailBlock.SHAPE)!=axis||!s.getValue(PoweredRailBlock.POWERED))return TURN;
        }
        if(key.equals("girder")&&s.hasProperty(BlockStateProperties.AXIS)&&s.getValue(BlockStateProperties.AXIS)!=Direction.Axis.Y)return TURN;
        return FIT;
    }
    private Check structure(Minecraft mc,BlockPos pos,Lesson.Part p,Direction face){
        if(p.large())return large(mc,pos,p,face);
        Level level=mc.level;
        int c=single(level,pos,p,face);
        if(p.rise()!=0){
            if(c==TURN)return new Check(TURN,pos,"检查斜坡方向");
            if(c==FREE||c==FIT){
                var above=pos.above();
                if(outside(level,above))return new Check(BLOCKED,above,"斜坡超出范围");
                if(!ClientChunks.loaded(level,above))return judged(OTHER);
                var upper=level.getBlockState(above);
                if(c==FREE&&!upper.canBeReplaced())return new Check(BLOCKED,above,"斜坡上方要留空");
                if(c==FIT&&!BeltSlope.paired(level.getBlockState(pos),upper))return new Check(BLOCKED,above,"斜坡不完整");
            }
        }
        if(c==BLOCKED&&p.key().equals("industrial_crate"))
            return new Check(BLOCKED,pos,"托管工厂要单个工业箱 · 潜行右击地面放");
        if(c==BLOCKED&&input(p)&&!outside(level,pos)&&crate(p,level.getBlockState(pos)))
            return new Check(BLOCKED,pos,level.getBlockState(pos).is(Industry.FREIGHT.get())
                ?"不同材料要分箱 · 整箱共用库存":"不同材料要分箱 · 潜行右击地面放单箱");
        if(p.key().equals("pylon")&&(c==FREE||c==FIT)){
            for(int n=1;n<=3;n++){
                var here=pos.above(n);
                if(outside(level,here))return new Check(BLOCKED,here,"塔身超出范围");
                var state=level.getBlockState(here);
                if(c==FIT){
                    if(!state.is(net.minecraft.core.registries.BuiltInRegistries.BLOCK.get(Industry.id("pylon_column"))))
                        return new Check(BLOCKED,here,"塔身不完整");
                }else if(!state.canBeReplaced())return new Check(BLOCKED,here,"塔身位置被占");
            }
        }
        return judged(c);
    }
    private static AABB socket(Mill.Port port){
        var d=port.face();
        var mid=port.pos().getCenter().relative(d,.52);
        return AABB.ofSize(mid,d.getStepX()==0?.55:.09,.55,d.getStepZ()==0?.55:.09);
    }
    private void sample(Minecraft mc){
        sampled=mc.level.getGameTime();correct=total=conflicts=turn=pending=0;
        visible.clear();references.clear();focus=null;focusPort=null;
        findMixedFeeds(mc.level);
        var taking=new HashSet<BlockPos>();
        for(var p:diagram.blocks){
            if(p.step()!=step||p.key().equals("pylon_column"))continue;
            BlockPos pos=root.offset(p.anchor().rotate(rotation));
            var facing=expected(p);
            String name=p.label();
            if(p.key().equals("barrel")&&ClientChunks.loaded(mc.level,pos)&&crate(p,mc.level.getBlockState(pos)))
                name=mc.level.getBlockState(pos).getBlock().getName().getString();
            if(!p.stock().isEmpty()){
                if(ClientChunks.loaded(mc.level,pos)&&depot(mc.level.getBlockState(pos))){facing=feedSide(p);name="收货站";}
                name+=" · "+p.cargo();
            }
            var check=structure(mc,pos,p,facing);
            if(facing!=null)name+=" · 朝"+Lesson.compass(facing);
            AABB hull=p.at(root,rotation);
            if(p.key().equals("pylon"))hull=hull.expandTowards(0,3,0);
            var ports=p.large()&&check.color()!=TURN?Mill.ports(p.key(),pos,facing,diagram.mirrored):List.<Mill.Port>of();
            visible.add(new Cell(p,pos,facing,check.color(),name,hull,ports,check.fault(),check.reason()));
            taking.add(pos);
            total++;
            if(check.color()==FIT)correct++;else if(check.color()==TURN)turn++;else if(check.color()==BLOCKED)conflicts++;
            else if(check.color()==OTHER)pending++;
        }
        // Preserve the relevant socket of any previously placed machine while the
        // current step adds a line, a power source, or a cable terminal against it.
        for(var part:diagram.blocks)if(part.step()<step&&part.large()){
            var anchor=root.offset(part.anchor().rotate(rotation));
            if(!ClientChunks.loaded(mc.level,anchor))continue;
            var state=mc.level.getBlockState(anchor);
            var face=expected(part);
            if(Mill.formed(state)&&(!state.is(part.state().getBlock())||Mill.facing(state)!=face
                    ||Mill.mirrored(state)!=diagram.mirrored))continue;
            for(var port:Mill.ports(part.key(),anchor,face,diagram.mirrored))
                if(taking.contains(port.pos().relative(port.face())))references.add(port);
        }
    }
    private void pick(Minecraft mc){
        focus=null;focusPort=null;
        var eye=mc.player.getEyePosition();var end=eye.add(mc.player.getLookAngle().scale(8));
        double min=64;
        for(var c:visible){
            if(c.hull.distanceToSqr(eye)>64)continue;
            var ray=c.hull.clip(eye,end);
            if(ray.isEmpty()&&!c.hull.contains(eye))continue;
            double dist=ray.map(v->v.distanceToSqr(eye)).orElse(0d);
            if(dist<min){min=dist;focus=c;}
        }
        if(focus!=null)for(var port:focus.ports)if(socket(port).clip(eye,end).isPresent()){focusPort=port;break;}
    }
    @SubscribeEvent public static void render(RenderLevelStageEvent e){
        if(active==null||e.getStage()!=RenderLevelStageEvent.Stage.AFTER_BLOCK_ENTITIES)return;
        var mc=Minecraft.getInstance();if(!active.display(mc))return;
        var buffer=mc.renderBuffers().bufferSource();var type=RenderType.lines();
        active.outline(e,buffer.getBuffer(type));buffer.endBatch(type);
    }
    private static void outlineBox(PoseStack pose,VertexConsumer out,AABB b,int tint,float a){
        LevelRenderer.renderLineBox(pose,out,b,(tint>>16&255)/255f,(tint>>8&255)/255f,(tint&255)/255f,a);
    }
    private Vec3 world(double x,double y,double z){
        var right=ahead.getClockWise();
        return root.getCenter().add(ahead.getStepX()*(x-.5)+right.getStepX()*(z-.5),y-.5,
            ahead.getStepZ()*(x-.5)+right.getStepZ()*(z-.5));
    }
    private static void base(PoseStack pose,VertexConsumer out,Cell cell,boolean picked){
        var box=cell.hull;
        int c=cell.color;
        // Base edges show the occupied rectangle even when most of a model is hollow.
        outlineBox(pose,out,box.setMaxY(box.minY+.075).inflate(.014),c,picked?1f:.8f);
        for(double x=box.minX+1;x<box.maxX;x++)
            outlineBox(pose,out,new AABB(x-.009,box.minY+.045,box.minZ,x+.009,box.minY+.05,box.maxZ),c,.34f);
        for(double z=box.minZ+1;z<box.maxZ;z++)
            outlineBox(pose,out,new AABB(box.minX,box.minY+.045,z-.009,box.maxX,box.minY+.05,z+.009),c,.34f);
        var pad=new AABB(cell.pos).deflate(.05);
        outlineBox(pose,out,pad,0xf0fffd,.98f);
        outlineBox(pose,out,pad.deflate(.07),0xf0fffd,.87f);
        if(cell.facing!=null){
            var d=cell.facing;
            var marker=cell.pos.getCenter().relative(d,.55);
            outlineBox(pose,out,AABB.ofSize(marker,d.getStepX()==0?.26:.05,.26,d.getStepZ()==0?.26:.05),0xffffff,.98f);
        }
    }
    private static boolean routing(Minecraft mc){
        return mc.player!=null&&mc.player.getMainHandItem().getItem() instanceof dev.frontier.field.RouterItem;
    }
    private void practice(PoseStack pose,VertexConsumer out){
        var cue=diagram.steps.get(step).cue();
        if(cue==GuideLayout.Cue.NONE||cue==GuideLayout.Cue.LOW)return;
        var low=root.offset(diagram.blocks.getFirst().anchor().rotate(rotation));
        var high=root.offset(diagram.blocks.get(1).anchor().rotate(rotation));
        if(cue==GuideLayout.Cue.HIGH){
            for(int y=low.getY();y<high.getY();y++)outlineBox(pose,out,new AABB(high.atY(y)).deflate(.035),OTHER,.64f);
            return;
        }
        if(cue==GuideLayout.Cue.FINISH&&correct==total)return;
        // Only mark the actual host face here. The held router draws the live,
        // collision-tested route, including the player's choice of shaft or slope.
        boolean start=cue==GuideLayout.Cue.START;
        var side=start?ahead:ahead.getOpposite();
        var mid=(start?low:high).getCenter().relative(side,.516);
        for(double span:new double[]{.78,.67,.2})
            outlineBox(pose,out,AABB.ofSize(mid,side.getStepX()==0?span:.023,span,side.getStepZ()==0?span:.023),start?0xffad51:FIT,1);
    }
    private void outline(RenderLevelStageEvent e,VertexConsumer out){
        var pose=e.getPoseStack();var eye=e.getCamera().getPosition();
        pose.pushPose();pose.translate(-eye.x,-eye.y,-eye.z);
        practice(pose,out);
        for(var cell:visible){
            var p=cell.pos;
            if(!e.getFrustum().isVisible(cell.hull.inflate(.1)))continue;
            int rise=cell.part.rise();
            if(rise!=0&&(cell.color==FREE||cell.color==FIT)&&routing(Minecraft.getInstance()))continue;
            boolean picked=cell==focus;
            var box=cell.hull.inflate(cell.color==FREE?-.028:.012);
            if(cell.part.state().getBlock() instanceof LineBlock b&&(b.basic||b.key.equals("pipe"))&&cell.facing.getAxis().isHorizontal())
                box=box.setMaxY(p.getY()+.46+Math.abs(rise));
            outlineBox(pose,out,box,cell.color,picked?1f:cell.color==FIT?.35f:.83f);
            if(picked)outlineBox(pose,out,box.inflate(.02),0xffffff,.85f);
            if(cell.part.large()){
                if(cell.color!=FIT)base(pose,out,cell,picked);
                for(var port:cell.ports){
                    var mark=socket(port);
                    outlineBox(pose,out,mark,Lesson.portColor(port),1f);
                    if(port==focusPort)outlineBox(pose,out,mark.inflate(.04),0xffffff,.96f);
                }
            }else if(cell.facing!=null&&cell.color!=FIT){
                var d=cell.facing;Vec3 tip=box.getCenter().relative(d,.43).add(0,.43*rise,0);
                outlineBox(pose,out,AABB.ofSize(tip,d.getStepX()==0?.26:.05,d.getStepY()==0?.26:.05,
                    d.getStepZ()==0?.26:.05),0xffc569,.99f);
            }
            if(cell.fault!=null)outlineBox(pose,out,new AABB(cell.fault).inflate(.025),cell.color,1);
        }
        for(var port:references)outlineBox(pose,out,socket(port),Lesson.portColor(port),.98f);
        for(var cable:diagram.cables)if(cable.action(step)){
            int tint=cable.removal()==step?0xff7959:0xffc569;
            var a=world(cable.x(),cable.y(),cable.z());
            var b=world(cable.x2(),cable.y2(),cable.z2());
            outlineBox(pose,out,AABB.ofSize(a,.23,.23,.23),tint,1);
            outlineBox(pose,out,AABB.ofSize(b,.23,.23,.23),tint,1);
            for(int j=0;j<20;j+=2)for(int k=0;k<2;k++){
                double t=(j+k)/20d;
                Vec3 v=a.lerp(b,t).add(0,-.9*t*(1-t),0);
                out.addVertex(pose.last(),(float)v.x,(float)v.y,(float)v.z).setColor(0xff000000|tint)
                    .setNormal(pose.last(),(float)(b.x-a.x),(float)(b.y-a.y),(float)(b.z-a.z));
            }
        }
        pose.popPose();
    }
    @SubscribeEvent public static void hud(RenderGuiEvent.Post event){
        var mc=Minecraft.getInstance();
        if(active==null||!active.display(mc)||mc.getDebugOverlay().showDebugScreen())return;
        active.status(mc,event.getGuiGraphics());
    }
    private void status(Minecraft mc,net.minecraft.client.gui.GuiGraphics g){
        String label=(diagram.mirrored?"镜像图解 ":"图解 ")+(page+1)+"  ·  "+(step+1)+"/"+diagram.steps.size()+"  "+diagram.steps.get(step).name();
        String detail;
        int color=FREE;
        String help=IndustryClient.GUIDE.getTranslatedKeyMessage().getString()+" 图解  ·  Alt + 滚轮换步  ·  "
            +IndustryClient.PLAN.getTranslatedKeyMessage().getString()+" 备料  ·  "+(diagram.mirrored?"图中东面朝":"向")+Lesson.compass(ahead);
        var cue=diagram.steps.get(step).cue();
        if(cue.hands()){
            detail=switch(cue){
                case START->"主手布线仪，副手传送带 · 右击橙框";
                case AIM->"瞄准绿框 · 看预览是否为 3 段斜坡";
                default->"潜行右击绿框换路线，朝空气潜行右击取消";
            };
            color=cue==GuideLayout.Cue.START?0xffad51:FIT;
        }else if(cue==GuideLayout.Cue.FINISH&&conflicts+pending+turn==0){
            detail=correct==total?"斜带已接好 · 打开高桶检查圆石":"看到 3 段斜坡时，松开潜行右击高桶绿框";
            color=FIT;
        }else if(focus!=null){
            color=focus.color;
            detail=switch(color){case FIT->"已对上";case BLOCKED->"位置被占";case TURN->"检查朝向或模式";case OTHER->"未加载";default->"还没放";};
            if(!focus.reason.isEmpty())detail=focus.reason;
            detail+="  "+focus.name;
            if(focus.fault!=null)help="检查 "+focus.fault.toShortString()+"  ·  Alt + 滚轮换步";
            else if(focusPort!=null){
                color=Lesson.portColor(focusPort);
                help=Lesson.connection(focusPort)+"  ·  接在 "+
                    focusPort.pos().relative(focusPort.face()).toShortString();
            }else if(focus.part.large()){
                help="放置点 "+focus.pos.toShortString()+"  ·  "+focus.part.dimensions()+"  ·  "
                    +MillPreview.keyName()+" 转向  "+MillPreview.mirrorKeyName()+" 镜像";
            }
         }else if(total==0){
            boolean cut=diagram.cables.stream().anyMatch(c->c.removal()==step);
            long spans=diagram.cables.stream().filter(c->c.step()==step).count();
            detail=cut?"拆掉红线 · 右击一端，再潜行右击另一端":spans>0?"用架线盘接 "+spans+" 段 · 需导线 "+spans+" 根":
                diagram.icon.equals("haul_head")&&step+1==diagram.steps.size()?"母站存够 2,944 FE，单圈试车后收 16 圆石":
                diagram.icon.equals("haul_head")?"在母站放车装货，再验线、登记":diagram.instructions(step);
            color=cut?0xff7959:TURN;
        }
        else if(pending>0){
            color=OTHER;
            detail="待加载 "+pending+"  ·  已对上 "+correct+"/"+total+"  ·  冲突 "+conflicts;
            help="靠近蓝灰色轮廓，或调高渲染距离";
        }
        else detail="已对上 "+correct+"/"+total+"  ·  冲突 "+conflicts+"  ·  待调整 "+turn;
        // Router notifications use the vanilla action bar near the bottom.
        // Keep a compact step below its preview HUD (y=42..84), above the crosshair.
        boolean compact=routing(mc)&&(cue.hands()||cue==GuideLayout.Cue.FINISH);
        if(compact){
            label="图解 "+(page+1)+"  ·  "+(step+1)+"/"+diagram.steps.size()+"  ·  Alt + 滚轮换步";
            help="";
        }
        int left=compact?8:7,top=compact?88:g.guiHeight()-95,height=compact?29:41;
        int width=Math.min(g.guiWidth()-14,Math.max(mc.font.width(label),Math.max(mc.font.width(detail),mc.font.width(help)))+14);
        dev.frontier.client.FrontierUi.hud(g,left,top,width,height);g.fill(left+2,top+2,left+4,top+height-2,0xff000000|color);
        g.drawString(mc.font,mc.font.plainSubstrByWidth(label,width-10),left+7,top+5,0xfff1f6ef,false);
        g.drawString(mc.font,mc.font.plainSubstrByWidth(detail,width-10),left+7,top+17,0xff000000|color,false);
        if(!compact)g.drawString(mc.font,mc.font.plainSubstrByWidth(help,width-10),left+7,top+29,0xffacc5d0,false);
    }
}
