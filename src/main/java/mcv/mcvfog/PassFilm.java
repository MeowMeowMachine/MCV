package mcv.mcvfog;

import com.mojang.brigadier.builder.LiteralArgumentBuilder;
import com.mojang.brigadier.exceptions.CommandSyntaxException;
import com.mojang.logging.LogUtils;
import io.netty.buffer.ByteBuf;
import mcv.mcvfog.actor.Actor;
import mcv.mcvfog.actor.Stage;
import mcv.mcvfog.actor.Vehicle;
import mcv.mcvfog.mixin.ChunkMapAccess;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.commands.Commands;
import net.minecraft.commands.arguments.blocks.BlockStateParser;
import net.minecraft.core.BlockPos;
import net.minecraft.core.particles.ParticleOptions;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.core.registries.Registries;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.IntArrayTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.nbt.LongArrayTag;
import net.minecraft.nbt.NbtIo;
import net.minecraft.nbt.NbtUtils;
import net.minecraft.nbt.Tag;
import net.minecraft.nbt.TagParser;
import net.minecraft.network.chat.Component;
import net.minecraft.network.codec.ByteBufCodecs;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.network.protocol.game.ClientboundSetCarriedItemPacket;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ChunkTrackingView;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.level.TicketType;
import net.minecraft.util.Mth;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.ai.attributes.Attributes;
import net.minecraft.world.entity.item.FallingBlockEntity;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.storage.LevelResource;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.neoforge.event.RegisterCommandsEvent;
import net.neoforged.neoforge.event.entity.living.LivingIncomingDamageEvent;
import net.neoforged.neoforge.event.entity.player.PlayerEvent;
import net.neoforged.neoforge.event.server.ServerStartedEvent;
import net.neoforged.neoforge.event.server.ServerStoppingEvent;
import net.neoforged.neoforge.event.tick.ServerTickEvent;
import net.neoforged.neoforge.network.PacketDistributor;
import net.neoforged.neoforge.network.registration.PayloadRegistrar;
import org.joml.Vector3f;
import org.slf4j.Logger;

import java.io.DataInputStream;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.Deque;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.function.Predicate;
import java.util.zip.GZIPInputStream;

/**
 * Films of map 2 "Pass" (key alpine_pass): the intro (PassIntro) and the three round endings (PassEnding). One film at a time, one clock on the server.
 * The picture, the sound, the slow motion and the handover are drawn by IntroClient: this class sends it the same packets the Duomo intro sends
 * (Intro.Film, Intro.Shot, Intro.Play), without the TEXTS flag. PassIntroClient adds only the "MISSION STATUS: ACTIVE" line.
 * Here: viewers, frozen and hidden bodies, chunks for the cameras, skip, pause, stop, logout, late join, blocks the films change (with a file that
 * puts them back after a crash), the parked vehicles of the map, the triggers in a match and the test commands.
 * Places: docs/plan_map2/ANCHORS.md, local coordinates from the anchor of the map (Maps.origin "alpine_pass").
 */
@EventBusSubscriber(modid = McvFog.MODID)
public final class PassFilm {
    private static final Logger LOG = LogUtils.getLogger();
    static final String KEY = "alpine_pass";

    /** What a film does; the engine does the rest. Ticks from 0 (first picture). */
    interface Script {
        String name();
        /** The film ends after this tick. */
        int length();
        /** Black wait: true when the world is ready (blocks put back to the state before the ambush, and so on). Called every tick of the wait. */
        default boolean prepare() { return true; }
        /** Clock 0, before play(0). */
        void cast();
        void play(int clock);
        /** Every way out: whole = to the end state (end, skip, pause), else the world as before (match stopped). Called once. */
        void done(boolean whole);
        /** Camera and the place it looks at, in pairs: the chunks the film needs. Local coordinates. */
        List<Vec3[]> views();
        /** Bodies go to the middle of the set (intro), or stay where they are (endings). */
        default boolean moveBodies() { return false; }
        /** Longest black wait for the chunks, ticks. */
        default int load() { return LOAD; }
        /** Still running in a match, else the film is stopped. */
        boolean valid();
    }

    // ---------------------------------------------------------------- the status line (PassIntroClient)

    /** The line "MISSION STATUS: ACTIVE" decodes and is complete in so many ticks; 0 = gone. */
    record Status(int ticks) implements CustomPacketPayload {
        static final Type<Status> TYPE = new Type<>(McvFog.id("pass_status"));
        static final StreamCodec<ByteBuf, Status> CODEC = ByteBufCodecs.VAR_INT.map(Status::new, Status::ticks);
        @Override public Type<Status> type() { return TYPE; }
    }

    /** Text track of the intro (PassIntroClient): film clock (-1: off), ticks of the main timer at the handover (the buy time), side. */
    record Track(int clock, int main, boolean t) implements CustomPacketPayload {
        static final Type<Track> TYPE = new Type<>(McvFog.id("pass_track"));
        static final StreamCodec<ByteBuf, Track> CODEC = StreamCodec.composite(ByteBufCodecs.VAR_INT, Track::clock, ByteBufCodecs.VAR_INT, Track::main, ByteBufCodecs.BOOL, Track::t, Track::new);
        @Override public Type<Track> type() { return TYPE; }
    }

    /**
     * A TaCZ gun effect on an actor (PassGunsClient): sound = a key of the gun's display sounds ("shoot_3p", "reload_tactical", "bolt", "draw";
     * "" none), heard from the camera up to range blocks; flash = TaCZ's third-person muzzle flash and the GunFireEvent of the shot.
     */
    record Gun(int entity, String sound, float range, boolean flash) implements CustomPacketPayload {
        static final Type<Gun> TYPE = new Type<>(McvFog.id("pass_gun"));
        static final StreamCodec<ByteBuf, Gun> CODEC = StreamCodec.composite(ByteBufCodecs.VAR_INT, Gun::entity, ByteBufCodecs.STRING_UTF8, Gun::sound,
                ByteBufCodecs.FLOAT, Gun::range, ByteBufCodecs.BOOL, Gun::flash, Gun::new);
        @Override public Type<Gun> type() { return TYPE; }
    }

    /** The gun in the actor's hand fires (or reloads, racks ...) for every viewer. */
    static void gun(Entity a, String sound, float range, boolean flash) {
        if (!registered || a == null) return;
        Gun g = new Gun(a.getId(), sound, range, flash);
        for (ServerPlayer p : viewers()) PacketDistributor.sendToPlayer(p, g);
    }

    /** One line in McvFog.registerPayloads. */
    static void register(PayloadRegistrar r) {
        registered = true;
        SiteGlow.register(r); // bomb site outlines of every map
        PassSmoke.register(r); // black smoke of impacts and wrecks
        r.playToClient(Status.TYPE, Status.CODEC, (p, ctx) -> ctx.enqueueWork(() -> PassIntroClient.status(p.ticks())));
        r.playToClient(Track.TYPE, Track.CODEC, (p, ctx) -> ctx.enqueueWork(() -> PassIntroClient.track(p.clock(), p.main(), p.t())));
        r.playToClient(Gun.TYPE, Gun.CODEC, (p, ctx) -> ctx.enqueueWork(() -> PassGunsClient.gun(p)));
    }

    /** Clock of the text track to every viewer, with the side (role, else team). Sent now and then: the client counts on by itself. */
    static void track(int c) {
        if (!registered || level == null) return;
        int main = buyTicks(level.getServer());
        for (ServerPlayer p : viewers()) {
            Role r = ROLES.get(p.getUUID());
            PacketDistributor.sendToPlayer(p, new Track(c, main, r != null ? r.t : isT(p)));
        }
    }

    /** The film hands over to the buy phase of round 1: its length from the match settings, score #buy (match/config), else storage mcv:game cfg.buy, else 1:30. */
    static int buyTicks(MinecraftServer server) {
        int r = Loot.score("mcv.game", "#buy", 0);
        if (r <= 0) r = server.getCommandStorage().get(ResourceLocation.fromNamespaceAndPath("mcv", "game")).getCompound("cfg").getInt("buy");
        return r > 0 ? r : 1800;
    }

    // ---------------------------------------------------------------- places

    private static BlockPos origin;

    /** Local map coordinates to the world. */
    static Vec3 at(double x, double y, double z) { return new Vec3(origin.getX() + x, origin.getY() + y, origin.getZ() + z); }

    static Vec3 at(Vec3 local) { return at(local.x, local.y, local.z); }

    static Vector3f v(double x, double y, double z) { return at(x, y, z).toVector3f(); }

    /** Top of the ground (feet) at a local place, world y. */
    static double ground(double x, double z) { return ground(x, 80, z); }

    /** First floor at or under local y from (barriers and plants do not count). */
    static double ground(double x, double fromY, double z) {
        Vec3 w = at(x, fromY, z);
        BlockPos.MutableBlockPos p = new BlockPos.MutableBlockPos(Mth.floor(w.x), Mth.floor(w.y), Mth.floor(w.z));
        for (int i = 0; i < 80; i++, p.move(0, -1, 0)) {
            BlockState s = level.getBlockState(p);
            if (s.blocksMotion() && !s.is(Blocks.BARRIER)) return p.getY() + s.getCollisionShape(level, p).max(net.minecraft.core.Direction.Axis.Y);
        }
        return origin.getY() + 41;
    }

    /** Local place on the ground. */
    static Vec3 onGround(double x, double z) { Vec3 w = at(x, 0, z); return new Vec3(w.x, ground(x, z), w.z); }

    static float yaw(Vec3 from, Vec3 to) { return (float) Math.toDegrees(Math.atan2(from.x - to.x, to.z - from.z)); }

    // ---------------------------------------------------------------- state

    private static final TicketType<String> TICKET = TicketType.create("mcvfog_pass", Comparator.<String>naturalOrder());
    static final int LOAD = 200, SETTLE = 20;
    private static final ResourceLocation FREEZE = ResourceLocation.parse("mcv:freeze");
    private static final double[] MIDDLE = {313.5, 205.5};          // where hidden bodies wait in the intro: entity tracking reaches the whole set

    /** A real player in the film. actor null: no double (late, or more than PassIntro.MAIN of the side). home: place and yaw at the handover. */
    static final class Role {
        final boolean t;
        final int place;
        final ServerPlayer skin;
        Actor actor;
        Vec3 home;
        float yaw;

        Role(boolean t, int place, ServerPlayer skin, Vec3 home, float yaw) {
            this.t = t;
            this.place = place;
            this.skin = skin;
            this.home = home;
            this.yaw = yaw;
        }
    }

    private static final class View {
        final Role role;
        final int slot;
        Vec3 body, entry;
        Intro.Sight sight;

        View(Role role, int slot) {
            this.role = role;
            this.slot = slot;
        }
    }

    private record Loop(Intro.Play play, int from) {}

    private static boolean on, ready, match;
    private static Script script;
    static int clock;
    private static int waited, slots;
    static ServerPlayer tester;
    static ServerLevel level;
    static final List<Role> CAST = new ArrayList<>();
    private static final Map<UUID, Role> ROLES = new LinkedHashMap<>();
    private static final Map<UUID, View> IN = new LinkedHashMap<>();
    private static final Set<ChunkPos> CHUNKS = new HashSet<>();
    private static final List<Loop> LOOPS = new ArrayList<>();
    private static Intro.Sight sight;
    private static Intro.Shot last;
    /** Displays and other entities of the film: gone at the end. */
    private static final List<Entity> PROPS = new ArrayList<>();

    /** A film of map 2 runs (for Afk, Killcam, Ultimate: like Intro.on()). */
    public static boolean on() { return on; }

    static boolean testing() { return tester != null; }

    // ---------------------------------------------------------------- start

    /** False: the map is not placed, a match or another film runs. */
    static boolean begin(MinecraftServer server, Script s, ServerPlayer test) {
        BlockPos o = Maps.origin(server, KEY);
        if (o == null || Intro.on() || Cinematic.testing() || on && test != null || !QUEUE.isEmpty()) return false; // blocks of the last film still going back
        if (on) close(server, false);
        origin = o;
        level = server.overworld();
        script = s;
        tester = test;
        match = test == null;
        clock = Intro.WAIT;
        waited = slots = 0;
        ready = false;
        Set<ChunkPos> seen = new HashSet<>();
        for (Vec3[] v : s.views()) look(seen, at(v[0]), at(v[1]));
        ChunkPos mid = new ChunkPos(BlockPos.containing(at(MIDDLE[0], 0, MIDDLE[1])));
        for (int x = -2; x <= 2; x++) for (int z = -2; z <= 2; z++) seen.add(new ChunkPos(mid.x + x, mid.z + z));
        CHUNKS.addAll(seen);
        for (ChunkPos c : CHUNKS) level.getChunkSource().addRegionTicket(TICKET, c, 2, "pass");
        sight = new Intro.Sight(mid, Set.copyOf(seen));
        on = true;
        LOG.info("mcvfog: film {} begins{}", s.name(), test == null ? "" : " (test)");
        return true;
    }

    /** A role for a real player; t from the team. */
    static Role role(ServerPlayer p, boolean t, int place) {
        Role r = new Role(t, place, p, p.position(), p.getYRot());
        ROLES.put(p.getUUID(), r);
        CAST.add(r);
        return r;
    }

    /** Side of a viewer in the film: its role, else its team (PassIntro frame 17: per viewer the other team first). */
    static boolean side(ServerPlayer p) { Role r = ROLES.get(p.getUUID()); return r != null ? r.t : isT(p); }

    static boolean isT(ServerPlayer p) { return p.getTeam() != null && p.getTeam().getName().equals("mcv.t"); }

    static List<ServerPlayer> players(MinecraftServer server) {
        return server.getPlayerList().getPlayers().stream().filter(p -> p.getTags().contains("mcv.player")).sorted(Comparator.comparing(ServerPlayer::getScoreboardName)).toList();
    }

    // ---------------------------------------------------------------- every tick

    private static int lastState, lastTimer, blown, resetRound;
    private static boolean lastRunning;

    @SubscribeEvent
    public static void onTick(ServerTickEvent.Post e) {
        MinecraftServer server = e.getServer();
        blocks(server);
        if (on) {
            try {
                step(server);
            } catch (RuntimeException ex) {
                LOG.error("mcvfog: the film of map 2 broke off", ex);
                finish(server);
            }
        }
        watch(server);
        PassEnding.after(server);
    }

    /** Match triggers: intro by round/start (match()), the endings by the scores of the round. Clean up between rounds and after a match. */
    private static void watch(MinecraftServer server) {
        boolean running = Loot.matchRunning();
        int state = Loot.score("mcv.game", "#state"), timer = Loot.score("mcv.game", "#timer"), round = Loot.score("mcv.game", "#round");
        CompoundTag game = server.getCommandStorage().get(Maps.GAME);
        boolean here = running && game.getString("map").equals(KEY);
        if (running != lastRunning) {
            PassEnding.reset(server); // a test before, or the match is over: everything back
            PassSmoke.clearAll(server); // bodies and wreck smoke of the intro stay for the rounds, not after the match
            PassBodies.clearAll(server);
            if (!on) unparkAll(server); // the intro of round 1 parks its own
            if (preview) { undoAll(); preview = false; } // state pre was left on
        }
        if (here && !on && server.getTickCount() % 20 == 0 && parkedPass().isEmpty() && placed(server) && QUEUE.isEmpty()) PassIntro.playState(); // any mode, after a restart
        if (here && !on) {
            if (state == 3 && timer <= -Cinematic.BLAST && blown == 0) blown = Math.max(1, Loot.score("mcv.game", "#site"));
            boolean defuse = game.getString("mode").equals("defuse"); // endings only in Bomb Defuse
            if (defuse && state == 4 && lastState == 3 && blown > 0) PassEnding.match(server, blown == 2 ? PassEnding.Kind.B : PassEnding.Kind.A);
            else if (defuse && state == 4 && lastState == 2 && lastTimer <= 20 && Loot.score("mcv.game", "#t_alive") > 0 && ctWon(server)) PassEnding.match(server, PassEnding.Kind.TIME);
            else if (defuse && state == 4 && lastState == 2 && Loot.score("mcv.game", "#won") == 2 && Loot.score("mcv.game", "#ct_alive") == 0
                    && Loot.score("mcv.game", "#t_alive") > 0) PassEnding.match(server, PassEnding.Kind.ELIM); // T killed every CT, no plant (round/win_t)
            else if (defuse && state == 4 && lastState == 2 && Loot.score("mcv.game", "#won") == 1 && Loot.score("mcv.game", "#t_alive") == 0
                    && Loot.score("mcv.game", "#ct_alive") > 0) PassEnding.match(server, PassEnding.Kind.CT_ELIM); // CT killed every T, no plant (round/win_ct)
            if (state == 1 && round != resetRound) { // next round: bridge and MLRS are whole again
                PassEnding.reset(server);
                resetRound = round;
            }
        }
        if (state != 3) blown = 0;
        lastRunning = running;
        lastState = state;
        lastTimer = timer;
    }

    private static boolean ctWon(MinecraftServer server) {
        return server.getPlayerList().getPlayers().stream().anyMatch(p -> p.getTags().contains("mcv.won") && !isT(p));
    }

    private static void step(MinecraftServer server) {
        if (tester != null ? Loot.matchRunning() || tester.hasDisconnected() : !Loot.matchRunning() || !script.valid()) {
            close(server, false);
            return;
        }
        if (match && Admin.paused()) { // the round stands still, with everybody at the right place
            finish(server);
            return;
        }
        if (match && script instanceof PassIntro) Loot.setScore("mcv.game", "#timer", Loot.score("mcv.game", "#buy")); // the buy phase waits for the film, as in Intro
        for (ServerPlayer p : List.copyOf(server.getPlayerList().getPlayers())) {
            boolean in = tester != null ? p.getUUID().equals(tester.getUUID()) : Kills.sees(p);
            View v = IN.get(p.getUUID());
            if (in) {
                if (v == null) v = join(p);
                if (!on) return;
                keep(p, v);
                look(p, v);
            } else if (v != null) {
                IN.remove(p.getUUID());
                back(p, v, false);
                Skip.remove(p);
                if (!on) return;
            }
        }
        List<ServerPlayer> all = online(server);
        if (all.isEmpty()) {
            finish(server);
            return;
        }
        if (!Skip.running()) Skip.start(script.name(), all, () -> finish(server));
        if (clock == Intro.WAIT) {
            boolean world = script.prepare() && QUEUE.isEmpty();
            boolean quick = script.load() < LOAD;                     // endings: the round end lasts only 200 ticks
            if (!ready && ++waited < script.load() && (waited < (quick ? 2 : 10) || !world || !CHUNKS.stream().allMatch(c -> level.isPositionEntityTicking(c.getWorldPosition())) || !sent(all))) return;
            if (!ready) waited = 0;
            ready = true;
            if (waited++ < (quick ? 0 : SETTLE)) return;
            clock = 0;
            script.cast();
            for (ServerPlayer p : all) PacketDistributor.sendToPlayer(p, film());
        } else clock++;
        script.play(clock);
        if (clock >= script.length()) finish(server);
    }

    /** Clients get Intro.Film: black until the first shot, and room for the chunks. The numbers for the text are not shown (no TEXTS). */
    private static Intro.Film film() { return new Intro.Film(clock, 0, 0); }

    private static List<ServerPlayer> online(MinecraftServer server) {
        return server.getPlayerList().getPlayers().stream().filter(p -> IN.containsKey(p.getUUID())).toList();
    }

    static List<ServerPlayer> viewers() { return level == null ? List.of() : online(level.getServer()); }

    private static View join(ServerPlayer p) {
        View v = new View(ROLES.get(p.getUUID()), slots++);
        v.entry = p.position();
        IN.put(p.getUUID(), v);
        PacketDistributor.sendToPlayer(p, film());
        if (last != null) PacketDistributor.sendToPlayer(p, last);
        for (Loop l : LOOPS) { // late: music and engines that run already
            Intro.Play s = l.play;
            int left = s.ticks() < 0 ? -1 : l.from + s.ticks() - clock;
            if (s.ticks() < 0 || left > 0) PacketDistributor.sendToPlayer(p, new Intro.Play(s.name(), left, s.loop(), s.on(), s.at(), s.fade()));
        }
        if (Skip.running()) Skip.add(p);
        else Skip.start(script.name(), List.of(p), () -> finish(p.server));
        return v;
    }

    /** Frozen, no shop, the body where it belongs. Every tick: relog, respawn and the rules of the round change these. */
    private static void keep(ServerPlayer p, View v) {
        if (p.containerMenu != p.inventoryMenu) p.closeContainer();
        p.removeTag("mcv.shopping");
        if (!p.isSpectator() && p.isAlive() && !p.getAttribute(Attributes.MOVEMENT_SPEED).hasModifier(FREEZE)) Admin.freeze(p);
        if (!script.moveBodies() || p.isSpectator() || !p.isAlive()) return;
        boolean home = v.role != null && clock >= PassIntro.FLY;
        Vec3 to = home ? v.role.home : middle(v.slot);
        if (to == null || to.equals(v.body) && p.level() == level && p.position().distanceToSqr(to) < 9) return;
        v.body = to;
        if (!home) {
            if (level.isLoaded(BlockPos.containing(to))) p.teleportTo(level, to.x, to.y, to.z, 180, 0);
            return;
        }
        p.teleportTo(level, to.x, to.y, to.z, v.role.yaw, 0);
        pistol(p);
        Vector3f from = last == null ? to.toVector3f() : last.from();
        Vector3f look = last == null ? to.toVector3f() : last.look();
        PacketDistributor.sendToPlayer(p, new Intro.Shot(from, from, look, last == null ? 70 : last.fovTo(), 0, PassIntro.HOMEWARD, -1, -1, 0, Intro.HOME));
    }

    /** Where a hidden body waits: on the ground in the middle of the set, a step apart. */
    private static Vec3 middle(int slot) {
        double x = MIDDLE[0] + slot % 4 * 1.5, z = MIDDLE[1] + slot / 4 % 6 * 1.5;
        return onGround(x, z);
    }

    /** Round 1: the own pistol in the hand, like the double at the handover. */
    private static void pistol(ServerPlayer p) {
        for (int i = 0; tester == null && i < 9; i++) if (isPistol(p.getInventory().getItem(i))) {
            p.getInventory().selected = i;
            p.connection.send(new ClientboundSetCarriedItemPacket(i));
            return;
        }
    }

    static boolean isPistol(ItemStack s) { return Kit.isGun(s) && Shop.category(level.getServer(), Kit.data(s).getString("GunId")).equals("pistol"); }

    /** The pistol of the player (match), or the free one of the side (test). */
    static ItemStack pistolOf(Role r) {
        if (tester == null) for (ItemStack s : r.skin.getInventory().items) if (isPistol(s)) return s;
        return gun(r.t ? "tacz:p320" : "tacz:glock_17");
    }

    static ItemStack gun(String id) { return Shop.gunStack(level.getServer(), id); }

    /** Every watcher in the film's level has got the film's chunks on his client (not only loaded on the server): no grey void in the first shot. */
    private static boolean sent(List<ServerPlayer> all) {
        for (ServerPlayer p : all) {
            if (p.level() != level) continue;
            for (ChunkPos c : CHUNKS)
                if (p.getChunkTrackingView().contains(c) && (level.getChunkSource().chunkMap.getChunkToSend(c.toLong()) == null || p.connection.chunkSender.isPending(c.toLong())))
                    return false;
        }
        return true;
    }

    /** For ChunkSightMixin, like Intro.sight. Null: the chunks around the body. */
    public static Intro.Sight sight(ServerPlayer p, ServerLevel in) {
        View v = on && in == level ? IN.get(p.getUUID()) : null;
        return v == null ? null : v.sight;
    }

    /** For ChunkSightMixin, like Intro.room: the client makes room for the chunks. */
    public static void room(ServerPlayer p) { PacketDistributor.sendToPlayer(p, film()); }

    private static void look(ServerPlayer p, View v) {
        if (p.level() != level || v.sight != null) return;
        Set<ChunkPos> seen = new HashSet<>(sight.chunks());
        ChunkTrackingView.of(p.chunkPosition(), p.server.getPlayerList().getViewDistance()).forEach(seen::add); // where the body stands: the handover
        v.sight = new Intro.Sight(sight.center(), seen);
        chunks(p);
    }

    private static void chunks(ServerPlayer p) { ((ChunkMapAccess) p.serverLevel().getChunkSource().chunkMap).mcvfog$update(p); }

    /** 60 degrees to both sides of the view, Intro.REACH chunks deep, one more at the edges. */
    private static void look(Set<ChunkPos> out, Vec3 from, Vec3 to) {
        double a = Math.atan2(to.z - from.z, to.x - from.x);
        ChunkPos c = new ChunkPos(BlockPos.containing(from));
        int reach = Intro.REACH;
        for (int x = c.x - reach - 2; x <= c.x + reach + 2; x++) for (int z = c.z - reach - 2; z <= c.z + reach + 2; z++) {
            double dx = x + 0.5 - from.x / 16, dz = z + 0.5 - from.z / 16, d = Math.hypot(dx, dz), side = Math.abs(Math.IEEEremainder(Math.atan2(dz, dx) - a, 2 * Math.PI));
            if (d < 3 || d < reach + 1.7 && side < Math.PI / 3 + 1.6 / d) out.add(new ChunkPos(x, z));
        }
    }

    // ---------------------------------------------------------------- what the scripts send

    static void send(Intro.Shot s) {
        last = s;
        for (ServerPlayer p : viewers()) PacketDistributor.sendToPlayer(p, s);
    }

    /** Fixed camera, slow push from -> to, looking at look (local). */
    static void shot(double[] from, double[] to, double[] look, float fov, int ticks, float rumble, int flags) {
        send(new Intro.Shot(v(from[0], from[1], from[2]), v(to[0], to[1], to[2]), v(look[0], look[1], look[2]), fov, fov - 3, ticks, -1, -1, rumble, flags));
    }

    /** Camera from -> to that follows an entity. */
    static void follow(double[] from, double[] to, Entity e, float fov, int ticks, float rumble, int flags) {
        Vec3 l = e.position();
        send(new Intro.Shot(v(from[0], from[1], from[2]), v(to[0], to[1], to[2]), l.toVector3f(), fov, fov - 2, ticks, -1, e.getId(), rumble, flags));
    }

    /** Camera in an entity: from, to and look are (left, up, front) of it. */
    static void inside(Entity e, Vector3f from, Vector3f to, Vector3f look, float fov, int ticks, float rumble, int flags) {
        send(new Intro.Shot(from, to, look, fov, fov - 2, ticks, e.getId(), -1, rumble, flags));
    }

    /** A curve: camera and look in turns (local), eased. */
    static void way(double[][] pts, float fov, int ticks, int flags) {
        List<Vector3f> w = new ArrayList<>();
        for (double[] q : pts) w.add(v(q[0], q[1], q[2]));
        send(new Intro.Shot(w.getFirst(), w.get(w.size() - 2), w.get(1), fov, fov, ticks, -1, -1, 0, flags, w));
    }

    /** A sound everybody hears in the ears (music, rumble). ticks: as in Intro.Play (-1 music: until the end, with a slow fade). */
    static void sound(String name, int ticks, boolean loop, int fade) {
        play(new Intro.Play(name, ticks, loop, Intro.NOBODY, new Vector3f(), fade), loop || ticks != 0);
    }

    /** At an entity (vehicle, double), heard from the camera. */
    static void sound(String name, Entity on, int ticks, boolean loop) {
        if (on != null) play(new Intro.Play(name, ticks, loop, on.getId(), new Vector3f(), 3), loop);
    }

    /** At a place (world). */
    static void sound(String name, Vec3 at) { play(new Intro.Play(name, 0, false, Intro.PLACE, at.toVector3f(), 3), false); }

    private static void play(Intro.Play s, boolean keep) {
        if (keep) LOOPS.add(new Loop(s, clock));
        for (ServerPlayer p : viewers()) PacketDistributor.sendToPlayer(p, s);
    }

    /** Particles for every viewer, also far from the body. */
    static void fx(ParticleOptions type, Vec3 at, int count, double spread, double speed) {
        for (ServerPlayer p : level.getServer().getPlayerList().getPlayers())
            if (p.level() == level && (IN.containsKey(p.getUUID()) || p.position().distanceToSqr(at) < 160 * 160))
                level.sendParticles(p, type, true, at.x, at.y, at.z, count, spread, spread * 0.6, spread, speed);
    }

    /** A line of particles (laser, smoke trail). */
    static void line(ParticleOptions type, Vec3 from, Vec3 to, double step) {
        double d = from.distanceTo(to);
        for (double s = 0; s < d; s += step) fx(type, from.lerp(to, s / d), 1, 0, 0);
    }

    static void shake(float strength, int ticks) {
        for (ServerPlayer p : viewers()) PacketDistributor.sendToPlayer(p, new McvFog.Shake(strength, ticks, false));
    }

    private static boolean registered;                              // until the coordinator line is in McvFog: no status line, no crash

    static void status(int ticks) {
        if (registered) for (ServerPlayer p : viewers()) PacketDistributor.sendToPlayer(p, new Status(ticks));
    }

    /** A display entity of the film from SNBT without the id, gone at the end. kind: block_display, item_display, text_display. */
    static Entity prop(String kind, String snbt, Vec3 at, float yaw, float pitch) {
        try {
            CompoundTag tag = TagParser.parseTag(snbt);
            tag.putString("id", "minecraft:" + kind);
            Entity e = EntityType.loadEntityRecursive(tag, level, x -> x);
            if (e == null) return null;
            e.moveTo(at.x, at.y, at.z, yaw, pitch);
            level.addFreshEntity(e);
            PROPS.add(e);
            return e;
        } catch (CommandSyntaxException ex) {
            LOG.error("mcvfog: bad prop {}", snbt, ex);
            return null;
        }
    }

    static void clearProps() {
        PROPS.forEach(Entity::discard);
        PROPS.clear();
    }

    /** A vehicle of map 2 by its id (pass_tank, pass_ac130 ...). Null and one log line: not registered yet. */
    static Vehicle vehicle(String id, Vec3 at, float yaw) {
        for (Vehicle.Type t : Vehicle.Type.values()) if (t.id.equals(id)) return Stage.spawnVehicle(t, level, at, yaw);
        if (MISSING.add(id)) LOG.warn("mcvfog: vehicle {} is not registered yet, the film goes on without it", id);
        return null;
    }

    private static final Set<String> MISSING = new HashSet<>();

    static Vehicle.Type kind(String id) {
        for (Vehicle.Type t : Vehicle.Type.values()) if (t.id.equals(id)) return t;
        return null;
    }

    /** Steve NPC: one skin field each (default Steve), a profile without textures whose UUID gives the wide Steve skin. */
    static Actor npc(int i, String skin, Vec3 at, float yaw) {
        var profile = steve(i);
        if (!skin.isEmpty()) profile.getProperties().put("textures", new com.mojang.authlib.properties.Property("textures", skin));
        return Stage.spawnActor(level, profile, at, yaw);
    }

    /** DefaultPlayerSkin.get(uuid) = skins[floorMod(uuid.hashCode(), 18)]; 15 = wide Steve. hashCode of UUID(0, n) is n for small n. */
    static com.mojang.authlib.GameProfile steve(int i) {
        return new com.mojang.authlib.GameProfile(new UUID(0, 15 + 18L * (i + 1)), "Soldier");
    }

    /** A double of a real player in the level of the film. */
    static Actor twin(ServerPlayer p, Vec3 at, float yaw) { return Stage.spawnActor(level, p.getGameProfile(), at, yaw).dress(p); }

    // ---------------------------------------------------------------- end

    static void finish(MinecraftServer server) {
        if (!on) return;
        boolean intro = script instanceof PassIntro, m = match;
        close(server, true);
        if (m && intro) players(server).stream().findFirst().ifPresent(p -> McvFog.function(p, "intro/buy"));
    }

    private static void close(MinecraftServer server, boolean home) {
        on = false;
        Skip.stop();
        try {
            script.done(home);
        } catch (RuntimeException e) {
            LOG.error("mcvfog: end state of {} failed", script.name(), e);
        }
        for (ServerPlayer p : online(server)) back(p, IN.get(p.getUUID()), home);
        if (script instanceof PassIntro) track(-1);
        if (clock < PassIntro.PING) status(0); // cut short: the line goes; after the ping it stays over the handover
        IN.clear();
        ROLES.clear();
        CAST.clear();
        LOOPS.clear();
        Stage.clear();
        clearProps();
        for (ChunkPos c : CHUNKS) level.getChunkSource().removeRegionTicket(TICKET, c, 2, "pass");
        CHUNKS.clear();
        sight = null;
        tester = null;
        last = null;
    }

    private static void back(ServerPlayer p, View v, boolean home) {
        if (v.role != null && script.moveBodies() && !p.isSpectator() && v.role.home != null) {
            Vec3 h = v.role.home;
            p.teleportTo(level, h.x, h.y, h.z, v.role.yaw, 0);
        } else if (v.role == null && script.moveBodies() && !p.isSpectator() && v.entry != null) p.teleportTo(level, v.entry.x, v.entry.y, v.entry.z, p.getYRot(), 0); // watched without a double
        thaw(p);
        v.sight = null;
        chunks(p);
        PacketDistributor.sendToPlayer(p, new Intro.Film(Intro.OVER, 0, 0));
        PacketDistributor.sendToPlayer(p, new McvFog.Inside(p.getTags().contains("mcv.inside")));
    }

    private static void thaw(ServerPlayer p) {
        boolean stay = Admin.paused() || Loot.score("mcv.game", "#freeze") == 1 || Loot.score("mcv.game", "#state") == 1 && Loot.score("mcv.game", "#ladder") == 1;
        if (!stay) Admin.unfreeze(p);
    }

    @SubscribeEvent
    public static void onLogout(PlayerEvent.PlayerLoggedOutEvent e) {
        if (!(e.getEntity() instanceof ServerPlayer p)) return;
        View v = IN.remove(p.getUUID());
        if (v == null) return;
        if (v.role != null && script.moveBodies() && v.role.home != null && !p.isSpectator() && p.level() == level) p.moveTo(v.role.home.x, v.role.home.y, v.role.home.z, v.role.yaw, 0);
        if (match && v.role != null && script instanceof PassIntro) p.addTag("mcv.shopping"); // back after the film: the buy phase runs
        thaw(p);
    }

    /** No real damage while the film runs (the shots of the film are pictures only). */
    @SubscribeEvent
    public static void onDamage(LivingIncomingDamageEvent e) {
        if (on && e.getEntity() instanceof ServerPlayer p && IN.containsKey(p.getUUID()) && !e.getSource().is(net.minecraft.tags.DamageTypeTags.BYPASSES_INVULNERABILITY)) e.setCanceled(true);
    }

    @SubscribeEvent
    public static void onStarted(ServerStartedEvent e) {
        recover(e.getServer());
    }

    @SubscribeEvent
    public static void onStopping(ServerStoppingEvent e) {
        if (on) close(e.getServer(), true);
        PassEnding.reset(e.getServer());
        while (!QUEUE.isEmpty()) blocks(e.getServer()); // the file stays only if this fails
        unparkAll(e.getServer());
    }

    // ---------------------------------------------------------------- blocks the films change

    /** Original state of every cell a film changed, until it is put back. Saved to a file: a crash puts it back at the next start. */
    private static final Map<Long, BlockState> UNDO = new LinkedHashMap<>();
    private static final Deque<long[]> QUEUE = new ArrayDeque<>();       // {pos, palette index} waiting to be set
    private static final List<BlockState> STATES = new ArrayList<>();
    private static final Map<BlockState, Integer> INDEX = new HashMap<>();
    private static final int PER_TICK = 6000;
    private static boolean dirty;

    private static int index(BlockState s) {
        return INDEX.computeIfAbsent(s, k -> {
            STATES.add(k);
            return STATES.size() - 1;
        });
    }

    /** Remember the cell as it is (once), without changing it: for areas where falling pieces land. */
    static void keepCell(BlockPos p) {
        if (UNDO.putIfAbsent(p.asLong(), level.getBlockState(p)) == null) dirty = true;
    }

    /** Change a cell now (it is remembered first). */
    static void set(BlockPos p, BlockState s) {
        keepCell(p);
        if (level.getBlockState(p) != s) level.setBlock(p, s, 2 | 16);
    }

    /** Change a cell in the next ticks, in order. */
    static void later(BlockPos p, BlockState s) {
        keepCell(p);
        QUEUE.add(new long[]{p.asLong(), index(s)});
    }

    /** Put these cells back as they were, in the next ticks, in this order. */
    static void undo(Collection<Long> cells) {
        for (long c : cells) {
            BlockState was = UNDO.remove(c);
            if (was != null) QUEUE.add(new long[]{c, index(was)});
        }
        dirty = true;
    }

    /** Everything back. */
    static void undoAll() { undo(new ArrayList<>(UNDO.keySet())); }

    static boolean changed(long cell) { return UNDO.containsKey(cell); }

    /** The state the cell had before a film changed it (the placed map, i.e. the post state), or null when unchanged. For PassCollapse. */
    static BlockState kept(long cell) { return UNDO.get(cell); }

    private static void blocks(MinecraftServer server) {
        ServerLevel world = server.overworld();
        for (int n = 0; n < PER_TICK && !QUEUE.isEmpty(); n++) {
            long[] q = QUEUE.poll();
            BlockPos p = BlockPos.of(q[0]);
            BlockState s = STATES.get((int) q[1]);
            if (world.getBlockState(p) != s) world.setBlock(p, s, 2 | 16);
        }
        if (dirty && QUEUE.isEmpty()) save(server);
    }

    private static Path file(MinecraftServer server) { return server.getWorldPath(LevelResource.ROOT).resolve("data").resolve("mcvfog_pass_undo.dat"); }

    private static void save(MinecraftServer server) {
        dirty = false;
        Path f = file(server);
        try {
            if (UNDO.isEmpty()) {
                Files.deleteIfExists(f);
                return;
            }
            ListTag palette = new ListTag();
            Map<BlockState, Integer> idx = new HashMap<>();
            long[] pos = new long[UNDO.size()];
            int[] st = new int[UNDO.size()];
            int i = 0;
            for (var e : UNDO.entrySet()) {
                pos[i] = e.getKey();
                st[i++] = idx.computeIfAbsent(e.getValue(), s -> {
                    palette.add(NbtUtils.writeBlockState(s));
                    return palette.size() - 1;
                });
            }
            CompoundTag tag = new CompoundTag();
            tag.put("palette", palette);
            tag.put("pos", new LongArrayTag(pos));
            tag.put("state", new IntArrayTag(st));
            Files.createDirectories(f.getParent());
            NbtIo.writeCompressed(tag, f);
        } catch (IOException e) {
            LOG.error("mcvfog: cannot write {}", f, e);
        }
    }

    /** After a crash in a film: the map as it was. */
    private static void recover(MinecraftServer server) {
        Path f = file(server);
        if (!Files.exists(f)) return;
        try {
            CompoundTag tag = NbtIo.readCompressed(f, net.minecraft.nbt.NbtAccounter.unlimitedHeap());
            var blocks = server.overworld().holderLookup(Registries.BLOCK);
            ListTag palette = tag.getList("palette", Tag.TAG_COMPOUND);
            long[] pos = tag.getLongArray("pos");
            int[] st = tag.getIntArray("state");
            for (int i = 0; i < pos.length; i++) QUEUE.add(new long[]{pos[i], index(NbtUtils.readBlockState(blocks, palette.getCompound(st[i])))});
            LOG.info("mcvfog: map 2 film was cut off, {} blocks go back", pos.length);
            dirty = true; // UNDO is empty: the file goes once they are set
        } catch (IOException e) {
            LOG.error("mcvfog: cannot read {}", f, e);
        }
    }

    /** Cells of the ambush (docs: tools/mcbuild/pass_film_blocks.py) and their state before it, by group. Local coordinates packed by BlockPos.asLong. */
    record Ambush(Map<String, List<long[]>> groups, List<BlockState> palette) {}

    private static Ambush ambush;

    static Ambush ambush() {
        if (ambush != null) return ambush;
        Map<String, List<long[]>> groups = new LinkedHashMap<>();
        List<BlockState> palette = new ArrayList<>();
        try (var raw = PassFilm.class.getResourceAsStream("/data/mcvfog/pass/ambush.bin")) {
            if (raw == null) {
                LOG.warn("mcvfog: ambush.bin is missing: the film shows the map as it is");
                return ambush = new Ambush(groups, palette);
            }
            DataInputStream in = new DataInputStream(new GZIPInputStream(raw));
            if (in.readInt() != 1) throw new IOException("unknown version");
            int n = in.readInt();
            for (int i = 0; i < n; i++) {
                String s = in.readUTF();
                BlockState b;
                try {
                    b = BlockStateParser.parseForBlock(BuiltInRegistries.BLOCK.asLookup(), s, false).blockState();
                } catch (CommandSyntaxException e) {
                    b = Blocks.AIR.defaultBlockState();
                }
                palette.add(b);
            }
            int g = in.readInt();
            for (int k = 0; k < g; k++) {
                String name = in.readUTF();
                List<long[]> cells = new ArrayList<>();
                int cols = in.readInt();
                for (int c = 0; c < cols; c++) {
                    int x = in.readShort(), z = in.readShort(), runs = in.readUnsignedByte();
                    for (int r = 0; r < runs; r++) {
                        int y0 = in.readShort(), len = in.readShort(), st = in.readShort();
                        for (int y = y0; y < y0 + len; y++) cells.add(new long[]{BlockPos.asLong(x, y, z), st});
                    }
                }
                groups.put(name, cells);
            }
        } catch (IOException e) {
            LOG.error("mcvfog: cannot read ambush.bin", e);
        }
        return ambush = new Ambush(groups, palette);
    }

    // ---------------------------------------------------------------- parked vehicles of map 2 (barrier bodies: in the schematic)

    static boolean pass(Vehicle v) { return v.kind.id.startsWith("pass_"); }

    /** Parks the vehicles of the film for the rest of the match (their barrier bodies are in the schematic). */
    static void park(List<Vehicle> vs) {
        for (Vehicle v : vs) if (v != null && !v.isRemoved()) Stage.park(v);
    }

    static List<Vehicle> parkedPass() { return Stage.parked().stream().filter(PassFilm::pass).toList(); }

    static Vehicle parked(String id) { return parkedPass().stream().filter(v -> v.kind.id.equals(id)).findFirst().orElse(null); }

    /** Swaps a parked vehicle for another kind at the same place (wreck, or whole again). */
    static Vehicle swap(Predicate<Vehicle> which, String id, Vec3 at, float yaw) {
        Stage.unpark(v -> pass(v) && which.test(v));
        Vehicle.Type t = kind(id);
        return t == null ? null : Stage.park(t, level, at, yaw);
    }

    static void unparkAll(MinecraftServer server) { Stage.unpark(PassFilm::pass); }

    // ---------------------------------------------------------------- commands (merged into /mcv cinematic, permission 2)

    @SubscribeEvent
    public static void onCommands(RegisterCommandsEvent e) {
        e.getDispatcher().register(Commands.literal("mcv").then(Commands.literal("cinematic").requires(s -> s.hasPermission(2))
                .then(Commands.literal("pass_intro")
                        .then(Commands.literal("test").executes(c -> PassIntro.test(c.getSource(), false))
                                .then(Commands.literal("ct").executes(c -> PassIntro.test(c.getSource(), false)))
                                .then(Commands.literal("t").executes(c -> PassIntro.test(c.getSource(), true))))
                        .then(Commands.literal("text") // only the text track over the normal view, any world
                                .then(Commands.literal("ct").executes(c -> text(c.getSource(), false)))
                                .then(Commands.literal("t").executes(c -> text(c.getSource(), true))))
                        .then(Commands.literal("match").requires(s -> s.getEntity() == null) // internal: round/start (server source); hidden from players
                                .executes(c -> PassIntro.match(c.getSource().getServer()) ? 1 : 0))
                        .then(Commands.literal("clear").executes(c -> clearCommand(c.getSource())))
                        .then(Commands.literal("state").executes(c -> state(c.getSource(), !preview)) // no word: toggle. Before the film (no vehicles, viaduct whole) or after it (as played)
                                .then(Commands.literal("pre").executes(c -> state(c.getSource(), true)))
                                .then(Commands.literal("post").executes(c -> state(c.getSource(), false)))))
                .then(ending("pass_end_a", PassEnding.Kind.A))
                .then(ending("pass_end_b", PassEnding.Kind.B))
                .then(ending("pass_end_time", PassEnding.Kind.TIME))
                .then(ending("pass_end_elim", PassEnding.Kind.ELIM))
                .then(ending("pass_end_ct", PassEnding.Kind.CT_ELIM))));
    }

    private static LiteralArgumentBuilder<CommandSourceStack> ending(String name, PassEnding.Kind kind) {
        return Commands.literal(name)
                .then(Commands.literal("test").executes(c -> PassEnding.test(c.getSource(), kind)))
                .then(Commands.literal("reset").executes(c -> clearCommand(c.getSource())));
    }

    private static int text(CommandSourceStack s, boolean t) {
        ServerPlayer p = s.getPlayer();
        if (p == null || on || !registered) return refuse(s);
        PacketDistributor.sendToPlayer(p, new Track(0, buyTicks(s.getServer()), t));
        s.sendSuccess(() -> Component.literal("Pass intro text as " + (t ? "T" : "CT") + ", " + PassIntro.END / 20 + " s"), false);
        return 1;
    }

    private static int clearCommand(CommandSourceStack s) {
        if (on || Loot.matchRunning()) {
            s.sendFailure(Component.literal("Not now: a match or a film is running"));
            return 0;
        }
        PassEnding.reset(s.getServer());
        PassSmoke.clearAll(s.getServer());
        PassBodies.clearAll(s.getServer());
        unparkAll(s.getServer());
        s.sendSuccess(() -> Component.literal("Map 2: vehicles and broken blocks are back to normal"), false);
        return 1;
    }

    /** True while the map shows the state before the film (state pre); a match start puts the played state back. */
    private static boolean preview;

    private static int state(CommandSourceStack s, boolean pre) {
        if (on || Loot.matchRunning() || !placed(s.getServer())) return refuse(s);
        PassEnding.reset(s.getServer());
        PassSmoke.clearAll(s.getServer());
        PassBodies.clearAll(s.getServer());
        undoAll();
        unparkAll(s.getServer());
        while (!QUEUE.isEmpty()) blocks(s.getServer()); // back to the placed map first, so the cells below remember the right state
        if (pre) {
            var a = ambush();
            for (List<long[]> cells : a.groups().values())
                for (long[] c : cells) {
                    BlockPos l = BlockPos.of(c[0]);
                    later(BlockPos.containing(at(l.getX(), l.getY(), l.getZ())), a.palette().get((int) c[1]));
                }
        } else PassIntro.playState();
        while (!QUEUE.isEmpty()) blocks(s.getServer()); // at once, not over the next ticks
        preview = pre;
        s.sendSuccess(() -> Component.literal(pre ? "Map 2: before the film (vehicles gone, ambush undone)" : "Map 2: after the film (as played)"), false);
        return 1;
    }

    /** Test failure text, the same for all films. */
    static int refuse(CommandSourceStack s) {
        s.sendFailure(Component.literal("Not now: a match or a film is running, you are dead or a spectator, or the map alpine_pass is not placed"));
        return 0;
    }

    /** Falling pieces of the films that are still in the air in this box (local). */
    static void clearFalling(AABB local) {
        AABB w = local.move(origin.getX(), origin.getY(), origin.getZ());
        for (FallingBlockEntity f : level.getEntitiesOfClass(FallingBlockEntity.class, w)) f.discard();
    }

    static boolean placed(MinecraftServer server) {
        origin = Maps.origin(server, KEY);
        level = server.overworld();
        return origin != null;
    }

    private PassFilm() {}
}
