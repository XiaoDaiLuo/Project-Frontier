package dev.frontier.remote;

import dev.frontier.core.IndustryLedger;
import dev.frontier.grid.Wiring;
import dev.frontier.haul.Haul;
import dev.frontier.research.Research;
import dev.frontier.tech.Commissioning;
import dev.frontier.tech.Technology;
import dev.frontier.vault.Vault;
import java.util.UUID;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.network.chat.Component;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.ChestBlock;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.BlockStateProperties;
import net.minecraft.world.level.block.state.properties.ChestType;
import net.minecraft.world.level.chunk.LevelChunk;
import net.neoforged.bus.api.EventPriority;
import net.neoforged.bus.api.IEventBus;
import net.neoforged.neoforge.common.NeoForge;
import net.neoforged.neoforge.energy.IEnergyStorage;
import net.neoforged.neoforge.event.level.LevelEvent;
import net.neoforged.neoforge.event.server.ServerStoppedEvent;
import net.neoforged.neoforge.event.server.ServerStoppingEvent;
import net.neoforged.neoforge.event.tick.ServerTickEvent;

/** Public handoff surface. Only a server thread can obtain a live ledger port. */
public final class RemoteWorks {
    private RemoteWorks() {}
    private static volatile Book book;

    public static void init(IEventBus bus) {
        Shell.register(bus);
        Fences.register(bus);
        Wiring.bindRemote(RemoteWorks::power);
        var game = NeoForge.EVENT_BUS;
        game.addListener(EventPriority.HIGHEST, RemoteWorks::load);
        game.addListener(EventPriority.HIGHEST, RemoteWorks::before);
        game.addListener(EventPriority.LOWEST, RemoteWorks::after);
        game.addListener(RemoteWorks::stopping);
        game.addListener(RemoteWorks::stop);
        Control.install(game);
    }

    private static void load(LevelEvent.Load event) {
        if (event.getLevel() instanceof ServerLevel level && level.dimension() == Level.OVERWORLD) {
            Goods.initialize();
            book = new Book(level);
        }
    }
    private static void stopping(ServerStoppingEvent event) {
        if (book != null && book.server == event.getServer()) book.tickets.close();
    }
    private static void stop(ServerStoppedEvent event) {
        if (book != null && book.server == event.getServer()) book = null;
    }
    private static void before(ServerTickEvent.Pre event) {
        var b = book;
        if (b != null && event.getServer() == b.server) b.begin();
    }
    private static void after(ServerTickEvent.Post event) {
        var b = book;
        if (b != null && event.getServer() == b.server) b.end();
    }

    static Book get(ServerLevel level) {
        var b = book;
        return b != null && b.world == level && b.server.isSameThread() ? b : null;
    }

    public static boolean active(MinecraftServer server, UUID team) {
        var b = book;
        return b != null && b.server == server && server.isSameThread() && b.active(team);
    }
    public static boolean active(ServerLevel level, UUID team, BlockPos pos) {
        var b = get(level);
        if (b == null) return false;
        Unit u = b.index.get(pos);
        return u != null && IndustryLedger.same(u.team,team) && b.live(u);
    }
    public static boolean managed(ServerLevel level, BlockPos pos) {
        var b = get(level);
        return b != null && b.locked(pos);
    }

    /** Verify the physical port's receipt even while its M4 line is paused.
     * A newly acquired claim cannot authorize moving another team's row. */
    public static boolean ownsExternal(ServerLevel level, UUID team, BlockPos pos, UUID serial) {
        var b = get(level);
        var u = b == null ? null : b.index.get(pos);
        return u != null && u.external() && !b.fences.sealed.contains(pos)
                && u.pos.equals(pos) && IndustryLedger.same(u.team,team)
                && serial != null && (u.page.hasUUID("External")
                    ? serial.equals(u.page.getUUID("External"))
                    : Site.NEEDS_BINDING.equals(u.page.getString("Fault")));
    }

    /** Budget denial only. A loaded machine still uses the regular live port. */
    public static boolean waiting(ServerLevel level, BlockPos machine) {
        var b = get(level);
        return b != null && b.tickets.waiting(machine);
    }

    /** Local commissioning only. Does not call live(), which can freeze a
     * machine, or ask the world to materialize a block entity from pending NBT. */
    public static Commissioning.Reading reading(ServerPlayer player, BlockPos pos, String group) {
        Book b = book;
        if (b == null || !b.server.isSameThread() || player == null || player.serverLevel() != b.world
                || !player.isAlive() || pos == null || group == null || group.isBlank()) return null;
        Unit u = b.index.get(pos);
        if (u == null || u.kind != Unit.Kind.MILL || !u.pos.equals(pos)
                || !group.equals(Technology.scale(u.name)) || !b.fresh(u)) return null;
        try {
            if (!IndustryLedger.member(player,u.team) || !IndustryLedger.online(b.server,u.team)
                    || !IndustryLedger.active(b.server,u.team) || !IndustryLedger.unlocked(b.server,u.team,"M4")
                    || (!IndustryLedger.unlocked(b.server,u.team,group+"1")
                    && !IndustryLedger.unlocked(b.server,u.team,group+"2")
                    && !IndustryLedger.unlocked(b.server,u.team,group+"3"))
                    || !Site.observable(b,player,u) || !u.permitted(b.server)) return null;
            return u.reading();
        } catch (IllegalArgumentException | IllegalStateException | ArithmeticException invalid) {
            return null;
        }
    }

    public static boolean protectDrops(ServerLevel level, BlockPos pos) {
        var b = get(level);
        return b != null && (b.locked(pos) || Research.protectedAt(level,pos) || Haul.protectedAt(level,pos));
    }

    /** The same on-site preview and single-use confirmation used by the control board. */
    public static UUID preview(ServerPlayer player, BlockPos hit, boolean connected) {
        var b = get(player.serverLevel());
        if (b == null) throw new IllegalArgumentException("只能在主世界使用");
        return b.control.preview(player,hit.immutable(),connected);
    }
    public static boolean confirm(ServerPlayer player, UUID request, boolean take) {
        return request != null && Control.command(player,take ? "take" : "return",request) == 1;
    }

    /** Bench and upload port already live in the common account. Register only
     * their physical address. The owner module suppresses its local ticker. */
    public static boolean setManaged(ServerPlayer player, BlockPos pos, boolean enabled) {
        var b = get(player.serverLevel());
        if (b == null) return false;
        try {
            b.toggle(player,pos.immutable(),enabled);
            // External stations keep their physical BE. Apply the same explicit
            // handoff as Unit.follow only after the on-site operation succeeds.
            if (enabled) {
                var chunk = Site.loaded(b.world,pos);
                var be = chunk == null ? null : chunk.getBlockEntity(pos);
                if (be != null && be.getPersistentData().getBoolean("frontier:personal")) {
                    be.getPersistentData().putBoolean("frontier:personal",false);
                    be.setChanged();
                }
            }
            return true;
        } catch (IllegalArgumentException e) {
            player.displayClientMessage(Component.literal(e.getMessage()),true);
            return false;
        }
    }

    // Mixin calls occur before native world writes. Never cause another chunk lookup.
    public static boolean blocked(ServerLevel level, BlockPos pos, BlockState next, LevelChunk chunk) {
        var b = get(level);
        if (b == null) return false;
        if (!pos.equals(b.exchanging) && b.fences.stale(chunk,pos)) return true;
        if (next.getBlock() instanceof ChestBlock && next.getValue(ChestBlock.TYPE) != ChestType.SINGLE
                && b.locked(pos.relative(ChestBlock.getConnectedDirection(next)))) return true;
        if (b.locked(pos) || Research.protectedAt(level,pos)) {
            var u = b.index.get(pos);
            if (u != null && u.external() && next.hasProperty(BlockStateProperties.LIT)) {
                var old = chunk.getBlockState(pos);
                if (old.is(next.getBlock()) && old.setValue(BlockStateProperties.LIT,
                        next.getValue(BlockStateProperties.LIT)) == next) return false;
            }
            return true;
        }
        return Haul.protectedAt(level,pos);
    }

    public static boolean protectEntity(ServerLevel level, BlockPos pos) {
        var b = get(level);
        return b != null && b.locked(pos) && !pos.equals(b.exchanging);
    }

    public static boolean rejectEntity(ServerLevel level, BlockEntity entity, LevelChunk chunk) {
        var b = get(level);
        BlockPos pos = entity.getBlockPos();
        if (b == null || pos.equals(b.exchanging)) return false;
        if (b.fences.stale(chunk,pos)) return true;
        if (entity instanceof Shell && !b.index.containsKey(pos)) {
            b.fences.sealed.add(pos.immutable());
            return false;
        }
        if (!protectEntity(level,pos)) return false;
        if (chunk.getBlockEntities().containsKey(pos)) return chunk.getBlockEntities().get(pos) != entity;
        Unit u = b.index.get(pos);
        if (u != null && Site.matches(b,u,entity)) return false;
        if (u != null && !Site.NEEDS_BINDING.equals(u.page.getString("Fault"))) b.freeze(u, "现场设备的登记号对不上");
        return !(entity instanceof Shell) && !(u != null && u.external() && entity.getType().isValid(chunk.getBlockState(pos)));
    }

    /** Direction points away from the machine. A closed registered endpoint
     * never falls back to an ordinary-world capability. */
    public static IEnergyStorage power(ServerLevel level, UUID team, BlockPos pos, Direction side) {
        var b = get(level);
        if (b == null || side == null) return Wiring.CLOSED;
        Unit u = b.index.get(pos);
        if (u == null) {
            if (b.locked(pos)) return Wiring.CLOSED;
            if (Haul.protectedAt(level,pos)) {
                var h = b.active(team) ? Haul.power(level,team,pos,side) : null;
                return h == null ? Wiring.CLOSED : h;
            }
            return null;
        }
        if (!IndustryLedger.same(u.team,team) || !b.live(u)) return Wiring.CLOSED;
        if (u.kind == Unit.Kind.BENCH) {
            var bench = Research.power(level,team,pos,side);
            return bench == null ? Wiring.CLOSED : bench;
        }
        if (u.kind == Unit.Kind.UPLOAD) {
            return side == Direction.UP ? new Port(b,u,b.server.getTickCount(),true) : Wiring.CLOSED;
        }
        return u.matches(pos,side,"power") && u.work.capacity > 0
                ? new Port(b,u,b.server.getTickCount(),false) : Wiring.CLOSED;
    }

    private record Port(Book b, Unit u, int tick, boolean upload) implements IEnergyStorage {
        private boolean valid() {
            return book == b && b.server.isSameThread() && b.server.getTickCount() == tick && b.live(u);
        }
        public boolean canReceive() { return (upload || u.work.input > 0) && valid(); }
        public boolean canExtract() { return u.work.output > 0 && valid(); }
        public int getEnergyStored() { return valid() ? u.work.energy() : 0; }
        public int getMaxEnergyStored() { return valid() ? upload ? Integer.MAX_VALUE : u.work.capacity : 0; }
        public int extractEnergy(int n, boolean simulate) {
            return n > 0 && canExtract() ? u.work.extract(n,simulate) : 0;
        }
        public int receiveEnergy(int n, boolean simulate) {
            if (n <= 0 || !canReceive()) return 0;
            return upload ? Vault.transfer(b.world,u.team,u.pos,Direction.UP,"FE",n,true,simulate)
                          : u.work.receive(n,simulate);
        }
    }
}
