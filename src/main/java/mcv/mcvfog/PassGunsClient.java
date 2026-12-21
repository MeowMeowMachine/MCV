package mcv.mcvfog;

import com.mojang.logging.LogUtils;
import net.minecraft.client.Minecraft;
import net.minecraft.client.resources.sounds.SimpleSoundInstance;
import net.minecraft.client.resources.sounds.SoundInstance;
import net.minecraft.sounds.SoundSource;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.phys.Vec3;
import org.slf4j.Logger;

/**
 * TaCZ's own gun effects on the film actors (map 2 films, docs/plan_map2/tacz_film_notes.md): the gun pack's third-person sounds, TaCZ's
 * third-person muzzle flash and the GunFireEvent of a shot. The volume follows the distance to the camera, not to the hidden body (as
 * KillcamClient.Guns). TaCZ is compileOnly: every call of it sits in Taz, and a failure falls back to pass_gunfire once and logs once.
 */
public final class PassGunsClient {
    private static final Logger LOG = LogUtils.getLogger();
    private static boolean broken;                          // TaCZ missing or changed: the fallback from now on

    static void gun(PassFilm.Gun g) {
        var level = Minecraft.getInstance().level;
        Entity e = level == null ? null : level.getEntity(g.entity());
        if (!(e instanceof LivingEntity by)) return;
        double far = camera().distanceTo(by.getEyePosition()) / Math.max(1, g.range());
        float volume = (float) Math.max(0, 1 - far);
        volume *= volume;
        if (!broken) {
            try {
                if (Taz.fire(by, by.getMainHandItem(), g.sound(), volume, g.flash())) return;
            } catch (Throwable t) {
                broken = true;
                LOG.warn("mcvfog: TaCZ gun effects of the film fell back to pass_gunfire", t);
            }
        }
        if (g.sound().startsWith("shoot") && volume > 0.01F) fallback(volume);
    }

    /** Draws an actor's gun with TaCZ's third-person muzzle bookkeeping on (ActorsClient.Held): its flash shows at the real muzzle. */
    public static void held(LivingEntity a, Runnable draw) {
        boolean on = !broken && Taz.current(a);
        try {
            draw.run();
        } finally {
            if (on) Taz.current(null);
        }
    }

    private static Vec3 camera() { return Minecraft.getInstance().gameRenderer.getMainCamera().getPosition(); }

    private static void fallback(float volume) {
        var loc = McvFog.id("pass_gunfire");
        if (Minecraft.getInstance().getSoundManager().getSoundEvent(loc) == null) return;
        Minecraft.getInstance().getSoundManager().play(new SimpleSoundInstance(loc, SoundSource.MASTER, volume, 1, SoundInstance.createUnseededRandom(), false, 0,
                SoundInstance.Attenuation.NONE, 0, 0, 0, true));
    }

    /** Own class: only loaded when TaCZ is installed. */
    private static final class Taz {
        /** False: no TaCZ gun in the hand (the caller plays the fallback). */
        static boolean fire(LivingEntity by, ItemStack gun, String sound, float volume, boolean flash) {
            var type = com.tacz.guns.api.item.IGun.getIGunOrNull(gun);
            if (type == null) return false;
            if (flash) {
                net.neoforged.neoforge.common.NeoForge.EVENT_BUS.post(new com.tacz.guns.api.event.common.GunFireEvent(by, gun, net.neoforged.fml.LogicalSide.CLIENT));
                com.tacz.guns.client.particle.ThirdPersonMuzzleParticleManager.onShoot(by, gun);
            }
            if (sound.isEmpty() || volume <= 0.01F) return true;
            float pitch = 0.94F + by.getRandom().nextFloat() * 0.12F;
            com.tacz.guns.client.sound.SoundPlayManager.playMessageSound(new com.tacz.guns.network.message.ServerMessageSound(by.getId(), type.getGunId(gun),
                    type.getGunDisplayId(gun), sound, volume, pitch, 1_000_000));
            return true;
        }

        /** True when set. */
        static boolean current(LivingEntity a) {
            try {
                com.tacz.guns.client.particle.ThirdPersonMuzzleParticleManager.currentEntity = a;
                return true;
            } catch (Throwable t) {
                broken = true;
                return false;
            }
        }
    }

    private PassGunsClient() {}
}
