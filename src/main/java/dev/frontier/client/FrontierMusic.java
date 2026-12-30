package dev.frontier.client;

import dev.frontier.industry.Mill;
import dev.frontier.industry.MillUnit;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.resources.sounds.SimpleSoundInstance;
import net.minecraft.client.resources.sounds.SoundInstance;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.sounds.SoundEvent;
import net.minecraft.sounds.SoundSource;
import net.minecraft.util.Mth;
import net.minecraft.world.level.block.state.properties.BlockStateProperties;
import net.neoforged.api.distmarker.Dist;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.neoforge.client.event.ClientPlayerNetworkEvent;
import net.neoforged.neoforge.client.event.ClientTickEvent;
import net.neoforged.neoforge.client.event.sound.PlaySoundEvent;
import net.neoforged.neoforge.event.level.LevelEvent;

/** Replaces vanilla Minecraft BGM with Project Frontier's three original stereo ambient tracks.
 * Yields to the optional user-controlled player. Jukebox discs and effects are independent. */
@EventBusSubscriber(modid = "frontier", value = Dist.CLIENT)
public final class FrontierMusic {
    private static final SoundEvent VALLEY_DAWN = SoundEvent.createVariableRangeEvent(ResourceLocation.fromNamespaceAndPath("frontier", "music.valley_dawn"));
    private static final SoundEvent IRON_WORKS = SoundEvent.createVariableRangeEvent(ResourceLocation.fromNamespaceAndPath("frontier", "music.iron_works"));
    private static final SoundEvent ORBITAL_DUSK = SoundEvent.createVariableRangeEvent(ResourceLocation.fromNamespaceAndPath("frontier", "music.orbital_dusk"));

    private static final boolean HAS_DANGO = net.neoforged.fml.ModList.get().isLoaded("dangomusicce");
    // Link the optional client-only API lazily. No account, track or network request here.
    private static final class PlayerStatus {
        static boolean busy() {
            return switch (dangomusicce.music.MusicPlayer.INSTANCE.getState()) {
                case PLAYING, LOADING, PAUSED -> true;
                default -> false;
            };
        }
    }
    private static ClientLevel world;
    private static SoundInstance current;
    private static int cooldownTicks = 40; // ~2 s soft start on title screen
    private static int lastTrack = -1;

    private FrontierMusic() {}

    @SubscribeEvent public static void onPlaySound(PlaySoundEvent event) {
        SoundInstance sound = event.getSound();
        if (sound != null && sound.getSource() == SoundSource.MUSIC
                && "minecraft".equals(sound.getLocation().getNamespace())) {
            event.setSound(null);
        }
    }

    @SubscribeEvent public static void tick(ClientTickEvent.Post event) {
        Minecraft mc = Minecraft.getInstance();
        if (world != mc.level) {
            boolean enteringFromMenu = (world == null && mc.level != null);
            world = mc.level;
            if (!enteringFromMenu) {
                stop();
                cooldownTicks = (mc.level == null) ? 40 : 80;
            } else if (current == null || !mc.getSoundManager().isActive(current)) {
                current = null;
                cooldownTicks = 80;
            }
        }
        if (HAS_DANGO && PlayerStatus.busy()) {
            stop();
            cooldownTicks = 100;
            return;
        }
        if (mc.options.getSoundSourceVolume(SoundSource.MUSIC) <= 0f
                || mc.options.getSoundSourceVolume(SoundSource.MASTER) <= 0f) {
            stop();
            return;
        }
        // Defensively clear any vanilla MusicManager track queued before the first tick.
        mc.getMusicManager().stopPlaying();

        if (mc.level != null && mc.isPaused()) return;
        var sounds = mc.getSoundManager();
        if (current != null) {
            if (!sounds.isActive(current)) {
                current = null;
                cooldownTicks = (mc.level != null)
                        ? 500 + mc.level.random.nextInt(400) // 25-45 s rest between tracks in-world
                        : 200;
            }
            return;
        }
        if (cooldownTicks > 0) {
            cooldownTicks--;
            return;
        }
        int pick = (mc.level == null || mc.player == null) ? 0 : chooseTrack(mc);
        if (pick == lastTrack) {
            pick = (pick + 1) % 3;
        }
        SoundEvent track = switch (pick) {
            case 1 -> IRON_WORKS;
            case 2 -> ORBITAL_DUSK;
            default -> VALLEY_DAWN;
        };
        lastTrack = pick;
        current = SimpleSoundInstance.forMusic(track);
        sounds.play(current);
    }

    private static int chooseTrack(Minecraft mc) {
        long tod = Math.floorMod(mc.level.getDayTime(), 24000L);
        if (tod >= 11500L && tod <= 22500L || mc.player.getY() >= 110) return 2;
        int px = Mth.floor(mc.player.getX()) >> 4;
        int pz = Mth.floor(mc.player.getZ()) >> 4;
        int active = 0;
        for (int cx = px - 2; cx <= px + 2; cx++) {
            for (int cz = pz - 2; cz <= pz + 2; cz++) {
                var chunk = mc.level.getChunkSource().getChunkNow(cx, cz);
                if (chunk == null) continue;
                for (var be : chunk.getBlockEntities().values()) {
                    if (be instanceof MillUnit && Mill.formed(be.getBlockState())
                            && be.getBlockState().getValue(BlockStateProperties.LIT)) {
                        if (++active >= 2) return 1;
                    }
                }
            }
        }
        return 0;
    }

    private static void stop() {
        if (current != null) {
            Minecraft.getInstance().getSoundManager().stop(current);
            current = null;
        }
    }

    @SubscribeEvent public static void leave(ClientPlayerNetworkEvent.LoggingOut event) {
        stop();
        world = null;
        cooldownTicks = 60;
    }

    @SubscribeEvent public static void unloadLevel(LevelEvent.Unload event) {
        if (event.getLevel() instanceof ClientLevel level && level == world) {
            Minecraft.getInstance().execute(() -> {
                if (level == world) {
                    stop();
                    world = null;
                    cooldownTicks = 60;
                }
            });
        }
    }
}
