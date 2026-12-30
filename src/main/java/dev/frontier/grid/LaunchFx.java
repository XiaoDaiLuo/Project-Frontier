package dev.frontier.grid;

import net.minecraft.core.particles.ParticleTypes;
import net.minecraft.util.Mth;
import net.minecraft.world.level.Level;

/** Local visual effects only. Clients derive every particle from the ignition time;
 * the server never spawns a projectile, burns a block, or sends a particle stream. */
final class LaunchFx {
    private LaunchFx() {}

    // The vehicle clears the gantry under constant positive acceleration.
    // Heights in blocks. Velocity is continuous through the release instant.
    static float height(float tick) {
        float u = Mth.clamp(tick / LaunchPad.ASCENT, 0, 1);
        return 104f * u * u;
    }

    static void tick(LaunchPad pad) {
        Level world = pad.getLevel();
        if (world == null || !world.isClientSide || pad.phase == LaunchPad.IDLE) return;
        var pos = pad.getBlockPos();
        long elapsed = world.getGameTime() - pad.start;
        double x = pos.getX() + .5, y = pos.getY() + 1.12, z = pos.getZ() + .5;
        if (elapsed < 0 || world.getNearestPlayer(x, y, z, 96, false) == null) return;
        var rng = world.getRandom();
        if (pad.phase == LaunchPad.COUNTDOWN) {
            if (elapsed < 60 || elapsed >= LaunchPad.WAIT) return;
            for (int k = 0; k < (elapsed < 150 ? 1 : 3); k++) {
                double a = rng.nextDouble() * Math.PI * 2;
                double dx = Math.cos(a), dz = Math.sin(a);
                world.addParticle(ParticleTypes.CLOUD, x + dx * .68, y, z + dz * .68, .07*dx, .01, .07*dz);
                if (elapsed % 10 == 0) world.addParticle(ParticleTypes.ELECTRIC_SPARK,
                    x + 1.13*dx, y + 1.1, z + 1.13*dz, dx*.04, .03, dz*.04);
            }
        } else if (elapsed <= LaunchPad.ASCENT) {
            double h = height(elapsed);
            if (elapsed < 42) {
                for (int k = 0; k < 6; k++) {
                    double a = rng.nextDouble() * Math.PI * 2;
                    double dx = Math.cos(a), dz = Math.sin(a);
                    world.addParticle(ParticleTypes.CLOUD, x + dx * .86, y, z + dz * .86, .18 * dx, .035, .18 * dz);
                }
            }
            for (int k = 0; k < 3; k++) {
                double dx = rng.nextDouble() - .5, dz = rng.nextDouble() - .5;
                world.addParticle(ParticleTypes.END_ROD, x + dx, y + h, z + dz, .07*dx, -.24, .07*dz);
            }
            if (elapsed < 80) world.addParticle(ParticleTypes.CAMPFIRE_COSY_SMOKE, x, y + h, z, 0, -.035, 0);
            if (elapsed == 30 || elapsed == 57 || elapsed == 95) {
                for (int j = 0; j < 24; j++) {
                    double a = j * Math.PI / 12;
                    world.addParticle(ParticleTypes.FIREWORK, x, y + 6, z,
                        .47 * Math.cos(a), .18 + rng.nextDouble() * .22, .47 * Math.sin(a));
                }
            }
        }
    }
}
