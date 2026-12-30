package dev.frontier.field;

import dev.frontier.industry.BeltSlope;

import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.blaze3d.vertex.VertexConsumer;
import dev.frontier.industry.Mill;
import dev.frontier.industry.MillItem;
import java.util.ArrayList;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.Font;
import net.minecraft.client.particle.Particle;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.renderer.LevelRenderer;
import net.minecraft.client.renderer.RenderType;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.particles.ParticleTypes;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.network.chat.Component;
import net.minecraft.util.Mth;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.BlockItem;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.EmptyBlockGetter;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.BlockStateProperties;
import net.minecraft.world.level.block.state.properties.DoubleBlockHalf;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.HitResult;
import net.minecraft.world.phys.Vec3;
import net.minecraft.world.phys.shapes.CollisionContext;
import net.neoforged.neoforge.client.event.RenderGuiEvent;
import net.neoforged.neoforge.client.event.RenderHighlightEvent;
import net.neoforged.neoforge.client.event.ClientTickEvent;
import net.neoforged.neoforge.client.event.InputEvent;
import net.neoforged.neoforge.common.NeoForge;
import org.lwjgl.glfw.GLFW;

/**
 * Uses the same line buffer & camera transform as vanilla selection outlines.
 * No raw GL calls, render-target changes, custom shaders or world-side preview entities.
 */
final class FieldClient {
    private FieldClient() {}
    private static final int BG = 0xe310202a, BAR = 0xef1c3542, ORANGE = 0xfff1a252, CYAN = 0xff5ae0c3,
        WHITE = 0xffedf6f7, MUTED = 0xff93b2bd, RED = 0xfffe7170, PIN = 0xff69c8ff;
    private static long cachedTick = Long.MIN_VALUE;
    private static BlockPos hit;
    private static Direction face, look, front;
    private static boolean shift;
    private static Construction.Plan cached;
    private static int heldId;
    private record RoutePreview(int tick, int actor, int tool, int source, BlockPos hit, Direction face, Direction front,
            Routing.Material material, RouterItem.Mark mark, RoutePath.Pin pin, Routing.Plan plan, String issue,
            String guidance) {}
    private static RoutePreview route;
    private static final Map<BlockState,List<Edge>> OUTLINES = new IdentityHashMap<>();
    private record Edge(float x, float y, float z, float a, float b, float c, float dx, float dy, float dz) {}

    /** Only our own static stairs, braces, transport links and gates reach this cache. Their shapes are
     * state-dependent and do not hold the current world, player or render buffers. */
    private static List<Edge> edges(BlockState state) {
        var output = new ArrayList<Edge>();
        state.getShape(EmptyBlockGetter.INSTANCE, BlockPos.ZERO).forAllEdges((x,y,z,a,b,c) -> {
            float dx = (float)Math.signum(a-x), dy = (float)Math.signum(b-y), dz = (float)Math.signum(c-z);
            output.add(new Edge((float)x, (float)y, (float)z, (float)a, (float)b, (float)c, dx, dy, dz));
        });
        return output;
    }

    private static void shape(PoseStack.Pose pose, VertexConsumer lines, Vec3 eye, BlockPos p, BlockState state,
                              int color, float alpha) {
        float x=(float)(p.getX()-eye.x), y=(float)(p.getY()-eye.y), z=(float)(p.getZ()-eye.z);
        int tint = (color & 0xffffff) | Math.round(255 * alpha) << 24;
        for (Edge e : OUTLINES.computeIfAbsent(state,FieldClient::edges)) {
            lines.addVertex(pose,x+e.x,y+e.y,z+e.z).setColor(tint).setNormal(pose,e.dx,e.dy,e.dz);
            lines.addVertex(pose,x+e.a,y+e.b,z+e.c).setColor(tint).setNormal(pose,e.dx,e.dy,e.dz);
        }
    }

    static void install() {
        NeoForge.EVENT_BUS.addListener(FieldClient::outline);
        NeoForge.EVENT_BUS.addListener(FieldClient::hud);
        NeoForge.EVENT_BUS.addListener(FieldClient::useOnce);
        NeoForge.EVENT_BUS.addListener(FieldClient::release);
        NeoForge.EVENT_BUS.addListener(FieldClient::scanTrail);
        NeoForge.EVENT_BUS.addListener(FieldClient::mouseUp);
        NeoForge.EVENT_BUS.addListener(FieldClient::keyUp);
    }

    // A held use key repeats every four ticks. Only latch a precision action
    // when Minecraft actually tries that hand. A wrench in the off hand must
    // never throttle ordinary block placement with the main hand.
    private static int heldHands;
    private static void mouseUp(InputEvent.MouseButton.Post e) {
        if(heldHands!=0 && e.getAction()==GLFW.GLFW_RELEASE &&
                Minecraft.getInstance().options.keyUse.matchesMouse(e.getButton()))heldHands=0;
    }
    private static void keyUp(InputEvent.Key e) {
        if(heldHands!=0 && e.getAction()==GLFW.GLFW_RELEASE &&
                Minecraft.getInstance().options.keyUse.matches(e.getKey(),e.getScanCode()))heldHands=0;
    }
    private static void release(ClientTickEvent.Post event) {
        var mc=Minecraft.getInstance();
        if(mc.player==null || mc.screen!=null || !mc.options.keyUse.isDown())heldHands=0;
    }

    private static String clickedKey(BlockState state) {
        return dev.frontier.industry.Mill.formed(state)?dev.frontier.industry.Mill.key(state):Routing.id(state.getBlock());
    }
    private static boolean precisionAction(Player p,InteractionHand hand,HitResult hit) {
        var stack=p.getItemInHand(hand);
        if(stack.getItem() instanceof BlockItem)return false;
        if(stack.getItem() instanceof ScannerItem)return true;
        if(stack.getItem() instanceof SurveyorItem || stack.getItem() instanceof RouterItem)
            return hand==InteractionHand.MAIN_HAND;
        if(stack.isEmpty() && hand!=InteractionHand.MAIN_HAND)return false;
        // The same click changes a water bucket into an empty bucket (and vice
        // versa). A second use on the reservoir would immediately undo it.
        if(stack.is(Items.BUCKET) || stack.is(Items.WATER_BUCKET)) {
            if(p.isSecondaryUseActive() || !(hit instanceof BlockHitResult ray)
                    || ray.getType()!=HitResult.Type.BLOCK)return false;
            return switch(clickedKey(p.level().getBlockState(ray.getBlockPos()))) {
                case "tank","roller","kiln","loom","retort","refinery","weaver","collider","uplink","quench" -> true;
                default -> false;
            };
        }
        var key=BuiltInRegistries.ITEM.getKey(stack.getItem());
        if(!stack.isEmpty() && !key.getNamespace().equals("frontier"))return false;
        String tool=stack.isEmpty() ? "" : key.getPath();
        if(tool.equals("hover_pack"))return p.isShiftKeyDown();
        if(!(hit instanceof BlockHitResult ray) || ray.getType()!=HitResult.Type.BLOCK)return false;
        var level=p.level();
        var pos=ray.getBlockPos();
        String target=clickedKey(level.getBlockState(pos));
        if(target.isEmpty())return false;
        boolean terminal=target.equals("line_tap") || target.equals("resonant_tap");
        // Spool.useOn runs even when Shift bypasses a block's own interaction.
        if(tool.equals("wire_spool"))
            return terminal || target.equals("pylon") || target.equals("pylon_column") || target.equals("utility_pole") || target.equals("pole_column");
        // Match the two-hand sneak check of MultiPlayerGameMode.useItemOn.
        // In particular, sneaking with blocks in the other hand can be a
        // continuous building gesture against a tap, gate, machine or belt.
        if(p.isSecondaryUseActive() && (!p.getMainHandItem().doesSneakBypassUse(level,pos,p)
                || !p.getOffhandItem().doesSneakBypassUse(level,pos,p)))return false;
        boolean rail=target.equals("rail_dock");
        boolean line=switch(target) {
            case "belt","fast_belt","express_belt","splitter","merger","sorter","meter",
                 "pump","tank","pipe","manifold","depot" -> true;
            default -> false;
        };
        return switch(tool) {
            case "wrench" -> rail || line;
            case "dispatch_chip" -> target.equals("depot");
            case "process_card" -> dev.frontier.industry.Mill.formed(level.getBlockState(pos)) || level.getBlockState(pos).is(Field.PRINTABLE);
            case "fluid_canister" -> line || dev.frontier.industry.Mill.formed(level.getBlockState(pos));
            case "ark" -> target.equals("launch_pad");
            case "" -> rail || target.equals("service_gate") || target.equals("launch_pad") || p.isShiftKeyDown() &&
                    (terminal || line || target.equals("drill") || target.equals("turbo_drill"));
            default -> false;
        };
    }
    private static void useOnce(InputEvent.InteractionKeyMappingTriggered e) {
        if(!e.isUseItem())return;
        var mc=Minecraft.getInstance();
        var p=mc.player;
        if(p==null || mc.level==null || p.isSpectator() || mc.screen!=null)return;
        if(!e.getKeyMapping().isDown()){heldHands=0;return;}
        if(!precisionAction(p,e.getHand(),mc.hitResult))return;
        int bit=1<<e.getHand().ordinal();
        if((heldHands & bit)!=0) {
            e.setCanceled(true);
            e.setSwingHand(false);
        }
        heldHands|=bit;
    }

    private static Construction.Plan plan(Player p, ItemStack stack, SurveyorItem tool, BlockHitResult ray) {
        long tick = p.level().getGameTime();
        Direction dir = Direction.orderedByNearest(p)[0];
        if (cached == null || cachedTick != tick || !ray.getBlockPos().equals(hit) || face != ray.getDirection()
                || shift != p.isShiftKeyDown() || p.getDirection() != front || look != dir || heldId != System.identityHashCode(stack)) {
            cachedTick = tick;
            hit = ray.getBlockPos();
            face = ray.getDirection();
            front = p.getDirection();
            shift = p.isShiftKeyDown();
            look = dir;
            heldId = System.identityHashCode(stack);
            cached = Construction.plan(p, stack, tool.blueprint, hit, face);
        }
        return cached;
    }

    private static void outline(RenderHighlightEvent.Block e) {
        Minecraft mc = Minecraft.getInstance();
        Player player = mc.player;
        if (player == null || mc.level == null || player.isSpectator() || mc.options.hideGui) return;
        ItemStack held = player.getMainHandItem();
        BlockHitResult ray = e.getTarget();
        Vec3 eye = e.getCamera().getPosition();
        if (held.getItem() instanceof RouterItem) {
            trace(e,eye,routePreview(player,held,ray));
            return;
        }
        if (!(held.getItem() instanceof SurveyorItem tool)) return;
        Construction.Plan plan = plan(player, held, tool, ray);
        if (plan.cells().isEmpty()) return;
        VertexConsumer lines = e.getMultiBufferSource().getBuffer(RenderType.lines());
        PoseStack pose = e.getPoseStack();
        for (Construction.Cell cell : plan.cells()) {
            if (plan.capture() && cell.flag() != Construction.Flag.COPY) continue;
            int color = switch (cell.flag()) {
                case READY -> CYAN;
                case COPY -> 0xff69c8ff;
                case MATCHED -> MUTED;
                case MISSING -> ORANGE;
                case OCCUPIED -> RED;
                case RECLAIM -> 0xffff6e33;
            };
            float alpha = cell.flag() == Construction.Flag.MATCHED ? .32f : .8f;
            if(cell.block()!=null && cell.block().asItem() instanceof MillItem mill
                    && cell.direction()!=null && cell.direction().getAxis().isHorizontal()){
                var machine=Mill.bounds(mill.key(),cell.pos(),cell.direction(),cell.mirrored());
                box(pose,lines,eye,machine.inflate(.007),color,alpha);
                box(pose,lines,eye,new AABB(cell.pos()).inflate(.014),0xf9ffed,alpha);
                for(var port:Mill.ports(mill.key(),cell.pos(),cell.direction(),cell.mirrored())){
                    var mark=port.pos().getCenter().relative(port.face(),.54);
                    int ink=switch(port.role()){
                        case "power"->0xffdc44;case "item_in"->0x49dfab;case "item_out"->0xff9c41;
                        case "fluid_in"->0x62c7ff;default->0xd995ff;
                    };
                    box(pose,lines,eye,AABB.ofSize(mark,.25,.25,.25),ink,alpha);
                }
            } else if (cell.block() instanceof RampBlock || cell.block() instanceof ServiceGateBlock) {
                BlockState state = cell.flag() == Construction.Flag.RECLAIM || cell.flag() == Construction.Flag.COPY
                    ? mc.level.getBlockState(cell.pos())
                    : Construction.orient(cell.block(),cell.direction()).apply(cell.block().defaultBlockState());
                if (state.is(cell.block())) {
                    shape(pose.last(),lines,eye,cell.pos(),state,color,alpha);
                    if (cell.block() instanceof GuardedRampBlock)
                        shape(pose.last(),lines,eye,cell.pos().above(),state.setValue(GuardedRampBlock.HALF,DoubleBlockHalf.UPPER),color,alpha);
                }
            } else {
                box(pose, lines, eye, new AABB(cell.pos()).inflate(.002), color, alpha);
            }
            if (cell.direction() != null && cell.block() != null && cell.block().defaultBlockState().is(Field.TRACKS)) {
                Direction d = cell.direction();
                Vec3 center = cell.pos().getCenter().add(d.getStepX() * .44, d.getStepY() * .44, d.getStepZ() * .44);
                box(pose, lines, eye, AABB.ofSize(center, d.getStepX() == 0 ? .28 : .04,
                    d.getStepY() == 0 ? .28 : .04, d.getStepZ() == 0 ? .28 : .04), WHITE, .95f);
            }
        }
        if (plan.capture()) {
            BlockPos a = Construction.point(plan.anchor(), front, 0), b = Construction.point(plan.anchor(), front, 74);
            box(pose, lines, eye, new AABB(a).minmax(new AABB(b)).inflate(.015), 0xff69c8ff, .75f);
        }
        box(pose, lines, eye, new AABB(plan.anchor()).inflate(.011), WHITE, .98f);
    }

    // After a successful route the mark clears while the player still faces the inlet.
    // Explain that endpoint without treating a generic inventory as a machine port.
    private static String routeGuidance(Player player, Routing.Material material, RouterItem.Mark mark,
            RoutePath.Pin pin, Routing.Plan plan, String issue) {
        if (mark!=null) return plan!=null && "same".equals(plan.error()) ? "same" : null;
        if (!"port".equals(issue) || material==null || !material.flow() || pin==null || pin.host()==null) return null;
        Level world=player.level();
        if (!Mill.formed(world.getBlockState(pin.host())) || Routing.hostIssue(player,pin,material,false)!=null) return null;
        // checkStart already checked access and loaded neighbors. The final link
        // must still fit here, or already be aimed into this exact hatch.
        var pos=pin.pos();
        var actual=world.getBlockState(pos);
        var into=pin.port().getOpposite();
        if (actual.is(material.block())) {
            if (actual.getValue(BlockStateProperties.FACING)!=into) return null;
        } else {
            if (!Routing.open(actual)) return null;
            var target=material.block().defaultBlockState().setValue(BlockStateProperties.FACING,into);
            if (!target.canSurvive(world,pos) || !world.isUnobstructed(target,pos,CollisionContext.of(player))) return null;
        }
        return material.wet() ? "liquid_inlet" : "item_inlet";
    }

    private static RoutePreview routePreview(Player player, ItemStack tool, BlockHitResult ray) {
        int id=System.identityHashCode(tool);
        var m=Routing.selected(player);
        var mark=RouterItem.mark(tool);
        int source=RouterItem.source(player);
        if (route!=null && route.tick()==player.tickCount && route.actor()==player.getId() && route.tool()==id
                && route.source()==source && Objects.equals(route.mark(),mark) && Objects.equals(route.material(),m)
                && route.hit().equals(ray.getBlockPos()) && route.face()==ray.getDirection()
                && route.front()==player.getDirection()) return route;
        var pin=m==null ? null : Routing.pin(player,m,ray.getBlockPos(),ray.getDirection());
        String issue=mark!=null ? mark.issue(player,m) : m==null ? "sample" : Routing.checkStart(player,pin,m);
        var path=issue==null && mark!=null ? Routing.plan(player,m,mark.pin(),pin,mark.turn()) : null;
        route=new RoutePreview(player.tickCount,player.getId(),id,source,ray.getBlockPos(),ray.getDirection(),
            player.getDirection(),m,mark,pin,path,issue,routeGuidance(player,m,mark,pin,path,issue));
        return route;
    }

    private static void trace(RenderHighlightEvent.Block e, Vec3 eye, RoutePreview preview) {
        if (preview.pin()==null) return;
        var lines=e.getMultiBufferSource().getBuffer(RenderType.lines());
        PoseStack pose=e.getPoseStack();
        if (preview.guidance()!=null) {
            box(pose,lines,eye,new AABB(preview.pin().pos()).inflate(.016),PIN,.96f);
            return;
        }
        Routing.Plan path=preview.plan();
        int end=preview.issue()==null ? CYAN : RED;
        if (path!=null) {
            end=path.canBuild() ? WHITE : path.error()==null ? ORANGE : RED;
            if (path.path().length()<=RoutePath.LIMIT) {
                box(pose,lines,eye,new AABB(preview.mark().pin().pos()).inflate(.01),PIN,.95f);
            }
            for (var cell : path.cells()) {
                int color=switch (cell.flag()) {
                    case READY -> CYAN;
                    case MATCH -> MUTED;
                    case SHORT -> ORANGE;
                    case BAD -> RED;
                };
                float alpha=cell.flag()==Routing.Flag.MATCH ? .4f : .88f;
                if (path.material().flow()) {
                    shape(pose.last(),lines,eye,cell.pos(),cell.state(),color,alpha);
                    Direction d=cell.dir();
                    if (BeltSlope.rise(cell.state())!=0)
                        shape(pose.last(),lines,eye,cell.pos().above(),BeltSlope.cap(cell.state()),color,alpha);
                    Vec3 tip=BeltSlope.output(cell.pos(),cell.state()).getCenter().add(.45*d.getStepX(),.45*d.getStepY(),.45*d.getStepZ());
                    box(pose,lines,eye,AABB.ofSize(tip,d.getStepX()==0?.24:.04,d.getStepY()==0?.24:.04,
                        d.getStepZ()==0?.24:.04),cell.flag()==Routing.Flag.BAD ? RED : WHITE,alpha);
                } else box(pose,lines,eye,new AABB(cell.pos()).inflate(.002),color,alpha);
            }
            if (path.firstBad()!=null) box(pose,lines,eye,new AABB(path.firstBad()).inflate(.04),RED,.97f);
        }
        box(pose,lines,eye,new AABB(preview.pin().pos()).inflate(.016),end,.96f);
    }

    private static void routingHud(GuiGraphics g, Font font, Player player, ItemStack held, HitResult cursor) {
        Component title=RouterItem.label("name");
        Component info=RouterItem.label("help");
        Component detail=null;
        int tone=CYAN;
        if (cursor instanceof BlockHitResult ray && ray.getType()==HitResult.Type.BLOCK) {
            RoutePreview r=routePreview(player,held,ray);
            if (r.guidance()!=null) {
                if (r.mark()!=null) title=r.mark().origin();
                info=RouterItem.label(r.guidance());
                tone=PIN;
            } else if (r.issue()!=null) {
                info=RouterItem.label("expired".equals(r.issue()) ? "stale" : r.issue());
                tone=ORANGE;
            } else if (r.plan()==null) {
                title=RouterItem.withSource(RouterItem.label("pick",r.material().block().getName()),r.source());
                info=RouterItem.label("origin",RouterItem.coordinates(r.pin().pos()));
            } else {
                Routing.Plan p=r.plan();
                if (!p.path().axis().isEmpty()) {
                    title=RouterItem.withSource(RouterItem.label("length",p.path().axis(),p.path().length(),p.blocked()),r.source());
                }
                if (p.error()==null && !p.path().steps().isEmpty()) {
                    info=RouterItem.label("bill",p.needed(),
                        p.available()==Integer.MAX_VALUE ? "∞" : p.available(),p.matched());
                    detail=p.canBuild() ? RouterItem.label("controls") : RouterItem.reason(p);
                } else info=RouterItem.reason(p);
                if (!p.canBuild()) tone=p.error()==null ? ORANGE : RED;
            }
        } else {
            var mark=RouterItem.mark(held);
            if (mark!=null) {
                String issue=mark.issue(player,Routing.selected(player));
                if (!"expired".equals(issue)) title=mark.origin();
                info=RouterItem.label(issue==null ? "controls" : "expired".equals(issue) ? "stale" : issue);
                if (issue!=null) tone=ORANGE;
            } else if (Routing.selected(player)==null) info=RouterItem.label("sample");
        }
        panel(g,font,title,info,tone,Double.NaN,detail);
    }

    private static void box(PoseStack pose, VertexConsumer lines, Vec3 eye, AABB b, int color, float alpha) {
        LevelRenderer.renderLineBox(pose, lines, b.move(-eye.x, -eye.y, -eye.z),
            (color >> 16 & 255) / 255f, (color >> 8 & 255) / 255f, (color & 255) / 255f, alpha);
    }

    private static void hud(RenderGuiEvent.Post event) {
        Minecraft mc = Minecraft.getInstance();
        Player player = mc.player;
        if (player == null || mc.level == null || player.isSpectator() || mc.options.hideGui || mc.screen != null) return;
        ItemStack held = player.getMainHandItem();
        GuiGraphics g = event.getGuiGraphics();
        if (held.getItem() instanceof ScannerItem) {
            scanner(g, mc.font, player, held);
        } else if (held.getItem() instanceof RouterItem) {
            routingHud(g,mc.font,player,held,mc.hitResult);
        } else if (held.getItem() instanceof SurveyorItem tool) {
            Component title = tool.blueprint ? Field.text(player.isShiftKeyDown() ? "print.copy" : "print.paste")
                : Field.text("build.mode", SurveyorItem.name(player,held));
            Component info = Field.text(tool.blueprint ? "print.help" : "build.help");
            int tone = CYAN;
            if (mc.hitResult instanceof BlockHitResult ray && ray.getType() == HitResult.Type.BLOCK) {
                Construction.Plan plan = plan(player, held, tool, ray);
                if(plan.resuming()) title=Field.text("build.resume");
                title = title.copy().append(Component.literal("  ·  Y " + plan.anchor().getY()));
                if(tool.blueprint) title=SurveyorItem.withMirrors(title,plan.mirrored());
                if (plan.capture()) info = Field.text("print.count", plan.count(Construction.Flag.COPY));
                else if (plan.count(Construction.Flag.RECLAIM) > 0) {
                    info = Field.text("build.reclaim_help", plan.work());
                    tone = ORANGE;
                } else if (!plan.cells().isEmpty()) {
                    info = Field.text("build.preview", plan.work(), plan.count(Construction.Flag.MISSING), plan.count(Construction.Flag.OCCUPIED));
                } else if (!tool.blueprint) {
                    String hint = SurveyorItem.emptyHint(player,held,false);
                    info = Field.text(hint);
                    if (!hint.equals("build.help")) tone = ORANGE;
                }
            }
            panel(g, mc.font, title, info, tone, Double.NaN);
        }
    }

    // Track only this scanner's markers so leaving the radius clears the old spiral immediately.
    private static final List<Particle> beacon=new ArrayList<>();
    private static BlockPos beaconAt;
    private static void clearBeacon(){
        for(var particle:beacon)particle.remove();
        beacon.clear();
        beaconAt=null;
    }

    // Local only. No chunk lookups or network particles for a distant, estimated target.
    private static void scanTrail(ClientTickEvent.Post event) {
        var mc=Minecraft.getInstance();
        var player=mc.player;
        if(player==null||mc.level==null||mc.options.hideGui||mc.level.dimension()!=Level.OVERWORLD
                ||player.isSpectator()||!(player.getMainHandItem().getItem() instanceof ScannerItem)){
            if(beaconAt!=null)clearBeacon();
            return;
        }
        if(mc.isPaused())return;
        long t=mc.level.getGameTime();
        if((t&1)!=0)return;
        var data=ScannerItem.data(player.getMainHandItem());
        var lock=ScannerItem.target(data);
        if(lock==null){clearBeacon();return;}
        Vec3 target=lock.pos().getCenter();
        Vec3 origin=player.position().add(0,1.1,0);
        Vec3 delta=target.subtract(origin);
        double horizontal=delta.horizontalDistance();
        // A short pulse travels out from the player, never toward an estimated underground Y.
        if(horizontal>2) {
            long age=t-ScannerItem.scanTime(data);
            double step=1.4+Math.floorMod(age,32)*.24;
            if(step<horizontal) {
                double grade=lock.confirmed()?Mth.clamp(delta.y/horizontal,-.27,.27):0;
                Vec3 pulse=origin.add(delta.x*step/horizontal,grade*step,delta.z*step/horizontal);
                mc.level.addParticle(ParticleTypes.END_ROD,pulse.x,pulse.y,pulse.z,0,.006,0);
                mc.level.addParticle(ParticleTypes.ELECTRIC_SPARK,pulse.x,pulse.y+.03,pulse.z,0,.025,0);
            }
        }
        if(!lock.confirmed()||player.position().add(0,.5,0).distanceToSqr(target)>48*48){clearBeacon();return;}
        if(!lock.pos().equals(beaconAt)){clearBeacon();beaconAt=lock.pos();}
        beacon.removeIf(p->!p.isAlive());
        // Use the local engine for this bounded two-particle marker. The ordinary
        // level path drops END_ROD past 32 blocks and on Minimal particles.
        for(int i=0;i<2;i++){
            double angle=t*.20+i*Math.PI;
            double h=.75+Math.floorMod(t+i*20,40)*.09;
            var rod=mc.particleEngine.createParticle(ParticleTypes.END_ROD,target.x+.38*Math.cos(angle),target.y+h,
                target.z+.38*Math.sin(angle),0,.02,0);
            if(rod!=null){
                // A resource reload can discard particles without aging them out.
                if(beacon.size()>=72)beacon.removeFirst().remove();
                beacon.add(rod);
            }
        }
    }

    private static void scanner(GuiGraphics g, Font font, Player player, ItemStack stack) {
        CompoundTag tag = ScannerItem.data(stack);
        ScannerItem.Lock lock = ScannerItem.target(tag);
        if (lock == null || player.level().dimension() != Level.OVERWORLD) {
            Seam filter = ScannerItem.sample(player.getOffhandItem());
            if (filter == null) filter = ScannerItem.mode(tag);
            panel(g, font, Field.text("scan.mode", ScannerItem.label(filter)),
                Field.text(player.level().dimension() == Level.OVERWORLD ? "scan.help" : "scan.world"), CYAN, Double.NaN);
            return;
        }
        BlockPos p = lock.pos();
        double dx = p.getX() + .5 - player.getX(), dz = p.getZ() + .5 - player.getZ();
        int distance = (int) Math.round(Math.hypot(dx, dz));
        double bearing = Mth.wrapDegrees(Math.toDegrees(Math.atan2(-dx, dz)) - player.getYRot());
        Component title = Field.text("scan.target", ScannerItem.label(lock.seam()), Field.grade(lock.grade()), distance, lock.ordinal() + 1);
        Component info = !lock.confirmed() ? Field.text("scan.estimate", p.getX(), p.getZ())
            : Field.text(lock.water() ? "scan.water" : "scan.exact", p.getX(), p.getY(), p.getZ());
        panel(g, font, title, info, lock.confirmed() ? CYAN : ORANGE, distance < 1 ? 0 : bearing);
    }

    private static void panel(GuiGraphics g, Font font, Component title, Component info, int accent, double bearing) {
        panel(g,font,title,info,accent,bearing,null);
    }
    private static void panel(GuiGraphics g, Font font, Component title, Component info, int accent, double bearing,
                              Component detail) {
        boolean compass = Double.isFinite(bearing);
        int width = Math.max(compass ? 152 : 124, Math.max(font.width(title), font.width(info)) + 16);
        if (detail!=null) width=Math.max(width,font.width(detail)+16);
        int h = compass || detail!=null ? 42 : 30;
        // Jade owns the top-centre band. Stay below its title, mod line and status
        // on narrow GUI scales, leaving the bottom chat/action area untouched.
        float scale = Math.min(1f, (g.guiWidth() * .70f - 16f) / width);
        g.pose().pushPose();
        g.pose().translate(8, 42, 0);
        g.pose().scale(scale, scale, 1f);
        dev.frontier.client.FrontierUi.hud(g, 0, 0, width, h);
        g.fill(2, 2, width - 2, 14, BAR);
        g.fill(2, 2, 4, h - 2, accent);
        g.drawString(font, title, 8, 3, WHITE, false);
        g.drawString(font, info, 8, 18, MUTED, false);
        if (detail!=null) g.drawString(font, detail, 8, 30, accent, false);
        if (compass) {
            int middle = width / 2, x = (int) Math.round(middle + bearing * (middle - 10) / 180.0);
            g.fill(9,34,width - 9,35,BAR);
            for (int i = -4; i <= 4; ++i) {
                int tick = middle + i * (middle - 10) / 4;
                g.fill(tick, i == 0 ? 30 : 33, tick + 1, 38, i == 0 ? WHITE : MUTED);
            }
            g.fill(x - 2, 32, x + 3, 37, accent);
            g.fill(x - 1, 31, x + 2, 38, accent);
        }
        g.pose().popPose();
    }
}
