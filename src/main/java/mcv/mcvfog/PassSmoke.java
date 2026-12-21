package mcv.mcvfog;

import com.mojang.brigadier.context.CommandContext;
import io.netty.buffer.ByteBuf;
import net.minecraft.client.Minecraft;
import net.minecraft.client.particle.Particle;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.commands.Commands;
import net.minecraft.core.particles.ParticleOptions;
import net.minecraft.core.particles.ParticleTypes;
import net.minecraft.core.particles.SimpleParticleType;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.network.chat.Component;
import net.minecraft.network.codec.ByteBufCodecs;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.util.RandomSource;
import net.minecraft.world.phys.Vec3;
import net.neoforged.api.distmarker.Dist;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.neoforge.client.event.ClientPlayerNetworkEvent;
import net.neoforged.neoforge.client.event.ClientTickEvent;
import net.neoforged.neoforge.event.RegisterCommandsEvent;
import net.neoforged.neoforge.event.entity.player.PlayerEvent;
import net.neoforged.neoforge.network.PacketDistributor;
import net.neoforged.neoforge.network.registration.PayloadRegistrar;
import org.joml.Vector3f;

import java.util.ArrayList;
import java.util.List;

/**
 * Thick black smoke of map 2: the cloud of the LR Tactical smoke grenade (particle lrtactical:smoke_cloud, 18 frames, light grey), tinted black.
 * The server keeps the sources and sends them; every client emits the particles itself each client tick (so slow motion slows the smoke too).
 * cloud: missile and RPG impacts, as dense as the grenade, gone after its ticks or at clearFilm. wreck: a thinner plume of a burning wreck that
 * lasts until clearAll (match end, reset). Late joiners get the plumes and the clouds still burning.
 * Without LR Tactical: vanilla campfire_signal_smoke, darkened.
 */
@EventBusSubscriber(modid = McvFog.MODID)
public final class PassSmoke {
    static final int CLOUD = 0, WRECK = 1, END_FILM = 2, OFF = 3, FIRE = 4;
    /** At most so many wreck plumes at once (the oldest goes). */
    static final int WRECKS_MAX = 8;

    /** kind, place, radius (cloud) or size (wreck), ticks left (cloud). */
    record Smoke(int kind, Vector3f at, float size, int ticks) implements CustomPacketPayload {
        static final Type<Smoke> TYPE = new Type<>(McvFog.id("pass_smoke"));
        static final StreamCodec<ByteBuf, Smoke> CODEC = StreamCodec.composite(ByteBufCodecs.VAR_INT, Smoke::kind, ByteBufCodecs.VECTOR3F, Smoke::at,
                ByteBufCodecs.FLOAT, Smoke::size, ByteBufCodecs.VAR_INT, Smoke::ticks, Smoke::new);
        @Override public Type<Smoke> type() { return TYPE; }
    }

    private static boolean registered;

    /** From PassFilm.register. */
    static void register(PayloadRegistrar r) {
        registered = true;
        r.playToClient(Smoke.TYPE, Smoke.CODEC, (p, ctx) -> ctx.enqueueWork(() -> Client.take(p)));
    }

    // ---------------------------------------------------------------- server

    /** end: server tick at which a cloud is over; wrecks: Integer.MAX_VALUE. */
    private record Source(Vec3 at, float size, int end) {}
    private static final List<Source> CLOUDS = new ArrayList<>(), WRECKS = new ArrayList<>(), FIRES = new ArrayList<>();

    /** Big thick black cloud for missile and RPG impacts: blocks sight like the grenade. radius in blocks (about 4..12), lasts ticks. */
    public static void cloud(MinecraftServer s, Vec3 at, float radius, int ticks) {
        int now = s.getTickCount();
        CLOUDS.removeIf(c -> c.end <= now);
        CLOUDS.add(new Source(at, radius, now + ticks));
        send(new Smoke(CLOUD, at.toVector3f(), radius, ticks));
    }

    /** Thinner lasting plume of a burning wreck (size about 1 = car, 2 = tank). Stays until clearAll. The same place twice: once. */
    public static void wreck(MinecraftServer s, Vec3 at, float size) {
        if (WRECKS.stream().anyMatch(w -> w.at.distanceToSqr(at) < 1)) return; // skip, pause and restarts call it again
        if (WRECKS.size() >= WRECKS_MAX) WRECKS.removeFirst(); // ponytail: the client keeps it until clearAll; fine for 8
        WRECKS.add(new Source(at, size, Integer.MAX_VALUE));
        send(new Smoke(WRECK, at.toVector3f(), size, 0));
    }

    /**
     * Flames with black smoke over them, for burning wrecks and impacts: flames in a disc of the radius (about 1 = car, 2..3 = truck or
     * crater), a smoke column rising from them. ticks > 0: burns out after so many ticks (and at clearFilm); ticks <= 0: burns until clearAll.
     * The same place twice: once.
     */
    public static void fire(MinecraftServer s, Vec3 at, float radius, int ticks) {
        int now = s.getTickCount();
        FIRES.removeIf(f -> f.end <= now);
        if (FIRES.stream().anyMatch(f -> f.at.distanceToSqr(at) < 1)) return;
        if (FIRES.size() >= WRECKS_MAX * 2) FIRES.removeFirst();
        FIRES.add(new Source(at, radius, ticks > 0 ? now + ticks : Integer.MAX_VALUE));
        send(new Smoke(FIRE, at.toVector3f(), radius, Math.max(0, ticks)));
    }

    /** The film is over: every cloud goes (its particles fade within 3 s), the wreck plumes stay. */
    public static void clearFilm(MinecraftServer s) {
        CLOUDS.clear();
        FIRES.removeIf(f -> f.end != Integer.MAX_VALUE);
        send(new Smoke(END_FILM, new Vector3f(), 0, 0));
    }

    /** Match end, reset, state pre/post, server stop: all smoke goes. */
    public static void clearAll(MinecraftServer s) {
        CLOUDS.clear();
        FIRES.clear();
        WRECKS.clear();
        send(new Smoke(OFF, new Vector3f(), 0, 0));
    }

    private static void send(Smoke p) {
        if (registered) PacketDistributor.sendToAllPlayers(p);
    }

    @SubscribeEvent
    public static void onLogin(PlayerEvent.PlayerLoggedInEvent e) {
        if (!registered || !(e.getEntity() instanceof ServerPlayer p)) return;
        int now = p.server.getTickCount();
        for (Source w : WRECKS) PacketDistributor.sendToPlayer(p, new Smoke(WRECK, w.at.toVector3f(), w.size, 0));
        for (Source c : CLOUDS) if (c.end > now) PacketDistributor.sendToPlayer(p, new Smoke(CLOUD, c.at.toVector3f(), c.size, c.end - now));
        for (Source f : FIRES)
            if (f.end > now) PacketDistributor.sendToPlayer(p, new Smoke(FIRE, f.at.toVector3f(), f.size, f.end == Integer.MAX_VALUE ? 0 : f.end - now));
    }

    @SubscribeEvent
    public static void onStopping(net.neoforged.neoforge.event.server.ServerStoppingEvent e) {
        CLOUDS.clear();
        FIRES.clear();
        WRECKS.clear();
    }

    // ---------------------------------------------------------------- test: /mcv cinematic pass_intro smoke test | film_end | clear

    @SubscribeEvent
    public static void onCommands(RegisterCommandsEvent e) {
        e.getDispatcher().register(Commands.literal("mcv").then(Commands.literal("cinematic").requires(s -> s.hasPermission(2))
                .then(Commands.literal("pass_intro").then(Commands.literal("smoke").requires(s -> s.hasPermission(2))
                        .then(Commands.literal("test").executes(PassSmoke::test))
                        .then(Commands.literal("fire").executes(PassSmoke::fireTest))
                        .then(Commands.literal("film_end").executes(c -> done(c, false)))
                        .then(Commands.literal("clear").executes(c -> done(c, true)))))));
    }

    /** A cloud (radius 7, 15 s) 16 blocks ahead and a wreck plume 10 blocks ahead on the left. */
    private static int test(CommandContext<CommandSourceStack> c) {
        ServerPlayer p = c.getSource().getPlayer();
        if (p == null) return 0;
        Vec3 ahead = Vec3.directionFromRotation(0, p.getYRot()), left = Vec3.directionFromRotation(0, p.getYRot() - 90);
        cloud(p.server, p.position().add(ahead.scale(16)), 7, 300);
        wreck(p.server, p.position().add(ahead.scale(10)).add(left.scale(6)), 1.5F);
        c.getSource().sendSuccess(() -> Component.literal("Smoke: cloud 16 ahead (15 s), wreck plume ahead left. Then: smoke film_end, smoke clear"
                + (registered ? "" : " (payload not registered: nothing to see)")), false);
        return 1;
    }

    /** A lasting fire (radius 2) 8 blocks ahead and a short one (radius 1, 10 s) 8 ahead on the right. */
    private static int fireTest(CommandContext<CommandSourceStack> c) {
        ServerPlayer p = c.getSource().getPlayer();
        if (p == null) return 0;
        Vec3 ahead = Vec3.directionFromRotation(0, p.getYRot()), right = Vec3.directionFromRotation(0, p.getYRot() + 90);
        fire(p.server, p.position().add(ahead.scale(8)), 2, 0);
        fire(p.server, p.position().add(ahead.scale(8)).add(right.scale(5)), 1, 200);
        c.getSource().sendSuccess(() -> Component.literal("Fire: lasting one ahead, 10 s one ahead right. Then: smoke clear"), false);
        return 1;
    }

    private static int done(CommandContext<CommandSourceStack> c, boolean all) {
        if (all) clearAll(c.getSource().getServer());
        else clearFilm(c.getSource().getServer());
        c.getSource().sendSuccess(() -> Component.literal(all ? "Smoke: all gone" : "Smoke: clouds gone, wreck plumes stay"), false);
        return 1;
    }

    private PassSmoke() {}

    // ---------------------------------------------------------------- client

    @EventBusSubscriber(modid = McvFog.MODID, value = Dist.CLIENT)
    static final class Client {
        /** Live smoke particles of all sources together: over it every source is thinned by the same share, and nothing new is made at it.
         *  LR grenade: 16 a tick x 20 ticks = 320 per grenade. */
        static final int CAP = 1200;
        /** Particles a tick of one cloud at most (radius 12+), and its life in ticks: alive per cloud = rate x life, at most 12 x 50 = 600. */
        static final int CLOUD_RATE = 12, CLOUD_LIFE = 40, WRECK_LIFE = 60;
        /** No particles for sources farther from the camera. */
        static final double FAR = 256;
        private static final ResourceLocation LR = ResourceLocation.parse("lrtactical:smoke_cloud");
        private static final List<Emitter> ON = new ArrayList<>();
        private static final List<Particle> LIVE = new ArrayList<>();
        private static final RandomSource R = RandomSource.create();

        private static final class Emitter {
            final Vec3 at;
            final float size;
            final boolean wreck, fire, lasting;
            int left;
            float carry; // part of a particle left from the last tick

            Emitter(Vec3 at, float size, boolean wreck, int left) { this(at, size, wreck, false, left); }

            Emitter(Vec3 at, float size, boolean wreck, boolean fire, int left) {
                this.at = at;
                this.size = size;
                this.wreck = wreck || fire;   // a fire smokes like a wreck plume
                this.fire = fire;
                this.lasting = wreck || fire && left <= 0;
                this.left = left;
            }
        }

        static void take(Smoke p) {
            switch (p.kind()) {
                case CLOUD -> ON.add(new Emitter(new Vec3(p.at()), Math.max(1, p.size()), false, p.ticks()));
                case WRECK -> {
                    Vec3 at = new Vec3(p.at());
                    if (ON.stream().noneMatch(e -> e.wreck && e.at.distanceToSqr(at) < 1)) ON.add(new Emitter(at, Math.max(0.5F, p.size()), true, 0));
                }
                case FIRE -> {
                    Vec3 at = new Vec3(p.at());
                    if (ON.stream().noneMatch(e -> e.fire && e.at.distanceToSqr(at) < 1)) ON.add(new Emitter(at, Math.max(0.5F, p.size()), false, true, p.ticks()));
                }
                case END_FILM -> ON.removeIf(e -> !e.lasting);
                default -> ON.clear();
            }
        }

        @SubscribeEvent
        public static void onTick(ClientTickEvent.Post e) {
            Minecraft mc = Minecraft.getInstance();
            if (mc.level == null) {
                ON.clear();
                LIVE.clear();
                return;
            }
            if (mc.isPaused()) return;
            LIVE.removeIf(pt -> !pt.isAlive());
            ON.removeIf(s -> !s.lasting && s.left-- <= 0);
            if (ON.isEmpty()) return;
            ParticleOptions type = type();
            Vec3 cam = mc.gameRenderer.getMainCamera().getPosition();
            // what all near sources want alive at once; over CAP every source gets the same share, so a new impact is as thick as the old ones
            float demand = 0;
            for (Emitter s : ON) if (s.at.distanceToSqr(cam) <= FAR * FAR) demand += rate(s) * (s.wreck ? WRECK_LIFE + 10 : CLOUD_LIFE + 10);
            float share = Math.min(1, CAP / Math.max(1, demand));
            for (Emitter s : ON) {
                if (s.at.distanceToSqr(cam) > FAR * FAR) continue;
                if (s.fire) flames(mc, s);
                s.carry = Math.min(s.carry + rate(s) * share, 2);
                for (; s.carry >= 1; s.carry--) {
                    if (LIVE.size() >= CAP) return;
                    if (s.wreck) plume(mc, type, s);
                    else puff(mc, type, s);
                }
            }
        }

        /** Particles a tick. Cloud: as many as the grenade per volume, with bigger quads; wreck: about 1.2 per tick per size. */
        private static float rate(Emitter s) { return s.wreck ? 1.2F * s.size : Math.min(CLOUD_RATE, 0.9F * s.size); }

        /** In a column: from a little under the impact up to 1.6 radius, widest low. */
        private static void puff(Minecraft mc, ParticleOptions type, Emitter s) {
            double r = s.size, a = R.nextDouble() * Math.PI * 2, d = Math.sqrt(R.nextDouble()) * r, h = Math.pow(R.nextDouble(), 0.8) * 1.6 * r - 0.2 * r;
            d *= 1 - 0.35 * Math.max(0, h) / (1.6 * r); // the top is narrower
            Vec3 p = s.at.add(Math.cos(a) * d, h, Math.sin(a) * d);
            spawn(mc, type, p, (R.nextDouble() - 0.5) * 0.03, 0.015 + R.nextDouble() * 0.025, (R.nextDouble() - 0.5) * 0.03,
                    CLOUD_LIFE + R.nextInt(20), 1.6F + 0.1F * s.size, 0.03F + R.nextFloat() * 0.06F);
        }

        /** Flames in a disc of the radius, low and dense in the middle, a spark now and then. Vanilla particles, short lived: not counted. */
        private static void flames(Minecraft mc, Emitter s) {
            int n = 1 + (int) (s.size * 1.5F);
            for (int i = 0; i < n; i++) {
                double a = R.nextDouble() * Math.PI * 2, d = Math.sqrt(R.nextDouble()) * s.size;
                Vec3 p = s.at.add(Math.cos(a) * d, 0.1 + R.nextDouble() * 0.5 * (1 - d / (s.size + 0.01)), Math.sin(a) * d);
                mc.particleEngine.createParticle(R.nextInt(3) == 0 ? ParticleTypes.SMALL_FLAME : ParticleTypes.FLAME, p.x, p.y, p.z,
                        (R.nextDouble() - 0.5) * 0.02, 0.02 + R.nextDouble() * 0.05, (R.nextDouble() - 0.5) * 0.02);
            }
            if (R.nextInt(12) == 0) mc.particleEngine.createParticle(ParticleTypes.LAVA, s.at.x, s.at.y + 0.3, s.at.z, 0, 0, 0);
        }

        /** A thin column that leans with the wind: 4 + 3 x size blocks high, thinner at the foot. */
        private static void plume(Minecraft mc, ParticleOptions type, Emitter s) {
            double top = 4 + 3 * s.size, h = Math.pow(R.nextDouble(), 1.3) * top, w = (0.3 + 0.6 * h / top) * s.size;
            Vec3 p = s.at.add((R.nextDouble() - 0.5) * w + h * 0.25, 0.5 + h, (R.nextDouble() - 0.5) * w + h * 0.08);
            spawn(mc, type, p, 0.01, 0.03 + R.nextDouble() * 0.03, 0.004, WRECK_LIFE + R.nextInt(20), 0.8F + 0.45F * s.size, 0.05F + R.nextFloat() * 0.08F);
        }

        private static void spawn(Minecraft mc, ParticleOptions type, Vec3 p, double dx, double dy, double dz, int life, float scale, float grey) {
            boolean lr = type != ParticleTypes.CAMPFIRE_SIGNAL_SMOKE;
            Particle pt = mc.particleEngine.createParticle(type, p.x, p.y, p.z, dx, dy, dz);
            if (pt == null) return;
            pt.setLifetime(lr ? life : life * 2); // LR: its 18 frames follow the age, so a longer life is a slower, denser puff
            pt.scale(lr ? scale : scale * 0.5F);  // campfire smoke is already 3x
            pt.setColor(grey, grey, grey);
            LIVE.add(pt);
        }

        private static ParticleOptions type() {
            return BuiltInRegistries.PARTICLE_TYPE.get(LR) instanceof SimpleParticleType t ? t : ParticleTypes.CAMPFIRE_SIGNAL_SMOKE;
        }

        @SubscribeEvent
        public static void onLogout(ClientPlayerNetworkEvent.LoggingOut e) {
            ON.clear();
            LIVE.clear();
        }
    }
}
