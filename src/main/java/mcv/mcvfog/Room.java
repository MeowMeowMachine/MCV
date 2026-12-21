package mcv.mcvfog;

import it.unimi.dsi.fastutil.longs.LongArrayList;
import it.unimi.dsi.fastutil.longs.LongOpenHashSet;
import mcv.mcvfog.mixin.ParticleAccess;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.particle.Particle;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.sounds.SoundSource;
import net.minecraft.util.Mth;
import net.minecraft.world.level.block.SoundType;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.BlockStateProperties;
import net.minecraft.world.level.material.FogType;
import net.minecraft.world.phys.Vec3;
import net.neoforged.api.distmarker.Dist;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.neoforge.client.event.ViewportEvent;
import org.lwjgl.opengl.GL20;

import java.util.Arrays;
import java.util.function.IntSupplier;

/**
 * The weather outside, seen and heard from inside a building (client). Fog and sound only while Indoor says "inside", the views under every roof.
 * A few rays per tick go out from the camera until a wall or open sky. From them:
 * - the box of the room: the fog shaders count only the part of the way to a block that is outside of it, so the room is clear
 *   and the street has the fog of the scene (Sodium terrain and all vanilla shaders, same code: {@link #shader});
 * - the views: rays that reached open sky through a window, a door or a hole. Flakes and drops that would appear under the roof
 *   are moved there.
 * The loudness of the weather comes from the shortest way through the air to open sky.
 */
@EventBusSubscriber(modid = McvFog.MODID, value = Dist.CLIENT)
public final class Room {
    /** Fog: blocks behind the wall or the edge of the roof where it starts, and ticks until the room is clear after walking in. */
    private static final double CLEAR = 0.5;
    private static final int FADE = 20;
    /** Longest ray. In a hall longer than this the far end gets fog. */
    private static final int RANGE = 32;
    private static final int RAYS = 24, KEEP = RAYS * 8;

    /** Particles: 1 = as many per piece of visible sky as outdoors, and how far behind the window they appear at most. */
    private static final float DENSITY = 2;
    private static final int BEHIND = 14;

    /** Sound, in steps through the air to open sky: full loudness up to NEAR, quietest from REACH on. A window counts as GLASS more steps. */
    private static final int NEAR = 3, REACH = 16, GLASS = 10;
    /** Loudness of the weather, quietest room and outdoors, and the most it changes in a tick. */
    private static final float QUIET = 0.12F, LOUD = 0.4F, SWELL = 0.04F;

    private static final Vec3[] ENDS = new Vec3[KEEP], DIRS = new Vec3[KEEP];
    private static final boolean[] VIEW = new boolean[KEEP];
    private static int rays, views;
    private static Vec3 lastEye = Vec3.ZERO;

    private static double[] box = new double[6], lastBox = new double[6]; // min x y z, max x y z
    private static float weight, lastWeight; // 0 = no room, the fog starts at the camera
    private static int ticks;
    private static float heard = 1, heardTarget = 1;

    // ---------------------------------------------------------------- each tick

    static void tick(boolean inside, boolean covered) {
        Minecraft mc = Minecraft.getInstance();
        if (mc.level == null) return;
        ticks++;
        lastWeight = weight;
        System.arraycopy(box, 0, lastBox, 0, 6);
        weight = Mth.clamp(weight + (inside ? 1F : -1F) / FADE, 0, 1);
        Vec3 eye = mc.gameRenderer.getMainCamera().getPosition();
        if (inside || covered) look(mc.level, eye);
        else rays = views = 0;
        // Measured always, not only while the tag says inside: the server sets that tag only during a weather scene, and the
        // wind of weather2 blows without one too (lobby, clear weather). Under open sky way() stops at the first block.
        if (ticks % 5 == 0) heardTarget = loudness(way(mc.level, BlockPos.containing(eye)));
        if (heard != heardTarget) {
            heard += Mth.clamp(heardTarget - heard, -SWELL, SWELL);
            mc.getSoundManager().updateSourceVolume(SoundSource.WEATHER, 1); // running sounds too, the 1 is not used
        }
    }

    static void reset() {
        rays = views = 0;
        weight = lastWeight = 0;
        heard = heardTarget = 1;
    }

    private static void look(ClientLevel level, Vec3 eye) {
        boolean first = rays == 0 || eye.distanceToSqr(lastEye) > 8 * 8; // walked in, or the camera jumped to another building
        if (first) rays = views = 0;
        lastEye = eye;
        var at = new BlockPos.MutableBlockPos();
        for (int i = first ? KEEP : RAYS; i > 0; i--, rays++) {
            // golden spiral of KEEP rays over the whole sphere, 31: the rays of one tick are spread over it too
            int k = rays % KEEP * 31 % KEEP;
            double y = 1 - 2 * (k + 0.5) / KEEP, r = Math.sqrt(1 - y * y), a = k * 2.399963;
            Vec3 ray = new Vec3(r * Math.cos(a), y, r * Math.sin(a)), end = eye;
            boolean view = false;
            for (double d = 0; d < RANGE; d += 0.5) {
                end = eye.add(ray.scale(d));
                if (view = !McvFogClient.roofed(end.x, end.y, end.z)) break;
                if (cost(level, at.set(end.x, end.y, end.z)) == 0) break;
            }
            int n = rays % KEEP;
            if (rays >= KEEP && VIEW[n]) views--;
            if (view) views++;
            VIEW[n] = view;
            ENDS[n] = end;
            DIRS[n] = ray;
        }
        double[] now = {eye.x, eye.y, eye.z, eye.x, eye.y, eye.z};
        for (int n = Math.min(rays, KEEP) - 1; n >= 0; n--) {
            Vec3 e = ENDS[n];
            now[0] = Math.min(now[0], e.x - CLEAR);
            now[1] = Math.min(now[1], e.y - CLEAR);
            now[2] = Math.min(now[2], e.z - CLEAR);
            now[3] = Math.max(now[3], e.x + CLEAR);
            now[4] = Math.max(now[4], e.y + CLEAR);
            now[5] = Math.max(now[5], e.z + CLEAR);
        }
        for (int i = 0; i < 6; i++) box[i] = first ? now[i] : box[i] + (now[i] - box[i]) * 0.2;
        if (first) System.arraycopy(box, 0, lastBox, 0, 6);
    }

    // ---------------------------------------------------------------- fog

    /** Corners of the box seen from the camera, uniforms of the shaders. All 0 = normal fog. */
    private static final float[] LO = new float[3], HI = new float[3];
    private static int version;

    @SubscribeEvent
    public static void onFog(ViewportEvent.RenderFog e) {
        float part = (float) e.getPartialTick(), w = e.getType() == FogType.NONE ? Mth.lerp(part, lastWeight, weight) : 0; // water keeps its fog
        Vec3 eye = e.getCamera().getPosition();
        double[] at = {eye.x, eye.y, eye.z};
        for (int i = 0; i < 3; i++) {
            float lo = w == 0 ? 0 : (float) Math.min(0, Mth.lerp(part, lastBox[i], box[i]) - at[i]) * w;
            float hi = w == 0 ? 0 : (float) Math.max(0, Mth.lerp(part, lastBox[i + 3], box[i + 3]) - at[i]) * w;
            if (lo != LO[i] || hi != HI[i]) version++;
            LO[i] = lo;
            HI[i] = hi;
        }
    }

    /** Sodium leaves out the chunks behind the end of the fog: so much further away is it now at most. Rounded, each change costs a new search. */
    public static float deeper() {
        double sum = 0;
        for (int i = 0; i < 3; i++) {
            double m = Math.max(-LO[i], HI[i]);
            sum += m * m;
        }
        return sum == 0 ? 0 : Mth.ceil(Math.sqrt(sum) / 8) * 8;
    }

    /** Puts the room into a fog shader: the function that measures the distance (name, parameters) now leaves out the way through the room. */
    public static String shader(String source, String function, String parameters, String arguments) {
        if (source == null || !source.contains("float " + function + "(")) return source;
        return source.replace("float " + function + "(", "float mcvfog_full_distance(") + """

                uniform vec3 mcvfog_lo;
                uniform vec3 mcvfog_hi;

                float %s(%s) {
                    vec3 wall = mix(-mcvfog_lo, mcvfog_hi, step(vec3(0.0), pos));
                    vec3 part = wall / max(abs(pos), vec3(0.0001));
                    float room = min(min(part.x, part.y), min(part.z, 1.0));
                    return mcvfog_full_distance(%s) * (1.0 - room);
                }
                """.formatted(function, parameters, arguments);
    }

    /** The two uniforms in one shader program. */
    public static final class Uniforms {
        private int lo = -2, hi, seen = -1;

        /** The program has to be in use. */
        public void set(IntSupplier program) {
            if (lo == -2) {
                int id = program.getAsInt();
                lo = GL20.glGetUniformLocation(id, "mcvfog_lo");
                hi = GL20.glGetUniformLocation(id, "mcvfog_hi");
            }
            if (lo < 0 || seen == version) return;
            seen = version;
            GL20.glUniform3f(lo, LO[0], LO[1], LO[2]);
            GL20.glUniform3f(hi, HI[0], HI[1], HI[2]);
        }
    }

    // ---------------------------------------------------------------- particles

    /** Moves a new particle to a place in the open that the player can see. False: there is none, or enough are there. */
    static boolean behindWindow(Particle p) {
        var level = Minecraft.getInstance().level;
        int known = Math.min(rays, KEEP);
        if (level == null || views == 0 || level.random.nextFloat() * known >= views * DENSITY) return false;
        int n = level.random.nextInt(known);
        while (!VIEW[n]) n = (n + 1) % known;
        Vec3 at = ENDS[n].add(DIRS[n].scale(0.5 + level.random.nextFloat() * BEHIND));
        if (McvFogClient.roofed(at.x, at.y, at.z)) return false;
        p.setPos(at.x, at.y, at.z);
        ParticleAccess old = (ParticleAccess) p; // else it is drawn on the way from the room to there for one tick
        old.mcvfog$xo(at.x);
        old.mcvfog$yo(at.y);
        old.mcvfog$zo(at.z);
        return true;
    }

    // ---------------------------------------------------------------- sound

    static float volume() { return QUIET + (LOUD - QUIET) * heard; }

    /** 1 under open sky, 0 deep inside a building (Wind: no wind loop indoors). */
    static float outside() { return heard; }

    /** For /mcv weather test wind. */
    static String debug() { return String.format("room heard %.2f (target %.2f), weather volume x%.2f", heard, heardTarget, volume()); }

    /** Thunder (Thunder): full outside, through the walls as much quieter as the rain. */
    static float thunder() { return volume() / LOUD; }

    private static float loudness(int way) { return Mth.clamp((REACH - way) / (float) (REACH - NEAR), 0, 1); }

    /** Steps from block to block to the next one under open sky, REACH if there is none so close. Walls and closed doors stop it. */
    private static int way(ClientLevel level, BlockPos start) {
        LongArrayList[] at = new LongArrayList[REACH]; // blocks by their number of steps
        Arrays.setAll(at, i -> new LongArrayList());
        var seen = new LongOpenHashSet();
        at[0].add(start.asLong());
        seen.add(start.asLong());
        var to = new BlockPos.MutableBlockPos();
        for (int steps = 0; steps < REACH; steps++) {
            for (int i = 0; i < at[steps].size(); i++) {
                long from = at[steps].getLong(i);
                if (!McvFogClient.roofed(BlockPos.getX(from), BlockPos.getY(from), BlockPos.getZ(from))) return steps;
                for (Direction d : Direction.values()) {
                    long next = BlockPos.offset(from, d);
                    if (!seen.add(next)) continue;
                    int cost = cost(level, to.set(next));
                    if (cost > 0 && steps + cost < REACH) at[steps + cost].add(next);
                }
            }
        }
        return REACH;
    }

    /** 1 = air, open door, furniture; more = window; 0 = wall, closed door. */
    private static int cost(ClientLevel level, BlockPos at) {
        BlockState s = level.getBlockState(at);
        if (s.isAir() || s.getOptionalValue(BlockStateProperties.OPEN).orElse(false) || s.getCollisionShape(level, at).isEmpty()) return 1;
        if (s.getSoundType() == SoundType.GLASS || BuiltInRegistries.BLOCK.getKey(s.getBlock()).getPath().contains("window")) return 1 + GLASS;
        var b = s.getCollisionShape(level, at).bounds(); // as wide as the block in two directions: wall, door, stairs, every kind of roof
        int wide = (b.getXsize() > 0.9 ? 1 : 0) + (b.getYsize() > 0.9 ? 1 : 0) + (b.getZsize() > 0.9 ? 1 : 0);
        return wide < 2 ? 1 : 0;
    }

    private Room() {}

    /** The two-layer fog curve (thick near layer, far silhouettes), patched into vanilla's and Sodium's fog.glsl. */
    public static final String FOG_CURVE = """
            float mcvfog_curve(float dist, float fogStart, float fogEnd) {
                float t = clamp((dist - fogStart) / max(fogEnd - fogStart, 0.001), 0.0, 1.0);
                float single = t * t * (3.0 - 2.0 * t);
                float layered = (1.0 - exp(-3.0 * t)) / (1.0 - exp(-3.0));
                float w = fogStart > 0.0 ? smoothstep(0.3, 0.7, fogStart / fogEnd) : 1.0;
                return mix(layered, single, w);
            }
            """;
}
