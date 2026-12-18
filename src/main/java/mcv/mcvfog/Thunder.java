package mcv.mcvfog;

import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.resources.sounds.SimpleSoundInstance;
import net.minecraft.client.resources.sounds.SoundInstance;
import net.minecraft.client.sounds.SoundManager;
import net.minecraft.client.sounds.WeighedSoundEvents;
import net.minecraft.client.resources.sounds.Sound;
import net.minecraft.util.Mth;
import net.minecraft.network.chat.Component;
import net.minecraft.sounds.SoundEvent;
import net.minecraft.sounds.SoundEvents;
import net.minecraft.sounds.SoundSource;
import net.minecraft.util.RandomSource;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.phys.Vec3;
import net.neoforged.api.distmarker.Dist;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.neoforge.client.event.ClientTickEvent;

import java.util.ArrayList;
import java.util.List;

/**
 * Thunder of every lightning bolt (vanilla and weather2), client side. The bolts play their thunder and impact at the flash, at the
 * same loudness at any distance (ThunderMixin stops that). Here the light comes first, thunder and camera shake follow together once
 * the sound has crossed the distance, measured from this player. Every bolt gets its own thunder; an older one keeps rolling.
 * The return strokes of a bolt (it flashes 1 to 3 times) belong to its first thunder.
 */
@EventBusSubscriber(modid = McvFog.MODID, value = Dist.CLIENT)
public final class Thunder {
    /** Blocks per second of the sound: 100 blocks take 0.8 s. Never later than CAP ticks. */
    static final float SPEED = 120;
    static final int CAP = 80;
    /** Shake up to SHAKE_REACH blocks, strongest at the bolt; beyond only the rumble. Impact crack up to IMPACT_REACH blocks. */
    static final float SHAKE = 3.5F, SHAKE_REACH = 96, IMPACT_REACH = 48;
    /** Loudness: 1 up to NEAR blocks, falls to QUIETEST at FAR blocks (the far bolts of the scenes land at 70 to 140). */
    static final float NEAR = 10, QUIETEST = 0.35F, FAR = 140;
    /** Light first: the thunder never comes sooner than this many ticks after the flash. */
    static final int SOONEST = 4;
    /**
     * Recordings of the Realistic Rain pack that are nearly silent (peak -14 to -30 dB, measured): picked again. Without the pack the
     * game has thunder1 to 3, all loud.
     */
    private static final java.util.Set<String> FAINT = java.util.Set.of("4", "5", "6", "7", "8", "9", "14", "16", "20", "21", "23");
    /** Name of the bolt of /mcv weather test thunder: this client writes the ticks into the chat. */
    public static final String TEST = "mcv thunder test";

    private record Clap(long at, Vec3 pos, double dist, float pitch, long flash, boolean test) {}

    private static final List<Clap> PENDING = new ArrayList<>();
    private static ClientLevel level;
    private static long ticks;
    /** True while a thunder of ours starts (McvFogClient.volume): no damping like the rain. Later ThunderVolumeMixin. */
    static boolean now;

    /** From ThunderMixin, at the flash, instead of the two sounds of the bolt. */
    public static void strike(Entity bolt, float pitch) {
        Minecraft mc = Minecraft.getInstance();
        if (mc.level == null) return;
        if (level != mc.level) { PENDING.clear(); level = mc.level; }
        Vec3 pos = bolt.position();
        double dist = mc.gameRenderer.getMainCamera().getPosition().distanceTo(pos);
        int delay = Math.max(SOONEST, Math.min(CAP, Math.round((float) dist / SPEED * 20)));
        boolean test = bolt.hasCustomName() && TEST.equals(bolt.getCustomName().getString());
        PENDING.add(new Clap(ticks + delay, pos, dist, pitch, ticks, test));
        if (test) say(String.format("Flash at tick %d, %.0f blocks away: thunder and shake in %d ticks", ticks, dist, delay));
    }

    @SubscribeEvent
    public static void onTick(ClientTickEvent.Post e) {
        ticks++;
        if (PENDING.isEmpty()) return;
        Minecraft mc = Minecraft.getInstance();
        if (mc.level != level) { PENDING.clear(); return; }
        PENDING.removeIf(c -> {
            if (c.at() > ticks) return false;
            clap(mc, c);
            return true;
        });
    }

    private static void clap(Minecraft mc, Clap c) {
        float loud = (float) Mth.clamp(1 - (1 - QUIETEST) * (c.dist() - NEAR) / (FAR - NEAR), QUIETEST, 1);
        RandomSource random = RandomSource.create();
        Loud thunder = new Loud(loud, c, random);
        play(mc, thunder);
        if (c.dist() < IMPACT_REACH) play(mc, new SimpleSoundInstance(SoundEvents.LIGHTNING_BOLT_IMPACT.getLocation(), SoundSource.WEATHER, 2,
                0.5F + random.nextFloat() * 0.2F, random, false, 0, SoundInstance.Attenuation.LINEAR, c.pos().x, c.pos().y, c.pos().z, false));
        float shake = c.dist() < SHAKE_REACH ? SHAKE * (float) Math.pow(1 - c.dist() / SHAKE_REACH, 1.5) : 0;
        if (shake > 0.05F) McvFogClient.shake(shake, 50, true);
        if (c.test()) say(String.format("Thunder at tick %d (%s, loudness %.2f), shake at tick %d (strength %.2f), %d ticks after the flash",
                ticks, thunder.getSound().getLocation().getPath(), loud, ticks, shake, ticks - c.flash()));
    }

    /** The thunder: no fall-off by distance (that is the loudness), but still from the side of the bolt. Never one of the FAINT recordings. */
    static final class Loud extends SimpleSoundInstance {
        Loud(float volume, Clap c, RandomSource random) {
            super(SoundEvents.LIGHTNING_BOLT_THUNDER.getLocation(), SoundSource.WEATHER, volume, c.pitch(), random, false, 0,
                    SoundInstance.Attenuation.NONE, c.pos().x, c.pos().y, c.pos().z, false);
        }

        @Override
        public WeighedSoundEvents resolve(SoundManager manager) {
            WeighedSoundEvents events = super.resolve(manager);
            for (int i = 0; i < 12 && events != null && faint(sound); i++) sound = events.getSound(random);
            return events;
        }

        private static boolean faint(Sound s) {
            String path = s.getLocation().getPath();
            return path.startsWith("ambient/weather/thunder") && FAINT.contains(path.substring("ambient/weather/thunder".length()));
        }
    }

    /** ThunderVolumeMixin: the game works the loudness of a playing sound out again (Room does it all the time). The thunder keeps its own. */
    public static float volume(SoundInstance sound, float v) { return sound instanceof Loud ? v / Room.volume() * Room.thunder() : v; }

    /** From ThunderMixin: false for thunder and impact of a bolt, its thunder comes later. */
    public static boolean later(Entity bolt, SoundEvent sound, float pitch) {
        if (sound == SoundEvents.LIGHTNING_BOLT_THUNDER) strike(bolt, pitch);
        return sound != SoundEvents.LIGHTNING_BOLT_THUNDER && sound != SoundEvents.LIGHTNING_BOLT_IMPACT;
    }

    private static void play(Minecraft mc, SoundInstance sound) {
        now = true;
        try { mc.getSoundManager().play(sound); } finally { now = false; }
    }

    private static void say(String text) {
        Minecraft mc = Minecraft.getInstance();
        if (mc.player != null) mc.player.displayClientMessage(Component.literal(text), false);
    }

    private Thunder() {}
}
