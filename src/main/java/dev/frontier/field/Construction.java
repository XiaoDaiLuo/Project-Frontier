package dev.frontier.field;

import dev.frontier.bridge.WarehousePlacement;
import dev.frontier.core.IndustryLedger;
import dev.frontier.industry.Mill;
import dev.frontier.industry.MillItem;
import dev.frontier.industry.MillPlan;
import dev.frontier.industry.MillShell;
import dev.frontier.sky.ClientChunks;
import dev.frontier.grid.ClaimAccess;
import dev.frontier.vault.Vault;
import java.util.ArrayList;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.component.DataComponents;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.nbt.Tag;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.tags.FluidTags;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.BlockItem;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.component.BlockItemStateProperties;
import net.minecraft.world.item.context.BlockPlaceContext;
import net.minecraft.world.item.context.UseOnContext;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.BlockStateProperties;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.shapes.CollisionContext;

/**
 * Both the preview and the server use this bounded planner. The server trusts no target
 * list from the client. Stamps carry block IDs, relative orientations, local mirrors and optional
 * fixed-process identifiers. No block entities, stock, components, owners or power.
 */
final class Construction {
    private Construction() {}
    enum Mode { PAD3, PAD5, LINE, WALL, RISE, PIER, RING, RECLAIM }
    enum Flag { READY, MISSING, OCCUPIED, MATCHED, RECLAIM, COPY }
    record Cell(BlockPos pos, Block block, Direction direction, Flag flag, String process, boolean mirrored) {
        Cell(BlockPos pos,Block block,Direction direction,Flag flag) { this(pos,block,direction,flag,"",false); }
        BlockItemStateProperties placement() {
            var properties = orient(block, direction);
            // Explicitly pin either handedness, independent of the builder's last manual placement.
            return block.asItem() instanceof MillItem ? properties.with(Mill.MIRRORED,mirrored) : properties;
        }
        boolean placed(Player player) {
            return block.asItem() instanceof MillItem ? matchesMachine(player,pos,block,direction,mirrored)
                    : player.level().getBlockState(pos).is(block);
        }
    }
    record Pattern(int index, Block block, Direction relative, String process, boolean mirrored) {}
    record BuildResult(int built, int restored, int skipped) {}
    record Plan(List<Cell> cells, BlockPos anchor, boolean capture, boolean crossesBoundary, boolean resuming, int source) {
        Plan(List<Cell> cells, BlockPos anchor, boolean capture) { this(cells,anchor,capture,false,false,0); }
        int count(Flag status) {
            int n = 0;
            for (Cell cell : cells) if (cell.flag() == status) ++n;
            return n;
        }
        int work() { return crossesBoundary ? 0 : count(Flag.READY) + count(Flag.RECLAIM); }
        long mirrored() { return cells.stream().filter(Cell::mirrored).count(); }
    }
    static final String PRINT = "frontier_plan";
    static final String PROCESS = "process";
    private static final String MIRRORED = "mirrored";
    static final int VOLUME = 5 * 5 * 3;
    private static final Set<String> PROCESS_PLANTS = Set.of("roller","kiln","loom","retort","refinery",
            "weaver","collider","uplink","quench","greenhouse");
    private static final java.util.regex.Pattern PROCESS_FORMAT = java.util.regex.Pattern.compile("[0-9a-f]{64}");

    private static boolean supportsProcess(Block block) {
        return block.defaultBlockState().is(Field.PRINTABLE) && PROCESS_PLANTS.contains(Routing.id(block));
    }

    private static String validated(Block block,String value) {
        return value!=null && value.length()==64 && PROCESS_FORMAT.matcher(value).matches() && supportsProcess(block)
                ? value : "";
    }

    static boolean printable(Block block) {
        BlockState s = block.defaultBlockState();
        return block.asItem() instanceof BlockItem bi && bi.getBlock() == block
            && (s.is(Field.MATERIALS) || s.is(Field.PRINTABLE) || s.is(Field.TRACKS));
    }
    static Block selected(Player player) {
        ItemStack stack = player.getOffhandItem();
        if (!(stack.getItem() instanceof BlockItem item)) return null;
        Block block = item.getBlock();
        if (!printable(block) || !plain(stack) || block.defaultBlockState().is(Field.PRINTABLE)) return null;
        return block;
    }

    static boolean plain(ItemStack stack) {
        return !stack.isEmpty() && stack.getComponentsPatch().isEmpty();
    }

    static boolean reclaimable(Block b) {
        return b.defaultBlockState().is(Field.MATERIALS) && BuiltInRegistries.BLOCK.getKey(b).getNamespace().equals("frontier")
            && !b.defaultBlockState().hasBlockEntity();
    }

    static int source(Player p) {
        return p.hasInfiniteMaterials() ? 0 : Vault.source(p);
    }

    static Map<Item,Integer> stock(Player p) {
        return stock(p, source(p), List.of(p.getOffhandItem().getItem()));
    }

    static Map<Item,Integer> stock(Player p, int source, Iterable<Item> materials) {
        Map<Item,Integer> counts = new IdentityHashMap<>();
        if (source != 0) {
            for (Item item : materials) counts.computeIfAbsent(item, key -> Vault.preview(p, source, key, "build"));
            return counts;
        }
        for (ItemStack stack : p.getInventory().items) {
            if (plain(stack)) counts.merge(stack.getItem(), stack.getCount(), Integer::sum);
        }
        ItemStack hand = p.getOffhandItem();
        if (plain(hand)) counts.merge(hand.getItem(), hand.getCount(), Integer::sum);
        return counts;
    }

    private static ItemStack payWith(Player p, Item item) {
        if (p.hasInfiniteMaterials()) return new ItemStack(item);
        // Keep the offhand sample until ordinary inventory stacks are exhausted.
        for (ItemStack s : p.getInventory().items) if (s.is(item) && plain(s)) return s;
        ItemStack hand = p.getOffhandItem();
        return hand.is(item) && plain(hand) ? hand : ItemStack.EMPTY;
    }

    private static Direction orientation(BlockState state) {
        if (state.hasProperty(BlockStateProperties.FACING)) return state.getValue(BlockStateProperties.FACING);
        if (state.hasProperty(BlockStateProperties.HORIZONTAL_FACING)) return state.getValue(BlockStateProperties.HORIZONTAL_FACING);
        if (state.hasProperty(BlockStateProperties.AXIS)) return switch (state.getValue(BlockStateProperties.AXIS)) {
            case X -> Direction.EAST;
            case Z -> Direction.SOUTH;
            case Y -> Direction.UP;
        };
        return null;
    }

    static BlockItemStateProperties orient(Block b, Direction face) {
        BlockItemStateProperties props = BlockItemStateProperties.EMPTY;
        if (face == null) return props;
        BlockState state = b.defaultBlockState();
        if (state.hasProperty(BlockStateProperties.FACING)) return props.with(BlockStateProperties.FACING, face);
        if (state.hasProperty(BlockStateProperties.HORIZONTAL_FACING) && face.getAxis().isHorizontal()) {
            return props.with(BlockStateProperties.HORIZONTAL_FACING, face);
        }
        if (state.hasProperty(BlockStateProperties.AXIS)) return props.with(BlockStateProperties.AXIS, face.getAxis());
        return props;
    }

    static Direction turn(Direction d, int quarterTurns) {
        if (d == null || d.getAxis().isVertical()) return d;
        return Direction.from2DDataValue(Math.floorMod(d.get2DDataValue() + quarterTurns, 4));
    }

    static BlockPos point(BlockPos anchor, Direction front, int index) {
        return anchor.relative(front, index % 25 / 5).relative(front.getClockWise(), index % 5 - 2).above(index / 25);
    }

    static ListTag record(Plan plan, Direction facing) {
        ListTag output = new ListTag();
        for (int i = 0; i < Math.min(plan.cells().size(), VOLUME); ++i) {
            Cell cell = plan.cells().get(i);
            if (cell.flag() != Flag.COPY) continue;
            CompoundTag t = new CompoundTag();
            t.putInt("index", i);
            t.putString("block", BuiltInRegistries.BLOCK.getKey(cell.block()).toString());
            Direction relative = turn(cell.direction(), -facing.get2DDataValue());
            if (relative != null) t.putInt("facing", relative.get3DDataValue());
            if (cell.mirrored()) t.putBoolean(MIRRORED,true);
            if (!cell.process().isEmpty()) t.putString(PROCESS,cell.process());
            output.add(t);
        }
        return output;
    }

    // Reject invalid orientations before from3DDataValue can wrap them onto a different face.
    // A null direction keeps that machine blocked in the preview without reserving stock.
    private static Direction machineFacing(CompoundTag t) {
        if (!t.contains("facing",Tag.TAG_INT)) return null;
        int id = t.getInt("facing");
        if (id < 0 || id > 5) return null;
        Direction face = Direction.from3DDataValue(id);
        if (!face.getAxis().isHorizontal()) return null;
        if (t.contains(MIRRORED) && (!t.contains(MIRRORED,Tag.TAG_BYTE)
                || t.getByte(MIRRORED) < 0 || t.getByte(MIRRORED) > 1)) return null;
        return face;
    }

    /** Share the same validated entries between the shopping list and placement. */
    static List<Pattern> pattern(ItemStack tool) {
        ListTag list = ScannerItem.data(tool).getList(PRINT, Tag.TAG_COMPOUND);
        boolean[] seen = new boolean[VOLUME];
        List<Pattern> entries = new ArrayList<>(Math.min(list.size(), VOLUME));
        for (int i = 0; i < Math.min(list.size(), VOLUME); ++i) {
            CompoundTag t = list.getCompound(i);
            int index = t.getInt("index");
            if (index < 0 || index >= VOLUME || seen[index]) continue;
            ResourceLocation key = ResourceLocation.tryParse(t.getString("block"));
            if (key == null) continue;
            Block block = BuiltInRegistries.BLOCK.get(key);
            if (block == null || !printable(block)) continue;
            seen[index] = true;
            boolean machine = block.asItem() instanceof MillItem;
            Direction relative = machine ? machineFacing(t)
                    : t.contains("facing") ? Direction.from3DDataValue(t.getInt("facing")) : null;
            boolean mirrored = machine && relative != null && t.getByte(MIRRORED)==1;
            // Drawings predating process locks have no such tag. Bad optional
            // metadata must not prevent otherwise valid blocks from being built.
            entries.add(new Pattern(index,block,relative,validated(block,t.getString(PROCESS)),mirrored));
        }
        return entries;
    }

    static Plan plan(Player player, ItemStack tool, boolean blueprint, BlockPos hit, Direction face) {
        List<Cell> cells = new ArrayList<>();
        Direction front = player.getDirection();
        Level level = player.level();
        if (!ClientChunks.loaded(level,hit)) return new Plan(cells,hit,false);
        if(blueprint) {
            BlockState surface=level.getBlockState(hit);
            if(surface.getBlock() instanceof MillShell && Mill.permits(player,hit,surface)) {
                var core=Mill.anchor(hit,surface);
                if (!Mill.sameAssembly(surface,level.getBlockState(core))) return new Plan(cells,hit,player.isShiftKeyDown());
                if(player.isShiftKeyDown())hit=core;
                else {
                    BlockPos resume=SurveyorItem.resumeAnchor(player,tool,true,core);
                    if(resume!=null) {
                        Plan pending=layout(player,tool,true,core,resume,true);
                        for(Cell cell:pending.cells())if(cell.flag()==Flag.MATCHED&&cell.pos().equals(core))return pending;
                    }
                }
            }
        }
        if (blueprint && player.isShiftKeyDown()) {
            for (int i = 0; i < VOLUME; ++i) {
                BlockPos p = point(hit, front, i);
                boolean ok = ClaimAccess.canEdit(player, p);
                BlockState s = ok ? level.getBlockState(p) : null;
                if (s != null && !GuardedRampBlock.upper(s) && printable(s.getBlock())
                        && (!Mill.formed(s) || Mill.permits(player,p,s) && Mill.complete(level,p,s))) {
                    // Client previews and cells denied by ClaimAccess never read a machine.
                    Block b=s.getBlock();
                    String process=player instanceof ServerPlayer && supportsProcess(b)
                            && level.getBlockEntity(p) instanceof ProcessPreset machine
                            ? validated(b,machine.copyProcessKey()) : "";
                    cells.add(new Cell(p,b,orientation(s),Flag.COPY,process,b.asItem() instanceof MillItem && Mill.mirrored(s)));
                } else cells.add(new Cell(p, null, null, Flag.OCCUPIED));
            }
            return new Plan(cells, hit, true);
        }

        BlockPos anchor = open(level.getBlockState(hit)) ? hit : hit.relative(face);
        BlockPos old=SurveyorItem.resumeAnchor(player,tool,blueprint,hit);
        if(old!=null) {
            Plan prior=layout(player,tool,blueprint,hit,old,true);
            // The original support may now be invisible under a freshly
            // placed floor. Only re-anchor if this click hits that exact
            // footprint and the block + orientation still match the design.
            if(old.equals(anchor)) return prior;
            for(Cell cell:prior.cells()) if(cell.flag()==Flag.MATCHED && (cell.pos().equals(hit)
                    || cell.block() instanceof GuardedRampBlock && cell.pos().above().equals(hit))) return prior;
        }
        return layout(player,tool,blueprint,hit,anchor,false);
    }

    private static Plan layout(Player player,ItemStack tool,boolean blueprint,BlockPos hit,BlockPos anchor,boolean resuming) {
        List<Cell> cells=new ArrayList<>();
        Direction front=player.getDirection();
        Level level=player.level();
        int source = source(player);
        if (blueprint) {
            var entries = pattern(tool);
            var available = stock(player, source, entries.stream().map(e -> e.block().asItem()).toList());
            for (Pattern entry : entries) {
                Direction facing = turn(entry.relative(), front.get2DDataValue());
                BlockPos pos = point(anchor,front,entry.index());
                // Rotating the whole drawing changes the front, never the machine's local left/right choice.
                Flag flag = test(player,pos,entry.block(),facing,entry.mirrored(),available,source);
                cells.add(new Cell(pos,entry.block(),facing,flag,flag==Flag.READY ? entry.process() : "",entry.mirrored()));
            }
            return new Plan(cells,anchor,false,false,resuming,source);
        }

        Mode mode = SurveyorItem.mode(tool);
        Block material = selected(player);
        if (material == null) return new Plan(cells, anchor, false);
        if (mode == Mode.RECLAIM) {
            if (!reclaimable(material)) return new Plan(cells, hit, false);
            if (GuardedRampBlock.upper(level.getBlockState(hit))) hit = hit.below();
            for (int i = 0; i < 25; ++i) {
                BlockPos p = point(hit, front, i);
                if (editable(player,p) && level.getBlockState(p).is(material)
                    && !GuardedRampBlock.upper(level.getBlockState(p))) cells.add(new Cell(p, material, null, Flag.RECLAIM));
            }
            return new Plan(cells, hit, false);
        }

        var available = stock(player, source, List.of(material.asItem()));
        boolean track = material.defaultBlockState().is(Field.TRACKS);
        if (material instanceof GuardedRampBlock && (mode == Mode.PIER || mode == Mode.WALL)) return new Plan(cells,anchor,false);
        boolean staircase = track && mode == Mode.RISE;
        if (staircase) {
            var link=Routing.selected(player);
            if (link==null || !link.flow()) return new Plan(cells,anchor,false);
        }
        Direction heading = !track || staircase ? front : mode == Mode.PIER ? Direction.DOWN : Direction.orderedByNearest(player)[0];
        int width = switch (mode) { case PAD3 -> 3; case PAD5, WALL -> 5; case RING -> 7; default -> 1; };
        int depth = switch (mode) { case LINE -> 9; case RISE -> staircase ? 11 : 6; case PIER -> 12; case WALL -> 3; default -> width; };
        boolean crossesBoundary=false;
        boolean extending=false;
        outer: for (int i = 0; i < depth; ++i) {
            for (int j = -width / 2; j <= width / 2; ++j) {
                if (mode == Mode.RING && i > 0 && i < width - 1 && Math.abs(j) != width / 2) continue;
                BlockPos p = anchor.relative(front.getClockWise(), j);
                p = switch (mode) {
                    case WALL -> p.above(i);
                    case PIER -> p.below(i);
                    // Tracks cannot move through a corner contact. Insert an
                    // upward-facing elbow between each pair of inclined cells.
                    case RISE -> staircase ? p.relative(front,(i+1)/2).above(i/2) : p.relative(front,i).above(i);
                    case LINE -> p.relative(heading, i);
                    default -> p.relative(front, i);
                };
                Direction facing = material.defaultBlockState().hasProperty(BlockStateProperties.AXIS) && mode != Mode.LINE ? Direction.UP : heading;
                if (staircase && (i&1)==1) facing=Direction.UP;
                if (track && (staircase || mode==Mode.LINE) && !cells.isEmpty() &&
                        level instanceof net.minecraft.server.level.ServerLevel server &&
                        !ClaimAccess.canLink(player,cells.getLast().pos(),p)) crossesBoundary=true;
                Cell cell = new Cell(p, material, facing, test(player, p, material, facing, false, available, source));
                if (mode == Mode.PIER) {
                    if (cell.flag()==Flag.OCCUPIED || cell.flag()==Flag.MATCHED && (!resuming || extending)) break outer;
                    if (cell.flag()!=Flag.MATCHED) extending=true;
                }
                cells.add(cell);
            }
        }
        return new Plan(cells,anchor,false,crossesBoundary,resuming,source);
    }

    private static boolean open(BlockState s) {
        return !s.hasBlockEntity() && (s.isAir() || s.canBeReplaced() && (s.getFluidState().isEmpty() || s.getFluidState().is(FluidTags.WATER)));
    }

    private static boolean editable(Player player, BlockPos p) {
        return ClaimAccess.canEdit(player,p) && Routing.surrounded(player.level(),p);
    }

    private static boolean matchesMachine(Player player, BlockPos pos, Block block, Direction facing, boolean mirrored) {
        Level level = player.level();
        if (!ClientChunks.loaded(level,pos)) return false;
        BlockState state = level.getBlockState(pos);
        return state.is(block) && Mill.facing(state)==facing && Mill.mirrored(state)==mirrored
                && Mill.permits(player,pos,state) && Mill.complete(level,pos,state);
    }

    private static Flag test(Player p, BlockPos pos, Block block, Direction facing, boolean mirrored,
                             Map<Item,Integer> available, int source) {
        Level level = p.level();
        if (!editable(p,pos)) return Flag.OCCUPIED;
        if (block.asItem() instanceof MillItem mill) {
            if (facing==null || !facing.getAxis().isHorizontal()) return Flag.OCCUPIED;
            if (matchesMachine(p,pos,block,facing,mirrored)) return Flag.MATCHED;
            // The assembled cells have their own collision shapes, including the core.
            if (!MillPlan.printable(p,mill.key(),pos,facing,mirrored)) return Flag.OCCUPIED;
        } else {
            BlockState actual = level.getBlockState(pos);
            BlockState target = orient(block, facing).apply(block.defaultBlockState());
            if (actual.is(block) && !GuardedRampBlock.upper(actual) && orientation(actual) == orientation(target)) return Flag.MATCHED;
            if (!open(actual) || !target.canSurvive(level, pos) || !level.isUnobstructed(target, pos, CollisionContext.of(p))
                || block instanceof GuardedRampBlock && (!ClaimAccess.canEdit(p,pos.above()) || !GuardedRampBlock.clearance(level,pos,target,p))) {
                return Flag.OCCUPIED;
            }
        }
        if (!p.hasInfiniteMaterials()) {
            if (source == 2 && p instanceof ServerPlayer sp) {
                var team = IndustryLedger.team(sp);
                if (team == null || !IndustryLedger.owns(sp.serverLevel(),pos,team))
                    return Flag.OCCUPIED;
            }
            int left = available.getOrDefault(block.asItem(), 0);
            if (left <= 0) return Flag.MISSING;
            available.put(block.asItem(), left - 1);
        }
        return Flag.READY;
    }

    static int apply(ServerPlayer player, Plan plan) {
        return build(player,plan).built();
    }

    private static boolean fromWarehouse(ServerPlayer player, Cell cell, int source, UseOnContext ctx) {
        BlockPos pos = cell.pos();
        var level = player.serverLevel();
        if (cell.block().asItem() instanceof MillItem mill) {
            if (!MillPlan.printable(player,mill.key(),pos,cell.direction(),cell.mirrored())) return false;
            var footprint = Mill.states(mill.key(),pos,cell.direction(),false,cell.mirrored()).keySet();
            return WarehousePlacement.place(player,source,ctx,footprint,() -> cell.placed(player));
        }
        boolean ramp = cell.block() instanceof GuardedRampBlock;
        var footprint = ramp ? Set.of(pos,pos.above()) : Set.of(pos);
        return WarehousePlacement.place(player,source,ctx,footprint,() -> {
            var state = level.getBlockState(pos);
            var target = orient(cell.block(),cell.direction()).apply(cell.block().defaultBlockState());
            return state.is(cell.block()) && orientation(state)==orientation(target) && !GuardedRampBlock.upper(state)
                    && (!ramp || GuardedRampBlock.upper(level.getBlockState(pos.above())));
        });
    }

    /** Called from onItemUseFirst, never inside a nested NeoForge block snapshot capture.
     * Each paid block takes the normal BlockItem + PlaceEvent + rollback path. */
    static BuildResult build(ServerPlayer player, Plan plan) {
        if (plan.crossesBoundary() || plan.capture() || !player.serverLevel().getServer().isSameThread())
            return new BuildResult(0,0,0);
        int count = 0, restored = 0, skipped = 0;
        Level level = player.level();
        int source = plan.source();
        var tool = player.getMainHandItem().copy();
        var sample = player.getOffhandItem().copy();
        var team = source == 0 ? null : IndustryLedger.team(player);
        for (Cell cell : plan.cells()) {
            if (player.level()!=level || !player.isAlive() || !ItemStack.matches(tool,player.getMainHandItem())) break;
            BlockPos p = cell.pos();
            if (cell.flag() == Flag.RECLAIM) {
                if (reclaimable(cell.block()) && editable(player,p) && level.getBlockState(p).is(cell.block())
                    && player.gameMode.destroyBlock(p)) count++;
                continue;
            }
            if (source != source(player) || source != 0 && (!IndustryLedger.member(player,team)
                    || !ItemStack.matches(sample,player.getOffhandItem()))) break;
            if (cell.flag()!=Flag.READY || !editable(player,p) || !open(level.getBlockState(p))) continue;
            ItemStack material = source == 0 ? payWith(player, cell.block().asItem()) : new ItemStack(cell.block().asItem());
            if (material.isEmpty() || !player.mayUseItemAt(p, Direction.UP, material)) continue;
            BlockHitResult target = new BlockHitResult(p.getCenter(), Direction.UP, p, false);
            UseOnContext ctx = new UseOnContext(level, player, InteractionHand.OFF_HAND, material, target);
            // Context-sensitive replaceability (for example layered snow)
            // must not redirect a paid placement one block above the preview.
            if (!new BlockPlaceContext(ctx).getClickedPos().equals(p)) continue;
            BlockItemStateProperties rotation = cell.placement();
            BlockItemStateProperties previous = material.get(DataComponents.BLOCK_STATE);
            try {
                if (!rotation.isEmpty()) material.set(DataComponents.BLOCK_STATE, rotation);
                boolean placed = source == 0 ? material.useOn(ctx).consumesAction() && player.level()==level && cell.placed(player)
                        : fromWarehouse(player,cell,source,ctx);
                if (placed) {
                    ++count;
                    // Only after a successful, paid placement. Never write to a
                    // pre-existing machine, a failed placement or a denied area.
                    if (!cell.process().isEmpty()) {
                        if (player.level()==level && supportsProcess(cell.block())
                                && matchesMachine(player,p,cell.block(),cell.direction(),cell.mirrored())
                                && level.getBlockEntity(p) instanceof ProcessPreset machine
                                && machine.restoreProcessKey(cell.process())) ++restored;
                        else ++skipped;
                    }
                }
            } finally {
                if (!rotation.isEmpty()) {
                    if (previous == null) material.remove(DataComponents.BLOCK_STATE);
                    else material.set(DataComponents.BLOCK_STATE, previous);
                }
            }
        }
        player.getInventory().setChanged();
        player.inventoryMenu.broadcastChanges();
        return new BuildResult(count,restored,skipped);
    }
}
