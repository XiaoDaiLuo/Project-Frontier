package dev.frontier.field;

import dev.frontier.grid.ClaimAccess;
import java.util.Comparator;
import java.util.IdentityHashMap;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import net.minecraft.ChatFormatting;
import net.minecraft.commands.Commands;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.network.chat.ClickEvent;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.FullChunkStatus;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.level.TicketType;
import net.minecraft.tags.BlockTags;
import net.minecraft.tags.FluidTags;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.monster.Monster;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.level.levelgen.Heightmap;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;
import net.neoforged.neoforge.common.NeoForge;
import net.neoforged.neoforge.event.EventHooks;
import net.neoforged.neoforge.event.RegisterCommandsEvent;
import net.neoforged.neoforge.event.server.ServerStoppingEvent;
import net.neoforged.neoforge.event.tick.ServerTickEvent;

/** Cooperative site planning. The optional one-time journey is per player, not per team.
 * Use a short ticket and poll getChunkNow so no server tick ever joins a generation future. */
final class SiteRoutes {
    private SiteRoutes() {}
    private static final TicketType<ChunkPos> SURVEY = TicketType.create("frontier:survey", Comparator.comparingLong(ChunkPos::toLong), 310);
    private static final Map<MinecraftServer, LinkedHashMap<UUID, Trip>> QUEUES = new IdentityHashMap<>();
    private static final String COOLDOWN = "frontierSiteRequest";
    private static final int[][] PROBES = {{0,0},{4,0},{0,4},{-4,0},{0,-4}};
    private static final int WARMUP = 100, TIMEOUT = 300, MAX_LINE = 32;

    static void install() {
        NeoForge.EVENT_BUS.addListener(SiteRoutes::commands);
        NeoForge.EVENT_BUS.addListener(SiteRoutes::tick);
        NeoForge.EVENT_BUS.addListener(SiteRoutes::stop);
    }

    private static void commands(RegisterCommandsEvent event) {
        event.getDispatcher().register(Commands.literal("frontier")
            .then(Commands.literal("site")
                .executes(c -> request(c.getSource().getPlayerOrException(), false, false))
                .then(Commands.literal("travel").executes(c -> request(c.getSource().getPlayerOrException(), false, true)))
                .then(Commands.literal("personal")
                    .executes(c -> request(c.getSource().getPlayerOrException(), true, false))
                    .then(Commands.literal("travel").executes(c -> request(c.getSource().getPlayerOrException(), true, true))))
                .then(Commands.literal("cancel").executes(c -> cancel(c.getSource().getPlayerOrException())))));
    }

    private static int fail(ServerPlayer player, String key) {
        player.sendSystemMessage(Field.text("site." + key).copy().withStyle(ChatFormatting.GOLD));
        return 0;
    }

    private static int request(ServerPlayer p, boolean personal, boolean travel) {
        ServerLevel world = p.serverLevel();
        if (world.dimension() != Level.OVERWORLD || p.isSpectator()) return fail(p,"dimension");
        if (!SiteBook.available()) return fail(p,"waiting");
        long now = world.getGameTime();
        long remaining = p.getPersistentData().getLong(COOLDOWN) - now;
        if (remaining > 0 && remaining <= 10) return fail(p,"slow");
        p.getPersistentData().putLong(COOLDOWN, now + 10);
        SiteBook book = SiteBook.get(world);
        if (travel && book.travelled.contains(p.getUUID())) return fail(p,"spent");
        UUID owner = SiteBook.owner(p, personal);
        SiteGrid.Plot site = book.assign(world, owner);
        if (site == null) return fail(p,"no_land");
        if (!travel) {
            p.sendSystemMessage(Field.text("site.title", Field.text(owner.equals(p.getUUID()) ? "site.solo" : "site.group"),
                site.x(), site.z()).copy().withStyle(ChatFormatting.AQUA));
            p.sendSystemMessage(Field.text("site.extent", site.x() - SiteGrid.HALF, site.x() + SiteGrid.HALF - 1,
                site.z() - SiteGrid.HALF, site.z() + SiteGrid.HALF - 1));
            p.sendSystemMessage(Field.text("site.ore", local(world, site, Seam.IRON), local(world, site, Seam.COPPER),
                local(world, site, Seam.COAL)).copy().withStyle(ChatFormatting.GRAY));
            String command = personal ? "/frontier site personal travel" : "/frontier site travel";
            if (book.travelled.contains(p.getUUID())) p.sendSystemMessage(Field.text("site.spent"));
            else p.sendSystemMessage(Field.text("site.invite", command).copy().withStyle(s -> s.withColor(ChatFormatting.GOLD)
                .withClickEvent(new ClickEvent(ClickEvent.Action.SUGGEST_COMMAND, command))));
            return 1;
        }
        if (!ready(p)) return fail(p, "ground");
        var queue = QUEUES.computeIfAbsent(world.getServer(), ignored -> new LinkedHashMap<>());
        if (queue.containsKey(p.getUUID())) return fail(p, "queued");
        if (queue.size() >= MAX_LINE) return fail(p, "busy");
        queue.put(p.getUUID(), new Trip(p, owner, personal, site, now));
        p.sendSystemMessage(Field.text("site.depart", queue.size(), site.x(), site.z()));
        return 1;
    }

    private static String local(ServerLevel world, SiteGrid.Plot site, Seam ore) {
        var sites = SeamFeature.survey(world, site.x(), site.z(), ore, 1);
        if (sites.isEmpty()) return "—";
        var best = sites.getFirst().pos();
        return best.getX() + ", " + best.getZ();
    }

    private static boolean ready(ServerPlayer p) {
        return p.isAlive() && !p.isSpectator() && !p.isPassenger() && !p.isVehicle() && !p.isSleeping()
            && p.hurtTime == 0 && !p.isOnFire() && p.onGround() && !p.isFallFlying();
    }

    private static int cancel(ServerPlayer p) {
        var queue = QUEUES.get(p.serverLevel().getServer());
        Trip trip = queue == null ? null : queue.remove(p.getUUID());
        if (trip == null) return fail(p,"absent");
        trip.release(p.serverLevel().getServer().overworld());
        p.sendSystemMessage(Field.text("site.cancel"));
        return 1;
    }

    private static void stop(ServerStoppingEvent event) {
        var queue = QUEUES.remove(event.getServer());
        if (queue != null) queue.values().forEach(t -> t.release(event.getServer().overworld()));
    }

    private static void tick(ServerTickEvent.Post event) {
        var queue = QUEUES.get(event.getServer());
        if (queue == null || queue.isEmpty()) return;
        ServerLevel world = event.getServer().overworld();
        Iterator<Map.Entry<UUID, Trip>> iterator = queue.entrySet().iterator();
        boolean busy = false;
        while (iterator.hasNext()) {
            var entry = iterator.next();
            ServerPlayer p = event.getServer().getPlayerList().getPlayer(entry.getKey());
            Trip trip = entry.getValue();
            if (p == null || p.hasDisconnected() || p.getId() != trip.entityId || p.level() != world ||
                    !ready(p) || p.position().distanceToSqr(trip.start) > .64) {
                trip.release(world);
                if (p != null) fail(p,"cancel");
                iterator.remove();
                continue;
            }
            if (busy) continue;
            busy = true;
            if (trip.step(world, p)) {
                trip.release(world);
                iterator.remove();
            }
        }
    }

    static final class Trip {
        final int entityId;
        final UUID owner;
        final boolean personal;
        final SiteGrid.Plot site;
        final Vec3 start;
        final long created;
        int probe;
        int stride=1;
        long sent;
        ChunkPos ticket;
        int range;
        private static final int ARRIVAL_RANGE=2;

        Trip(ServerPlayer p, UUID owner, boolean personal, SiteGrid.Plot site, long created) {
            entityId = p.getId();
            this.owner = owner;
            this.personal = personal;
            this.site = site;
            this.created = created;
            start = p.position();
        }

        void release(ServerLevel world) {
            if (ticket != null) {
                world.getChunkSource().removeRegionTicket(SURVEY, ticket, range, ticket);
                ticket = null;
                range = 0;
            }
        }

        boolean step(ServerLevel world, ServerPlayer player) {
            long now = world.getGameTime();
            if (now - created < WARMUP) {
                if ((now - created) % 20 == 0) player.displayClientMessage(Field.text("site.countdown", (WARMUP - now + created) / 20), true);
                return false;
            }
            if (probe >= PROBES.length) { fail(player,"unsafe"); return true; }
            if (ticket == null) {
                ChunkPos candidate = new ChunkPos((site.x() >> 4) + stride*PROBES[probe][0],
                        (site.z() >> 4) + stride*PROBES[probe][1]);
                if (!world.getWorldBorder().isWithinBounds(candidate)) { probe++; return false; }
                ticket = candidate;
                world.getChunkSource().addRegionTicket(SURVEY, ticket, 0, ticket);
                sent = now;
                player.displayClientMessage(Field.text("site.check", probe + 1), true);
                return false;
            }
            LevelChunk chunk = world.getChunkSource().getChunkNow(ticket.x, ticket.z);
            // First probe a single column group. Only a viable site earns a
            // short entity-ticking ticket. Poll instead of joining chunk futures:
            // teleporting straight into a lone FULL chunk can make the first
            // collision / player tick wait for its neighbours on the main thread.
            if (chunk == null || range>0 && (!chunk.getFullStatus().isOrAfter(FullChunkStatus.ENTITY_TICKING)
                    || !world.areEntitiesLoaded(ticket.toLong()))) {
                if (now - sent >= TIMEOUT) { fail(player,"timeout"); return true; }
                return false;
            }
            if (!SiteBook.available() || !owner.equals(SiteBook.owner(player, personal))) {
                fail(player,"cancel");
                return true;
            }
            Arrival arrival = selectLanding(world, player, chunk);
            if (arrival == null) {
                // Tectonic can widen a river into a lake even where the
                // biome sampler reports land. Spend the remaining tickets
                // farther inland rather than checking four more ice sheets.
                if(stride==1 && mostlyWaterOrIce(chunk))stride=3;
                release(world);
                probe++;
                return false;
            }
            if (range==0) {
                world.getChunkSource().removeRegionTicket(SURVEY, ticket, 0, ticket);
                range=ARRIVAL_RANGE;
                world.getChunkSource().addRegionTicket(SURVEY, ticket, range, ticket);
                return false; // rescan for claims, monsters and occupants after the area wakes
            }
            SiteBook book = SiteBook.get(world);
            if (book.travelled.contains(player.getUUID())) { fail(player,"spent"); return true; }
            BlockPos destination=arrival.feet();
            Vec3 goal = Vec3.atBottomCenterOf(destination);
            var event = EventHooks.onEntityTeleportCommand(player, goal.x, goal.y, goal.z);
            // A modified target has not passed these safety checks. Respect vetoes.
            if (event.isCanceled() || goal.x != event.getTargetX() || goal.y != event.getTargetY() || goal.z != event.getTargetZ()) {
                fail(player,"cancel");
                return true;
            }
            if (!player.teleportTo(world, goal.x, goal.y, goal.z, Set.of(), arrival.facing().toYRot(), 0)) {
                fail(player,"cancel");
                return true;
            }
            // POST runs after the player's network tick. An immediate teleport
            // acknowledgement must compare the first movement against the new
            // location, including when both packets arrive before the next tick.
            player.connection.resetPosition();
            player.setDeltaMovement(Vec3.ZERO);
            player.fallDistance = 0;
            player.setOnGround(true);
            book.travelled.add(player.getUUID());
            book.setDirty();
            player.sendSystemMessage(Field.text("site.arrival", destination.getX(), destination.getY(), destination.getZ())
                .copy().withStyle(ChatFormatting.AQUA));
            return true;
        }
    }

    private static boolean mostlyWaterOrIce(LevelChunk chunk) {
        ChunkPos pos=chunk.getPos();
        int liquid=0;
        for(int i=2;i<16;i+=4) for(int j=2;j<16;j+=4) {
            int x=pos.getMinBlockX()+i,z=pos.getMinBlockZ()+j;
            int y=chunk.getHeight(Heightmap.Types.MOTION_BLOCKING_NO_LEAVES,x,z);
            BlockState top=chunk.getBlockState(new BlockPos(x,y,z));
            if(!top.getFluidState().isEmpty() || top.is(BlockTags.ICE)) ++liquid;
        }
        return liquid>=9;
    }

    /** Local surface cache. Even at the edge, only read the current ticket's full chunk. */
    private record Surface(int y, boolean natural, boolean walkable, boolean headroom, boolean sky) {
        static Surface read(LevelChunk chunk, int x, int z) {
            int y=chunk.getHeight(Heightmap.Types.MOTION_BLOCKING_NO_LEAVES,x,z)+1;
            if(y<=chunk.getMinBuildHeight()+1 || y+2>=chunk.getMaxBuildHeight())
                return new Surface(y,false,false,false,false);
            BlockPos feet=new BlockPos(x,y,z);
            boolean ground=naturalGround(chunk,feet.below());
            boolean open=ground && clear(chunk,feet) && clear(chunk,feet.above());
            return new Surface(y,ground,open,open && clear(chunk,feet.above(2)),
                open && chunk.getHeight(Heightmap.Types.MOTION_BLOCKING,x,z)<y);
        }
        boolean safeStep(Surface next) {
            return next.walkable && Math.abs(y-next.y)<=1
                && (y==next.y || (y<next.y ? headroom : next.headroom));
        }
    }

    record Arrival(BlockPos feet, Direction facing, int score) {}

    /** Evaluate 3x3 and 5x5 clearings instead of accepting the first open shaft
     * under a canopy. A safe, shaded site remains valid if no open clearing exists. */
    private static Arrival rank(ChunkPos chunk, Surface[] map, int x, int z, Direction front) {
        Surface centre=map[x+16*z];
        if(!centre.walkable) return null;
        int score=(centre.sky?70:0)+(centre.headroom?16:0);
        Direction facing=null;
        int best=0;
        for(Direction side:Direction.Plane.HORIZONTAL) {
            int dx=side.getStepX(),dz=side.getStepZ();
            Surface near=map[x+dx+16*(z+dz)];
            // The four immediate edges must remain solid and free of cliffs.
            if(!near.natural || Math.abs(near.y-centre.y)>1) return null;
            if(!centre.safeStep(near)) continue;
            score+=9;
            int path=side==front?3:0;
            Surface last=centre;
            for(int distance=1;distance<=5;distance++) {
                int xx=x+distance*dx,zz=z+distance*dz;
                if(xx<0 || xx>=16 || zz<0 || zz>=16) break;
                Surface step=map[xx+16*zz];
                if(!last.safeStep(step)) break;
                path+=10+(last.y==step.y?4:0)+(step.sky?6:0)+(step.headroom?2:0);
                last=step;
            }
            if(path>best) {best=path;facing=side;}
        }
        if(facing==null) return null;
        for(int dz=-2;dz<=2;dz++) for(int dx=-2;dx<=2;dx++) {
            int ring=Math.max(Math.abs(dx),Math.abs(dz));
            if(ring==0)continue;
            Surface other=map[x+dx+16*(z+dz)];
            if(!other.walkable || Math.abs(other.y-centre.y)>ring) continue;
            int value=4+(other.y==centre.y?3:0)+(other.headroom?2:0)+(other.sky?6:0);
            score+=ring==1?value*3:value;
        }
        // A central position breaks ties without outweighing even one extra clear tile.
        int radius=Math.abs(2*x-15)+Math.abs(2*z-15);
        return new Arrival(new BlockPos(chunk.getMinBlockX()+x,centre.y,chunk.getMinBlockZ()+z),
                facing,32*(score+best)-radius);
    }

    static BlockPos findLanding(ServerLevel level, ServerPlayer p, LevelChunk chunk) {
        var best=selectLanding(level,p,chunk);
        return best==null ? null : best.feet();
    }

    static Arrival selectLanding(ServerLevel level, ServerPlayer p, LevelChunk chunk) {
        ChunkPos pos=chunk.getPos();
        int x0=pos.getMinBlockX(),z0=pos.getMinBlockZ();
        if(!SiteBook.landingAllowed(p,new BlockPos(x0+8,level.getSeaLevel(),z0+8))) return null;
        Surface[] map=new Surface[256];
        for(int z=0;z<16;z++) for(int x=0;x<16;x++) map[x+z*16]=Surface.read(chunk,x0+x,z0+z);
        var candidates=new java.util.ArrayList<Arrival>(144);
        Direction front=p.getDirection();
        for(int z=2;z<=13;z++) for(int x=2;x<=13;x++) {
            Arrival result=rank(pos,map,x,z,front);
            if(result!=null) candidates.add(result);
        }
        if(candidates.isEmpty())return null;
        candidates.sort(Comparator.comparingInt(Arrival::score).reversed());

        // One entity index query for the whole area, even on crowded sites. Entity
        // lookups do not request terrain. A second player can use an adjacent cell
        // only when no safe space farther from their teammate is available.
        AABB area=new AABB(x0-6,level.getMinBuildHeight(),z0-6,x0+22,level.getMaxBuildHeight(),z0+22);
        var nearby=level.getEntitiesOfClass(LivingEntity.class,area,e->e!=p && e.isAlive() && !e.isSpectator());
        double half=Math.max(.30,p.getBbWidth()*.5);
        Arrival backup=null;
        outer: for(Arrival candidate:candidates) {
            BlockPos feet=candidate.feet();
            int x=feet.getX(), y=feet.getY(), z=feet.getZ();
            if (hazardNear(chunk, feet)) continue;
            AABB body=new AABB(x+.5-half,y,z+.5-half,x+.5+half,y+Math.max(1.8,p.getBbHeight()),z+.5+half);
            // Keep even the collision scan's padding inside the ticket, including for resized players.
            if(body.minX<=x0+1 || body.maxX>=x0+15 || body.minZ<=z0+1 || body.maxZ>=z0+15 ||
                !level.getWorldBorder().isWithinBounds(body)) continue;
            AABB danger=body.inflate(6), space=body.inflate(1.25);
            boolean crowded=false;
            for(LivingEntity mob:nearby) {
                AABB occupied=mob.getBoundingBox();
                if(occupied.intersects(body) || mob instanceof Monster && occupied.intersects(danger)) continue outer;
                if(mob instanceof ServerPlayer && occupied.intersects(space))crowded=true;
            }
            if(!ClaimAccess.canEdit(p,feet) || !level.noCollision(p,body)) continue;
            if(!crowded) return candidate;
            if(backup==null)backup=candidate;
        }
        return backup;
    }

    private static boolean clear(LevelChunk chunk, BlockPos pos) {
        BlockState state = chunk.getBlockState(pos);
        return state.isAir() || state.is(Blocks.SHORT_GRASS) || state.is(Blocks.TALL_GRASS)
            || state.is(Blocks.FERN) || state.is(Blocks.LARGE_FERN)
            || state.is(Blocks.SNOW) && state.getCollisionShape(chunk, pos).isEmpty();
    }

    // The ranking already restricts feet to x,z = 2..13. Inspect the diagonals
    // and the floor as well, entirely inside the already loaded chunk.
    private static boolean hazardNear(LevelChunk chunk, BlockPos feet) {
        BlockPos.MutableBlockPos q=new BlockPos.MutableBlockPos();
        for(int dy=-1;dy<=1;dy++) for(int dz=-1;dz<=1;dz++) for(int dx=-1;dx<=1;dx++) {
            BlockState s=chunk.getBlockState(q.setWithOffset(feet,dx,dy,dz));
            if(s.getFluidState().is(FluidTags.LAVA) || s.is(BlockTags.FIRE) || s.is(BlockTags.CAMPFIRES)
                || s.is(Blocks.MAGMA_BLOCK) || s.is(Blocks.POWDER_SNOW) || s.is(Blocks.CACTUS)
                || s.is(Blocks.WITHER_ROSE) || s.is(Blocks.SWEET_BERRY_BUSH)) return true;
        }
        return false;
    }

    private static boolean naturalGround(LevelChunk chunk, BlockPos pos) {
        BlockState s = chunk.getBlockState(pos);
        return (s.is(BlockTags.DIRT) || s.is(BlockTags.BASE_STONE_OVERWORLD) || s.is(BlockTags.SAND)
            || s.is(BlockTags.TERRACOTTA) || s.is(Blocks.SNOW_BLOCK) || s.is(Blocks.CLAY)
            || s.is(Blocks.GRAVEL) || s.is(Blocks.SANDSTONE) || s.is(Blocks.MOSS_BLOCK)
            || SeamFeature.volcanicRock(s))
            && s.getFluidState().isEmpty() && s.isFaceSturdy(chunk, pos, Direction.UP);
    }
}
