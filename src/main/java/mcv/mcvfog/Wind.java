package mcv.mcvfog;

import com.mojang.logging.LogUtils;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.particle.BaseAshSmokeParticle;
import net.minecraft.client.particle.CampfireSmokeParticle;
import net.minecraft.client.particle.CherryParticle;
import net.minecraft.client.particle.DripParticle;
import net.minecraft.client.particle.ExplodeParticle;
import net.minecraft.client.particle.FallingDustParticle;
import net.minecraft.client.particle.Particle;
import net.minecraft.client.particle.PlayerCloudParticle;
import net.minecraft.client.particle.SnowflakeParticle;
import net.minecraft.client.particle.WaterDropParticle;
import net.minecraft.client.resources.sounds.AbstractTickableSoundInstance;
import net.minecraft.client.resources.sounds.SoundInstance;
import net.minecraft.core.BlockPos;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.sounds.SoundEvent;
import net.minecraft.sounds.SoundSource;
import net.minecraft.util.Mth;
import net.minecraft.world.level.Level;
import net.minecraft.world.phys.Vec3;
import net.neoforged.fml.ModList;

import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.MethodType;

/**
 * The wind of weather2 (client): which particles it pushes, and the sound of it.
 * weather2 pushes every particle of the game from a wind speed of 0.1 on, also in clear weather (0.3). Speeds of the scenes: rain 0.15,
 * clear 0.3, breeze 0.7, thunder 0.8, hail and snowstorm 1.5.
 */
public final class Wind {
    /** Wind speed with the full sound, and how fast it gets quiet below that (1 = in step with the speed, more = faster). */
    private static final float FULL = 1.5F, CURVE = 2.5F;   // 1.6 was too loud in clear weather (0.3) and breeze (0.7): user 2026-12-18
    /** Most the loudness changes in a tick. */
    private static final float SWELL = 0.01F;
    /** Below this weather2 does not push, so there is no sound either. */
    private static final float CALM = 0.1F;
    /** Smoke of a signal fire lives at least so long: it marks places (flare, column of the bomb) and stays upright. */
    private static final int SIGNAL = 280;

    private static float speed, target;
    private static int ticks;
    private static Bed bed;

    // ---------------------------------------------------------------- particles

    /** On every particle (WindParticleMixin): may the wind push it? */
    public interface Blown {
        void mcvfog$blown(boolean now);
        boolean mcvfog$blown();
    }

    /**
     * A particle that came through the level (server, commands, blocks, entities). Those that code makes directly in the particle engine
     * never get here and are never pushed: muzzle, tracer and impact of the guns, dust ring and debris of the cinematics.
     * Not in the list on purpose: coloured dust (flare, ring of the strike, bomb), smoke grenades, clouds of Explosive Enhancement (column of the bomb).
     */
    public static void spawned(Particle p) {
        if (p instanceof BaseAshSmokeParticle // smoke, large and white smoke, ash, white ash, dust plume
                || p instanceof CampfireSmokeParticle && p.getLifetime() < SIGNAL
                || p instanceof SnowflakeParticle || p instanceof WaterDropParticle || p instanceof DripParticle || p instanceof CherryParticle
                || p instanceof PlayerCloudParticle || p instanceof ExplodeParticle || p instanceof FallingDustParticle
                || McvFogClient.hail(p)) ((Blown) p).mcvfog$blown(true);
    }

    /** Strength of the push of weather2: less in light wind, 0 for everything that stays where it is and under a roof. */
    public static float push(Object o, float strength) {
        if (!(o instanceof Particle p) || !((Blown) p).mcvfog$blown() && !weather(p)) return 0;
        Vec3 at = p.getPos();
        return McvFogClient.roofed(at.x, at.y, at.z) ? 0 : strength * Math.min(1, speed);
    }

    /** Rain, snow and leaves of the weather mods, they put them into the engine themselves. */
    private static boolean weather(Particle p) {
        String type = p.getClass().getName();
        return type.startsWith("pigcart.particlerain.") || type.startsWith("weather2.") || type.startsWith("extendedrenderer.");
    }

    // ---------------------------------------------------------------- sound

    static void tick() {
        Minecraft mc = Minecraft.getInstance();
        speed = mc.level == null ? 0 : read(mc.level);
        // the intro has its own wind
        target = speed < CALM || IntroClient.on() ? 0 : (float) Math.pow(Math.min(1, speed / FULL), CURVE) * Room.outside();   // gone inside a building
        // again after "stopsound" of the scenes, after a change of the sound device or a world
        if (ticks++ % 20 == 0 && target > 0 && (bed == null || !mc.getSoundManager().isActive(bed))) mc.getSoundManager().play(bed = new Bed());
    }

    static void reset() { speed = target = 0; }

    /** For /mcv weather test wind. */
    static String debug() {
        boolean on = bed != null && Minecraft.getInstance().getSoundManager().isActive(bed);
        return String.format("wind speed %.2f, bed target %.2f, bed volume %.2f, bed %s", speed, target, bed == null ? 0 : bed.getVolume(), on ? "playing" : "off");
    }

    /** One loop all the time, the loudness follows the wind. Weather sound: Room makes it quiet inside a building. */
    private static final class Bed extends AbstractTickableSoundInstance {
        Bed() {
            super(SoundEvent.createVariableRangeEvent(ResourceLocation.fromNamespaceAndPath("weather2", "streaming.wind_close")), SoundSource.WEATHER, SoundInstance.createUnseededRandom());
            looping = relative = true;
            attenuation = Attenuation.NONE;
            volume = 0;
        }

        @Override
        public boolean canStartSilent() { return true; }

        @Override
        public void tick() {
            volume += Mth.clamp(target - volume, -SWELL, SWELL);
            if (speed < CALM && volume <= 0) stop();   // silent indoors keeps the loop, so it swells again at the door
        }
    }

    // ---------------------------------------------------------------- weather2

    private static MethodHandle windSpeed;
    private static boolean tried;

    /** Wind of the whole map, gusts included. Not the one at the player: that one stops at 1 and grows with the height. */
    private static float read(ClientLevel level) {
        try {
            if (!tried) {
                tried = true;
                if (ModList.get().isLoaded("weather2")) windSpeed = MethodHandles.publicLookup().findStatic(Class.forName("weather2.util.WindReader"), "getWindSpeed",
                        MethodType.methodType(float.class, Level.class, BlockPos.class));
            }
            return windSpeed == null ? 0 : (float) windSpeed.invoke(level, (BlockPos) null);
        } catch (Throwable t) {
            windSpeed = null;
            LogUtils.getLogger().error("mcvfog: wind of weather2 not readable, no wind sound and no push", t);
            return 0;
        }
    }

    private Wind() {}
}
