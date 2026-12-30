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
                "等待现场模拟 " + pos.toShortString());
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
                "需本队管理权限");
        check(IndustryLedger.unlocked(p.serverLevel().getServer(),team,"M4"),"先研究 M4 分厂值守");
        check(p.isAlive() && p.canInteractWithBlock(at,1.5),"请回到设备旁操作");
        local(p.serverLevel(),at);
    }

    static long editable(ServerPlayer p, UUID team, BlockPos cell) {
        var level = p.serverLevel();
        local(level,cell);
        check(team.equals(IndustryLedger.claim(level,cell)) && ClaimAccess.canEdit(p,cell),
                "本队需认领并可编辑 " + cell.toShortString());
        long epoch = IndustryLedger.claimEpoch(level,cell);
        check(epoch > 0,"无法核验领地代次 " + cell.toShortString());
        return epoch;
    }

    private static boolean redstone(ServerLevel level, BlockPos p) {
        for (int x = -2; x <= 2; x += 4) for (int z = -2; z <= 2; z += 4)
            check(loaded(level,p.offset(x,0,z)) != null,"等待红石邻区就绪");
        return level.hasNeighborSignal(p);
    }

    static Unit inspect(Book book, ServerPlayer player, UUID team, BlockPos at, boolean external) {
        ServerLevel level = book.world;
        BlockState part = local(level,at).getBlockState(at);
        BlockPos pos = anchor(at,part).immutable();
        var chunk = local(level,pos);
        check(!book.fences.stale(chunk,pos),"交还凭据与现场不符");
        var state = chunk.getBlockState(pos);
        var key = BuiltInRegistries.BLOCK.getKey(state.getBlock());
        check(key.getNamespace().equals("frontier"),"仅限拓境工业设备");
        String name = key.getPath();
        var kind = Unit.kind(name);
        check(external == (kind == Unit.Kind.BENCH || kind == Unit.Kind.UPLOAD),"请在该设备面板操作");
        var entity = chunk.getBlockEntity(pos);
        check(entity != null && !entity.isRemoved() && !(entity instanceof Shell),"设备未就绪");
        String reason = "需要完整设备 " + pos.toShortString();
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
            check(!Mill.formed(base),"机身不能用作托管基座，请另垫一层实心方块");
            check(!base.hasBlockEntity() && (name.equals("quench") || base.getBlock() instanceof DepositBlock ||
                    base.isFaceSturdy(level,pos.below(),Direction.UP)), "请使用固定实心基座");
        } else if (Mill.supports(name)) {
            throw new IllegalArgumentException("需要完整装配机身，请重新放置");
        }
        if (name.equals("quench") || kind == Unit.Kind.PUMP) {
            var source = pos.below();
            var liquid = local(level,source).getBlockState(source);
            check(liquid.is(kind == Unit.Kind.PUMP ? Blocks.WATER : Blocks.LAVA)
                    && liquid.getFluidState().isSource(),"正下方需独立完整的源方块");
            cells.add(source);
            for (var side : Direction.values()) if (side != Direction.UP) {
                var atWall = source.relative(side);
                var wall = local(level,atWall).getBlockState(atWall);
                check(!Mill.formed(wall),"托管井壁不能借用机身，请另垫实心方块 " + atWall.toShortString());
                check(!wall.hasBlockEntity() && wall.getFluidState().isEmpty()
                        && wall.isCollisionShapeFullBlock(level,atWall) && wall.isFaceSturdy(level,atWall,side.getOpposite())
                        && !(wall.getBlock() instanceof net.minecraft.world.level.block.FallingBlock),
                        "井壁须为固定实心方块 " + atWall.toShortString());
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
                } else check(state.getValue(ChestBlock.TYPE) == ChestType.SINGLE,"请先拆分双箱");
            }
            case DRILL -> {
                check(entity instanceof DrillEntity,reason);
                DrillEntity drill = (DrillEntity)entity;
                var floor = chunk.getBlockState(pos.below());
                check(floor.getBlock() instanceof DepositBlock deposit && deposit.seam == drill.seam()
                        && floor.getValue(DepositBlock.GRADE) == drill.grade() && drill.cycleTicks() > 0,
                        "正下方矿点、品位或钻头不符，等待一次采矿脉冲");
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
        page.putLong("Base",pos.asLong());
        page.putString("Type",name);
        page.putString("Face",face.getName());
        page.putBoolean("Formed",formed);
        if (formed) page.putBoolean("Mirrored",mirrored);
        page.putInt("Slope",BeltSlope.rise(state));
        var states = new CompoundTag();
        var claims = new CompoundTag();
        for (var cell : cells) {
            check(!book.locked(cell),"已有登记 " + cell.toShortString());
            long epoch = editable(player,team,cell);
            var s = local(level,cell).getBlockState(cell);
            if (!external && (cell.equals(pos) || Mill.control(s)) && kind != Unit.Kind.STORE && kind != Unit.Kind.BOX)
                check(!redstone(level,cell),"先解除红石锁定 " + cell.toShortString());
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
            check(team.equals(binding.team()) && binding.epoch() == page.getLong("Epoch")
                    && binding.claimed() && binding.territory(),"请本队成员先在现场操作设备，核对绑定和领地");
        }
        var u = NativeImage.read(level,team,page,entity);
        check(u.permitted(book.server),"缺少开工许可 " + name);
        check(NativeImage.write(u,level.registryAccess()).equals(entity.saveWithoutMetadata(level.registryAccess())),
                "原机读写不一致，保留在现场 " + pos.toShortString());
        NativeImage.restore(u,level,state);
        return u;
    }

    // The two domain BEs keep only an ownership token. Never copy their
    // inventory into M4 or accept another port at the same coordinates.
    private static UUID binding(ServerLevel world, UUID team, Unit.Kind kind, BlockEntity be) {
        boolean bench = kind == Unit.Kind.BENCH;
        String expected = bench ? "frontier:trial_bench" : "frontier:upload_port";
        var type = BuiltInRegistries.BLOCK_ENTITY_TYPE.getKey(be.getType());
        if (type == null || !expected.equals(type.toString())) return null;
        var data = be.saveWithoutMetadata(world.registryAccess());
        String owner = bench ? "team" : "Team", serial = bench ? "seal" : "Serial";
        return data.hasUUID(owner) && team.equals(data.getUUID(owner)) && data.hasUUID(serial) ? data.getUUID(serial) : null;
    }

    static boolean matches(Book book, Unit unit, BlockEntity be) {
        if (be == null || be.isRemoved() || !unit.pos.equals(be.getBlockPos())) return false;
        if (!unit.external()) return be instanceof Shell shell && shell.matches(book.worldId,unit.id);
        var serial = binding(book.world,unit.team,unit.kind,be);
        return serial != null && unit.page.hasUUID("External") && serial.equals(unit.page.getUUID("External"));
    }

    /** Read-only validation. Do not promote a pending shell or change the
     * registration on a missed check. Every dependency must be in view. */
    static boolean observable(Book book, ServerPlayer player, Unit u) {
        if (!u.page.hasUUID("World") || !book.worldId.equals(u.page.getUUID("World"))
                || !u.page.hasUUID("Id") || !u.id.equals(u.page.getUUID("Id"))
                || u.page.getLong("Epoch") != IndustryLedger.epoch(book.server,u.team)) return false;
        var world = book.world;
        var root = loaded(world,u.pos);
        if (root == null || !matches(book,u,root.getBlockEntities().get(u.pos))) return false;
        var owners = u.page.getCompound("Claims");
        for (var claim : u.claims.entrySet()) {
            long key = claim.getKey(), epoch = claim.getValue();
            BlockPos at = new ChunkPos(key).getWorldPosition();
            if (loaded(world,at) == null || !world.shouldTickBlocksAt(at) || !world.areEntitiesLoaded(key)
                    || epoch <= 0 || epoch != owners.getLong(Long.toString(key))
                    || !u.team.equals(IndustryLedger.claim(world,at))
                    || epoch != IndustryLedger.claimEpoch(world,at)) return false;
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
        check(u.page.getLong("Epoch") == IndustryLedger.epoch(book.server,u.team),"团队代次已失效");
        for (var cell : u.cells.entrySet()) {
            var pos = cell.getKey();
            long epoch = editable(player,u.team,pos);
            check(renew || epoch == u.claims.get(ChunkPos.asLong(pos)), "领地已变，请先复验");
            check(signature(local(book.world,pos).getBlockState(pos)).equals(cell.getValue()),
                    "机身变化 " + pos.toShortString());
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
        check(matches(book,u,current),"外壳与登记号不符");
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
