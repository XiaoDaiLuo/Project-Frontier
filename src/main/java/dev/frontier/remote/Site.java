package dev.frontier.remote;

import dev.frontier.core.IndustryLedger;
import dev.frontier.field.DepositBlock;
import dev.frontier.field.DrillEntity;
import dev.frontier.grid.ClaimAccess;
import dev.frontier.grid.PowerUnit;
import dev.frontier.industry.*;
import dev.frontier.tech.Technology;
import java.util.*;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.block.ChestBlock;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.BlockStateProperties;
import net.minecraft.world.level.block.state.properties.ChestType;
import net.minecraft.world.level.chunk.LevelChunk;
import static dev.frontier.remote.Unit.check;

/** World access is confined to an explicitly present, physically checked site. */
final class Site {
    private Site() {}
    static final String NEEDS_BINDING = "原队须在面板复核设备编号";

    static LevelChunk loaded(ServerLevel level, BlockPos pos) {
        return level.getChunkSource().getChunkNow(pos.getX()>>4,pos.getZ()>>4);
    }
    static LevelChunk local(ServerLevel level, BlockPos pos) {
        var c = loaded(level,pos);
        check(c != null && level.shouldTickBlocksAt(pos) && level.areEntitiesLoaded(ChunkPos.asLong(pos)),
                "区块还没加载 " + pos.toShortString());
        return c;
    }

    static BlockPos anchor(BlockPos pos, BlockState state) {
        if (state.getBlock() instanceof FreightContainer) return FreightContainer.origin(pos,state);
        if (BeltSlope.isCap(state)) return BeltSlope.root(pos,state);
        return Mill.anchor(pos,state);
    }

    static String signature(BlockState s) {
        // Research controls its activity indicator independently.
        if (s.hasProperty(BlockStateProperties.LIT)) s = s.setValue(BlockStateProperties.LIT,false);
        // Version 1 pages predate the mirrored property. Keep their exact
        // signatures for ordinary machines, including waterlogged drills.
        if (s.hasProperty(Mill.MIRRORED) && !Mill.mirrored(s))
            return s.toString().replace(",mirrored=false","");
        return s.toString();
    }

    static boolean matchesCell(BlockState expected, String saved) {
        return signature(expected).equals(saved) || expected.hasProperty(BlockStateProperties.WATERLOGGED)
                && signature(expected.setValue(BlockStateProperties.WATERLOGGED,true)).equals(saved);
    }

    static void authority(ServerPlayer p, UUID team, BlockPos at) {
        check(IndustryLedger.manager(p,team) && IndustryLedger.active(p.serverLevel().getServer(),team),
                "需要本队管理员权限");
        check(IndustryLedger.unlocked(p.serverLevel().getServer(),team,"M4"),"要先研究 M4（解锁托管）");
        check(p.isAlive() && p.canInteractWithBlock(at,1.5),"请回到设备旁操作");
        local(p.serverLevel(),at);
    }

    static long editable(ServerPlayer p, UUID team, BlockPos cell) {
        var level = p.serverLevel();
        local(level,cell);
        check(IndustryLedger.owns(level,cell,team) && ClaimAccess.canEdit(p,cell),
                "这里要是本队领地且能编辑 " + cell.toShortString());
        long epoch = IndustryLedger.claimEpoch(level,cell);
        check(epoch > 0,"无法确认领地归属 " + cell.toShortString());
        return epoch;
    }

    private static boolean redstone(ServerLevel level, BlockPos p) {
        for (int x = -2; x <= 2; x += 4) for (int z = -2; z <= 2; z += 4)
            check(loaded(level,p.offset(x,0,z)) != null,"旁边的区块还没加载，暂时无法检查红石");
        return level.hasNeighborSignal(p);
    }

    static Unit inspect(Book book, ServerPlayer player, UUID team, BlockPos at, boolean external) {
        ServerLevel level = book.world;
        BlockState part = local(level,at).getBlockState(at);
        BlockPos pos = anchor(at,part).immutable();
        var chunk = local(level,pos);
        check(!book.fences.stale(chunk,pos),"停止托管的记录和现场对不上");
        var state = chunk.getBlockState(pos);
        var key = BuiltInRegistries.BLOCK.getKey(state.getBlock());
        check(key.getNamespace().equals("frontier"),"只能托管拓境工业的设备");
        String name = key.getPath();
        var kind = Unit.kind(name);
        check(external == (kind == Unit.Kind.BENCH || kind == Unit.Kind.UPLOAD),"请在该设备面板操作");
        var entity = chunk.getBlockEntity(pos);
        check(entity != null && !entity.isRemoved() && !(entity instanceof Shell),"设备还没就绪");
        String reason = "机器结构不完整 " + pos.toShortString();
        boolean formed = Mill.formed(state);
        if (Mill.formed(part)) check(Mill.sameAssembly(part,state), reason);
        boolean mirrored = formed && Mill.mirrored(state);
        var face = state.getBlock() instanceof LineBlock ? state.getValue(LineBlock.FACE) : Mill.facing(state);
        Set<BlockPos> cells = new LinkedHashSet<>();
        cells.add(pos);
        if (formed) {
            cells.addAll(Mill.states(name,pos,face,false,mirrored).keySet());
            for (var cell : cells) local(level,cell);
            check(cells.contains(at) && Mill.complete(level,pos,state), reason);
            cells.add(pos.below());
            var base = local(level,pos.below()).getBlockState(pos.below());
            // Locking a single cell of another assembly could leave an
            // orphan when that assembly is dismantled via a different cell.
            check(!Mill.formed(base),"别的机器不能当底座，请在下面另垫一层实心方块");
            check(!base.hasBlockEntity() && (name.equals("quench") || base.getBlock() instanceof DepositBlock ||
                    base.isFaceSturdy(level,pos.below(),Direction.UP)), "底下要放固定的实心方块");
        } else if (Mill.supports(name)) {
            throw new IllegalArgumentException("机器结构不完整，请拆下重新放置");
        }
        if (name.equals("quench") || kind == Unit.Kind.PUMP) {
            var source = pos.below();
            var liquid = local(level,source).getBlockState(source);
            check(liquid.is(kind == Unit.Kind.PUMP ? Blocks.WATER : Blocks.LAVA)
                    && liquid.getFluidState().isSource(),"正下方要有一个独立完整的液体源方块");
            cells.add(source);
            for (var side : Direction.values()) if (side != Direction.UP) {
                var atWall = source.relative(side);
                var wall = local(level,atWall).getBlockState(atWall);
                check(!Mill.formed(wall),"别的机器不能当井壁，请另垫实心方块 " + atWall.toShortString());
                check(!wall.hasBlockEntity() && wall.getFluidState().isEmpty()
                        && wall.isCollisionShapeFullBlock(level,atWall) && wall.isFaceSturdy(level,atWall,side.getOpposite())
                        && !(wall.getBlock() instanceof net.minecraft.world.level.block.FallingBlock),
                        "井壁要用固定的实心方块 " + atWall.toShortString());
                cells.add(atWall);
            }
        }
        switch (kind) {
            case BOX -> {
                check(RemoteIndustry.storage(entity),reason);
                if (state.getBlock() instanceof FreightContainer) {
                    cells.addAll(RemoteIndustry.freight(pos,state));
                    for (var cell : cells) local(level,cell);
                    check(FreightContainer.assembled(level,pos,state),reason);
                } else check(state.getValue(ChestBlock.TYPE) == ChestType.SINGLE,"大箱子不能托管，请先拆成单箱");
            }
            case DRILL -> {
                check(entity instanceof DrillEntity,reason);
                DrillEntity drill = (DrillEntity)entity;
                var floor = chunk.getBlockState(pos.below());
                check(floor.getBlock() instanceof DepositBlock deposit && deposit.seam == drill.seam()
                        && floor.getValue(DepositBlock.GRADE) == drill.grade() && drill.cycleTicks() > 0,
                        "正下方的矿点、品位或钻头对不上，请让钻机先在现场采出一次矿");
            }
            case MILL -> check(entity instanceof PlantEntity,reason);
            case STORE,SOURCE -> check(entity instanceof PowerUnit,reason);
            case BELT,PIPE,TANK,PUMP -> {
                check(entity instanceof LineEntity,reason);
                if (BeltSlope.rise(state) != 0) {
                    check(BeltSlope.paired(state,chunk.getBlockState(pos.above())),reason);
                    cells.add(pos.above());
                }
            }
            default -> { }
        }
        var page = new CompoundTag();
        page.putInt("Version",1);
        page.putUUID("Id",UUID.randomUUID());
        page.putUUID("World",book.worldId);
        page.putLong("Epoch",IndustryLedger.epoch(book.server,team));
        // FTB gives a private claim back when its player leaves a party. The
        // register follows the current captain, but keep the original FTB
        // identity as evidence of who can recover this particular machine.
        UUID custodian = IndustryLedger.ftbTeam(player);
        page.putUUID("Custodian",custodian == null ? team : custodian);
        page.putLong("Base",pos.asLong());
        page.putString("Type",name);
        page.putString("Face",face.getName());
        page.putBoolean("Formed",formed);
        if (formed) page.putBoolean("Mirrored",mirrored);
        page.putInt("Slope",BeltSlope.rise(state));
        var states = new CompoundTag();
        var claims = new CompoundTag();
        for (var cell : cells) {
            check(!book.locked(cell),"这里已经登记过 " + cell.toShortString());
            long epoch = editable(player,team,cell);
            var s = local(level,cell).getBlockState(cell);
            if (!external && (cell.equals(pos) || Mill.control(s)) && kind != Unit.Kind.STORE && kind != Unit.Kind.BOX)
                check(!redstone(level,cell),"请先解除红石锁 " + cell.toShortString());
            states.putString(Long.toString(cell.asLong()),signature(s));
            claims.putLong(Long.toString(ChunkPos.asLong(cell)),epoch);
        }
        page.put("Cells",states);
        page.put("Claims",claims);
        if (external) {
            UUID serial = binding(level,team,kind,entity);
            check(serial != null,"请先绑定本队的试验台或上传口");
            page.putUUID("External",serial);
            return new Unit(team,page);
        }
        if (entity instanceof Technology.Device tech && tech.binding() != null) {
            var binding = tech.binding();
            check(IndustryLedger.same(team,binding.team()) && binding.claimed() && binding.territory(),"请让本队成员先到现场操作一次设备，确认归属和领地");
        }
        var u = NativeImage.read(level,team,page,entity);
        check(u.permitted(book.server),"还没解锁这个工艺 " + name);
        check(NativeImage.write(u,level.registryAccess()).equals(entity.saveWithoutMetadata(level.registryAccess())),
                "设备数据读写对不上，保留在现场 " + pos.toShortString());
        NativeImage.restore(u,level,state);
        return u;
    }

    // The two domain BEs keep only an ownership token. Never copy their
    // inventory into M4 or accept another port at the same coordinates.
    private static UUID binding(ServerLevel world, UUID team, Unit.Kind kind, BlockEntity be) {
        return binding(world,team,kind,be,null);
    }

    private static UUID binding(ServerLevel world, UUID team, Unit.Kind kind, BlockEntity be, UUID receipt) {
        boolean bench = kind == Unit.Kind.BENCH;
        String expected = bench ? "frontier:trial_bench" : "frontier:upload_port";
        var type = BuiltInRegistries.BLOCK_ENTITY_TYPE.getKey(be.getType());
        if (type == null || !expected.equals(type.toString())) return null;
        var data = be.saveWithoutMetadata(world.registryAccess());
        String owner = bench ? "team" : "Team", serial = bench ? "seal" : "Serial";
        if (!data.hasUUID(owner) || !data.hasUUID(serial)) return null;
        UUID seal = data.getUUID(serial);
        // The loaded station can be one tick behind its safely migrated page.
        // This exception is for an existing receipt, never a new delegation.
        return seal.equals(receipt) || IndustryLedger.same(team,data.getUUID(owner)) ? seal : null;
    }

    static boolean matches(Book book, Unit unit, BlockEntity be) {
        if (be == null || be.isRemoved() || !unit.pos.equals(be.getBlockPos())) return false;
        if (!unit.external()) return be instanceof Shell shell && shell.matches(book.worldId,unit.id);
        if (!unit.page.hasUUID("External")) return false;
        UUID receipt = unit.page.getUUID("External");
        return receipt.equals(binding(book.world,unit.team,unit.kind,be,receipt));
    }

    /** Read-only validation. Do not promote a pending shell or change the
     * registration on a missed check. Every dependency must be in view. */
    static boolean observable(Book book, ServerPlayer player, Unit u) {
        if (!u.page.hasUUID("World") || !book.worldId.equals(u.page.getUUID("World"))
                || !u.page.hasUUID("Id") || !u.id.equals(u.page.getUUID("Id"))) return false;
        var world = book.world;
        var root = loaded(world,u.pos);
        if (root == null || !matches(book,u,root.getBlockEntities().get(u.pos))) return false;
        var owners = u.page.getCompound("Claims");
        for (var claim : u.claims.entrySet()) {
            long key = claim.getKey(), epoch = claim.getValue();
            BlockPos at = new ChunkPos(key).getWorldPosition();
            if (loaded(world,at) == null || !world.shouldTickBlocksAt(at) || !world.areEntitiesLoaded(key)
                    || epoch <= 0 || epoch != owners.getLong(Long.toString(key))
                    || !IndustryLedger.owns(world,at,u.team)) return false;
        }
        for (var e : u.cells.entrySet()) {
            BlockPos at = e.getKey();
            var chunk = loaded(world,at);
            if (chunk == null || book.index.get(at) != u || book.fences.sealed.contains(at)
                    || !signature(chunk.getBlockState(at)).equals(e.getValue())
                    || !ClaimAccess.canEdit(player,at)) return false;
        }
        return true;
    }

    static void verify(Book book, ServerPlayer player, Unit u, boolean renew) {
        for (var cell : u.cells.entrySet()) {
            var pos = cell.getKey();
            editable(player,u.team,pos);
            check(signature(local(book.world,pos).getBlockState(pos)).equals(cell.getValue()),
                    "机器结构被改动过 " + pos.toShortString());
        }
        var current = local(book.world,u.pos).getBlockEntity(u.pos);
        if (renew && u.external() && !u.page.contains("External") && current != null
                && NEEDS_BINDING.equals(u.page.getString("Fault"))) {
            // First beta snapshots did not include the bench/upload token.
            // Only the original domain's authorized, local panel may migrate it.
            UUID serial = binding(book.world,u.team,u.kind,current);
            check(serial != null,"设备编号不符");
            u.page.putUUID("External",serial);
        }
        check(matches(book,u,current),"机身和登记号对不上");
    }

    static void install(Book book, Unit u, BlockEntity replacement) {
        var level = book.world;
        var chunk = local(level,u.pos);
        book.exchanging = u.pos;
        try {
            BlockEntity old = chunk.getBlockEntity(u.pos);
            chunk.removeBlockEntity(u.pos);
            check(old != null && old.isRemoved(),"旧设备仍在工作");
            // Native single crates have a same-chunk InvWrapper without an
            // epoch check. Detach and empty this retired object permanently.
            if (old instanceof net.minecraft.world.Container container) container.clearContent();
            chunk.addAndRegisterBlockEntity(replacement);
            chunk.setUnsaved(true);
            check(chunk.getBlockEntity(u.pos) == replacement,"交接失败");
            for (BlockPos cell : u.cells.keySet()) level.invalidateCapabilities(cell);
        } finally {
            book.exchanging = null;
        }
    }
}
