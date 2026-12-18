package mcv.mcvfog;

import com.mojang.logging.LogUtils;
import it.unimi.dsi.fastutil.longs.Long2DoubleOpenHashMap;
import mcv.mcvfog.mixin.ParticleAccess;
import net.minecraft.client.Minecraft;
import net.minecraft.client.particle.BreakingItemParticle;
import net.minecraft.client.particle.DripParticle;
import net.minecraft.client.particle.Particle;
import net.minecraft.client.particle.SingleQuadParticle;
import net.minecraft.client.particle.SnowflakeParticle;
import net.minecraft.client.particle.SplashParticle;
import net.minecraft.client.particle.WaterDropParticle;
import net.minecraft.client.particle.WhiteAshParticle;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.particles.ParticleTypes;
import net.minecraft.sounds.SoundSource;
import net.minecraft.tags.BlockTags;
import net.minecraft.util.Mth;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.levelgen.Heightmap;
import net.minecraft.world.phys.Vec3;
import net.neoforged.api.distmarker.Dist;
import net.neoforged.bus.api.EventPriority;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.ModList;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.neoforge.client.event.ClientPlayerNetworkEvent;
import net.neoforged.neoforge.client.event.ClientTickEvent;
import net.neoforged.neoforge.client.event.RenderNameTagEvent;
import net.neoforged.neoforge.client.event.ViewportEvent;
import net.neoforged.neoforge.common.util.TriState;
import net.neoforged.neoforge.network.PacketDistributor;
import org.joml.Vector3f;
import org.slf4j.Logger;

import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.MethodType;
import java.util.ArrayList;
import java.util.List;
import java.util.Random;

/** Client side of mcvfog: FogTools bridge, camera shake, precipitation override state. Never loaded on a server. */
@EventBusSubscriber(modid = McvFog.MODID, value = Dist.CLIENT)
public final class McvFogClient {
    private static final Logger LOG = LogUtils.getLogger();

    // ---------------------------------------------------------------- fog
    //
    // FogTools' own network handler does: enqueueWork -> FogClientController.get().onServerPaste(paste), and
    // onServerPaste = PasteFormat.parse + FogEngine.setManual (marked "from server", so it resets on disconnect).
    // We call exactly that, through its public API, on our own mcvfog:fog channel. The old path (building FogTools'
    // payload class by reflection, sending on fogtools:* only if hasChannel() was true) could fail silently at
    // hasChannel(), and FogTools prints parse errors only to System.err. Cause of the old failure is not confirmed.
    // Here we parse first and log every failure to the game log.

    private static MethodHandle controllerGet, onServerPaste, onServerClear, parse;
    private static boolean fogToolsTried;

    private static boolean fogTools() {
        if (fogToolsTried) return controllerGet != null;
        fogToolsTried = true;
        if (!ModList.get().isLoaded("fogtools")) return false;
        try {
            var lookup = MethodHandles.publicLookup();
            Class<?> ctrl = Class.forName("org.cotii.fogtools.core.FogClientController");
            Class<?> profile = Class.forName("org.cotii.fogtools.core.FogProfile");
            Class<?> paste = Class.forName("org.cotii.fogtools.core.PasteFormat");
            parse = lookup.findStatic(paste, "parse", MethodType.methodType(profile, String.class));
            onServerPaste = lookup.findVirtual(ctrl, "onServerPaste", MethodType.methodType(void.class, String.class));
            onServerClear = lookup.findVirtual(ctrl, "onServerClear", MethodType.methodType(void.class));
            controllerGet = lookup.findStatic(ctrl, "get", MethodType.methodType(ctrl));
        } catch (ReflectiveOperationException e) {
            LOG.error("mcvfog: FogTools API not found, fog commands disabled", e);
        }
        return controllerGet != null;
    }

    static void fog(String paste) {
        if (!fogTools()) return;
        try {
            parse.invoke(paste); // throws IllegalArgumentException with a readable message on bad input
            Object ctrl = controllerGet.invoke();
            if (ctrl != null) onServerPaste.invoke(ctrl, paste);
            else LOG.warn("mcvfog: FogTools controller not initialised, fog ignored");
        } catch (IllegalArgumentException e) {
            LOG.warn("mcvfog: bad fog paste ({}): {}", e.getMessage(), paste);
        } catch (Throwable t) {
            LOG.error("mcvfog: applying fog failed", t);
        }
    }

    static void fogClear() {
        if (!fogTools()) return;
        try {
            Object ctrl = controllerGet.invoke();
            if (ctrl != null) onServerClear.invoke(ctrl);
        } catch (Throwable t) {
            LOG.error("mcvfog: clearing fog failed", t);
        }
    }

    // Distant Horizons (enableVanillaFog = false, its default here) pushes the terrain fog distance to 4e14 at the end
    // of setupFog, after FogTools set it, so FogTools fog was never visible. While FogTools fog is active (fades
    // included) allow vanilla fog and hide the LODs, which would stand unfogged behind it. These are API overrides:
    // the user's DH config file is not changed, clearValue() restores it.

    private static Object fogEngine;
    private static MethodHandle fogActive;
    private static boolean dhFogMode, dhBroken;

    private static void syncDistantHorizons() {
        if (dhBroken) return;
        try {
            if (fogActive == null) {
                if (!ModList.get().isLoaded("fogtools") || !ModList.get().isLoaded("distanthorizons")) {
                    dhBroken = true;
                    return;
                }
                Class<?> engine = Class.forName("org.cotii.fogtools.core.FogEngine");
                fogEngine = engine.getField("INSTANCE").get(null);
                fogActive = MethodHandles.publicLookup().findVirtual(engine, "isFogActive", MethodType.methodType(boolean.class));
            }
            boolean active = (boolean) fogActive.invoke(fogEngine);
            if (active == dhFogMode) return;
            Object configs = Class.forName("com.seibel.distanthorizons.api.DhApi$Delayed").getField("configs").get(null);
            if (configs == null) return; // DH not initialised yet, try again next tick
            String api = "com.seibel.distanthorizons.api.interfaces.config.";
            Object graphics = Class.forName(api + "IDhApiConfig").getMethod("graphics").invoke(configs);
            Class<?> graphicsType = Class.forName(api + "client.IDhApiGraphicsConfig");
            Object fog = graphicsType.getMethod("fog").invoke(graphics);
            Object vanillaFog = Class.forName(api + "client.IDhApiFogConfig").getMethod("enableVanillaFog").invoke(fog);
            Object rendering = graphicsType.getMethod("renderingEnabled").invoke(graphics);
            Class<?> value = Class.forName(api + "IDhApiConfigValue");
            var set = value.getMethod("setValue", Object.class, String.class);
            if (active) {
                set.invoke(vanillaFog, true, McvFog.MODID);
                set.invoke(rendering, false, McvFog.MODID);
            } else {
                value.getMethod("clearValue").invoke(vanillaFog);
                value.getMethod("clearValue").invoke(rendering);
            }
            dhFogMode = active;
            LOG.info("mcvfog: fog {}, Distant Horizons LODs {}", active ? "on" : "off", active ? "hidden" : "restored");
        } catch (Throwable t) {
            dhBroken = true;
            LOG.error("mcvfog: Distant Horizons bridge failed, fog may be invisible", t);
        }
    }

    // ---------------------------------------------------------------- perks, use key

    private static int gyro;
    private static boolean useDown;

    static void perks(int gyroLevel, int lungsLevel) {
        gyro = gyroLevel;
        Breath.lungs = lungsLevel;
    }

    /** Tells the server when the use key goes down or up: plant and defuse. */
    private static void syncUse(Minecraft mc) {
        boolean down = mc.player != null && mc.screen == null && mc.options.keyUse.isDown();
        if (down == useDown || mc.getConnection() == null) return;
        useDown = down;
        PacketDistributor.sendToServer(new McvFog.Use(down));
    }

    // ---------------------------------------------------------------- bullet tracers

    /** Normal guns: large light ash that hangs in the air. Silencer: few thin white swirls that are gone quickly.
     * Pellets of a shotgun: thin and dense, with the large ash all of them look like one trail (it is as wide as the spread). */
    static void tracer(Vector3f from, Vector3f to, boolean silent, boolean pellet) {
        if (MuzzleFlash.marker(from, to, silent)) return; // a tracer shorter than 0.1 blocks is a muzzle flash (MuzzleFlash)
        Minecraft mc = Minecraft.getInstance();
        if (mc.level == null) return;
        var eye = mc.gameRenderer.getMainCamera().getPosition();
        Vector3f d = new Vector3f(to).sub(from);
        float length = d.length(), step = silent ? 1.6F : pellet ? 0.35F : 0.7F;
        if (length < 0.1F) return;
        var rng = mc.level.random;
        for (float at = rng.nextFloat() * step; at < length; at += step) {
            double x = from.x + d.x * at / length, y = from.y + d.y * at / length, z = from.z + d.z * at / length;
            if (eye.distanceToSqr(x, y, z) > 96 * 96) continue;
            Particle p = mc.particleEngine.createParticle(silent ? ParticleTypes.DUST_PLUME : ParticleTypes.ASH, x, y, z, 0, 0, 0);
            if (p == null) continue;
            p.setParticleSpeed(0, 0, 0);
            if (silent) {
                p.setColor(1, 1, 1);
                p.scale(0.6F);
                p.setLifetime(8 + rng.nextInt(5));
            } else {
                float grey = 0.6F + rng.nextFloat() * 0.25F;
                p.setColor(grey, grey, grey);
                p.scale(pellet ? 0.9F : 2.6F);
                p.setLifetime(pellet ? 14 + rng.nextInt(8) : 24 + rng.nextInt(16));
            }
        }
    }

    // ---------------------------------------------------------------- precipitation

    /** 0 auto, 1 rain, 2 snow. Read by BiomeMixin, only on the render thread (never the integrated server). */
    public static volatile int precipMode;
    public static volatile Thread renderThread;

    static void precip(int mode) {
        renderThread = Thread.currentThread(); // enqueueWork runs on the client main (render) thread
        precipMode = mode;
    }

    // ---------------------------------------------------------------- inside a building (Indoor)

    private static boolean inside;
    /** A roof over the camera. Also true where Indoor says outside: arcades, halls with an open side, gateways. */
    private static boolean covered;
    /** 1 outside, 0 inside, fades in 5 ticks: strength of the weather shake. */
    private static float outdoor = 1;

    static void inside(boolean now) { inside = now; }

    /** Loudness of a sound (0..1, slider included). Music keeps its own. */
    public static float volume(float v, SoundSource source) {
        if (source == SoundSource.MUSIC || source == SoundSource.RECORDS) return v;
        return source == SoundSource.WEATHER ? v * (Thunder.now ? Room.thunder() : Room.volume()) : Math.min(1, v * 1.3F);
    }

    /**
     * No weather particle under a roof, wherever the player is: the tag "inside" is not asked, it says outside in a hall with an open side.
     * Those of the scenes move into the open behind a window or a doorway instead, if the camera is under a roof too.
     * Splashes belong on the ground and only go.
     */
    public static boolean dropParticle(Particle p) {
        if (!weatherParticle(p)) return false;
        String type = p.getClass().getName();
        if ((p instanceof DripParticle || p instanceof SplashParticle) && precipMode == 0) return false; // no rain: a leaking ceiling, a swimmer
        if (roofed(p) && !(type.startsWith("net.minecraft.") && !(p instanceof WaterDropParticle) && Room.behindWindow(p))) {
            p.remove(); // weather2 keeps lists of its living particles
            return true;
        }
        WEATHER.add(p);
        return false;
    }

    /** Rain, snow, hail: of the vanilla game, the scenes, Particle Rain and weather2. */
    public static boolean weatherParticle(Particle p) {
        if (p instanceof WaterDropParticle || p instanceof SnowflakeParticle || p instanceof WhiteAshParticle || p instanceof DripParticle || hail(p)) return true;
        String type = p.getClass().getName();
        return type.startsWith("weather2.") || type.startsWith("extendedrenderer.") || type.startsWith("pigcart.particlerain.");
    }

    /** Hailstones are crumbs of a snowball, like those of food. Only hail starts high above the camera. */
    static boolean hail(Particle p) {
        return p instanceof BreakingItemParticle && p.getPos().y > Minecraft.getInstance().gameRenderer.getMainCamera().getPosition().y + 2.5;
    }

    /** Living weather particles: the wind carries them in through doors and open sides. */
    private static final List<Particle> WEATHER = new ArrayList<>();
    private static net.minecraft.world.level.Level weatherLevel;
    /** Top of the roof of a column (x, z), asked for again every 10 s. */
    private static final Long2DoubleOpenHashMap ROOFS = new Long2DoubleOpenHashMap();

    private static void indoorParticles() {
        if (clientTicks % 200 == 0) ROOFS.clear();
        var level = Minecraft.getInstance().level;
        if (level != weatherLevel || WEATHER.size() > 20000) WEATHER.clear(); // the game drops particles without ending them
        weatherLevel = level;
        WEATHER.removeIf(p -> {
            if (p.isAlive() && roofed(p)) {
                p.remove();
                Vec3 at = p.getPos();
                p.setPos(at.x, -10000, at.z); // the game draws it once more, on its way in
                ((ParticleAccess) p).mcvfog$yo(-10000);
            }
            return !p.isAlive();
        });
    }

    /** Big ones (sheets of rain and snow) also with their edges, they would stick through the wall. */
    private static boolean roofed(Particle p) {
        Vec3 at = p.getPos();
        double r = covered && p instanceof SingleQuadParticle q ? Math.min(4, q.getQuadSize(1)) : 0;
        return roofed(at.x, at.y, at.z) || r > 0.5 && (roofed(at.x + r, at.y, at.z) || roofed(at.x - r, at.y, at.z) || roofed(at.x, at.y, at.z + r) || roofed(at.x, at.y, at.z - r));
    }

    static boolean roofed(double px, double y, double pz) {
        int x = Mth.floor(px), z = Mth.floor(pz);
        return y < ROOFS.computeIfAbsent(ChunkPos.asLong(x, z), k -> {
            var level = Minecraft.getInstance().level;
            if (level == null) return Double.NEGATIVE_INFINITY;
            var at = new BlockPos.MutableBlockPos(x, level.getHeight(Heightmap.Types.MOTION_BLOCKING, x, z) - 1, z);
            for (; at.getY() >= level.getMinBuildHeight(); at.move(Direction.DOWN)) { // as in Indoor, garlands, lamps and barriers are no roof. Leaves neither: snow blows under trees
                var s = level.getBlockState(at);
                if (s.isAir() || s.is(Blocks.BARRIER) || s.is(BlockTags.LEAVES)) continue;
                var shape = s.getCollisionShape(level, at);
                if (shape.isEmpty() || shape.max(Direction.Axis.X) - shape.min(Direction.Axis.X) <= 0.9
                        || shape.max(Direction.Axis.Z) - shape.min(Direction.Axis.Z) <= 0.9) continue;
                return at.getY() + shape.max(Direction.Axis.Y) - 0.01; // a drop that lies on the ground is not under it
            }
            return Double.NEGATIVE_INFINITY;
        });
    }

    // ---------------------------------------------------------------- camera shake
    //
    // Each timed shake: 3-tick ease-in (no snap on start), full strength for the first half, then ease-out to 0.
    // On top of that a continuous shake (ticks 0) that stays until changed. The strongest one wins, they do not add up.
    // Amplitude in degrees = I^1.26: I=1 -> 1 deg, 3 -> 4 deg, 5 -> 7.6 deg, 10 -> 18 deg. The wobble is a sum of
    // three sines per axis with random phases, evaluated at (ticks + partialTick), so it is smooth per frame.
    // Only yaw/pitch/roll of the camera change, never its position or the player's real rotation.

    private record ShakeInstance(float intensity, long start, int ticks, boolean weather) {}

    private static final List<ShakeInstance> SHAKES = new ArrayList<>();
    private static final float[] PHASES = new float[9];
    static {
        Random rng = new Random();
        for (int i = 0; i < PHASES.length; i++) PHASES[i] = rng.nextFloat() * 6.2832F;
    }
    private static long clientTicks;
    private static float steady, steadyTarget;

    /** Continuous weather shake, 0 in calm weather. Also makes aiming harder (Breath). */
    static float steadyShake() { return steady * outdoor; }

    static void shake(float intensity, int ticks, boolean weather) {
        if (ticks == 0) {
            steadyTarget = intensity;
            if (intensity == 0) {
                steady = 0;
                SHAKES.clear();
            }
            return;
        }
        SHAKES.add(new ShakeInstance(Math.min(intensity, 10F), clientTicks, Math.max(ticks, 1), weather));
    }

    @SubscribeEvent
    public static void onTick(ClientTickEvent.Post e) {
        syncDistantHorizons();
        syncUse(Minecraft.getInstance());
        if (Minecraft.getInstance().isPaused()) return;
        clientTicks++;
        Vec3 eye = Minecraft.getInstance().gameRenderer.getMainCamera().getPosition();
        covered = Minecraft.getInstance().level != null && roofed(eye.x, eye.y, eye.z);
        indoorParticles();
        float outdoorTarget = inside ? 0 : 1;
        if (outdoor != outdoorTarget) outdoor = inside ? Math.max(0, outdoor - 0.2F) : Math.min(1, outdoor + 0.2F);
        Room.tick(inside, covered);
        Wind.tick();
        steady += Math.clamp(steadyTarget - steady, -0.05F, 0.05F);
        SHAKES.removeIf(s -> clientTicks - s.start() >= s.ticks());
    }

    @SubscribeEvent
    public static void onCamera(ViewportEvent.ComputeCameraAngles e) {
        if (SHAKES.isEmpty() && steady == 0) return;
        double now = clientTicks + e.getPartialTick();
        float trauma = steadyShake();
        for (ShakeInstance s : SHAKES) {
            float age = (float) (now - s.start());
            float t = Math.min(1F, Math.max(0F, age / s.ticks()));
            float fade = Math.min(1F, 2 * (1 - t));
            trauma = Math.max(trauma, s.intensity() * (s.weather() ? outdoor : 1) * Math.min(1F, Math.max(0F, age / 3F)) * fade * fade);
        }
        trauma = Math.min(trauma * Breath.shake() * (1 - 0.1F * gyro), 10F);
        if (trauma <= 0.001F) return;
        float deg = (float) Math.pow(trauma, 1.26);
        double sec = now / 20.0;
        e.setYaw(e.getYaw() + deg * noise(sec, 0));
        e.setPitch(e.getPitch() + deg * 0.8F * noise(sec, 3));
        // Roll fades in with strength: barely there for a rumble, full at intensity 5+.
        e.setRoll(e.getRoll() + deg * 0.7F * Math.min(1F, trauma / 5F) * noise(sec, 6));
    }

    /** Smooth noise in about [-1, 1]: three sines at about 1.5, 2.8 and 5 Hz (rad/s below) with random phases. */
    private static float noise(double sec, int p) {
        return 0.55F * (float) Math.sin(sec * 9.4 + PHASES[p])
                + 0.30F * (float) Math.sin(sec * 17.9 + PHASES[p + 1])
                + 0.15F * (float) Math.sin(sec * 31.3 + PHASES[p + 2]);
    }

    // ---------------------------------------------------------------- names of the other team

    /** True for a player of another team while the local player is in a team (also as a dead spectator). */
    public static boolean isEnemy(Entity entity) {
        var self = Minecraft.getInstance().player;
        return self != null && entity instanceof Player && entity != self
                && self.getTeam() != null && entity.getTeam() != null && !self.isAlliedTo(entity);
    }

    @SubscribeEvent(priority = EventPriority.LOWEST)
    public static void onNameTag(RenderNameTagEvent e) {
        if (isEnemy(e.getEntity())) e.setCanRender(TriState.FALSE);
    }

    // ---------------------------------------------------------------- reset on leaving a world

    @SubscribeEvent
    public static void onLogout(ClientPlayerNetworkEvent.LoggingOut e) {
        SHAKES.clear();
        steady = steadyTarget = 0;
        precipMode = 0;
        inside = covered = false;
        Room.reset();
        Wind.reset();
        WEATHER.clear();
        ROOFS.clear();
        outdoor = 1;
        useDown = false;
        KillFeed.clear();
        perks(0, 0);
    }
}
