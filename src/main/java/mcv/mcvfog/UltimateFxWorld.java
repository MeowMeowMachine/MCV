package mcv.mcvfog;

import com.mojang.blaze3d.vertex.VertexConsumer;
import net.minecraft.client.Camera;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.particle.Particle;
import net.minecraft.client.particle.ParticleRenderType;
import net.minecraft.client.particle.SpriteSet;
import net.minecraft.client.renderer.LevelRenderer;
import net.minecraft.client.renderer.LightTexture;
import net.minecraft.client.renderer.texture.TextureAtlasSprite;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.particles.SimpleParticleType;
import net.minecraft.core.registries.Registries;
import net.minecraft.sounds.SoundSource;
import net.minecraft.util.Mth;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;
import net.minecraft.world.phys.shapes.VoxelShape;
import net.neoforged.api.distmarker.Dist;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.neoforge.client.event.RegisterParticleProvidersEvent;
import net.neoforged.neoforge.registries.RegisterEvent;
import org.joml.Vector3f;

/**
 * Client: what the ultimates put into the world. Everything is a particle of the vanilla engine with our own sprites (one particle type "ult",
 * sprites from tools/ult_fx_textures.py), so light, fog, pause, Sodium and Iris treat it like any other particle. Nothing here places a block.
 */
public final class UltimateFxWorld {
    // Sprite numbers: the order of ORDER in tools/ult_fx_textures.py.
    static final int SMOKE = 0, FIRE = 8, FLASH = 14, CHUNK = 15, SPARK = 18, RING = 19, SCORCH = 20, FLARE = 21, GLOW = 25, PULSE = 26, SCAN = 27,
            STEEL = 28, HAZARD = 30, SIGN = 31, POST = 33, LAMP = 34, COUNT = 35;
    private static final int BRIGHT = LightTexture.FULL_BRIGHT;
    /** Farther away than this an impact gets half of its particles. */
    private static final double FAR = 80;

    private static SpriteSet sprites;
    private static final BlockPos.MutableBlockPos AT = new BlockPos.MutableBlockPos();

    private static TextureAtlasSprite sprite(int i) { return sprites.get(i, COUNT - 1); }

    private static boolean ready() { return sprites != null && Minecraft.getInstance().level != null; }

    private static void add(Particle p) { Minecraft.getInstance().particleEngine.add(p); }

    private static int light(ClientLevel level, double x, double y, double z) {
        return level.hasChunkAt(AT.set(Mth.floor(x), Mth.floor(y), Mth.floor(z))) ? LevelRenderer.getLightColor(level, AT) : LightTexture.pack(0, 15); // not loaded: as under the open sky, never black
    }

    /** Top of the floor in this column, at most 2 above and 3 below y. NaN: a wall or nothing. */
    static double floor(ClientLevel level, int x, int y, int z) {
        for (int dy = 2; dy >= -3; dy--) {
            VoxelShape shape = level.getBlockState(AT.set(x, y + dy, z)).getCollisionShape(level, AT);
            if (shape.isEmpty()) continue;
            return dy == 2 ? Double.NaN : y + dy + shape.max(Direction.Axis.Y);
        }
        return Double.NaN;
    }

    // ---------------------------------------------------------------- drawing, nothing is allocated here

    /** A square that faces the camera. cx cy cz: already minus the camera. */
    private static void billboard(VertexConsumer b, Camera c, float cx, float cy, float cz, float half, float roll, TextureAtlasSprite s, float r, float g, float bl, float a, int light) {
        Vector3f l = c.getLeftVector(), u = c.getUpVector();
        float cos = half, sin = 0;
        if (roll != 0) {
            cos = Mth.cos(roll) * half;
            sin = Mth.sin(roll) * half;
        }
        float lx = l.x() * cos + u.x() * sin, ly = l.y() * cos + u.y() * sin, lz = l.z() * cos + u.z() * sin;
        float ux = u.x() * cos - l.x() * sin, uy = u.y() * cos - l.y() * sin, uz = u.z() * cos - l.z() * sin;
        b.addVertex(cx - lx - ux, cy - ly - uy, cz - lz - uz).setUv(s.getU1(), s.getV1()).setColor(r, g, bl, a).setLight(light);
        b.addVertex(cx - lx + ux, cy - ly + uy, cz - lz + uz).setUv(s.getU1(), s.getV0()).setColor(r, g, bl, a).setLight(light);
        b.addVertex(cx + lx + ux, cy + ly + uy, cz + lz + uz).setUv(s.getU0(), s.getV0()).setColor(r, g, bl, a).setLight(light);
        b.addVertex(cx + lx - ux, cy + ly - uy, cz + lz - uz).setUv(s.getU0(), s.getV1()).setColor(r, g, bl, a).setLight(light);
    }

    /** Four corners in order, seen from both sides (the second time backwards). Texture: u0 v0 at the first corner, u1 v1 at the third. */
    private static void sheet(VertexConsumer b, float x0, float y0, float z0, float x1, float y1, float z1, float x2, float y2, float z2, float x3, float y3, float z3,
                              float u0, float v0, float u1, float v1, float r, float g, float bl, float a, int light, boolean both) {
        b.addVertex(x0, y0, z0).setUv(u0, v0).setColor(r, g, bl, a).setLight(light);
        b.addVertex(x1, y1, z1).setUv(u0, v1).setColor(r, g, bl, a).setLight(light);
        b.addVertex(x2, y2, z2).setUv(u1, v1).setColor(r, g, bl, a).setLight(light);
        b.addVertex(x3, y3, z3).setUv(u1, v0).setColor(r, g, bl, a).setLight(light);
        if (!both) return;
        b.addVertex(x3, y3, z3).setUv(u1, v0).setColor(r, g, bl, a).setLight(light);
        b.addVertex(x2, y2, z2).setUv(u1, v1).setColor(r, g, bl, a).setLight(light);
        b.addVertex(x1, y1, z1).setUv(u0, v1).setColor(r, g, bl, a).setLight(light);
        b.addVertex(x0, y0, z0).setUv(u0, v0).setColor(r, g, bl, a).setLight(light);
    }

    /** Lies on the ground, seen from above. */
    private static void flat(VertexConsumer b, float x0, float z0, float x1, float z1, float y, float u0, float v0, float u1, float v1, float r, float g, float bl, float a, int light) {
        sheet(b, x0, y, z0, x0, y, z1, x1, y, z1, x1, y, z0, u0, v0, u1, v1, r, g, bl, a, light, false);
    }

    /** A box with the whole sprite on every side. */
    private static void box(VertexConsumer b, float x0, float y0, float z0, float x1, float y1, float z1, TextureAtlasSprite s, float shade, int light) {
        float u0 = s.getU0(), u1 = s.getU1(), v0 = s.getV0(), v1 = s.getV1(), d = shade * 0.8F, t = shade * 0.6F;
        sheet(b, x0, y1, z0, x0, y0, z0, x1, y0, z0, x1, y1, z0, u0, v0, u1, v1, d, d, d, 1, light, true);
        sheet(b, x0, y1, z1, x0, y0, z1, x1, y0, z1, x1, y1, z1, u0, v0, u1, v1, d, d, d, 1, light, true);
        sheet(b, x0, y1, z0, x0, y0, z0, x0, y0, z1, x0, y1, z1, u0, v0, u1, v1, t, t, t, 1, light, true);
        sheet(b, x1, y1, z0, x1, y0, z0, x1, y0, z1, x1, y1, z1, u0, v0, u1, v1, t, t, t, 1, light, true);
        sheet(b, x0, y1, z0, x0, y1, z1, x1, y1, z1, x1, y1, z0, u0, v0, u1, v1, shade, shade, shade, 1, light, true);
        sheet(b, x0, y0, z0, x0, y0, z1, x1, y0, z1, x1, y0, z0, u0, v0, u1, v1, t * 0.8F, t * 0.8F, t * 0.8F, 1, light, true);
    }

    private abstract static class Base extends Particle {
        Base(ClientLevel level, double x, double y, double z) {
            super(level, x, y, z);
            hasPhysics = false;
        }

        @Override public ParticleRenderType getRenderType() { return ParticleRenderType.PARTICLE_SHEET_TRANSLUCENT; }

        @Override public AABB getRenderBoundingBox(float partial) { return AABB.INFINITE; }

        float t(float partial) { return Math.clamp((age + partial) / lifetime, 0F, 1F); }

        /** Set in tick() by the ones that are kept (flare, charge, shutter). The engine drops particles without a word when its queue is full. */
        long beat = UltimateFx.now();

        /** Alive and still ticked by the engine. */
        boolean live() { return isAlive() && UltimateFx.now() - beat <= 3; }

        // for the code outside: the fields of Particle are protected
        double px() { return x; }

        double py() { return y; }

        double pz() { return z; }

        ClientLevel world() { return level; }
    }

    // ---------------------------------------------------------------- one puff: smoke, fire, flash, chunk, spark

    /** A sprite that faces the camera, runs through its frames once, grows, changes colour and fades. */
    private static final class Puff extends Base {
        private int first = SMOKE, frames = 1, wait, light, lit;
        private float size0 = 0.5F, size1 = 0.5F, in = 0.05F, out = 0.6F, peak = 1, spin;
        private float r0 = 1, g0 = 1, b0 = 1, r1 = 1, g1 = 1, b1 = 1;
        private double windX, windZ;
        private boolean glow;

        Puff(ClientLevel level, double x, double y, double z, int life) {
            super(level, x, y, z);
            lifetime = life;
            roll = oRoll = random.nextFloat() * Mth.TWO_PI;
            light = light(level, x, y, z);
        }

        Puff look(int first, int frames) { this.first = first; this.frames = frames; return this; }

        Puff go(double dx, double dy, double dz, float friction, float gravity) { xd = dx; yd = dy; zd = dz; this.friction = friction; this.gravity = gravity; return this; }

        Puff size(float from, float to) { size0 = from; size1 = to; return this; }

        Puff color(int from, int to) {
            r0 = (from >> 16 & 255) / 255F; g0 = (from >> 8 & 255) / 255F; b0 = (from & 255) / 255F;
            r1 = (to >> 16 & 255) / 255F; g1 = (to >> 8 & 255) / 255F; b1 = (to & 255) / 255F;
            return this;
        }

        /** Fades in until in, out from out on (parts of its life). */
        Puff fade(float in, float out, float peak) { this.in = in; this.out = out; this.peak = peak; return this; }

        Puff glow() { glow = true; return this; }

        /** Lit by something next to it: never darker than this block light (0 to 15). */
        Puff lit(int block) { lit = block; return this; }

        Puff spin(float perTick) { spin = perTick; return this; }

        Puff solid() { hasPhysics = true; setSize(0.15F, 0.15F); return this; }

        /**
         * Vanilla's move, without its freeze: Particle.move stops a particle for good once its vertical move is blocked, so a chunk that
         * hits an overhang or a ceiling on the way up hung in the air until its life ended (R4). Here a blocked climb only loses its
         * vertical speed and falls again; the ground stops the fall (onGround), sideways walls stop that axis.
         */
        @Override public void move(double dx, double dy, double dz) {
            if (!hasPhysics) {
                super.move(dx, dy, dz);
                return;
            }
            double ox = dx, oy = dy, oz = dz;
            if ((dx != 0 || dy != 0 || dz != 0) && dx * dx + dy * dy + dz * dz < 100) {
                Vec3 v = Entity.collideBoundingBox(null, new Vec3(dx, dy, dz), getBoundingBox(), level, java.util.List.of());
                dx = v.x;
                dy = v.y;
                dz = v.z;
            }
            if (dx != 0 || dy != 0 || dz != 0) {
                setBoundingBox(getBoundingBox().move(dx, dy, dz));
                setLocationFromBoundingbox();
            }
            onGround = oy != dy && oy < 0;
            if (oy != dy) yd = 0;
            if (ox != dx) xd = 0;
            if (oz != dz) zd = 0;
        }

        Puff still() { roll = oRoll = 0; return this; }

        Puff after(int ticks) { wait = ticks; return this; }

        /** Pushed sideways a little more every tick. */
        Puff drift(double x, double z) { windX = x; windZ = z; return this; }

        @Override public void tick() {
            if (wait > 0) {
                wait--;
                return;
            }
            oRoll = roll;
            roll += onGround ? 0 : spin;
            xd += windX;
            zd += windZ;
            super.tick();
            if (!glow && (age & 3) == 0) light = light(level, x, y, z);
        }

        @Override public void render(VertexConsumer b, Camera c, float partial) {
            if (wait > 0) return;
            float t = t(partial), grow = 1 - (1 - t) * (1 - t);
            float a = peak * (t < in ? t / in : t > out ? (1 - t) / (1 - out) : 1);
            if (a <= 0.01F) return;
            Vec3 eye = c.getPosition();
            billboard(b, c, (float) (Mth.lerp(partial, xo, x) - eye.x), (float) (Mth.lerp(partial, yo, y) - eye.y), (float) (Mth.lerp(partial, zo, z) - eye.z),
                    Mth.lerp(grow, size0, size1), Mth.lerp(partial, oRoll, roll), sprite(first + Math.min(frames - 1, (int) (t * frames))),
                    Mth.lerp(t, r0, r1), Mth.lerp(t, g0, g1), Mth.lerp(t, b0, b1), a, glow ? BRIGHT : lit > LightTexture.block(light) ? LightTexture.pack(lit, LightTexture.sky(light)) : light);
        }
    }

    private static Puff puff(ClientLevel level, double x, double y, double z, int life) { return new Puff(level, x, y, z, life); }

    // ---------------------------------------------------------------- flat on the ground: shock ring, pulse

    /** A sprite lying on the ground that grows from r0 to r1. */
    private static final class Ring extends Base {
        private final int sprite, light;
        private final float from, to, r, g, bl, peak;
        private int wait;

        Ring(ClientLevel level, double x, double y, double z, int sprite, float from, float to, int life, int rgb, float peak, boolean glow, int wait) {
            super(level, x, y, z);
            this.sprite = sprite;
            this.from = from;
            this.to = to;
            this.peak = peak;
            this.wait = wait;
            lifetime = life;
            r = (rgb >> 16 & 255) / 255F;
            g = (rgb >> 8 & 255) / 255F;
            bl = (rgb & 255) / 255F;
            light = glow ? BRIGHT : light(level, x, y + 0.5, z);
        }

        @Override public void tick() {
            if (wait > 0) wait--;
            else if (age++ >= lifetime) remove();
        }

        @Override public void render(VertexConsumer b, Camera c, float partial) {
            if (wait > 0) return;
            float t = t(partial), size = Mth.lerp(1 - (1 - t) * (1 - t), from, to);
            Vec3 eye = c.getPosition();
            float cx = (float) (x - eye.x), cy = (float) (y - eye.y), cz = (float) (z - eye.z);
            TextureAtlasSprite s = sprite(sprite);
            flat(b, cx - size, cz - size, cx + size, cz + size, cy, s.getU0(), s.getV0(), s.getU1(), s.getV1(), r, g, bl, peak * (1 - t * t), light);
        }
    }

    // ---------------------------------------------------------------- scorch mark: follows the floor block by block

    private static final class Scorch extends Base {
        private static final int N = 3, W = 2 * N + 1; // 7 x 7 blocks
        private final double[] tops = new double[W * W];
        private int light;

        Scorch(ClientLevel level, double x, double y, double z) {
            super(level, Mth.floor(x) + 0.5, y, Mth.floor(z) + 0.5);
            lifetime = 400; // 20 seconds
            for (int i = 0; i < W * W; i++) tops[i] = floor(level, Mth.floor(x) + i % W - N, Mth.floor(y), Mth.floor(z) + i / W - N);
            light = light(level, x, y + 1, z);
        }

        @Override public void tick() {
            if (age++ >= lifetime) remove();
            else if (age % 20 == 0) light = light(level, x, y + 1, z);
        }

        @Override public void render(VertexConsumer b, Camera c, float partial) {
            float t = t(partial), a = t > 0.7F ? (1 - t) / 0.3F : Math.min(1, (age + partial) / 4F);
            Vec3 eye = c.getPosition();
            TextureAtlasSprite s = sprite(SCORCH);
            for (int i = 0; i < W * W; i++) {
                if (Double.isNaN(tops[i])) continue;
                int ix = i % W, iz = i / W;
                float x0 = (float) (x - 0.5 + ix - N - eye.x), z0 = (float) (z - 0.5 + iz - N - eye.z);
                flat(b, x0, z0, x0 + 1, z0 + 1, (float) (tops[i] + 0.02 - eye.y), s.getU(ix / (float) W), s.getV(iz / (float) W), s.getU((ix + 1) / (float) W), s.getV((iz + 1) / (float) W), 1, 1, 1, a, light);
            }
        }
    }

    // ---------------------------------------------------------------- lightning between two points

    /** A jagged line that jumps every second tick. With an entity: between its two hands (the defibrillator paddles). */
    private static final class Bolt extends Base {
        private static final int POINTS = 7;
        private final float[] line = new float[POINTS * 3];
        private final Entity holder;
        private double ax, ay, az, bx, by, bz;
        private final float width, r, g, bl;

        Bolt(ClientLevel level, Entity holder, double ax, double ay, double az, double bx, double by, double bz, int life, float width, int rgb) {
            super(level, ax, ay, az);
            this.holder = holder;
            this.ax = ax; this.ay = ay; this.az = az; this.bx = bx; this.by = by; this.bz = bz;
            this.width = width;
            lifetime = life;
            r = (rgb >> 16 & 255) / 255F;
            g = (rgb >> 8 & 255) / 255F;
            bl = (rgb & 255) / 255F;
            jump();
        }

        private void jump() {
            if (holder != null) { // hands in front of the chest, 0.5 apart
                float yaw = holder.getYRot() * Mth.DEG_TO_RAD;
                double fx = -Mth.sin(yaw), fz = Mth.cos(yaw), hx = holder.getX() + fx * 0.5, hy = holder.getY() + holder.getBbHeight() * 0.64, hz = holder.getZ() + fz * 0.5;
                ax = hx - fz * 0.2; ay = hy; az = hz + fx * 0.2;
                bx = hx + fz * 0.2; by = hy; bz = hz - fx * 0.2;
                setPos(hx, hy, hz);
            }
            double length = Math.sqrt((bx - ax) * (bx - ax) + (by - ay) * (by - ay) + (bz - az) * (bz - az)), wild = length * 0.16;
            for (int i = 0; i < POINTS; i++) {
                float f = i / (POINTS - 1F);
                double off = i == 0 || i == POINTS - 1 ? 0 : wild;
                line[i * 3] = (float) (Mth.lerp(f, ax, bx) + (random.nextDouble() - 0.5) * 2 * off);
                line[i * 3 + 1] = (float) (Mth.lerp(f, ay, by) + (random.nextDouble() - 0.5) * 2 * off);
                line[i * 3 + 2] = (float) (Mth.lerp(f, az, bz) + (random.nextDouble() - 0.5) * 2 * off);
            }
        }

        @Override public void tick() {
            beat = UltimateFx.now();
            if (age++ >= lifetime || holder != null && !holder.isAlive()) remove();
            else if ((age & 1) == 0) jump();
        }

        @Override public void render(VertexConsumer b, Camera c, float partial) {
            Vec3 eye = c.getPosition();
            TextureAtlasSprite s = sprite(GLOW);
            float u = s.getU(0.5F), v = s.getV(0.5F), flicker = (age & 1) == 0 ? 1 : 0.6F; // the middle of the glow: plain white
            for (int pass = 0; pass < 2; pass++) { // a wide coloured line, a thin white one in it
                float w = pass == 0 ? width : width * 0.35F, a = pass == 0 ? 0.55F * flicker : flicker;
                float cr = pass == 0 ? r : 1, cg = pass == 0 ? g : 1, cb = pass == 0 ? bl : 1;
                for (int i = 0; i < POINTS - 1; i++) {
                    float x0 = (float) (line[i * 3] - eye.x), y0 = (float) (line[i * 3 + 1] - eye.y), z0 = (float) (line[i * 3 + 2] - eye.z);
                    float x1 = (float) (line[i * 3 + 3] - eye.x), y1 = (float) (line[i * 3 + 4] - eye.y), z1 = (float) (line[i * 3 + 5] - eye.z);
                    float dx = x1 - x0, dy = y1 - y0, dz = z1 - z0; // across: the line x the view
                    float px = dy * z0 - dz * y0, py = dz * x0 - dx * z0, pz = dx * y0 - dy * x0, n = Mth.sqrt(px * px + py * py + pz * pz);
                    if (n < 1e-5F) continue;
                    px *= w / n; py *= w / n; pz *= w / n;
                    sheet(b, x0 - px, y0 - py, z0 - pz, x0 + px, y0 + py, z0 + pz, x1 + px, y1 + py, z1 + pz, x1 - px, y1 - py, z1 - pz, u, v, u, v, cr, cg, cb, a, BRIGHT, true);
                }
            }
        }
    }

    // ---------------------------------------------------------------- 1 artillery

    /** One per strike that runs, both teams may fire at once. */
    private static final java.util.List<Flare> FLARES = new java.util.ArrayList<>();

    /** The burning marker at the target: a flickering core, red signal smoke 20 blocks high, and small lights running around the edge of the danger zone. */
    private static final class Flare extends Base {
        private static final int LIGHTS = 64;
        private final float radius;
        private final double[] edge = new double[LIGHTS];
        private final double windX, windZ;

        Flare(ClientLevel level, double x, double y, double z, float radius, int life) {
            super(level, x, y + 0.25, z);
            this.radius = radius;
            lifetime = life;
            double angle = random.nextDouble() * Math.PI * 2; // the column leans one way
            windX = Math.cos(angle) * 0.012;
            windZ = Math.sin(angle) * 0.012;
            for (int i = 0; i < LIGHTS; i++) {
                double a = i * Math.PI * 2 / LIGHTS;
                edge[i] = floor(level, Mth.floor(x + radius * Math.cos(a)), Mth.floor(y), Mth.floor(z + radius * Math.sin(a)));
            }
        }

        Flare again() { return new Flare(level, x, y - 0.25, z, radius, lifetime - age); }

        @Override public void tick() {
            beat = UltimateFx.now();
            if (age++ >= lifetime) {
                remove();
                return;
            }
            for (int i = 0; i < 2; i++) // the column: about 200 puffs at once
                add(puff(level, x + random.nextGaussian() * 0.08, y + 0.2, z + random.nextGaussian() * 0.08, 90 + random.nextInt(30))
                        .go(random.nextGaussian() * 0.015, 0.3 + random.nextDouble() * 0.08, random.nextGaussian() * 0.015, 0.985F, 0).look(SMOKE, 8)
                        .size(0.35F, 2.4F + random.nextFloat()).color(0xFF3B24, 0x8E2B26).fade(0.04F, 0.55F, 0.9F).spin((random.nextFloat() - 0.5F) * 0.03F).drift(windX, windZ).lit(11)); // signal smoke: seen at night too
            if ((age & 1) == 0) add(puff(level, x, y + 0.15, z, 12 + random.nextInt(10)).go(random.nextGaussian() * 0.09, 0.18 + random.nextDouble() * 0.2, random.nextGaussian() * 0.09, 0.96F, 0.9F)
                    .look(SPARK, 1).size(0.07F, 0.03F).color(0xFFE0C0, 0xFF3020).glow());
        }

        @Override public void render(VertexConsumer b, Camera c, float partial) {
            Vec3 eye = c.getPosition();
            float cx = (float) (x - eye.x), cy = (float) (y - eye.y), cz = (float) (z - eye.z), time = age + partial;
            float beat = 0.8F + 0.2F * Mth.sin(time * 1.9F) * Mth.sin(time * 0.7F);
            billboard(b, c, cx, cy, cz, 2.2F * beat, 0, sprite(GLOW), 1, 0.16F, 0.1F, 0.42F, BRIGHT); // red light around it
            billboard(b, c, cx, cy, cz, 0.42F * beat, 0, sprite(FLARE + (age >> 1 & 3)), 1, 1, 1, 1, BRIGHT);
            float run = time / 30F % 1; // one round in 1.5 seconds, 4 bright spots
            for (int i = 0; i < LIGHTS; i++) {
                if (Double.isNaN(edge[i])) continue;
                double a = i * Math.PI * 2 / LIGHTS;
                float lit = ((i * 4F / LIGHTS - run * 4) % 1 + 1) % 1; // 0 right behind a spot
                float glow = 0.3F + 0.7F * (1 - lit) * (1 - lit);
                billboard(b, c, (float) (x + radius * Math.cos(a) - eye.x), (float) (edge[i] + 0.3 - eye.y), (float) (z + radius * Math.sin(a) - eye.z), 0.16F + 0.14F * glow, 0, sprite(FLARE), 1, 1, 1, glow, BRIGHT);
            }
        }
    }

    /** Start of the strike: the marker with its smoke. life: until the last shell is down. */
    static void flare(double x, double y, double z, int radius, int life) {
        if (!ready()) return;
        endFlare(x, z);
        ClientLevel level = Minecraft.getInstance().level;
        Flare flare = new Flare(level, x, y, z, radius, life);
        FLARES.add(flare);
        add(flare);
        add(puff(level, x, y + 0.4, z, 6).look(FLASH, 1).size(0.6F, 2.4F).color(0xFFFFFF, 0xFF6040).fade(0.1F, 0.3F, 1).glow());
    }

    /** The strike at this target is over. */
    static void endFlare(double x, double z) {
        FLARES.removeIf(f -> {
            if (Math.abs(f.px() - x) > 1.5 || Math.abs(f.pz() - z) > 1.5) return false;
            f.remove();
            return true;
        });
    }

    /** 0: not in a marked zone. 1: in the middle of one. Only while its marker burns. */
    static float danger(Vec3 at) {
        float most = 0;
        for (int i = 0; i < FLARES.size(); i++) {
            Flare f = FLARES.get(i);
            if (!f.live() || f.world() != Minecraft.getInstance().level) continue;
            double d = Math.sqrt((at.x - f.px()) * (at.x - f.px()) + (at.z - f.pz()) * (at.z - f.pz()));
            if (d < f.radius) most = Math.max(most, (float) Math.min(1, (f.radius - d) / 3 + 0.35));
        }
        return most;
    }

    /** Once a second: what is over leaves the lists, and a flare or shutter the engine dropped (queue full) is put back. */
    static void heal() {
        ClientLevel level = Minecraft.getInstance().level;
        for (int i = FLARES.size() - 1; i >= 0; i--) {
            Flare f = FLARES.get(i);
            if (!f.isAlive() || f.world() != level) FLARES.remove(i);
            else if (!f.live()) {
                Flare again = f.again();
                FLARES.set(i, again);
                add(again);
            }
        }
        CHARGES.values().removeIf(b -> !b.live() || b.world() != level);
        for (int i = 1; i < LOCKS.length; i++) {
            Shutter s = LOCKS[i];
            if (s == null || s.live()) continue;
            if (s.isAlive() && s.world() == level && s.opening < 0) add(LOCKS[i] = s.again());
            else LOCKS[i] = null;
        }
    }

    /** One shell hits the ground. */
    static void impact(double x, double y, double z, int blast) {
        if (!ready()) return;
        ClientLevel level = Minecraft.getInstance().level;
        var r = level.random;
        boolean far = Minecraft.getInstance().gameRenderer.getMainCamera().getPosition().distanceToSqr(x, y, z) > FAR * FAR;
        int less = far ? 2 : 1;
        float size = blast / 6F;
        int ground = level.getBlockState(AT.set(Mth.floor(x), Mth.floor(y - 0.5), Mth.floor(z))).getMapColor(level, AT).col;
        if (ground == 0) ground = 0x8A7A5C;
        int dust = mix(ground, 0xB8AD98, 0.55F);

        add(puff(level, x, y + 1, z, 4).look(FLASH, 1).size(3 * size, 9 * size).color(0xFFFFFF, 0xFFD890).fade(0.01F, 0.25F, 1).glow().still());
        add(new Ring(level, x, y + 0.06, z, RING, 1, blast * 1.9F, 16, dust, 0.9F, false, 0));
        add(new Scorch(level, x, y, z));
        for (int i = 0; i < 10 / less; i++) // the fireball
            add(puff(level, x + r.nextGaussian() * 0.8 * size, y + 0.8 + r.nextDouble() * 1.6 * size, z + r.nextGaussian() * 0.8 * size, 10 + r.nextInt(8))
                    .go(r.nextGaussian() * 0.12, 0.12 + r.nextDouble() * 0.2, r.nextGaussian() * 0.12, 0.9F, 0).look(FIRE, 6).size(1.1F * size, 2.6F * size).fade(0.02F, 0.7F, 1).glow().spin((r.nextFloat() - 0.5F) * 0.1F));
        for (int i = 0; i < 26 / less; i++) { // the black column that stays
            double up = 0.1 + r.nextDouble() * 0.42;
            add(puff(level, x + r.nextGaussian() * 0.9 * size, y + 0.5 + r.nextDouble() * 2, z + r.nextGaussian() * 0.9 * size, 110 + r.nextInt(70))
                    .go(r.nextGaussian() * 0.05, up, r.nextGaussian() * 0.05, 0.965F, -0.012F).look(SMOKE, 8).size(1.2F * size, (2.8F + r.nextFloat() * 1.6F) * size)
                    .color(0x2A2622, 0x6A6560).fade(0.03F, 0.45F, 0.95F).spin((r.nextFloat() - 0.5F) * 0.025F).after(r.nextInt(5)));
        }
        for (int i = 0; i < 18 / less; i++) { // dust rolling outwards along the ground
            double a = r.nextDouble() * Math.PI * 2, v = 0.25 + r.nextDouble() * 0.3;
            add(puff(level, x + Math.cos(a) * size, y + 0.35, z + Math.sin(a) * size, 40 + r.nextInt(30)).go(Math.cos(a) * v, 0.015, Math.sin(a) * v, 0.9F, 0).look(SMOKE, 8)
                    .size(0.7F * size, 2.2F * size).color(dust, mix(dust, 0xFFFFFF, 0.2F)).fade(0.05F, 0.3F, 0.7F));
        }
        for (int i = 0; i < 40 / less; i++) { // chunks of the ground, they land and lie
            double a = r.nextDouble() * Math.PI * 2, v = 0.12 + r.nextDouble() * 0.42;
            add(puff(level, x + Math.cos(a) * 0.5, y + 0.4, z + Math.sin(a) * 0.5, 50 + r.nextInt(40)).go(Math.cos(a) * v, 0.35 + r.nextDouble() * 0.75, Math.sin(a) * v, 0.99F, 1.6F)
                    .look(CHUNK + r.nextInt(3), 1).size(0.09F + r.nextFloat() * 0.13F, 0.09F).color(mix(ground, 0, r.nextFloat() * 0.45F), mix(ground, 0, 0.3F)).fade(0, 0.85F, 1).spin((r.nextFloat() - 0.5F) * 0.7F).solid());
        }
        for (int i = 0; i < 22 / less; i++) { // glowing splinters
            double a = r.nextDouble() * Math.PI * 2, v = 0.2 + r.nextDouble() * 0.6;
            add(puff(level, x, y + 0.6, z, 14 + r.nextInt(16)).go(Math.cos(a) * v, 0.3 + r.nextDouble() * 0.8, Math.sin(a) * v, 0.97F, 1.2F).look(SPARK, 1).size(0.1F, 0.03F).color(0xFFF0C0, 0xFF5A18).fade(0, 0.5F, 1).glow().solid());
        }
    }

    /** Behind a falling shell, once per tick: a hot streak and grey smoke that stays for a second. */
    static void trail(double x, double y, double z, double step) {
        if (!ready()) return;
        ClientLevel level = Minecraft.getInstance().level;
        var r = level.random;
        for (int i = 0; i < 4; i++) {
            double at = y + step * i / 4;
            add(puff(level, x + r.nextGaussian() * 0.05, at, z + r.nextGaussian() * 0.05, 18 + r.nextInt(14)).go(r.nextGaussian() * 0.01, 0.02, r.nextGaussian() * 0.01, 0.95F, 0).look(SMOKE, 8)
                    .size(0.25F, 0.8F + r.nextFloat() * 0.4F).color(0xD8D4CC, 0x8A8884).fade(0.1F, 0.3F, 0.75F));
            add(puff(level, x, at, z, 3).look(GLOW, 1).size(0.5F, 0.15F).color(0xFFE2A0, 0xFF7020).fade(0, 0.2F, 0.9F).glow());
        }
    }

    // ---------------------------------------------------------------- 2 revive

    /** Arcs between the paddles while the defibrillator charges. */
    static void charge(int entity, int ticks) {
        if (!ready()) return;
        ClientLevel level = Minecraft.getInstance().level;
        Entity holder = level.getEntity(entity);
        endCharge(entity);
        if (holder == null) return;
        Bolt bolt = new Bolt(level, holder, 0, 0, 0, 0, 0, 0, ticks, 0.035F, 0x7FC8FF);
        CHARGES.put(entity, bolt);
        add(bolt);
    }

    /** By the entity id of the caster: two teams may revive at once. */
    private static final it.unimi.dsi.fastutil.ints.Int2ObjectMap<Bolt> CHARGES = new it.unimi.dsi.fastutil.ints.Int2ObjectOpenHashMap<>();

    /** The cast of this caster was interrupted. A finished one ends by itself with the shock. */
    static void endCharge(int entity) {
        Bolt old = CHARGES.remove(entity);
        if (old != null) old.remove();
    }

    /** The shock: white-blue flash, two rings running out on the floor, arcs out of the chest. */
    static void shock(double x, double y, double z) {
        if (!ready()) return;
        ClientLevel level = Minecraft.getInstance().level;
        var r = level.random;
        add(puff(level, x, y + 1, z, 5).look(FLASH, 1).size(0.8F, 3.2F).color(0xFFFFFF, 0x9AD8FF).fade(0.02F, 0.3F, 1).glow().still());
        add(puff(level, x, y + 1, z, 12).look(GLOW, 1).size(2.2F, 3.4F).color(0xBDE6FF, 0x56B4E9).fade(0.02F, 0.2F, 0.6F).glow());
        add(new Ring(level, x, y + 0.08, z, PULSE, 0.3F, 3.6F, 10, 0xCFEFFF, 1, true, 0));
        add(new Ring(level, x, y + 0.08, z, PULSE, 0.3F, 5.2F, 14, 0x56B4E9, 0.8F, true, 4));
        for (int i = 0; i < 9; i++) {
            double a = r.nextDouble() * Math.PI * 2, up = r.nextDouble() * 1.6 - 0.5, len = 1.1 + r.nextDouble() * 1.2;
            add(new Bolt(level, null, x, y + 1, z, x + Math.cos(a) * len, y + 1 + up, z + Math.sin(a) * len, 5 + r.nextInt(5), 0.05F, 0x7FC8FF));
        }
        for (int i = 0; i < 18; i++) {
            double a = r.nextDouble() * Math.PI * 2, v = 0.15 + r.nextDouble() * 0.3;
            add(puff(level, x, y + 1, z, 10 + r.nextInt(12)).go(Math.cos(a) * v, 0.1 + r.nextDouble() * 0.35, Math.sin(a) * v, 0.92F, 0.8F).look(SPARK, 1).size(0.08F, 0.02F).color(0xFFFFFF, 0x56B4E9).glow().solid());
        }
    }

    // ---------------------------------------------------------------- 5 EE1D

    /** A ring of light that runs out from the caster through the whole map: a bright line at eye height, thin lines fading above and below. */
    private static final class Scan extends Base {
        private static final int PARTS = 72;
        private static final float[] COS = new float[PARTS + 1], SIN = new float[PARTS + 1];
        static {
            for (int i = 0; i <= PARTS; i++) {
                COS[i] = (float) Math.cos(i * Math.PI * 2 / PARTS);
                SIN[i] = (float) Math.sin(i * Math.PI * 2 / PARTS);
            }
        }
        private final float reach, r, g, bl;

        Scan(ClientLevel level, double x, double y, double z, float reach, int life, int rgb) {
            super(level, x, y + 1.5, z);
            this.reach = reach;
            lifetime = life;
            r = (rgb >> 16 & 255) / 255F;
            g = (rgb >> 8 & 255) / 255F;
            bl = (rgb & 255) / 255F;
        }

        @Override public void tick() { if (age++ >= lifetime) remove(); }

        @Override public void render(VertexConsumer b, Camera c, float partial) {
            float t = t(partial), radius = reach * t, a = Math.min(1, (1 - t) * 3) * 0.85F, tall = 3 + 9 * Math.min(1, t * 4);
            Vec3 eye = c.getPosition();
            float cx = (float) (x - eye.x), cy = (float) (y - eye.y), cz = (float) (z - eye.z);
            TextureAtlasSprite s = sprite(SCAN);
            float u0 = s.getU0(), u1 = s.getU1(), v0 = s.getV0(), v1 = s.getV1();
            for (int i = 0; i < PARTS; i++) {
                float x0 = cx + COS[i] * radius, z0 = cz + SIN[i] * radius, x1 = cx + COS[i + 1] * radius, z1 = cz + SIN[i + 1] * radius;
                sheet(b, x0, cy + tall, z0, x0, cy, z0, x1, cy, z1, x1, cy + tall, z1, u0, v0, u1, v1, r, g, bl, a, BRIGHT, true);
                sheet(b, x0, cy - tall, z0, x0, cy, z0, x1, cy, z1, x1, cy - tall, z1, u0, v0, u1, v1, r, g, bl, a, BRIGHT, true);
            }
        }
    }

    static void scan(double x, double y, double z, float reach, int ticks, int rgb) {
        if (ready()) add(new Scan(Minecraft.getInstance().level, x, y, z, reach, ticks, rgb));
    }

    /** Somebody moved: red rings at his feet and a red light on him. */
    static void caught(double x, double y, double z) {
        if (!ready()) return;
        ClientLevel level = Minecraft.getInstance().level;
        add(new Ring(level, x, y + 0.08, z, PULSE, 0.4F, 2.6F, 12, 0xFF3030, 1, true, 0));
        add(new Ring(level, x, y + 0.08, z, PULSE, 0.4F, 2.6F, 12, 0xFF3030, 1, true, 8));
        add(new Ring(level, x, y + 0.08, z, PULSE, 0.4F, 2.6F, 12, 0xFF3030, 1, true, 16));
        add(puff(level, x, y + 1, z, 26).look(GLOW, 1).size(1.6F, 2.6F).color(0xFF2020, 0xFF2020).fade(0.05F, 0.3F, 0.55F).glow());
    }

    // ---------------------------------------------------------------- 4 lockdown

    private static final Shutter[] LOCKS = new Shutter[3];

    /** How far the shutter is down, 0 to 1, at part t of its fall: it speeds up, hits the ground and jumps back a little once. */
    static float drop(float t) {
        if (t <= 0) return 0;
        if (t >= 1) return 1;
        if (t < 0.8F) return t * t / 0.64F;
        float after = (t - 0.8F) / 0.2F;
        return 1 - 0.045F * Mth.sin(after * Mth.PI) * (1 - after);
    }

    /**
     * Steel roller shutters in every opening of the border of a site. They roll down out of a housing 4 blocks up, with a hazard lip,
     * a red sign and turning warning lights, and roll up again at the end. No blocks, no collision: planting is forbidden by the game.
     */
    private static final class Shutter extends Base {
        static final int CLOSE = 50, OPEN = 30, STAGGER = 4, HIGH = 4;
        private final int site, count, half;
        /** Per column: middle x, z, floor. along: 0 the border runs along x, 1 along z. */
        private final float[] cx, cz, floor;
        private final byte[] along, side;
        private final boolean[] end;
        private final int[] light;
        private int opening = -1;
        boolean slammed;

        Shutter(ClientLevel level, double x, double y, double z, int half, int site, boolean late) {
            super(level, Mth.floor(x) + 0.5, y, Mth.floor(z) + 0.5);
            this.site = site;
            this.half = half;
            if (late) { // it came down while this player was not here
                age = CLOSE + 4 * STAGGER;
                slammed = true;
            }
            lifetime = Integer.MAX_VALUE;
            int max = 4 * (2 * half + 1), n = 0;
            cx = new float[max]; cz = new float[max]; floor = new float[max]; along = new byte[max]; side = new byte[max]; end = new boolean[max]; light = new int[max];
            int bx = Mth.floor(x), by = Mth.floor(y), bz = Mth.floor(z);
            for (int s = 0; s < 4; s++) {
                int sign = s < 2 ? -1 : 1;
                boolean before = false;
                for (int i = -half; i <= half; i++) { // the last row of the site and the first one outside: both must be open
                    int inX = s % 2 == 0 ? bx + i : bx + sign * half, inZ = s % 2 == 0 ? bz + sign * half : bz + i;
                    double in = floor(level, inX, by, inZ), outside = floor(level, s % 2 == 0 ? inX : inX + sign, by, s % 2 == 0 ? inZ + sign : inZ);
                    boolean open = !Double.isNaN(in) && !Double.isNaN(outside);
                    if (open) {
                        cx[n] = (float) (s % 2 == 0 ? inX + 0.5 : inX + 0.5 + sign * 0.5);
                        cz[n] = (float) (s % 2 == 0 ? inZ + 0.5 + sign * 0.5 : inZ + 0.5);
                        floor[n] = (float) Math.max(in, outside);
                        along[n] = (byte) (s % 2);
                        side[n] = (byte) s;
                        end[n] = !before; // a lamp on the first and the last column of a run
                        n++;
                    } else if (before) end[n - 1] = true;
                    before = open;
                }
                if (before) end[n - 1] = true;
            }
            count = n;
            lights();
        }

        private void lights() {
            for (int i = 0; i < count; i++) light[i] = light(level, cx[i], floor[i] + 1.5, cz[i]);
        }

        void open() { if (opening < 0) opening = age; }

        /** Blocks the shutter of this side hangs down. */
        private float down(int s, float time) {
            if (opening >= 0) {
                float t = Math.clamp((time - opening) / OPEN, 0F, 1F);
                return HIGH * (1 - t * t * (3 - 2 * t));
            }
            return HIGH * drop((time - s * STAGGER) / CLOSE);
        }

        Shutter again() { return new Shutter(level, x, y, z, half, site, true); }

        @Override public void tick() {
            beat = UltimateFx.now();
            age++;
            if (age % 20 == 0) lights();
            if (opening >= 0 && age - opening > OPEN + 10) {
                remove();
                return;
            }
            if (!slammed && opening < 0 && age >= CLOSE * 4 / 5) { // the first side hits the ground
                slammed = true;
                level.playLocalSound(x, y + 1, z, McvFog.sound("ult_shutter_slam"), SoundSource.MASTER, 4, 1, false);
                if (Minecraft.getInstance().gameRenderer.getMainCamera().getPosition().distanceToSqr(x, y, z) < 30 * 30) McvFogClient.shake(1.6F, 8, false);
                for (int i = 0; i < count; i += 2)
                    add(puff(level, cx[i], floor[i] + 0.15, cz[i], 24 + random.nextInt(14)).go(random.nextGaussian() * 0.03, 0.02, random.nextGaussian() * 0.03, 0.92F, 0).look(SMOKE, 8)
                            .size(0.25F, 0.9F).color(0xC8C0B0, 0xE0DCD0).fade(0.1F, 0.3F, 0.55F));
            }
        }

        @Override public void render(VertexConsumer b, Camera c, float partial) {
            Vec3 eye = c.getPosition();
            if (eye.distanceToSqr(x, y, z) > 200 * 200) return;
            float time = age + partial, gone = opening >= 0 ? Math.clamp((time - opening - OPEN) / 10F, 0F, 1F) : 0; // the housing fades last
            if (gone >= 1) return;
            float in = opening >= 0 ? 1 : Math.min(1, time / 6F), solid = in * (1 - gone);
            TextureAtlasSprite post = sprite(POST), hazard = sprite(HAZARD), sign = sprite(SIGN + (site == 2 ? 1 : 0)), lamp = sprite(LAMP), glow = sprite(GLOW);
            for (int i = 0; i < count; i++) {
                boolean z = along[i] == 1;
                float px = (float) (cx[i] - eye.x), pz = (float) (cz[i] - eye.z), bottom = (float) (floor[i] - eye.y), top = bottom + HIGH, hx = z ? 0 : 0.5F, hz = z ? 0.5F : 0;
                float down = down(side[i], time), edge = top - down;
                int l = light[i];
                // the housing the shutter rolls out of; it appears first and goes last
                float thick = 0.22F * solid;
                if (solid < 1) sheetBox(b, px - hx - (z ? thick : 0), top, pz - hz - (z ? 0 : thick), px + hx + (z ? thick : 0), top + 0.5F * solid, pz + hz + (z ? 0 : thick), post, l, solid);
                else box(b, px - hx - (z ? thick : 0), top, pz - hz - (z ? 0 : thick), px + hx + (z ? thick : 0), top + 0.5F, pz + hz + (z ? 0 : thick), post, 1, l);
                // the slats, counted from the lip upwards so that they move with it
                for (int k = 0; edge + k < top - 0.001F; k++) {
                    float y0 = edge + k, y1 = Math.min(y0 + 1, top);
                    TextureAtlasSprite s = k == 0 ? hazard : sprite(STEEL + (k + i & 1));
                    sheet(b, px - hx, y1, pz - hz, px - hx, y0, pz - hz, px + hx, y0, pz + hz, px + hx, y1, pz + hz, s.getU0(), s.getV(1 - (y1 - y0)), s.getU1(), s.getV1(), 1, 1, 1, 1, l, true);
                }
                // the sign, 2 columns wide, 1.3 above the lip, readable from both sides
                if (i + 1 < count && side[i + 1] == side[i] && Math.abs(cx[i + 1] - cx[i]) + Math.abs(cz[i + 1] - cz[i]) < 1.01F && i % 6 == 2 && down > 1.4F) {
                    float y0 = edge + 1.3F, y1 = Math.min(y0 + 1, top), v0 = sign.getV(1 - (y1 - y0)), o = 0.03F;
                    if (z) {
                        face(b, px + o, pz + 1.5F, px + o, pz - 0.5F, y0, y1, sign, v0);
                        face(b, px - o, pz - 0.5F, px - o, pz + 1.5F, y0, y1, sign, v0);
                    } else {
                        face(b, px - 0.5F, pz + o, px + 1.5F, pz + o, y0, y1, sign, v0);
                        face(b, px + 1.5F, pz - o, px - 0.5F, pz - o, y0, y1, sign, v0);
                    }
                }
                // warning light on the housing: amber and red in turns, a beam that sweeps past the camera
                if (end[i] || i % 6 == 5) {
                    float ly = top + 0.62F;
                    boolean red = (i & 1) == 0;
                    float bearing = (float) Mth.atan2(pz, px), sweep = Math.max(0, Mth.cos(time * 0.42F + i * 1.7F - bearing)), beam = sweep * sweep * sweep * sweep;
                    float lr = 1, lg = red ? 0.16F : 0.66F, lb = red ? 0.1F : 0.05F;
                    billboard(b, c, px, ly, pz, 0.14F, 0, lamp, lr, lg * 0.8F + 0.2F * beam, lb, solid, BRIGHT);
                    billboard(b, c, px, ly, pz, 0.45F + 1.1F * beam, 0, glow, lr, lg, lb, (0.22F + 0.6F * beam) * solid, BRIGHT);
                }
            }
        }

        /** An upright picture between a left and a right end, as the one in front of it sees it. */
        private static void face(VertexConsumer b, float lx, float lz, float rx, float rz, float y0, float y1, TextureAtlasSprite s, float v0) {
            sheet(b, lx, y1, lz, lx, y0, lz, rx, y0, rz, rx, y1, rz, s.getU0(), v0, s.getU1(), s.getV1(), 1, 1, 1, 1, BRIGHT, false);
        }

        /** The housing while it fades in or out: only its faces towards the two sides, see-through. */
        private static void sheetBox(VertexConsumer b, float x0, float y0, float z0, float x1, float y1, float z1, TextureAtlasSprite s, int light, float a) {
            sheet(b, x0, y1, z0, x0, y0, z0, x1, y0, z0, x1, y1, z0, s.getU0(), s.getV0(), s.getU1(), s.getV1(), 0.8F, 0.8F, 0.8F, a, light, true);
            sheet(b, x0, y1, z1, x0, y0, z1, x1, y0, z1, x1, y1, z1, s.getU0(), s.getV0(), s.getU1(), s.getV1(), 0.8F, 0.8F, 0.8F, a, light, true);
            sheet(b, x0, y1, z0, x0, y0, z0, x0, y0, z1, x0, y1, z1, s.getU0(), s.getV0(), s.getU1(), s.getV1(), 0.6F, 0.6F, 0.6F, a, light, true);
            sheet(b, x1, y1, z0, x1, y0, z0, x1, y0, z1, x1, y1, z1, s.getU0(), s.getV0(), s.getU1(), s.getV1(), 0.6F, 0.6F, 0.6F, a, light, true);
        }
    }

    /**
     * The shutters of a site come down. Sent again to late joiners: a site that is already closed stays as it is.
     * False: the site is not loaded yet (the openings cannot be found), ask again later. late: no fall, they are down.
     */
    static boolean lock(double x, double y, double z, int half, int site, boolean late) {
        if (!ready() || site < 1 || site > 2) return true;
        ClientLevel level = Minecraft.getInstance().level;
        Shutter old = LOCKS[site];
        if (old != null && old.live() && old.world() == level && old.opening < 0) return true;
        for (int i = 0; i < 4; i++) if (!level.hasChunkAt(AT.set(Mth.floor(x) + (i % 2 * 2 - 1) * (half + 1), Mth.floor(y), Mth.floor(z) + (i / 2 * 2 - 1) * (half + 1)))) return false;
        if (old != null) old.remove();
        add(LOCKS[site] = new Shutter(level, x, y, z, half, site, late));
        return true;
    }

    /** They roll up and are gone. */
    static void unlock(int site) {
        for (int i = 1; i < LOCKS.length; i++) {
            Shutter s = LOCKS[i];
            if (s == null || site != 0 && site != i || !s.live() || s.opening >= 0) continue;
            s.open();
            s.world().playLocalSound(s.px(), s.py() + 1, s.pz(), McvFog.sound("ult_shutter_open"), SoundSource.MASTER, 4, 1, false);
        }
    }

    static void forget() {
        FLARES.clear();
        CHARGES.clear();
        java.util.Arrays.fill(LOCKS, null);
    }

    static int mix(int a, int b, float f) {
        int r = (int) Mth.lerp(f, a >> 16 & 255, b >> 16 & 255), g = (int) Mth.lerp(f, a >> 8 & 255, b >> 8 & 255), bl = (int) Mth.lerp(f, a & 255, b & 255);
        return r << 16 | g << 8 | bl;
    }

    /** Both sides: the particle registry is compared when a player joins. */
    @EventBusSubscriber(modid = McvFog.MODID, bus = EventBusSubscriber.Bus.MOD)
    public static final class Type {
        static final SimpleParticleType ULT = new SimpleParticleType(true);

        @SubscribeEvent
        public static void register(RegisterEvent e) { e.register(Registries.PARTICLE_TYPE, McvFog.id("ult"), () -> ULT); }
    }

    @EventBusSubscriber(modid = McvFog.MODID, value = Dist.CLIENT, bus = EventBusSubscriber.Bus.MOD)
    public static final class Setup {
        /** The type only carries the sprites into the particle atlas; the particles are made here, never by /particle. */
        @SubscribeEvent
        public static void providers(RegisterParticleProvidersEvent e) {
            e.registerSpriteSet(Type.ULT, set -> {
                sprites = set;
                return (type, level, x, y, z, dx, dy, dz) -> null;
            });
        }
    }

    private UltimateFxWorld() {}
}
