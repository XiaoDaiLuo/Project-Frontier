package dev.frontier.haul;

import dev.frontier.core.IndustryLedger;
import dev.frontier.grid.ClaimAccess;
import dev.frontier.haul.engine.Track;
import dev.frontier.vault.Vault;
import java.util.*;
import net.minecraft.core.*;
import net.minecraft.core.particles.ParticleTypes;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.*;
import net.minecraft.util.StringRepresentable;
import net.minecraft.world.*;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.*;
import net.minecraft.world.item.context.UseOnContext;
import net.minecraft.world.level.*;
import net.minecraft.world.level.block.*;
import net.minecraft.world.level.block.state.*;
import net.minecraft.world.level.block.state.properties.*;
import net.minecraft.world.level.material.PushReaction;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.shapes.*;
import net.neoforged.neoforge.common.util.BlockSnapshot;
import net.neoforged.neoforge.event.EventHooks;

import static dev.frontier.haul.Yard.require;

/** The same Track.Part supplies the server preview, paid cells and the running geometry. */
final class Beam extends Block {
    enum Shape implements StringRepresentable {
        STRAIGHT, LEFT, RIGHT, UP, DOWN;
        public String getSerializedName() { return name().toLowerCase(Locale.ROOT); }
        Track.Part segment(int length) {
            return switch (this) {
                case STRAIGHT -> Track.Part.straight(length);
                case LEFT -> Track.Part.left();
                case RIGHT -> Track.Part.right();
                case UP -> Track.Part.up();
                case DOWN -> Track.Part.down();
            };
        }
    }
    static final DirectionProperty FACE = BlockStateProperties.HORIZONTAL_FACING;
    static final EnumProperty<Shape> SHAPE = EnumProperty.create("shape",Shape.class);
    static final IntegerProperty PART = IntegerProperty.create("part",0,11);
    static final BooleanProperty END = BooleanProperty.create("end");
    private static final Map<BlockState,VoxelShape> OUTLINES = new java.util.concurrent.ConcurrentHashMap<>();

    Beam() {
        super(Properties.of().strength(1.8f,12).sound(SoundType.METAL).noOcclusion().requiresCorrectToolForDrops().pushReaction(PushReaction.BLOCK));
        registerDefaultState(defaultBlockState().setValue(FACE,Direction.NORTH)
                .setValue(SHAPE,Shape.STRAIGHT).setValue(PART,0).setValue(END,false));
    }
    @Override protected void createBlockStateDefinition(StateDefinition.Builder<Block,BlockState> b) {
        b.add(FACE,SHAPE,PART,END);
    }
    @Override protected VoxelShape getShape(BlockState s, BlockGetter level, BlockPos pos, CollisionContext ctx) {
        return OUTLINES.computeIfAbsent(s,Beam::profile);
    }
    private static VoxelShape strip(Direction forward,double left,double start,double right,double end,double height) {
        Direction side = forward.getClockWise();
        double ax = 8+side.getStepX()*left+forward.getStepX()*start;
        double az = 8+side.getStepZ()*left+forward.getStepZ()*start;
        double bx = 8+side.getStepX()*right+forward.getStepX()*end;
        double bz = 8+side.getStepZ()*right+forward.getStepZ()*end;
        return Block.box(Math.min(ax,bx),0,Math.min(az,bz),Math.max(ax,bx),height,Math.max(az,bz));
    }
    /** Match the 10/16 crown, raised bumper and four samples of each graded OBJ. */
    private static VoxelShape profile(BlockState s) {
        Direction f = s.getValue(FACE);
        Shape type = s.getValue(SHAPE);
        int part = s.getValue(PART);
        var crown = strip(f,-5,-8,5,8,6);
        if (s.getValue(END)) return Shapes.or(crown,strip(f,-8,6,8,8,14));
        if (type==Shape.STRAIGHT) return Shapes.or(crown,strip(f,-7,-2,7,2,2));
        var result = Shapes.empty();
        for (int i=0;i<4;i++) {
            if (type==Shape.UP || type==Shape.DOWN) {
                int y = RailProfile.grade(Math.min(7,part),i,type==Shape.UP);
                result = Shapes.or(result,strip(f,-5,-8+i*4,5,-4+i*4,y));
            } else {
                var p = RailProfile.turn(part,i,type==Shape.RIGHT);
                result = Shapes.or(result,strip(f,p.left(),p.start(),p.right(),p.end(),6));
            }
        }
        return result;
    }
    @Override protected InteractionResult useWithoutItem(BlockState state, Level world, BlockPos p,
                                                         Player who, BlockHitResult hit) {
        if (!who.isShiftKeyDown() || !who.getMainHandItem().isEmpty()) return InteractionResult.PASS;
        if (world.dimension()!=Level.OVERWORLD) return InteractionResult.FAIL;
        if (who instanceof ServerPlayer actor) {
            try {
                Yard.of(actor.serverLevel()).recertify(actor,p);
                say(actor,"ok");
            } catch (Yard.Failure f) { actor.displayClientMessage(f.text,true); }
        }
        return InteractionResult.sidedSuccess(world.isClientSide);
    }
    @Override protected void onRemove(BlockState s, Level world, BlockPos pos, BlockState next, boolean moved) {
        if (!next.is(this) && world instanceof ServerLevel level && level.dimension()==Level.OVERWORLD
                && !level.restoringBlockSnapshots) Yard.of(level).removed(pos);
        super.onRemove(s,world,pos,next,moved);
    }

    static Track.Pos cell(BlockPos p) { return new Track.Pos(p.getX(),p.getY(),p.getZ()); }
    static BlockPos block(Track.Pos p) { return new BlockPos(p.x(),p.y(),p.z()); }
    static Track.Heading heading(Direction d) { return Track.Heading.valueOf(d.name()); }
    static Direction face(Track.Heading h) { return Direction.valueOf(h.name()); }
    static BlockState state(Track.Rail rail) {
        return Haul.BEAM.get().defaultBlockState().setValue(FACE,face(rail.facing()))
                .setValue(SHAPE,Shape.valueOf(rail.shape().name())).setValue(PART,rail.part()).setValue(END,rail.end());
    }
    record Mark(UUID team, Direction facing, Shape shape, int part, long epoch) {
        Mark {
            require(facing.getAxis().isHorizontal() && part>=0 && part<shape.segment(1).blocks() && epoch>0,"stale");
        }
        Direction exit() { return face(shape.segment(1).exit(heading(facing))); }
        boolean matches(Track.Rail r) {
            return shape.name().equals(r.shape().name()) && r.part()==part
                    && (r.end() && shape==Shape.STRAIGHT ? facing.getAxis()==face(r.facing()).getAxis() : facing==face(r.facing()));
        }
    }

    static final class Spanner extends BlockItem {
        Spanner(Block b) { super(b,new Item.Properties()); }
        @Override public InteractionResult onItemUseFirst(ItemStack stack, UseOnContext ctx) {
            if (ctx.getHand()!=InteractionHand.MAIN_HAND || ctx.getPlayer()==null) return InteractionResult.FAIL;
            if (ctx.getPlayer() instanceof ServerPlayer sp) {
                BlockPos hit = ctx.getClickedPos();
                if (!ctx.getLevel().getBlockState(hit).is(Haul.BEAM.get())) {
                    if (ctx.getClickedFace()!=Direction.UP) return InteractionResult.FAIL;
                    hit = hit.above();
                }
                interact(sp,hit);
            }
            return InteractionResult.sidedSuccess(ctx.getLevel().isClientSide);
        }
        @Override public InteractionResult useOn(UseOnContext ctx) { return InteractionResult.FAIL; }
        @Override public InteractionResultHolder<ItemStack> use(Level level, Player player, InteractionHand hand) {
            if (player instanceof ServerPlayer sp && hand==InteractionHand.MAIN_HAND) interact(sp,null);
            return InteractionResultHolder.sidedSuccess(player.getItemInHand(hand),level.isClientSide);
        }
        @Override public void appendHoverText(ItemStack s, TooltipContext ctx, List<Component> lines, TooltipFlag f) {
            lines.add(Component.translatable("haul.tip.beam"));
            lines.add(Component.translatable("haul.tip.extend"));
            lines.add(Component.translatable("haul.tip.recheck"));
        }
    }

    private record Preview(List<Track.Rail> plan, Map<BlockPos,BlockState> surroundings, Map<ChunkPos,Long> claims,
                           long revision, int source) {}

    static final class Survey {
        int mode;
        BlockPos start;
        Direction along;
        UUID team;
        Preview preview;
        Shape shape() { return Shape.values()[Math.max(0,mode-2)]; }
        void reset() { start = null; preview = null; }
    }

    private static void interact(ServerPlayer player, BlockPos target) {
        try {
            ServerLevel level = player.serverLevel();
            UUID team = IndustryLedger.team(player);
            require(level.dimension()==Level.OVERWORLD && team!=null && player.getOffhandItem().isEmpty(),"hand");
            require(IndustryLedger.unlocked(level.getServer(),team,"M5"),"m5");
            Yard yard = Yard.of(level);
            var s = yard.surveys.computeIfAbsent(player.getUUID(),id->new Survey());
            if (!team.equals(s.team)) { s.reset(); s.team = team; }
            if (player.isShiftKeyDown()) {
                if (target!=null) { s.reset(); say(player,"cancel"); }
                else {
                    s.mode = (s.mode+1)%7;
                    s.preview = null;
                    say(player,"mode."+s.mode);
                }
                return;
            }
            if (s.start==null) {
                require(target!=null && player.canInteractWithBlock(target,1.0),"start");
                check(player,team,target);
                var mark = yard.marks.get(target);
                boolean existing = level.getBlockState(target).is(Haul.BEAM.get());
                require(!existing || mark!=null && IndustryLedger.same(team,mark.team)
                        && mark.part==mark.shape.segment(1).blocks()-1,"start");
                s.along = existing ? mark.exit() : player.getDirection();
                s.start = target;
                say(player,"anchor",target.toShortString(),Component.translatable("haul.direction."+s.along.getName()));
                return;
            }
            if (s.start.equals(target)) { s.reset(); say(player,"cancel"); return; }
            boolean projected = target==null || s.shape()!=Shape.STRAIGHT;
            if (projected) require(player.canInteractWithBlock(s.start,1.0),"reach");
            else require(player.canInteractWithBlock(target,1.0) && s.start.distSqr(target)<=1024,"reach");
            check(player,team,s.start);
            boolean fresh = !level.getBlockState(s.start).is(Haul.BEAM.get());
            require(!fresh || s.shape()==Shape.STRAIGHT,"start");
            if (!fresh) {
                var m = yard.marks.get(s.start);
                require(m!=null && IndustryLedger.same(m.team,team) && m.exit()==s.along && !yard.locked(s.start)
                        && m.part==m.shape.segment(1).blocks()-1 && IndustryLedger.owns(level,s.start,team),"stale");
            }
            int count = 8<<s.mode;
            if (!projected) {
                int len = (target.getX()-s.start.getX())*s.along.getStepX()+(target.getZ()-s.start.getZ())*s.along.getStepZ();
                require(len>0 && len+(fresh?1:0)<=32 && target.equals(s.start.relative(s.along,len)),"straight");
                count = len+(fresh?1:0);
            }
            var segment = s.shape().segment(count);
            Track.Pos origin = cell(fresh ? s.start.relative(s.along,-1) : s.start);
            var h = heading(s.along);
            var cells = Track.lay(origin,h,segment);
            List<Track.Rail> plan = new ArrayList<>();
            Set<BlockPos> footprint = new HashSet<>();
            for (Track.Pos p : cells) {
                plan.add(new Track.Rail(p,h,segment.shape(),s.shape()==Shape.STRAIGHT?0:plan.size(),false));
                footprint.add(block(p));
                footprint.add(block(p).below());
            }
            Map<ChunkPos,Long> chunks = new HashMap<>();
            Map<BlockPos,BlockState> surroundings = new HashMap<>();
            if (!fresh) surroundings.put(s.start,level.getBlockState(s.start));
            for (Track.Rail r : plan) {
                BlockPos pos = block(r.pos());
                check(player,team,pos);
                check(player,team,pos.below());
                require(level.getBlockState(pos).isAir() && !yard.locked(pos) && !yard.locked(pos.below())
                        && !yard.marks.containsKey(pos) && !yard.sites.containsKey(pos)
                        && level.getBlockState(pos.below()).isFaceSturdy(level,pos.below(),Direction.UP),"support",pos.toShortString());
                surroundings.put(pos.below(),level.getBlockState(pos.below()));
                int span = segment.curve()?2:1;
                int forward = segment.curve()?2:0;
                int dy = segment.grade() ? (origin.y()==pos.getY() ? (s.shape()==Shape.UP?1:-1) : origin.y()-pos.getY()) : 0;
                for (int x=-forward; x<=forward; x++) for (int z=-span; z<=span; z++)
                    for (int y=Math.min(0,dy); y<=3+Math.max(0,dy); y++) {
                        var p = pos.relative(s.along,x).relative(s.along.getClockWise(),z).above(y);
                        chunks.computeIfAbsent(new ChunkPos(p),k->IndustryLedger.claimEpoch(level,p));
                        if (footprint.contains(p)) continue;
                        if (surroundings.containsKey(p)) continue;
                        check(player,team,p);
                        require(!yard.locked(p) && (level.getBlockState(p).isAir() ||
                                segment.curve() && level.getBlockState(p).is(Haul.BEAM.get())
                                && (p.equals(s.start) || p.equals(s.start.relative(s.along,-1)))),"clear",p.toShortString());
                        surroundings.put(p,level.getBlockState(p));
                    }
            }
            var preview = new Preview(plan,surroundings,chunks,IndustryLedger.revision(yard.server,team),source(player));
            if (!preview.equals(s.preview)) {
                s.preview = preview;
                for (var r : plan) {
                    BlockPos p = block(r.pos());
                    level.sendParticles(player,ParticleTypes.END_ROD,true,p.getX()+.5,p.getY()+.35,p.getZ()+.5,2,.06,.02,.06,0);
                }
                say(player,"preview",plan.size(),chunks.size(),block(cells.getLast()).toShortString(),
                        Component.translatable("haul.source."+preview.source));
                return;
            }
            s.preview = null;
            place(player,yard,team,preview);
            s.start = block(cells.getLast());
            s.along = face(segment.exit(h));
            if (s.mode>2) s.mode = 0;
            say(player,"laid",plan.size(),s.start.toShortString());
        } catch (Yard.Failure f) {
            player.displayClientMessage(f.text,true);
        } catch (IllegalArgumentException outside) {
            say(player,"reach");
        }
    }
    static void check(ServerPlayer player, UUID team, BlockPos pos) {
        var level = player.serverLevel();
        require(dev.frontier.sky.ClientChunks.loaded(level,pos) && level.shouldTickBlocksAt(pos) && ClaimAccess.canEdit(player,pos)
                && IndustryLedger.owns(level,pos,team) && IndustryLedger.claimEpoch(level,pos)>0,"area",pos.toShortString());
    }
    private static void say(ServerPlayer player, String key, Object... args) {
        player.displayClientMessage(Component.translatable("haul."+key,args),true);
    }

    private static int source(ServerPlayer actor) { return actor.hasInfiniteMaterials() ? -1 : Vault.source(actor); }

    private static void place(ServerPlayer actor, Yard yard, UUID team, Preview preview) {
        ServerLevel level = actor.serverLevel();
        var plan = preview.plan;
        require(!level.captureBlockSnapshots && !level.restoringBlockSnapshots && level.capturedBlockSnapshots.isEmpty(),"stale");
        List<BlockSnapshot> snaps = new ArrayList<>();
        boolean paid = false;
        int source = preview.source;
        try {
            try {
                level.captureBlockSnapshots = true;
                for (var r : plan) require(level.setBlock(block(r.pos()),state(r),Block.UPDATE_ALL),"stale");
            } finally {
                level.captureBlockSnapshots = false;
                snaps.addAll(level.capturedBlockSnapshots);
                level.capturedBlockSnapshots.clear();
            }
            require(snaps.size()==plan.size(),"stale");
            boolean cancel = snaps.size()==1 ? EventHooks.onBlockPlace(actor,snaps.getFirst(),Direction.UP)
                    : EventHooks.onMultiBlockPlace(actor,List.copyOf(snaps),Direction.UP);
            require(!cancel && actor.level()==level && IndustryLedger.member(actor,team)
                    && actor.getMainHandItem().is(Haul.BEAM.get().asItem()) && actor.getOffhandItem().isEmpty()
                    && IndustryLedger.revision(yard.server,team)==preview.revision && source==source(actor)
                    && IndustryLedger.unlocked(yard.server,team,"M5"),"stale");
            for (var e : preview.claims.entrySet())
                require(IndustryLedger.claimEpoch(level,e.getKey().getWorldPosition())==e.getValue(),"stale");
            for (var e : preview.surroundings.entrySet()) {
                check(actor,team,e.getKey());
                require(!yard.locked(e.getKey()) && level.getBlockState(e.getKey())==e.getValue(),"stale");
            }
            for (var r : plan) {
                check(actor,team,block(r.pos()));
                require(!yard.locked(block(r.pos())) && level.getBlockState(block(r.pos()))==state(r),"stale");
            }
            if (source>0) {
                try (var hold = Vault.reserve(actor,source,Haul.BEAM.get().asItem(),plan.size(),"build")) {
                    require(hold!=null,"materials",plan.size());
                    hold.commit();
                }
            } else if (!actor.hasInfiniteMaterials()) {
                var stock = actor.getInventory().items.stream().filter(stack->stack.is(Haul.BEAM.get().asItem())
                        && stack.getComponentsPatch().isEmpty()).toList();
                int left = plan.size();
                require(stock.stream().mapToInt(ItemStack::getCount).sum()>=left,"materials",left);
                for (var stack : stock) {
                    int n = Math.min(left,stack.getCount());
                    stack.shrink(n);
                    if ((left-=n)==0) break;
                }
            }
            paid = true;
        } finally {
            if (!paid) {
                level.restoringBlockSnapshots = true;
                try {
                    for (var snap : snaps.reversed())
                        snap.restore(Block.UPDATE_CLIENTS|Block.UPDATE_KNOWN_SHAPE|Block.UPDATE_SUPPRESS_DROPS);
                } finally { level.restoringBlockSnapshots = false; }
            }
        }
        for (var r : plan) {
            BlockPos p = block(r.pos());
            yard.mark(p,new Mark(team,face(r.facing()),Shape.valueOf(r.shape().name()),r.part(),IndustryLedger.claimEpoch(level,p)));
        }
        for (var snap : snaps) {
            var p = snap.getPos();
            var current = level.getBlockState(p);
            current.onPlace(level,p,snap.getState(),false);
            level.markAndNotifyBlock(p,level.getChunkAt(p),snap.getState(),current,snap.getFlags(),512);
        }
        actor.getInventory().setChanged();
        actor.inventoryMenu.broadcastChanges();
    }
}
