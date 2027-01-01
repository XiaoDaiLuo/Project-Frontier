package dev.frontier.industry;

import com.mojang.blaze3d.platform.InputConstants;
import com.mojang.blaze3d.vertex.*;
import java.util.*;
import net.minecraft.client.*;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.renderer.*;
import net.minecraft.client.renderer.texture.*;
import net.minecraft.client.resources.model.BakedModel;
import net.minecraft.core.*;
import net.minecraft.network.chat.Component;
import net.minecraft.util.RandomSource;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.inventory.InventoryMenu;
import net.minecraft.world.item.context.BlockPlaceContext;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.BlockItem;
import net.minecraft.world.phys.shapes.CollisionContext;
import dev.frontier.grid.ClaimAccess;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.*;
import net.neoforged.api.distmarker.Dist;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.neoforge.client.event.*;
import net.neoforged.neoforge.client.model.data.ModelData;
import net.neoforged.neoforge.client.settings.IKeyConflictContext;
import net.neoforged.neoforge.client.settings.KeyConflictContext;
import net.neoforged.neoforge.network.PacketDistributor;
import org.lwjgl.glfw.GLFW;

/**
 * Translucent world-space assembly, geometry and textures from the real block
 * models. No world edits, temporary entities, own shader or fixed screen size.
 */
@EventBusSubscriber(modid="frontier",value=Dist.CLIENT)
public final class MillPreview {
    private static final int OK=0x52e6cf, BAD=0xff6c5d, WARN=0xffc478, WHITE=0xf1fffa;
    private static final KeyMapping ORIENT=new KeyMapping("key.frontier.orient",KeyConflictContext.IN_GAME,
        InputConstants.Type.KEYSYM,GLFW.GLFW_KEY_R,"key.categories.frontier");
    private static final IKeyConflictContext MACHINE=new IKeyConflictContext() {
        public boolean isActive() {
            var mc=Minecraft.getInstance();
            var p=mc.player;
            if(mc.level==null || mc.screen!=null || mc.getOverlay()!=null || p==null
                    || !p.mayBuild() || p.isSpectator() || p.containerMenu!=p.inventoryMenu)return false;
            // A number key followed immediately by M precedes handleKeybinds.
            // Read the queued selection in vanilla priority order, without
            // draining the slot, so the map and the mirror see the same hand.
            var main=p.getMainHandItem();
            if(!p.isCreative() || !(mc.options.keySaveHotbarActivator.isDown() || mc.options.keyLoadHotbarActivator.isDown())) {
                var slots=mc.options.keyHotbarSlots;
                for(int i=slots.length-1;i>=0;i--)if(((dev.frontier.mixin.PendingKey)slots[i]).frontier$pendingClicks()>0) {
                    main=p.getInventory().getItem(i);
                    break;
                }
            }
            return (main.isEmpty()?p.getOffhandItem():main).getItem() instanceof MillItem;
        }
        public boolean conflicts(IKeyConflictContext other) {
            return other==this || KeyConflictContext.IN_GAME.conflicts(other);
        }
    };
    private static final KeyMapping MIRROR=new KeyMapping("key.frontier.mirror",MACHINE,
        InputConstants.Type.KEYSYM,GLFW.GLFW_KEY_M,"key.categories.frontier");
    private static final RandomSource RANDOM=RandomSource.create(8);
    private static final Direction[] SIDES={null,Direction.NORTH,Direction.SOUTH,Direction.EAST,Direction.WEST,Direction.UP,Direction.DOWN};
    private static View last;
    private static LinePreview lineFrame;
    private static BlockPos guideSkip;
    private static int playerHash;
    private static final Set<String> synced=new HashSet<>();
    private static int beltPlayer;
    private record Cursor(int world,long tick,BlockPos pos,Direction side,Direction yaw,boolean hold,int rotation,boolean mirrored,String key){}
    private record View(Cursor cursor,MillPlan plan,List<Mill.Port> ports,AABB bounds){}
    private MillPreview(){}
    private static BeltBlock heldBelt(Minecraft mc) {
        if (mc.player==null || mc.level==null || mc.player.isSpectator()) return null;
        return mc.player.getMainHandItem().getItem() instanceof BlockItem b && b.getBlock() instanceof BeltBlock belt ? belt : null;
    }
    private record Placement(BlockPos pos, BlockState state, boolean clear, boolean sneak) {}
    private static Placement beltPlacement(Minecraft mc) {
        BeltBlock belt=heldBelt(mc);
        if (belt==null || mc.screen!=null || mc.options.hideGui || !(mc.hitResult instanceof BlockHitResult hit)
                || hit.getType()!=HitResult.Type.BLOCK) return null;
        var player=mc.player;
        var ctx=new BlockPlaceContext(player,InteractionHand.MAIN_HAND,player.getMainHandItem(),hit);
        var pos=ctx.getClickedPos();
        if (!dev.frontier.sky.ClientChunks.loaded(mc.level,pos) || !dev.frontier.sky.ClientChunks.loaded(mc.level,hit.getBlockPos())) return null;
        var target=mc.level.getBlockState(hit.getBlockPos());
        boolean sneak=!player.isSecondaryUseActive() && (Mill.formed(target)
            || target.is(Industry.FREIGHT.get())
            || target.getBlock() instanceof net.minecraft.world.level.block.ChestBlock
            || target.getBlock() instanceof net.minecraft.world.level.block.BarrelBlock
            || target.getBlock() instanceof dev.frontier.grid.GridBlock
            || target.getBlock() instanceof dev.frontier.dispatch.DispatchBlock);
        int slope=MillControls.slope(player);
        if (slope!=0) {
            var plan=SlopePlacement.plan(ctx,belt,slope);
            return new Placement(plan.root(),plan.state(),plan.clear(),sneak);
        }
        var state=belt.getStateForPlacement(ctx);
        boolean fits=ctx.canPlace() && ClaimAccess.canEdit(player,pos) && state.canSurvive(mc.level,pos)
            && mc.level.isUnobstructed(state,pos,CollisionContext.of(player));
        return new Placement(pos,state,fits,sneak);
    }
    @SubscribeEvent public static void keys(RegisterKeyMappingsEvent event){
        event.register(ORIENT);
        event.register(MIRROR);
    }
    /** FTB Chunks opens its map on the raw key event, before any tick listener.
     * Only give this binding precedence while its placement context is active. */
    public static boolean usesMapKey(KeyMapping map,int key,int scan) {
        return !MIRROR.isUnbound() && MIRROR.matches(key,scan) && MIRROR.getKeyModifier()==map.getKeyModifier()
            && MACHINE.isActive();
    }
    @SubscribeEvent public static void repeat(InputEvent.Key e) {
        if(e.getAction()!=GLFW.GLFW_REPEAT || !MACHINE.isActive())return;
        if(MIRROR.matches(e.getKey(),e.getScanCode()))MIRROR.consumeClick();
        if(ORIENT.matches(e.getKey(),e.getScanCode()))ORIENT.consumeClick();
    }
    // The hotbar can change inside handleKeybinds. Process pending inputs
    // after that change, but before useItemOn can send a placement packet.
    @SubscribeEvent public static void beforeUse(InputEvent.InteractionKeyMappingTriggered event) {
        if(event.isUseItem() && event.getHand()==InteractionHand.MAIN_HAND)prepare(Minecraft.getInstance());
    }
    private static void prepare(Minecraft mc) {
        var p=mc.player;
        if(playerHash!=System.identityHashCode(p)) {
            playerHash=System.identityHashCode(p);
            synced.clear();
            last=null;
            cargo=null;
        }
        boolean flip=false;
        while(MIRROR.consumeClick())flip=!flip;
        String key=MillControls.held(p);
        if(key.isEmpty()){
            last=null;
            return;
        }
        int rotate=0;
        while(ORIENT.consumeClick())rotate++;
        if(mc.level==null || mc.screen!=null || mc.getOverlay()!=null || mc.gameMode==null || mc.getConnection()==null
                || !p.mayBuild() || p.containerMenu!=p.inventoryMenu)return;
        flip&=Mill.supports(key);
        boolean initial=synced.add(key);
        if(!initial && rotate==0 && !flip)return;
        boolean reset=rotate!=0 && (p.isShiftKeyDown() || mc.options.keyShift.isDown()
                || net.minecraft.client.gui.screens.Screen.hasShiftDown());
        int turns=reset?0:(MillControls.turns(p,key)+rotate)&3;
        boolean mirror=!reset && (MillControls.mirrored(p,key)^flip);
        MillControls.set(p,turns,mirror);
        last=null;
        cargo=null;
        ((dev.frontier.mixin.PlacementSlot)mc.gameMode).frontier$syncSlot();
        PacketDistributor.sendToServer(new MillControls.Orient(key,turns,mirror));
        if(Mill.supports(key) && (flip||reset))
            p.displayClientMessage(Component.translatable(reset?"frontier.mill.reset":mirror?"frontier.mill.mirror":"frontier.mill.normal"),true);
    }
    @SubscribeEvent public static void input(ClientTickEvent.Post event) {
        var mc=Minecraft.getInstance();
        lineFrame=null;
        prepare(mc);
        var belt=heldBelt(mc);
        if(belt!=null && System.identityHashCode(mc.player)!=beltPlayer && mc.getConnection()!=null) {
            beltPlayer=System.identityHashCode(mc.player);
            PacketDistributor.sendToServer(new MillControls.BeltDirection(MillControls.belt(mc.player),MillControls.slope(mc.player)));
        }
        if(MillControls.hand(mc.player)!=null)return;
        while(ORIENT.consumeClick()) {
            var p=mc.player;
            if(mc.screen!=null)continue;
            if(belt!=null) {
                var placement=beltPlacement(mc);
                Direction current=MillControls.belt(p);
                if(current==null)current=placement==null?p.getDirection():placement.state.getValue(LineBlock.FACE);
                int grade=MillControls.slope(p);
                Direction next;
                if(p.isShiftKeyDown()){
                    next=null;grade=0;
                }else if(net.minecraft.client.gui.screens.Screen.hasAltDown()){
                    next=current==Direction.UP?Direction.DOWN:Direction.UP;
                    grade=0;
                }else if(net.minecraft.client.gui.screens.Screen.hasControlDown()){
                    grade=grade==0?1:grade>0?-1:0;
                    next=current.getAxis().isVertical()?null:MillControls.belt(p);
                }else next=current.getAxis().isVertical()?p.getDirection():current.getClockWise();
                MillControls.belt(p,next,grade);
                PacketDistributor.sendToServer(new MillControls.BeltDirection(next,grade));
                String heading=next==null?"传送带 · 自动对准":"传送带 · 出口朝"+Lesson.compass(next);
                if(next==null||next.getAxis().isHorizontal())heading+=" · "+gradeName(grade);
                p.displayClientMessage(Component.literal(heading),true);
            }
        }
    }
    @SubscribeEvent public static void tooltip(net.neoforged.neoforge.event.entity.player.ItemTooltipEvent event){
        if(event.getItemStack().getItem() instanceof BlockItem block && block.getBlock() instanceof BeltBlock) {
            event.getToolTip().add(Component.translatable("frontier.slope.keys",keyName()).withStyle(net.minecraft.ChatFormatting.GRAY));
            event.getToolTip().add(Component.translatable("frontier.slope.tip").withStyle(net.minecraft.ChatFormatting.GRAY));
            event.getToolTip().add(Component.literal("§7箭头指向运送方向。潜行可贴着机器放，扳手可改已铺的方向"));
        }
        if(!(event.getItemStack().getItem() instanceof MillItem item))return;
        var d=Mill.DESIGNS.get(item.key());
        var tips=event.getToolTip();
        tips.add(Component.literal("§6整机  §f"+d.w+" × "+d.d+" × "+d.h+" §7（宽、深、高），一次放好"));
        tips.add(keysHint().withStyle(net.minecraft.ChatFormatting.GRAY));
        if(net.minecraft.client.gui.screens.Screen.hasShiftDown()){
            tips.add(Component.literal("§7主手拿着时放置距离 +5 格，潜行可关闭自动对齐"));
            tips.add(Component.literal("§7"+(d.drill()?"把底座正中对准资源点":"把正面底边中点对准要放的地面")));
            if(item.key().equals("quench"))tips.add(Component.literal("§6机器对准格的正下方留一格熔岩源，接上水才工作"));
            var row=new LinkedHashMap<String,Integer>();
            for(var port:d.ports)row.merge(port.role,1,Integer::sum);
            var text=Component.empty();
            for(var entry:row.entrySet()) {
                String role=entry.getKey();
                var sample=new Mill.Port(BlockPos.ZERO,Direction.NORTH,role,0);
                String name=switch(role){case "item_in"->"进料";case "item_out"->"出料";default->Mill.portLabel(sample);};
                text.append(Component.literal(name+(entry.getValue()>1?" ×"+entry.getValue():"")+"  ").withColor(Lesson.portColor(sample)));
            }
            tips.add(text);
        }
    }
    static String keyName(){return ORIENT.getTranslatedKeyMessage().getString();}
    static String mirrorKeyName(){return MIRROR.getTranslatedKeyMessage().getString();}
    private static net.minecraft.network.chat.MutableComponent keysHint() {
        return Component.translatable("frontier.mill.keys",keyName(),mirrorKeyName(),
            Minecraft.getInstance().options.keyShift.getTranslatedKeyMessage());
    }
    private static String gradeName(int grade){
        return Component.translatable(grade>0?"frontier.slope.up":grade<0?"frontier.slope.down":"frontier.slope.flat").getString();
    }
    private record CargoView(Cursor cursor,BlockPos origin,Direction face,FreightContainer.Placement plan){}
    private static CargoView cargo;
    private static CargoView freight(Minecraft mc){
        var player=mc.player;
        var hand=MillControls.hand(player);
        if(hand==null||mc.level==null||player.isSpectator()||mc.screen!=null||mc.options.hideGui
                ||!player.getItemInHand(hand).is(Industry.FREIGHT.get().asItem())
                ||!(mc.hitResult instanceof BlockHitResult hit)||hit.getType()!=HitResult.Type.BLOCK)return null;
        var cursor=new Cursor(System.identityHashCode(mc.level),mc.level.getGameTime(),hit.getBlockPos(),
            hit.getDirection(),player.getDirection(),player.isShiftKeyDown(),MillControls.turns(player),false,"freight_container");
        if(cargo!=null&&cargo.cursor.equals(cursor))return cargo;
        var context=new BlockPlaceContext(player,hand,player.getItemInHand(hand),hit);
        var state=Industry.FREIGHT.get().getStateForPlacement(context);
        return cargo=new CargoView(cursor,context.getClickedPos(),state.getValue(FreightContainer.FACE),
            FreightContainer.layout(context,state));
    }
    private static View current(Minecraft mc) {
        var p=mc.player;
        if(p==null || mc.level==null || mc.options.hideGui || p.isSpectator()||mc.screen!=null
                || !(mc.hitResult instanceof BlockHitResult hit)||hit.getType()!=HitResult.Type.BLOCK)return null;
        InteractionHand hand=MillControls.hand(p);
        if(hand==null)return null;
        ItemStack held=p.getItemInHand(hand);
        if(!(held.getItem() instanceof MillItem item))return null;
        var cursor=new Cursor(System.identityHashCode(mc.level),mc.level.getGameTime(),hit.getBlockPos(),
            hit.getDirection(),p.getDirection(),p.isShiftKeyDown(),MillControls.turns(p),MillControls.mirrored(p),item.key());
        if(last!=null && last.cursor.equals(cursor))return last;
        var plan=MillPlan.resolve(new BlockPlaceContext(p,hand,held,hit),item.key());
        var d=plan.design;
        last=new View(cursor,plan,Mill.ports(d.key,plan.origin,plan.face,plan.mirrored),
            Mill.bounds(d.key,plan.origin,plan.face,plan.mirrored));
        return last;
    }
    @SubscribeEvent public static void draw(RenderLevelStageEvent event) {
        if(event.getStage()!=RenderLevelStageEvent.Stage.AFTER_TRANSLUCENT_BLOCKS)return;
        var mc=Minecraft.getInstance();
        var view=current(mc);
        lineFrame=view==null?LinePreview.pick(mc):null;
        if(view==null){
            // The lesson keeps its target outline and step. Only suppress the duplicate
            // translucent model in the held part's cell during the guide pass.
            guideSkip=lineFrame==null?null:lineFrame.pos();
            try { FieldPlan.materialize(mc,event); }
            finally { guideSkip=null; }
            var box=freight(mc);
            if(box!=null){
                drawPreview(event,box.origin,box.face,box.plan.states(),box.plan.blocked(),OK);
                return;
            }
            showSockets(mc,event);
            if(lineFrame!=null){
                lineFrame.draw(event);
                return;
            }
            var belt=beltPlacement(mc);
            if (belt!=null) drawPreview(event,belt.pos,belt.state.getValue(LineBlock.FACE),
                Map.of(belt.pos,belt.state),belt.clear?Set.of():Set.of(belt.pos),belt.sneak?WARN:OK);
            return;
        }
        var src=mc.renderBuffers().bufferSource();
        var poses=event.getPoseStack();
        Vec3 cam=event.getCamera().getPosition();
        poses.pushPose();
        poses.translate(-cam.x,-cam.y,-cam.z);
        var plan=view.plan;
        int paint=plan.clear()?OK:BAD;
        var type=RenderType.entityTranslucentCull(InventoryMenu.BLOCK_ATLAS);
        var translucent=src.getBuffer(type);
        ghost(mc,poses,translucent,plan.design,plan.origin,plan.face,plan.states,plan.errors.keySet(),plan.clear(),0x86ffef,.54f);
        src.endBatch(type);
        var out=src.getBuffer(RenderType.lines());
        var bounds=view.bounds;
        var floor=bounds.setMaxY(bounds.minY+.05).inflate(.012);
        box(poses,out,floor,paint,.96f);
        for(double x=bounds.minX+1;x<bounds.maxX;x++)
            box(poses,out,new AABB(x-.003,bounds.minY+.05,bounds.minZ,x+.003,bounds.minY+.054,bounds.maxZ),paint,.41f);
        for(double z=bounds.minZ+1;z<bounds.maxZ;z++)
            box(poses,out,new AABB(bounds.minX,bounds.minY+.05,z-.003,bounds.maxX,bounds.minY+.054,z+.003),paint,.41f);
        box(poses,out,new AABB(plan.origin).inflate(.013),WHITE,1);
        box(poses,out,new AABB(plan.origin).deflate(.055),WHITE,.72f);
        for(var p:view.ports) {
            int color=Lesson.portColor(p);
            outlinePort(poses,out,p,color);
        }
        for(BlockPos bad:plan.errors.keySet())box(poses,out,new AABB(bad).inflate(.018),BAD,1);
        poses.popPose();
        src.endBatch(RenderType.lines());
    }
    /** Reuse the assembly preview renderer for short placements built from real block models. */
    public static void drawPreview(RenderLevelStageEvent event,BlockPos origin,Direction facing,
            Map<BlockPos,BlockState> states,Set<BlockPos> errors,int tint) {
        var mc=Minecraft.getInstance();
        var poses=event.getPoseStack();
        Vec3 eye=event.getCamera().getPosition();
        var buffers=mc.renderBuffers().bufferSource();
        var layer=RenderType.entityTranslucentCull(InventoryMenu.BLOCK_ATLAS);
        poses.pushPose();
        poses.translate(-eye.x,-eye.y,-eye.z);
        ghost(mc,poses,buffers.getBuffer(layer),null,origin,facing,states,errors,errors.isEmpty(),tint,.65f);
        buffers.endBatch(layer);
        poses.popPose();
    }

    static void ghost(Minecraft mc,PoseStack poses,VertexConsumer translucent,Mill.Design d,
                      BlockPos origin,Direction direction,Map<BlockPos,BlockState> states,Set<BlockPos> errors,
                      boolean clear,int tint,float alpha) {
        var models=mc.getBlockRenderer();
        for(var row:states.entrySet()) {
            BlockPos pos=row.getKey();
            if(pos.equals(guideSkip))continue;
            BlockState state=row.getValue();
            boolean blocked=errors.contains(pos);
            poses.pushPose();
            poses.translate(pos.getX(),pos.getY(),pos.getZ());
            model(poses.last(),translucent,models.getBlockModel(state),state,blocked?BAD:clear?tint:0xffba8f,blocked?.74f:alpha);
            poses.popPose();
        }
        if(d==null)return;
        poses.pushPose();
        boolean mirrored=Mill.mirrored(states.get(origin));
        poses.translate(origin.getX(),origin.getY(),origin.getZ());
        MillRenderer.orient(poses,d,direction,mirrored);
        for(var part:d.motion){
            if(part.activeOnly)continue;
            var baked=MillRenderer.model(part,mirrored);
            if(baked==null)continue;
            poses.pushPose();
            MillRenderer.transform(poses,part,part.phase,mirrored);
            model(poses.last(),translucent,baked,states.get(origin),clear?tint:0xffb697,alpha+.08f);
            poses.popPose();
        }
        poses.popPose();
    }
    private static void model(PoseStack.Pose pose,VertexConsumer out,BakedModel model,BlockState s,int color,float alpha) {
        for(Direction dir:SIDES) {
            RANDOM.setSeed(42);
            for(var quad:model.getQuads(s,dir,RANDOM,ModelData.EMPTY,null)) {
                float shade=switch(quad.getDirection().getAxis()){case Y->1;case Z->.91f;case X->.79f;};
                out.putBulkData(pose,quad,red(color)*shade,green(color)*shade,blue(color)*shade,alpha,LightTexture.FULL_BRIGHT,OverlayTexture.NO_OVERLAY);
            }
        }
    }
    private static float red(int c){return ((c>>16)&255)/255f;}
    private static float green(int c){return ((c>>8)&255)/255f;}
    private static float blue(int c){return (c&255)/255f;}
    private static void box(PoseStack poses,VertexConsumer out,AABB box,int c,float a) {
        LevelRenderer.renderLineBox(poses,out,box,red(c),green(c),blue(c),a);
    }
    private static void outlinePort(PoseStack poses,VertexConsumer out,Mill.Port p,int color) {
        Direction dir=p.face();
        boolean x=dir.getAxis()==Direction.Axis.X;
        Vec3 panel=p.pos().getCenter().relative(dir,.512);
        box(poses,out,AABB.ofSize(panel,x?.032:.77,.74,x?.77:.032),color,1);
        Vec3 tip=panel.relative(dir,.22);
        box(poses,out,AABB.ofSize(tip,x?.42:.07,.07,x?.07:.42),color,1);
        double offset=p.role().endsWith("in")?.04:.4;
        box(poses,out,AABB.ofSize(panel.relative(dir,offset),.158,.158,.158),color,1);
    }
    private static String mode(Minecraft mc){
        var item=mc.player.getMainHandItem();
        var id=net.minecraft.core.registries.BuiltInRegistries.ITEM.getKey(item.getItem());
        if(id.equals(Industry.id("router")))item=mc.player.getOffhandItem();
        if(item.getItem() instanceof net.minecraft.world.item.BlockItem b && b.getBlock() instanceof LineBlock line)
            return line.wet?"fluid_":"item_";
        if(item.getItem() instanceof Canister)return "fluid_";
        if(id.getNamespace().equals("frontier"))return switch(id.getPath()){
            case "line_tap","resonant_tap","accumulator","matrix_bank","hearth_generator" -> "power";
            case "wrench","sensor" -> "all";
            default -> "";
        };
        if(id.getNamespace().equals("minecraft"))return switch(id.getPath()){
            case "comparator","repeater","lever","redstone","redstone_block","redstone_torch" -> "control";
            default -> "";
        };
        return "";
    }
    private static void showSockets(Minecraft mc,RenderLevelStageEvent event){
        if(mc.level==null||mc.player==null||mc.screen!=null||mc.options.hideGui||mc.player.isSpectator()
            ||!(mc.hitResult instanceof BlockHitResult hit)||hit.getType()!=HitResult.Type.BLOCK)return;
        var here=hit.getBlockPos();
        var state=mc.level.getBlockState(here);
        if(!Mill.formed(state))return;
        String focus=mode(mc);
        if(focus.isEmpty())return;
        var d=Mill.design(state);
        if(d==null)return;
        var front=Mill.facing(state);
        var core=Mill.anchor(here,state);
        var buffer=mc.renderBuffers().bufferSource();
        var poses=event.getPoseStack();
        var camera=event.getCamera().getPosition();
        poses.pushPose();
        poses.translate(-camera.x,-camera.y,-camera.z);
        var lines=buffer.getBuffer(RenderType.lines());
        if(focus.equals("control")||focus.equals("all")){
            var panel=d.at(core,front,d.control,Mill.mirrored(state)).getCenter().relative(front,.515);
            boolean across=front.getAxis()==Direction.Axis.Z;
            box(poses,lines,AABB.ofSize(panel,across?.74:.04,.68,across?.04:.74),0xff624d,1);
        }
        for(var port:Mill.ports(d.key,core,front,Mill.mirrored(state))){
            if(!focus.equals("all")&&!port.role().startsWith(focus))continue;
            outlinePort(poses,lines,port,Lesson.portColor(port));
        }
        poses.popPose();
        buffer.endBatch(RenderType.lines());
    }
    @SubscribeEvent public static void hud(RenderGuiEvent.Post event) {
        var mc=Minecraft.getInstance();
        if(mc.player==null||mc.level==null||mc.options.hideGui||mc.screen!=null||mc.getDebugOverlay().showDebugScreen())return;
        var view=current(mc);var g=event.getGuiGraphics();
        var box=freight(mc);
        if(box!=null){
            var blocked=box.plan.blocked();
            String status=blocked.isEmpty()?"可放置 · "+FreightInventory.SIZE+" 格共用库存":"检查空间与领地 · "+blocked.iterator().next().toShortString();
            panel(g,mc,Industry.FREIGHT.get().getName().getString()+"  2×3×2   门朝"+Lesson.compass(box.face),
                status,keyName()+" 转向   潜行 + "+keyName()+" 复位",blocked.isEmpty()?OK:BAD);
            return;
        }
        var line=lineFrame;
        if(line!=null && mc.hitResult==line.hit() && !mc.player.isSpectator()
                && mc.player.getMainHandItem().is(line.state().getBlock().asItem())){
            panel(g,mc,line.title(),line.status(),line.route(),line.tint());
            return;
        }
        var belt=beltPlacement(mc);
        if(belt!=null) {
            Direction out=belt.state.getValue(LineBlock.FACE);
            boolean left=belt.state.getValue(BeltBlock.LEFT), right=belt.state.getValue(BeltBlock.RIGHT);
            boolean back=belt.state.getValue(BeltBlock.BACK);
            String joint=(left||right)&&(back||left&&right)?"汇入":left?"左转":right?"右转":out.getAxis().isVertical()?"垂直":"直行";
            int grade=BeltSlope.rise(belt.state);
            if (grade!=0) joint=gradeName(grade);
            String control=Component.translatable("frontier.slope.keys",keyName()).getString();
            panel(g,mc,belt.state.getBlock().getName().getString()+" · "+joint+" · 出口朝"+Lesson.compass(out),
                !belt.clear?(grade==0?"位置受阻":Component.translatable("frontier.slope.blocked").getString()):belt.sneak?"潜行右击贴靠放置":MillControls.belt(mc.player)==null?"自动对齐，箭头是运送方向":"方向已锁定",
                control,!belt.clear?BAD:belt.sneak?WARN:OK);
            return;
        }
        if(view!=null) {
            var plan=view.plan;var d=plan.design;
            String title=d.block().getName().getString()+"  "+d.w+"×"+d.d+"×"+d.h+"   朝"+Lesson.compass(plan.face)
                +"  ·  "+Component.translatable(plan.mirrored?"frontier.mill.mirror":"frontier.mill.normal").getString();
            int color=!plan.clear()?BAD:plan.overhang>0||!plan.warning.isEmpty()?WARN:OK;
            String status=!plan.clear()?plan.message()+"  ×"+plan.errors.size():!plan.warning.isEmpty()?"可放置 · "+plan.warning:plan.overhang>0?"可放置 · 悬空 "+plan.overhang+" 格":
                !plan.mineral.isEmpty()?plan.mineral:view.cursor.hold?"精确放置":plan.snap.isEmpty()?"这里放得下":plan.snap;
            if(!plan.clear() && !plan.errors.isEmpty())status+="  "+plan.errors.keySet().iterator().next().toShortString();
            String control=keysHint().getString();
            String hint=FieldPlan.alignment(mc,plan,keyName());
            panel(g,mc,title,status,hint.isEmpty()?control:hint,color);
        } else if(mc.hitResult instanceof BlockHitResult hit&&hit.getType()==HitResult.Type.BLOCK) {
            if(mc.player.getMainHandItem().getItem() instanceof dev.frontier.field.SurveyorItem)return;
            BlockPos pos=hit.getBlockPos();
            var state=mc.level.getBlockState(pos);
            if(Mill.control(state)&&hit.getDirection()==Mill.facing(state)){
                panel(g,mc,Mill.design(state).block().getName().getString()+"   红石控制",
                    "红石信号停机 · 比较器输出"+(Mill.design(state).key.equals("fuel_turbine") || Mill.design(state).key.equals("fusion_core")?"储电":"产物量"),"",0xff725f);
                return;
            }
            var port=Mill.port(pos,state);
            if(port==null || port.face()!=hit.getDirection())return;
            Direction travel=port.role().endsWith("in")?port.face().getOpposite():port.face();
            String name=Mill.design(state).block().getName().getString();
            String desc=port.role().equals("power")?"配电端子贴在这个接口外":(port.role().startsWith("fluid")?"管道":"输送带")+"箭头朝"+Lesson.compass(travel);
            String choice=mode(mc);
            if(mc.player.getMainHandItem().getItem() instanceof Canister && port.role().startsWith("fluid_"))
                desc=port.role().equals("fluid_in")?"潜行右击 · 灌入液体":"右击 · 抽取液体";
            boolean conflict=!choice.isEmpty()&&!choice.equals("all")&&!port.role().startsWith(choice);
            panel(g,mc,name+"   "+Mill.portLabel(port),desc,conflict?"手里的东西接不上这个接口":"",conflict?WARN:Lesson.portColor(port));
        }
    }
    private static void panel(GuiGraphics g,Minecraft mc,String first,String second,String third,int c) {
        int x=7,y=g.guiWidth()<544?45:8;
        int width=Math.min(g.guiWidth()-14,Math.max(mc.font.width(first),Math.max(mc.font.width(second),mc.font.width(third)))+16);
        int h=third.isEmpty()?30:42;
        g.fill(x,y,x+width,y+h,0xdf0a1922);
        g.fill(x,y,x+2,y+h,0xff000000|c);
        g.drawString(mc.font,mc.font.plainSubstrByWidth(first,width-14),x+8,y+5,0xfff0f8ef,false);
        g.drawString(mc.font,mc.font.plainSubstrByWidth(second,width-14),x+8,y+17,0xff000000|c,false);
        if(!third.isEmpty())g.drawString(mc.font,mc.font.plainSubstrByWidth(third,width-14),x+8,y+29,0xffacbbc8,false);
    }
}

