package mcv.mcvfog;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.mojang.brigadier.arguments.IntegerArgumentType;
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
import net.minecraft.core.BlockPos;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.network.chat.Component;
import net.minecraft.network.codec.ByteBufCodecs;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.network.protocol.game.ClientboundSetCarriedItemPacket;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.level.ChunkTrackingView;
import net.minecraft.server.level.TicketType;
import net.minecraft.util.Mth;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.ai.attributes.Attributes;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.levelgen.Heightmap;
import net.minecraft.world.phys.Vec3;
import net.neoforged.neoforge.common.NeoForge;
import net.neoforged.neoforge.event.entity.player.PlayerEvent;
import net.neoforged.neoforge.event.server.ServerStartedEvent;
import net.neoforged.neoforge.event.server.ServerStoppingEvent;
import net.neoforged.neoforge.event.tick.ServerTickEvent;
import net.neoforged.neoforge.network.PacketDistributor;
import net.neoforged.neoforge.network.registration.PayloadRegistrar;
import org.joml.Vector3f;
import org.slf4j.Logger;

import java.io.IOException;
import java.io.InputStreamReader;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.function.Consumer;
import java.util.function.ToDoubleFunction;

/**
 * The film before the first buy phase of Bomb Defuse: title, SWAT truck, hideout, van, everybody gets out, then each camera flies into its own double.
 * One clock on the server (play), the clients only draw what they are told (IntroClient). Doubles and vehicles act; the real players are hidden,
 * frozen and stand between both sets, because the game sends entities near the body, not near the camera.
 * round/start calls match(). finish() (end, skip, pause) closes the ring, opens the buy phase (mcv:intro/buy) and leaves both vehicles parked.
 * Storyboard, places and the lines for the datapack: docs/plan_intro.
 */
public final class Intro {
    private static final Logger LOG = LogUtils.getLogger();

    // Ticks. tools/mcbuild/intro_timeline.py reads these numbers and checks them against the routes: run it after a change.
    static final int TEXT = 45, LINE = 15, STATUS = 875;            // first line of text, from line to line, full-screen mission status (END - 45: the last thing before the players play, StatusCard)
    static final int DRIFT = 160, INSIDE = 228, HIDEOUT = 292, KNIFE = 328, BAG = 374, VAN = 402, VAN_OUT = 464, TRUCK = 626, TRUCK_OUT = 708, GO = 856, FLY = 884, END = 920; // END: the doubles have come to a stand, real players take over and the buy phase begins. The flight home goes on after it, on the clients alone
    private static final int HOMEWARD = 60;                         // length of the flight home in slow motion; from END on the player can already play (IntroClient)
    private static final float SLOW = 0.3F;                         // slowest speed of the world in it
    /** After the "go" all run the last blocks to their places. The flight begins in the middle of that run, so nobody stands still in it. Ticks before FLY, and of the whole run. */
    private static final int RUN_UP = 8, LAST_RUN = 14, TURN = 5; // TURN: who has to turn a lot at his place starts so much earlier
    /** Where that run begins, place 1 to 12: behind the place, so most of them look where they run. Free ground, checked by intro_timeline.py. Map coordinates. */
    private static final double[][] T_RUN = {{312.9, 367.9}, {317.1, 368.3}, {315.2, 365.1}, {319.0, 369.7}, {320.7, 368.2}, {309.1, 370.3}, {314.5, 372.3}, {317.2, 373.3}, {311.8, 374.3}, {319.9, 374.2}, {314.5, 377.3}, {309.0, 378.3}},
            CT_RUN = {{342.4, 128.9}, {336.2, 122.6}, {330.8, 124.5}, {329.7, 125.5}, {329.6, 129.8}, {331.8, 131.8}, {333.7, 133.5}, {330.5, 130.7}, {325.5, 134.7}, {328.5, 134.7}, {326.2, 133.5}, {324.5, 133.3}};
    private static final int STREET = 130, STREET_TICKS = 126, STREET_DRIFT = 66;           // the whole way, seen from outside
    private static final int INNER_FROM = 4, INNER_TICKS = 99, INNER_DRIFT = 39;            // seen from inside: from this point of the way on
    private static final int VAN_DRIVE = 372, VAN_TICKS = 90, VAN_DOOR = 456, VAN_FIRST = 470;
    private static final int ARRIVE = 608, ARRIVE_FROM = 9, ARRIVE_TICKS = 100, ARRIVE_DRIFT = 28, TRUCK_DOOR = 694;
    private static final int GAP = 10, FULL = 6; // ticks from one to the next at the door; more than FULL of a side (6 against 6 is the most in a match) hurry and are put in place at GO
    /** While they get out the camera goes back and up, until all places are in the picture: {camera, place it looks at}. Map coordinates. */
    private static final double[][] VAN_BACK = {{316.6, 180.2, 374.5}, {315.5, 174.5, 362.5}}, TRUCK_BACK = {{330.5, 182.5, 139.8}, {334, 174.5, 128}};
    private static final int LOAD = 200, SETTLE = 20;               // longest wait for the chunks; black after that, the client builds its picture
    private static final double WALK = 2.1, RUN = 5.4;              // blocks per second to the door and on the ground; above 1.8 times the pace of the animation the feet slide
    private static final int LAND = 4;                              // ticks after the jump until the knees are straight again (Route.LANDED)
    private static final int JUMP = 11;                             // ticks from the order of a jump until the boots touch the ground (Route.JUMP)
    private static final int LEAD = 30, FOLLOW = 14, SIGNAL = 32;   // the second one starts so long after the leader; the leader runs so long after the last one; length of a hand signal
    /** Where the leader stands to direct the others, beside the door and out of their way, then points he passes on the way to his place. Map coordinates. */
    private static final double[][] VAN_LEAD = {{319.4, 174, 357.5}, {319.5, 174, 359.4}}, TRUCK_LEAD = {{330.6, 174, 134.3}};
    /** Places in the order they get out: who runs the same way goes together. The last one of the first FULL is the leader and gets out before all others (crew). */
    private static final List<Integer> TRUCK_ORDER = List.of(2, 1, 3, 4, 5, 6, 7, 8, 9, 10, 11, 12), VAN_ORDER = List.of(6, 3, 1, 4, 5, 2, 7, 8, 9, 10, 11, 12);
    private static final int[] TRUCK_SEATS = {6, 12, 5, 11, 4, 10, 3, 9, 2, 8, 1, 7}, VAN_SEATS = {12, 7, 1, 2, 8, 3, 9, 4, 10, 5, 11, 6};
    /** Flight over the town under title and text: camera and the place it looks at, in turns. Past the Duomo from the east, down to the street of the truck. Map coordinates. */
    private static final double[][] FLIGHT = {
            {422, 224, 270}, {345, 206, 225}, {420, 221, 244}, {345, 206, 222}, {414, 217, 219}, {345, 204, 214},
            {405, 213, 198}, {344, 196, 198}, {393, 208, 182}, {340, 187, 180}, {379, 202, 171}, {334, 178, 165}};

    /**
     * Sounds the server starts. ticks: longest time, after that it is silent (0: to its end, below 0: until the film is over). loop: again and again for that time.
     * on: 't' truck, 'v' van, 'o' first operator, 'm' the one at the map, 'b' the one with the bag, 'k' knife, 'c' clock on the wall: heard from there, seen from the camera.
     * ' ': in the ears of everybody. fade: the last ticks of its time, in which it goes away.
     * How loud each one is: GAINS in IntroClient. intro_tick comes from there too, intro_gear, intro_land and intro_steps from leave and steps. A sound that is missing in sounds.json is silent.
     */
    private record Cue(int at, String name, int ticks, boolean loop, char on, int fade) {}

    private static final int CUT = 3, SOFT = 10;                    // fade at a cut of the picture, and within a shot
    private static final int STREET_IN = 172, VAN_BEND = 408;       // bends to the left: first one of the street, the one of the van in front of the camera
    private static final int VAN_STOP = VAN_DRIVE + VAN_TICKS, TRUCK_STOP = ARRIVE + ARRIVE_TICKS;
    private static final int PACK = BAG - 33;                       // pack_bag starts again: the hands go into the bag while it is in the picture
    private static final double[] CLOCK = {293.5, 177, 363.5};      // on the wall of the hideout opposite the camera. Map coordinates
    private static final int BRAKING = 24;                          // ticks before the stop: the redline ends, the tyres squeal

    /** One engine per vehicle: redline while it is fast, drive while it brakes, idle from the stop to the end of the film. One squeal per bend, never two at once. */
    private static final List<Cue> SOUNDS = List.of(
            new Cue(0, "intro_music", -1, true, ' ', CUT),
            new Cue(0, "intro_wind", END + 100, true, ' ', SOFT), // quieter under a roof: IntroClient
            new Cue(4, "intro_title", DRIFT + 10, false, ' ', 50),
            new Cue(STATUS, "intro_status", 45, false, ' ', 20),
            // one siren from the first metre of the truck until it stands, over all cuts: far away it is only faint (IntroClient). 608 ticks
            new Cue(STREET, "intro_siren", TRUCK_STOP + 30 - STREET, true, 't', 30),
            // street, seen from outside, then from the benches
            new Cue(DRIFT, "intro_thump", 0, false, ' ', CUT),
            new Cue(DRIFT, "intro_engine_redline", HIDEOUT - DRIFT, true, 't', CUT),
            new Cue(STREET_IN, "intro_tyres", 24, false, 't', SOFT),
            new Cue(STREET + STREET_DRIFT + 4, "intro_tyres", 34, false, 't', SOFT),
            new Cue(INSIDE + 16, "intro_tyres", 26, false, 't', SOFT),
            new Cue(INSIDE + 24, "intro_gear", 0, false, 'o', CUT),  // with the nod
            new Cue(INSIDE - 1 + INNER_DRIFT + 5, "intro_tyres", HIDEOUT - INSIDE - INNER_DRIFT - 4, false, 't', CUT),
            new Cue(INSIDE + 48, "intro_gear", HIDEOUT - INSIDE - 48, false, 'o', CUT),
            // hideout
            new Cue(HIDEOUT, "intro_room", VAN - HIDEOUT, true, ' ', CUT),
            new Cue(HIDEOUT + 4, "intro_clock", 0, false, 'c', CUT),
            new Cue(HIDEOUT + 10, "intro_paper", 0, false, 'm', CUT), // the arm goes out over the map
            new Cue(HIDEOUT + 12, "intro_bag", 0, false, 'b', CUT),
            new Cue(HIDEOUT + 24, "intro_clock", 0, false, 'c', CUT),
            new Cue(KNIFE, "intro_knife", 0, false, 'k', CUT),      // on the cut: it already sticks in the table, the hit belongs to the first look at it
            new Cue(HIDEOUT + 44, "intro_clock", 0, false, 'c', CUT),
            new Cue(HIDEOUT + 64, "intro_clock", 0, false, 'c', CUT),
            new Cue(BAG + 4, "intro_bag", 0, false, 'b', CUT),      // right hand, then left hand: see PACK
            new Cue(HIDEOUT + 84, "intro_clock", 0, false, 'c', CUT),
            new Cue(BAG + 15, "intro_bag", 0, false, 'b', CUT),
            new Cue(HIDEOUT + 104, "intro_clock", 0, false, 'c', CUT),
            // van
            new Cue(VAN, "intro_thump", 0, false, ' ', CUT),
            new Cue(VAN, "intro_engine_redline", VAN_STOP - BRAKING + SOFT - VAN, true, 'v', SOFT),
            new Cue(VAN_BEND, "intro_tyres", 26, false, 'v', SOFT),
            new Cue(VAN_STOP - BRAKING, "intro_engine_drive", BRAKING, true, 'v', SOFT),
            new Cue(VAN_STOP - BRAKING, "intro_tyres", BRAKING, false, 'v', SOFT),
            new Cue(VAN_STOP - SOFT, "intro_engine_idle", END - VAN_STOP + 100, true, 'v', SOFT),
            new Cue(VAN_STOP - 8, "intro_brake", 0, false, 'v', CUT),
            new Cue(VAN_DOOR, "intro_doors", 0, false, 'v', CUT),
            // truck
            new Cue(TRUCK, "intro_engine_redline", TRUCK_STOP - BRAKING + SOFT - TRUCK, true, 't', SOFT),
            new Cue(ARRIVE + ARRIVE_DRIFT, "intro_tyres", 40, false, 't', SOFT),
            new Cue(TRUCK_STOP - BRAKING, "intro_engine_drive", BRAKING, true, 't', SOFT),
            new Cue(TRUCK_STOP - BRAKING, "intro_tyres", BRAKING, false, 't', SOFT),
            new Cue(TRUCK_DOOR, "intro_doors_truck", 0, false, 't', CUT),
            new Cue(TRUCK_STOP - SOFT, "intro_engine_idle", END - TRUCK_STOP + 100, true, 't', SOFT),
            new Cue(TRUCK_STOP - 8, "intro_brake", 0, false, 't', CUT),
            new Cue(GO, "intro_go", 0, false, ' ', CUT),
            new Cue(GO, "intro_thump", 0, false, ' ', CUT),
            new Cue(FLY, "intro_whoosh", 0, false, ' ', CUT));

    // ---------------------------------------------------------------- to the clients

    static final int WAIT = -1, OVER = -2;

    /** clock: tick of the film, WAIT = black, OVER = the camera goes back at once. t, ct: numbers for the text. */
    record Film(int clock, int t, int ct) implements CustomPacketPayload {
        static final Type<Film> TYPE = new Type<>(McvFog.id("intro_film"));
        static final StreamCodec<ByteBuf, Film> CODEC = StreamCodec.composite(ByteBufCodecs.VAR_INT, Film::clock, ByteBufCodecs.VAR_INT, Film::t, ByteBufCodecs.VAR_INT, Film::ct, Film::new);
        @Override public Type<Film> type() { return TYPE; }
    }

    static final int NOBODY = -1, PLACE = -2;

    /** on: entity that makes the sound, or NOBODY, or PLACE: it is made at this place. The rest as in Cue. */
    record Play(String name, int ticks, boolean loop, int on, Vector3f at, int fade) implements CustomPacketPayload {
        static final Type<Play> TYPE = new Type<>(McvFog.id("intro_play"));
        static final StreamCodec<ByteBuf, Play> CODEC = StreamCodec.composite(ByteBufCodecs.STRING_UTF8, Play::name, ByteBufCodecs.VAR_INT, Play::ticks,
                ByteBufCodecs.BOOL, Play::loop, ByteBufCodecs.VAR_INT, Play::on, ByteBufCodecs.VECTOR3F, Play::at, ByteBufCodecs.VAR_INT, Play::fade, Play::new);
        @Override public Type<Play> type() { return TYPE; }
    }

    static final int ROOM = 1, FLASH = 2, HOME = 4, TEXTS = 8;

    /**
     * The camera goes from -> to in so many ticks, looks at a place and stays until the next shot. in: entity it sits in, then all places are
     * (left, up, front) of it. at: entity it looks at instead. rumble: shake, with at only while that is near. ROOM: no weather in the picture,
     * HOME: flies into the own body from behind. TEXTS: title and text lie over it.
     * way: not empty = a curve instead, camera and place it looks at in turns.
     */
    record Shot(Vector3f from, Vector3f to, Vector3f look, float fov, float fovTo, int ticks, int in, int at, float rumble, int flags, List<Vector3f> way) implements CustomPacketPayload {
        static final Type<Shot> TYPE = new Type<>(McvFog.id("intro_shot"));
        private static final StreamCodec<ByteBuf, List<Vector3f>> WAY = ByteBufCodecs.VECTOR3F.apply(ByteBufCodecs.list(64));
        static final StreamCodec<ByteBuf, Shot> CODEC = StreamCodec.of((b, s) -> {
            for (Vector3f v : List.of(s.from, s.to, s.look)) ByteBufCodecs.VECTOR3F.encode(b, v);
            b.writeFloat(s.fov).writeFloat(s.fovTo).writeInt(s.ticks).writeInt(s.in).writeInt(s.at).writeFloat(s.rumble).writeInt(s.flags);
            WAY.encode(b, s.way);
        }, b -> new Shot(ByteBufCodecs.VECTOR3F.decode(b), ByteBufCodecs.VECTOR3F.decode(b), ByteBufCodecs.VECTOR3F.decode(b),
                b.readFloat(), b.readFloat(), b.readInt(), b.readInt(), b.readInt(), b.readFloat(), b.readInt(), WAY.decode(b)));

        Shot(Vector3f from, Vector3f to, Vector3f look, float fov, float fovTo, int ticks, int in, int at, float rumble, int flags) { this(from, to, look, fov, fovTo, ticks, in, at, rumble, flags, List.of()); }

        @Override public Type<Shot> type() { return TYPE; }
    }

    /** One line in McvFog.registerPayloads. */
    static void register(PayloadRegistrar r) {
        r.playToClient(Film.TYPE, Film.CODEC, (p, ctx) -> ctx.enqueueWork(() -> IntroClient.film(p)))
                .playToClient(Play.TYPE, Play.CODEC, (p, ctx) -> ctx.enqueueWork(() -> IntroClient.play(p)))
                .playToClient(Shot.TYPE, Shot.CODEC, (p, ctx) -> ctx.enqueueWork(() -> IntroClient.shot(p)));
    }

    /** One line in the constructor of McvFog. */
    static void init() {
        NeoForge.EVENT_BUS.addListener((ServerTickEvent.Post e) -> tick(e.getServer()));
        NeoForge.EVENT_BUS.addListener((PlayerEvent.PlayerLoggedOutEvent e) -> { if (e.getEntity() instanceof ServerPlayer p) logout(p); });
        NeoForge.EVENT_BUS.addListener((ServerStartedEvent e) -> barriers(e.getServer(), false)); // after a crash
        NeoForge.EVENT_BUS.addListener((ServerStoppingEvent e) -> {
            if (on) {
                if (tester == null) for (ServerPlayer p : online(e.getServer())) p.addTag("mcv.shopping");
                close(e.getServer(), true);
            }
            clear(e.getServer());
        });
    }

    // ---------------------------------------------------------------- places

    /** anchors.json, moved to where the map stands. */
    private record Places(JsonObject json, Vec3 shift) {
        /** Null: the map is not placed. */
        static Places of(MinecraftServer server) {
            BlockPos o = Maps.origin(server, "duomo_city2");
            if (o == null) return null;
            try (var in = Intro.class.getResourceAsStream("/data/mcvfog/intro/anchors.json")) { // copy of docs/plan_intro/anchors.json
                if (in == null) throw new IOException("anchors.json is missing in the jar");
                return new Places(JsonParser.parseReader(new InputStreamReader(in, StandardCharsets.UTF_8)).getAsJsonObject(), new Vec3(o.getX(), o.getY() - 163, o.getZ()));
            } catch (IOException e) {
                throw new UncheckedIOException(e);
            }
        }

        Vec3 at(JsonElement e) {
            JsonArray a = e.getAsJsonArray();
            return new Vec3(a.get(0).getAsDouble(), a.get(1).getAsDouble(), a.get(2).getAsDouble()).add(shift);
        }

        Vector3f at(double[] a) { return new Vec3(a[0], a[1], a[2]).add(shift).toVector3f(); }

        Vec3 pos(JsonObject o) { return at(o.get("pos")); }

        List<Vec3> way(JsonElement e) { return e.getAsJsonArray().asList().stream().map(this::at).toList(); }

        JsonObject part(String name) { return json.getAsJsonObject(name); }

        /** Way of the truck or van from this point on. */
        List<Vec3> path(String vehicle, int from) {
            List<Vec3> all = way(part(vehicle).get("path"));
            return all.subList(from, all.size());
        }

        /** place, i: from 0. */
        JsonObject end(boolean t, int place) { return json.getAsJsonArray(t ? "t_end" : "ct_end").get(place).getAsJsonObject(); }

        JsonObject stand(int i) { return part("hideout").getAsJsonArray("stand").get(i).getAsJsonObject(); }

        JsonObject camera(String name) { return part("camera").getAsJsonObject(name); }

        /** Every chunk of both sets and the one between them. */
        Set<ChunkPos> chunks() {
            Set<ChunkPos> out = new HashSet<>();
            for (boolean t : new boolean[]{false, true}) {
                List<Vec3> all = new ArrayList<>(path(t ? "van" : "truck", 0));
                for (int i = 0; i < 12; i++) {
                    all.add(pos(end(t, i)));
                    if (t) all.add(pos(stand(i)));
                }
                int x0 = min(all, v -> v.x), x1 = -min(all, v -> -v.x), z0 = min(all, v -> v.z), z1 = -min(all, v -> -v.z);
                for (int x = x0 >> 4; x <= x1 >> 4; x++) for (int z = z0 >> 4; z <= z1 >> 4; z++) out.add(new ChunkPos(x, z));
            }
            for (int i = 0; i < 24; i++) out.add(new ChunkPos(BlockPos.containing(middle(i))));
            return out;
        }

        /** Chunks in the picture of the cameras. first: of the shots before the van, the others have time to come while the film runs. Goes with the shots in play. */
        Set<ChunkPos> seen(boolean first) {
            Set<ChunkPos> out = new HashSet<>();
            List<Vec3> truck = path("truck", 0);
            if (first) {
                for (int i = 0; i + 3 < FLIGHT.length; i += 2) for (int k = 0; k <= 4; k++)
                    look(out, new Vec3(at(FLIGHT[i])).lerp(new Vec3(at(FLIGHT[i + 2])), k / 4.0), new Vec3(at(FLIGHT[i + 1])).lerp(new Vec3(at(FLIGHT[i + 3])), k / 4.0));
                for (Vec3 v : truck) look(out, pos(camera("truck_drift")), v);
                for (int i = INNER_FROM; i < truck.size(); i++) for (int k = 1; k < 4; k++) look(out, truck.get(i), truck.get(i - k)); // out of the back door, the truck drifts
                return out;
            }
            for (Vec3 v : path("van", 0)) look(out, pos(camera("van_arrival")), v);
            for (Vec3 v : path("truck", ARRIVE_FROM)) look(out, pos(camera("truck_arrival")), v);
            for (String s : List.of("hideout_wide", "hideout_bag", "van_dismount", "truck_dismount", "ct_go")) look(out, pos(camera(s)), at(camera(s).get("look")));
            for (double[][] b : new double[][][]{VAN_BACK, TRUCK_BACK}) look(out, new Vec3(at(b[0])), new Vec3(at(b[1])));
            return out;
        }

        /** 60 degrees to both sides, and one chunk more at the edges: a chunk is drawn only when its neighbours are there. */
        private static void look(Set<ChunkPos> out, Vec3 from, Vec3 to) {
            double a = Math.atan2(to.z - from.z, to.x - from.x);
            ChunkPos c = new ChunkPos(BlockPos.containing(from));
            for (int x = c.x - REACH - 2; x <= c.x + REACH + 2; x++) for (int z = c.z - REACH - 2; z <= c.z + REACH + 2; z++) {
                double dx = x + 0.5 - from.x / 16, dz = z + 0.5 - from.z / 16, d = Math.hypot(dx, dz), side = Math.abs(Math.IEEEremainder(Math.atan2(dz, dx) - a, 2 * Math.PI));
                if (d < 3 || d < REACH + 1.7 && side < Math.PI / 3 + 1.6 / d) out.add(new ChunkPos(x, z));
            }
        }

        private static int min(List<Vec3> all, ToDoubleFunction<Vec3> of) { return (int) Math.floor(all.stream().mapToDouble(of).min().orElseThrow()); }

        /** Between both sets, less than SEE chunks from the furthest actor. One step apart, so nobody pushes. y is not set. */
        Vec3 middle(int i) { return new Vec3(314.5 + i % 4 * 1.5, 0, 248.5 + i / 4 % 6 * 1.5).add(shift); }
    }

    // ---------------------------------------------------------------- state

    private static final TicketType<String> TICKET = TicketType.create("mcvfog_intro", Comparator.<String>naturalOrder());
    private static final String BODY = "intro_body";                // cells with the barriers of the vehicles, in storage mcv:game
    private static final ResourceLocation FREEZE = ResourceLocation.parse("mcv:freeze");
    /** Chunks a client must get around its body to see both sets from the middle. With fewer the body goes along with the shots. */
    private static final int SEE = 9;
    /** Chunks from the camera that are sent and drawn in the film, whatever the players have set. The haze of the map hides most of what ends there. */
    static final int REACH = 12;
    /** Chunks from the middle for which the client makes room: more than from there to the furthest one of seen. */
    static final int ROOMY = 26;

    /** What the cameras see. The game would send the surroundings of the body, which is far from them (ChunkSightMixin). */
    public record Sight(ChunkPos center, Set<ChunkPos> chunks) implements ChunkTrackingView {
        @Override public boolean contains(int x, int z, boolean border) { return chunks.contains(new ChunkPos(x, z)); }
        @Override public void forEach(Consumer<ChunkPos> to) { chunks.forEach(to); }
    }

    /** A place in this film. actor null: that player came too late for a double. */
    private static final class Role {
        final boolean t;
        final int place;
        final ServerPlayer skin;
        Actor actor;

        Role(boolean t, int place, ServerPlayer skin) {
            this.t = t;
            this.place = place;
            this.skin = skin;
        }
    }

    private static final class View {
        final Role role;                                            // null: only watches
        final int slot;
        Vec3 body;                                                  // where the hidden body stands, null: not moved yet
        Sight sight;                                                // null: the chunks around the body, as always

        View(Role role, int slot) {
            this.role = role;
            this.slot = slot;
        }
    }

    private static boolean on, ready;
    private static int music = 1;                                   // /mcv cinematic intro music: 1 intro_music, 2 intro_music2. Until the server stops
    private static int clock, waited, slots;
    private static ServerPlayer tester;                             // null: a real match
    private static Places places;
    private static ServerLevel level;
    private static final List<Role> CAST = new ArrayList<>();
    private static final Map<UUID, Role> ROLES = new LinkedHashMap<>(); // stays after a logout: the same place after a relog
    private static final Map<UUID, View> IN = new LinkedHashMap<>();
    private static final Set<ChunkPos> CHUNKS = new HashSet<>();
    private static Sight first, all;                                // until the film begins, then
    private static Vehicle truck, van;
    private static Actor vanDriver;
    private static Shot last;
    /** #match the vehicles are parked for, 0 = none, -1 = test. */
    private static int parked;

    static boolean on() { return on; }

    // ---------------------------------------------------------------- start

    /** Last lines of round/start. True: the film runs and opens the buy phase itself. */
    static boolean match(MinecraftServer server) {
        CompoundTag game = server.getCommandStorage().get(Maps.GAME);
        if (!Loot.matchRunning() || Loot.score("mcv.game", "#round") != 1 || Loot.score("mcv.game", "#state") != 1
                || !game.getString("mode").equals("defuse") || !game.getString("map").equals("duomo_city2")) return false;
        List<ServerPlayer> in = server.getPlayerList().getPlayers().stream().filter(p -> p.getTags().contains("mcv.player"))
                .sorted(Comparator.comparing(ServerPlayer::getScoreboardName)).toList();
        if (in.isEmpty() || !begin(server, null)) return false;
        for (ServerPlayer p : in) role(p);
        CAST.addAll(ROLES.values());
        Maps.open(server); // round/start has ordered the ring in this tick: not yet, the truck and the runners need the space
        return true;
    }

    /** Alone, all other places are doubles of the same player. */
    private static int test(CommandSourceStack s, boolean t) throws CommandSyntaxException { return test(s, t, 1, FULL, FULL); }

    /** place 1..12 of the own side; cts and ts: how many are in the film, the own side has at least up to the own place. */
    private static int test(CommandSourceStack s, boolean t, int place, int cts, int ts) throws CommandSyntaxException {
        ServerPlayer p = s.getPlayerOrException();
        if (Loot.matchRunning() || on || Cinematic.testing() || !p.isAlive() || p.isSpectator() || !begin(p.server, p)) {
            s.sendFailure(Component.literal("Not now: a match or a cinematic is running, you are dead or a spectator, or the map duomo_city2 is not placed"));
            return 0;
        }
        if (t) ts = Math.max(ts, place); else cts = Math.max(cts, place);
        for (int i = 0; i < cts; i++) CAST.add(new Role(false, i, p));
        for (int i = 0; i < ts; i++) CAST.add(new Role(true, i, p));
        ROLES.put(p.getUUID(), CAST.get((t ? cts : 0) + place - 1));
        return 1;
    }

    private static boolean begin(MinecraftServer server, ServerPlayer test) {
        Places here = Places.of(server);
        if (here == null) return false;
        if (on) close(server, false); // a test runs while the match starts
        clear(server);
        Stage.clear();
        places = here;
        level = server.overworld();
        tester = test;
        clock = WAIT;
        waited = slots = 0;
        ready = false;
        CHUNKS.addAll(places.chunks());
        for (ChunkPos c : CHUNKS) level.getChunkSource().addRegionTicket(TICKET, c, 2, "intro");
        ChunkPos center = new ChunkPos(BlockPos.containing(places.middle(0)));
        Set<ChunkPos> seen = places.seen(true);
        seen.addAll(CHUNKS); // also where the bodies are
        first = new Sight(center, Set.copyOf(seen));
        seen.addAll(places.seen(false));
        all = new Sight(center, Set.copyOf(seen));
        for (ChunkPos c : seen) level.getChunkSource().addRegionTicket(TICKET, c, 1, "sight"); // 1: loaded and ready to be sent
        return on = true;
    }

    /** The next free place of the side. */
    private static Role role(ServerPlayer p) {
        boolean t = p.getTeam() != null && p.getTeam().getName().equals("mcv.t");
        Role r = new Role(t, (int) (ROLES.values().stream().filter(q -> q.t == t).count() % 12), p);
        ROLES.put(p.getUUID(), r);
        return r;
    }

    // ---------------------------------------------------------------- every tick

    private static void tick(MinecraftServer server) {
        if (!on && (parked > 0 && !(Loot.matchRunning() && Loot.score("mcv.game", "#match") == parked) || parked < 0 && Loot.matchRunning())) clear(server);
        if (!on) return;
        try {
            step(server);
        } catch (RuntimeException e) {
            LOG.error("mcvfog: the intro broke off", e);
            finish(server);
        }
    }

    private static void step(MinecraftServer server) {
        if (tester != null ? Loot.matchRunning() || tester.hasDisconnected()
                : !Loot.matchRunning() || Loot.score("mcv.game", "#state") != 1 || Loot.score("mcv.game", "#round") != 1) {
            close(server, false);
            return;
        }
        if (tester == null) {
            if (Admin.paused()) { // the buy phase stands still then, with everybody at the right place
                finish(server);
                return;
            }
            Loot.setScore("mcv.game", "#timer", Loot.score("mcv.game", "#buy"));
        }
        for (ServerPlayer p : List.copyOf(server.getPlayerList().getPlayers())) {
            boolean in = tester != null ? p.getUUID().equals(tester.getUUID()) : Kills.sees(p);
            View v = IN.get(p.getUUID());
            if (in) {
                if (v == null) v = join(p);
                if (!on) return; // came back and had voted before: that was the vote that ends the film
                keep(p, v);
                look(p, v);
            }
            else if (v != null) { // left the match
                IN.remove(p.getUUID());
                back(p, v, false);
                Skip.remove(p); // may be what ends the vote, and the film with it
                if (!on) return;
            }
        }
        List<ServerPlayer> all = online(server);
        if (all.isEmpty()) {
            finish(server);
            return;
        }
        if (!Skip.running()) Skip.start("intro", all, () -> finish(server)); // the end of a bomb test took the vote along
        if (clock == WAIT) {
            if (!ready && ++waited < LOAD && (waited < 10 || !CHUNKS.stream().allMatch(c -> level.isPositionEntityTicking(c.getWorldPosition())) || !all.stream().allMatch(Intro::sees))) return;
            if (!ready) waited = 0;
            ready = true;
            if (waited++ < SETTLE) return;
            McvFog.function(all.getFirst(), "map/hideout");
            cast();
            clock = 0;
            for (ServerPlayer p : all) PacketDistributor.sendToPlayer(p, film());
        } else clock++;
        if (clock >= FLY) for (Role r : CAST) r.actor.tempo(pace((clock - FLY) / (float) HOMEWARD));
        play(server);
        for (Cue c : SOUNDS) if (c.at == clock) sound(c);
        if (clock >= END) finish(server);
    }

    /** Speed of the world in the flight home, u: 0 to 1 of its time. Quickly slow, then faster and faster. The server moves the doubles with it, each client its own clock: both the same. */
    static float pace(float u) {
        float v = (Mth.clamp(u, 0, 1) - 0.1F) / 0.9F;
        return v < 0 ? Mth.lerp(u / 0.1F, 1, SLOW) : Mth.lerp(v * v, SLOW, 1);
    }

    /** This client has got all chunks of the first shots: the film begins with a wide view. */
    private static boolean sees(ServerPlayer p) {
        if (IN.get(p.getUUID()).body == null) return p.isSpectator();
        return p.getChunkTrackingView() == first && first.chunks.stream().allMatch(c -> level.getChunkSource().chunkMap.getChunkToSend(c.toLong()) != null && !p.connection.chunkSender.isPending(c.toLong()));
    }

    /** For ChunkSightMixin. Null: this player gets the chunks around the body. */
    public static Sight sight(ServerPlayer p, ServerLevel in) {
        View v = on && in == level ? IN.get(p.getUUID()) : null;
        return v == null ? null : v.sight;
    }

    /** For ChunkSightMixin: the client makes room for these chunks, also after it came from another level. */
    public static void room(ServerPlayer p) { PacketDistributor.sendToPlayer(p, film()); }

    /** The chunks of the next shots. In the flight home those around the own place come too: behind the camera nothing was there. */
    private static void look(ServerPlayer p, View v) {
        if (v.body == null && !p.isSpectator() || p.level() != level) return;
        boolean home = clock >= FLY && v.role != null;
        if (home ? v.sight != first && v.sight != all : v.sight == (clock == WAIT ? first : all)) return;
        if (home) {
            Set<ChunkPos> seen = new HashSet<>(all.chunks);
            ChunkTrackingView.of(p.chunkPosition(), p.server.getPlayerList().getViewDistance()).forEach(seen::add);
            v.sight = new Sight(all.center, seen);
        } else v.sight = clock == WAIT ? first : all;
        chunks(p);
    }

    private static void chunks(ServerPlayer p) { ((ChunkMapAccess) p.serverLevel().getChunkSource().chunkMap).mcvfog$update(p); }

    private static List<ServerPlayer> online(MinecraftServer server) {
        return server.getPlayerList().getPlayers().stream().filter(p -> IN.containsKey(p.getUUID())).toList();
    }

    private static void sound(Cue c) {
        Play s = made(c, c.ticks);
        if (s != null) sound(s);
    }

    /** Null: small team, nobody does that. */
    private static Play made(Cue c, int ticks) {
        Vector3f at = c.on == 'k' ? places.at(places.part("hideout").get("knife")).toVector3f() : c.on == 'c' ? places.at(CLOCK) : null;
        Entity on = switch (c.on) {
            case 't' -> truck;
            case 'v' -> van;
            case 'o' -> count(false) == 0 ? null : crew(false).getFirst().actor;
            case 'm' -> standing("point_at_map");
            case 'b' -> standing("pack_bag");
            default -> null;
        };
        if (on == null && at == null && c.on != ' ') return null;
        return new Play(c.name.equals("intro_music") && music == 2 ? "intro_music2" : c.name, ticks, c.loop, at != null ? PLACE : on != null ? on.getId() : NOBODY, at != null ? at : new Vector3f(), c.fade);
    }

    /** Once, at this double. */
    private static void sound(String name, Actor on) { sound(new Play(name, 0, false, on.getId(), new Vector3f(), CUT)); }

    private static void sound(Play s) {
        for (ServerPlayer p : online(level.getServer())) PacketDistributor.sendToPlayer(p, s);
    }

    /** Who has this pose in the hideout, or null. */
    private static Actor standing(String pose) {
        for (Role r : CAST) if (r.t && stand(r).get("pose").getAsString().equals(pose)) return r.actor;
        return null;
    }

    private static int count(boolean t) { return (int) CAST.stream().filter(r -> r.t == t).count(); }

    private static Film film() { return new Film(clock, count(true), count(false)); }

    private static View join(ServerPlayer p) {
        Role r = ROLES.get(p.getUUID());
        if (r == null && p.getTags().contains("mcv.player")) {
            r = role(p);
            if (clock == WAIT) CAST.add(r); // still in time for a double
        }
        View v = new View(r, slots++);
        IN.put(p.getUUID(), v);
        PacketDistributor.sendToPlayer(p, film());
        if (last != null) PacketDistributor.sendToPlayer(p, last);
        for (Cue c : SOUNDS) if (c.loop && c.at <= clock && (c.ticks < 0 || clock < c.at + c.ticks)) { // late: music, siren and engines that run already
            Play s = made(c, c.ticks < 0 ? -1 : c.at + c.ticks - clock);
            if (s != null) PacketDistributor.sendToPlayer(p, s);
        }
        if (Skip.running()) Skip.add(p);
        else Skip.start("intro", List.of(p), () -> finish(p.server));
        return v;
    }

    /** Frozen, no shop, at the right place. Every tick: a relog, a respawn and other rules of the round change these. */
    private static void keep(ServerPlayer p, View v) {
        if (p.containerMenu != p.inventoryMenu) p.closeContainer();
        p.removeTag("mcv.shopping");
        if (!p.isSpectator() && !p.getAttribute(Attributes.MOVEMENT_SPEED).hasModifier(FREEZE)) Admin.freeze(p);
        if (clock == WAIT && !level.isLoaded(BlockPos.containing(places.middle(v.slot))) || p.isSpectator() && p.getCamera() != p) return; // not loaded yet; a watcher who sits in somebody goes with him
        boolean home = clock >= FLY && v.role != null;
        Vec3 to = home ? places.pos(places.end(v.role.t, v.role.place)) : stay(p, v);
        if (to.equals(v.body) && p.level() == level && p.position().distanceToSqr(to) < 9) return;
        v.body = to;
        if (!home) {
            p.teleportTo(level, to.x, to.y, to.z, 180, 0);
            return;
        }
        place(p, v.role);
        draw(p);
        JsonObject c = places.camera("ct_go");
        Vector3f from = v.role.t ? places.at(VAN_BACK[0]) : places.pos(c).toVector3f(), look = v.role.t ? places.at(VAN_BACK[1]) : places.at(c.get("look")).toVector3f();
        PacketDistributor.sendToPlayer(p, new Shot(from, from, look, c.get("fov").getAsFloat(), 0, HOMEWARD, -1, -1, 0, HOME));
    }

    /** Where the hidden body waits. On the ground: in the air the server takes it for flying and kicks. */
    private static Vec3 stay(ServerPlayer p, View v) {
        if (Math.min(p.requestedViewDistance(), p.server.getPlayerList().getViewDistance()) < SEE)
            return places.pos(places.end(clock >= HIDEOUT - 1 && clock < TRUCK - 1, v.slot % 12));
        Vec3 m = places.middle(v.slot);
        return new Vec3(m.x, level.getHeight(Heightmap.Types.MOTION_BLOCKING, (int) Math.floor(m.x), (int) Math.floor(m.z)), m.z);
    }

    /** The same gun in the hand as the double. */
    private static void draw(ServerPlayer p) {
        for (int i = 0; tester == null && i < 9; i++) if (isPistol(p.getInventory().getItem(i))) {
            p.getInventory().selected = i;
            p.connection.send(new ClientboundSetCarriedItemPacket(i));
            return;
        }
    }

    private static void place(ServerPlayer p, Role r) {
        JsonObject end = places.end(r.t, r.place);
        Vec3 at = places.pos(end);
        p.teleportTo(level, at.x, at.y, at.z, end.get("yaw").getAsFloat(), 0);
    }

    // ---------------------------------------------------------------- the film

    private static void cast() {
        truck = Stage.spawnVehicle(Vehicle.Type.TRUCK, level, places.path("truck", 0).getFirst(), 90);
        van = Stage.spawnVehicle(Vehicle.Type.VAN, level, places.path("van", 0).getFirst(), 0);
        Vec3 knife = places.at(places.part("hideout").get("knife")), bag = places.at(places.part("hideout").get("bag"));
        for (Role r : CAST) {
            if (r.t) {
                JsonObject at = stand(r);
                String pose = at.get("pose").getAsString();
                r.actor = twin(r.skin, places.pos(at), at.get("yaw").getAsFloat()).hold(ItemStack.EMPTY)
                        .play(pose.equals("point_at_map") || pose.equals("look_around") ? "lean_table" : pose); // look_around: the head wanders without aim
                r.actor.lookAt(pose.equals("pack_bag") ? bag : knife);
            } else r.actor = twin(r.skin, truck.position(), 90).holster(gun(r));
        }
        board(false, truck);
        driver(false, truck).ride(truck, 13).calm();
        vanDriver = driver(true, van);
    }

    /** In the level of the film, wherever the player is. */
    private static Actor twin(ServerPlayer p, Vec3 at, float yaw) { return Stage.spawnActor(level, p.getGameProfile(), at, yaw).dress(p); }

    /** Place in the hideout: the last one always packs the bag (12). */
    private static JsonObject stand(Role r) { return places.stand(r.place == count(true) - 1 ? 11 : r.place); }

    /** Same face as the first one of the side. */
    private static Actor driver(boolean t, Vehicle v) {
        ServerPlayer skin = CAST.stream().filter(r -> r.t == t).findFirst().orElse(CAST.getFirst()).skin;
        return twin(skin, v.position(), 0).hold(ItemStack.EMPTY);
    }

    /** Round 1 starts with a pistol. In a match the own one, also when the knife is in the hand; in a test the free one of the side (Kit), never what the tester carries. */
    private static ItemStack gun(Role r) {
        if (tester == null) for (ItemStack s : r.skin.getInventory().items)
            if (isPistol(s)) return s;
        return Shop.gunStack(level.getServer(), r.t ? "tacz:p320" : "tacz:glock_17");
    }

    private static boolean isPistol(ItemStack s) { return Kit.isGun(s) && Shop.category(level.getServer(), Kit.data(s).getString("GunId")).equals("pistol"); }

    /** One side in the order it gets out, the leader first: the one with a short way, he goes to his place last. */
    private static List<Role> crew(boolean t) {
        List<Role> all = new ArrayList<>(CAST.stream().filter(r -> r.t == t).sorted(Comparator.comparing(r -> (t ? VAN_ORDER : TRUCK_ORDER).indexOf(r.place + 1))).toList());
        if (!all.isEmpty()) all.addFirst(all.remove(Math.min(all.size(), FULL) - 1));
        return all;
    }

    /** Calm on the bench, the eyes on the one opposite: every sit_sway swings the head by 25 degrees, and the body rolls with the vehicle anyway. */
    private static void board(boolean t, Vehicle in) {
        List<Role> all = crew(t);
        for (int i = 0; i < all.size(); i++) all.get(i).actor.ride(in, (t ? VAN_SEATS : TRUCK_SEATS)[i]).calm();
    }

    /** Orders to vehicles and doubles that belong to a cut go out one tick before their shot: they reach the client together. */
    private static void play(MinecraftServer server) {
        switch (clock) {
            case 0 -> {
                List<Vector3f> way = Arrays.stream(FLIGHT).map(places::at).toList();
                send(server, new Shot(way.getFirst(), way.get(way.size() - 2), way.get(1), 75, 70, DRIFT, -1, -1, 0, TEXTS, way));
            }
            case STREET -> truck.drive(places.path("truck", 0), STREET_TICKS);
            case STREET + STREET_DRIFT, INSIDE - 1 + INNER_DRIFT, ARRIVE + ARRIVE_DRIFT -> truck.play("drift");
            case DRIFT -> shot(server, "truck_drift", truck, 5, 0);
            case INSIDE - 1 -> truck.drive(places.path("truck", INNER_FROM), INNER_TICKS);
            case INSIDE -> { // from the partition to the back doors; a small team sits at the doors, so closer
                float z = count(false) > 6 ? 1.3F : -0.2F;
                send(server, new Shot(new Vector3f(0, 2.3F, z), new Vector3f(0.15F, 2.25F, z - 0.25F), new Vector3f(0, 1.75F, -3.2F), 78, 74,
                        HIDEOUT - INSIDE, truck.getId(), -1, 1.1F, ROOM));
            }
            case INSIDE + 22 -> { // the first two agree: it is about to begin
                List<Role> all = crew(false);
                for (Role r : all.subList(0, Math.min(2, all.size()))) r.actor.play("nod");
            }
            case HIDEOUT - 1 -> { // gestures that run once begin with the picture
                for (Role r : CAST) if (r.t) {
                    String pose = stand(r).get("pose").getAsString();
                    if (pose.equals("point_at_map") || pose.equals("arms_wide")) r.actor.play(pose);
                }
            }
            case HIDEOUT -> shot(server, "hideout_wide", null, 0, ROOM);
            case KNIFE -> {
                JsonObject a = places.camera("knife_zoom_start"), b = places.camera("knife_zoom_end");
                send(server, new Shot(places.pos(a).toVector3f(), places.pos(b).toVector3f(), places.at(b.get("look")).toVector3f(),
                        a.get("fov").getAsFloat(), b.get("fov").getAsFloat(), BAG - KNIFE, -1, -1, 0, ROOM));
            }
            case PACK -> {
                Actor a = standing("pack_bag");
                if (a != null) a.play("pack_bag");
            }
            case BAG -> shot(server, "hideout_bag", null, 0, ROOM);
            case VAN_DRIVE -> van.drive(places.path("van", 0), VAN_TICKS, false, true);
            case VAN - 1 -> {
                vanDriver.ride(van, 13).calm();
                for (Role r : CAST) if (r.t) r.actor.lookStraight().holster(gun(r));
                board(true, van);
            }
            case VAN -> shot(server, "van_arrival", van, 4, 0);
            case VAN_DOOR -> van.play("side_door_open");
            case VAN_OUT -> dismount(server, "van_dismount", VAN_BACK, TRUCK - VAN_OUT);
            case VAN_FIRST -> getOut(true, van);
            case ARRIVE -> truck.drive(places.path("truck", ARRIVE_FROM), ARRIVE_TICKS, false, true);
            case TRUCK -> shot(server, "truck_arrival", truck, 5, 0);
            case TRUCK_DOOR -> truck.play("doors_open");
            case TRUCK_OUT -> {
                dismount(server, "truck_dismount", TRUCK_BACK, GO - TRUCK_OUT);
                getOut(false, truck);
            }
            case GO - 1 -> { // a cut: all stand ready a few steps behind their places
                Stage.drop();
                for (Role r : CAST) {
                    JsonObject end = places.end(r.t, r.place);
                    double[] from = (r.t ? T_RUN : CT_RUN)[r.place];
                    r.actor.calm().lookStraight().hold(gun(r)).put(new Vec3(places.at(new double[]{from[0], end.getAsJsonArray("pos").get(1).getAsDouble(), from[1]})), end.get("yaw").getAsFloat()).play(end.get("pose").getAsString());
                }
            }
            case FLY - RUN_UP - TURN -> {
                for (Role r : CAST) {
                    JsonObject end = places.end(r.t, r.place);
                    Vec3 to = places.pos(end);
                    float yaw = end.get("yaw").getAsFloat();
                    boolean turns = Math.abs(Mth.wrapDegrees(yaw(r.actor.position(), to) - yaw)) > 60;
                    Stage.later(turns ? 1 : 1 + TURN, () -> {
                        r.actor.moveTo(to, LAST_RUN).play("run").then("stand_aim"); // nearest to how a real player holds a gun
                        steps(r.actor);
                        then(r.actor, () -> r.actor.face(yaw));
                    });
                }
            }
            case GO -> shot(server, "ct_go", null, 0, FLASH);
            default -> {}
        }
    }

    /** The leader first: he steps aside and shows the others the way. They follow one after the other, he goes to his own place last. */
    private static void getOut(boolean t, Vehicle from) {
        List<Role> all = crew(t);
        Role lead = all.isEmpty() ? null : all.getFirst();
        Vec3 ground = from.anchor("exit");
        int gap = Math.clamp(GAP * (FULL - 1) / Math.max(1, all.size() - 1), 4, GAP);
        int[] shown = {-SIGNAL, 0}; // tick of the last signal and its yaw
        for (int i = 0; i < all.size(); i++) {
            Role r = all.get(i);
            List<Vec3> way = places.way(places.end(t, r.place).get("path_from_door"));
            boolean end = i == all.size() - 1;
            if (i > 0) Stage.later(1 + LEAD + (i - 1) * gap, () -> leave(r, from, t, way.getFirst(), () -> direct(lead.actor, way, ground, shown), () -> {
                run(r, way);
                if (end) Stage.later(FOLLOW, () -> run(lead, leadWay(t, lead)));
            }));
            else if (end) Stage.later(1, () -> leave(r, from, t, way.getFirst(), () -> {}, () -> run(r, way))); // alone: nobody to lead
            else {
                Vec3 spot = new Vec3(places.at(t ? VAN_LEAD[0] : TRUCK_LEAD[0]));
                Stage.later(1, () -> leave(r, from, t, spot, () -> {}, () -> {
                    r.actor.moveTo(spot, ticks(ground.distanceTo(spot), RUN)).play("run").then("idle");
                    steps(r.actor);
                    then(r.actor, () -> r.actor.lookAt(ground.add(0, 1.6, 0)).face(yaw(spot, ground)));
                }));
            }
        }
    }

    /** Along the aisle to the door and a jump out of it. jumps: the feet are about to leave, lands: the knees are straight again. next: where the way goes on. */
    private static void leave(Role r, Vehicle from, boolean t, Vec3 next, Runnable jumps, Runnable lands) {
        Actor a = r.actor;
        Vec3 ground = from.anchor("exit"), door = ground.subtract(Vec3.directionFromRotation(0, from.getYRot() + (t ? 90 : 180)).scale(1.5)).add(0, from.seat(1).y - ground.y, 0);
        sound("intro_gear", a);
        a.moveTo(door, ticks(a.position().distanceTo(door), WALK)).play("walk");
        then(a, () -> {
            a.jump(ground, "run");
            jumps.run();
            Stage.later(5, () -> a.face(yaw(ground, next))); // in the air
            Stage.later(JUMP, () -> sound("intro_land", a));
            then(a, () -> Stage.later(LAND, lands));
        });
    }

    /** From where he stands to his place. */
    private static void run(Role r, List<Vec3> way) {
        JsonObject end = places.end(r.t, r.place);
        Vec3 at = r.actor.position();
        List<Vec3> run = round(at, way);
        double length = at.distanceTo(run.getFirst());
        for (int i = 1; i < run.size(); i++) length += run.get(i).distanceTo(run.get(i - 1));
        r.actor.lookStraight().moveAlong(run, ticks(length, RUN)).play("run").then(end.get("pose").getAsString());
        steps(r.actor);
        then(r.actor, () -> r.actor.face(end.get("yaw").getAsFloat()));
    }

    /** A boot on the ground every four ticks: two in one round of the animation run (0.6 s, 1.5 times as fast). Less often in slow motion. */
    private static void steps(Actor a) {
        Stage.later(clock < FLY ? 4 : Math.round(4 / pace((clock - FLY) / (float) HOMEWARD)), () -> {
            if (!a.moving()) return;
            sound("intro_steps", a);
            steps(a);
        });
    }

    /** The way of the leader begins beside the door: the points at the door are left out. */
    private static List<Vec3> leadWay(boolean t, Role lead) {
        List<Vec3> way = new ArrayList<>(places.way(places.end(t, lead.place).get("path_from_door")));
        if (way.size() > 1) way.removeFirst();
        double[][] spot = t ? VAN_LEAD : TRUCK_LEAD;
        for (int i = spot.length - 1; i > 0; i--) way.addFirst(new Vec3(places.at(spot[i])));
        return way;
    }

    /** Body, head and hand of the leader point where the one who jumps now has to run. One signal is for all who run the same way, then he looks at the door again. */
    private static void direct(Actor lead, List<Vec3> way, Vec3 door, int[] shown) {
        float to = yaw(lead.position(), way.get(Math.min(1, way.size() - 1)).lerp(way.getLast(), 0.5));
        boolean other = Math.abs(Mth.wrapDegrees(to - shown[1])) > 25;
        if (clock - shown[0] < (other ? SIGNAL / 2 : SIGNAL)) return;
        boolean first = shown[0] < 0;
        shown[0] = clock;
        shown[1] = Math.round(to);
        lead.lookStraight().face(to);
        lead.play(first || !other ? "hand_signal_forward" : "wave");
        Stage.later(22, () -> {
            if (shown[0] == clock - 22 && !lead.moving()) lead.lookAt(door.add(0, 1.6, 0));
        });
    }

    private static float yaw(Vec3 from, Vec3 to) { return (float) Math.toDegrees(Math.atan2(from.x - to.x, to.z - from.z)); }

    /** When the running movement has ended. */
    private static void then(Actor a, Runnable what) {
        Stage.later(1, () -> {
            if (a.moving()) then(a, what);
            else what.run();
        });
    }

    private static int ticks(double way, double speed) { return Math.max(1, (int) Math.round(way / speed * 20)); }

    /** A point per block, so the curve through them cannot swing out, with the corners a little rounded: nobody runs sideways. */
    private static List<Vec3> round(Vec3 at, List<Vec3> way) {
        List<Vec3> fine = new ArrayList<>(List.of(at));
        for (Vec3 to : way) {
            Vec3 a = fine.getLast();
            for (int i = 1, n = Math.max(1, (int) Math.ceil(a.distanceTo(to))); i <= n; i++) fine.add(a.lerp(to, i / (double) n));
        }
        List<Vec3> out = new ArrayList<>();
        for (int i = 1; i < fine.size(); i++) out.add(i == fine.size() - 1 ? fine.get(i) : fine.get(i).scale(0.5).add(fine.get(i - 1).add(fine.get(i + 1)).scale(0.25)));
        return out;
    }

    /** A camera of anchors.json. It moves in slowly, or stands and follows a vehicle. */
    private static void shot(MinecraftServer server, String name, Vehicle at, float rumble, int flags) {
        JsonObject c = places.camera(name);
        Vec3 from = places.pos(c), look = places.at(c.get("look"));
        float fov = c.get("fov").getAsFloat();
        send(server, new Shot(from.toVector3f(), from.lerp(look, at == null ? 0.06 : 0).toVector3f(), look.toVector3f(), fov, fov - 3, 80, -1, at == null ? -1 : at.getId(), rumble, flags));
    }

    private static void dismount(MinecraftServer server, String name, double[][] back, int ticks) {
        JsonObject c = places.camera(name);
        Vector3f from = places.pos(c).toVector3f(), look = places.at(c.get("look")).toVector3f(), to = places.at(back[0]), end = places.at(back[1]);
        float fov = c.get("fov").getAsFloat();
        send(server, new Shot(from, to, look, fov, fov, ticks, -1, -1, 0, 0, List.of(from, look, from, look, to, end, to, end))); // stands for the first third
    }

    private static void send(MinecraftServer server, Shot s) {
        last = s;
        for (ServerPlayer p : online(server)) PacketDistributor.sendToPlayer(p, s);
    }

    // ---------------------------------------------------------------- end

    /** The film is over, skipped or the match is paused: everybody and everything at its end place, the buy phase begins. */
    private static void finish(MinecraftServer server) {
        if (!on) return;
        boolean match = tester == null;
        try {
            park(Vehicle.Type.TRUCK, truck, "truck");
            park(Vehicle.Type.VAN, van, "van");
            barriers(server, true); // before the ring: that one takes only what is still air
        } catch (RuntimeException e) {
            LOG.error("mcvfog: cannot park the vehicles of the intro", e); // the match must go on
        }
        parked = match ? Loot.score("mcv.game", "#match") : -1;
        close(server, true);
        if (!match) return;
        Maps.round(server);
        server.getPlayerList().getPlayers().stream().filter(p -> p.getTags().contains("mcv.player")).findFirst().ifPresent(p -> McvFog.function(p, "intro/buy"));
    }

    private static void park(Vehicle.Type type, Vehicle v, String name) {
        JsonObject stop = places.part(name).getAsJsonObject("stop");
        float yaw = stop.get("yaw").getAsFloat();
        if (v == null || v.isRemoved()) Stage.park(type, level, places.pos(stop), yaw);
        else Stage.park(v.put(places.pos(stop), yaw));
    }

    /** Every way out of the film. home: all to their end places. */
    private static void close(MinecraftServer server, boolean home) {
        on = false; // first: what follows may come back here
        Skip.stop();
        for (ServerPlayer p : online(server)) back(p, IN.get(p.getUUID()), home);
        IN.clear();
        ROLES.clear();
        CAST.clear();
        Stage.clear();
        for (ChunkPos c : CHUNKS) level.getChunkSource().removeRegionTicket(TICKET, c, 2, "intro");
        if (all != null) for (ChunkPos c : all.chunks) level.getChunkSource().removeRegionTicket(TICKET, c, 1, "sight");
        first = all = null;
        CHUNKS.clear();
        truck = van = null;
        vanDriver = null;
        tester = null;
        last = null;
    }

    /** Body and camera are free again. Who was taken to the lobby meanwhile stays there. */
    private static void back(ServerPlayer p, View v, boolean home) {
        if (v.role != null && !p.isSpectator() && (home || v.body != null && p.level() == level && p.position().distanceToSqr(v.body) < 100)) place(p, v.role);
        thaw(p);
        v.sight = null;
        chunks(p);
        PacketDistributor.sendToPlayer(p, new Film(OVER, 0, 0));
        PacketDistributor.sendToPlayer(p, new McvFog.Inside(p.getTags().contains("mcv.inside"))); // the shots have changed it on the client
    }

    /** Not when the host froze everybody, or a gun game begins after a test: that one starts frozen. */
    private static void thaw(ServerPlayer p) {
        boolean stay = Admin.paused() || Loot.score("mcv.game", "#freeze") == 1 || Loot.score("mcv.game", "#state") == 1 && Loot.score("mcv.game", "#ladder") == 1;
        if (!stay) Admin.unfreeze(p);
    }

    /** Before the player is saved: nobody comes back frozen on a roof. */
    private static void logout(ServerPlayer p) {
        View v = IN.remove(p.getUUID());
        if (v == null) return;
        if (v.role != null && !p.isSpectator() && p.level() == level) {
            Vec3 at = places.pos(places.end(v.role.t, v.role.place));
            p.moveTo(at.x, at.y, at.z, 0, 0);
        }
        if (tester == null && v.role != null) p.addTag("mcv.shopping"); // back after the film: the buy phase runs and nobody opens it for him (keep() takes it away again)
        thaw(p);
    }

    // ---------------------------------------------------------------- parked vehicles

    private static void clear(MinecraftServer server) {
        if (parked != 0) Stage.unpark();
        parked = 0;
        barriers(server, false);
    }

    /** Where the vehicles stand nobody walks through. Only in air, and the storage knows the cells: only those go away again. */
    private static void barriers(MinecraftServer server, boolean put) {
        CompoundTag game = server.getCommandStorage().get(Maps.GAME).copy();
        ServerLevel world = server.overworld();
        if (put) {
            List<Long> cells = new ArrayList<>();
            for (String name : List.of("truck", "van")) for (JsonElement e : places.part(name).getAsJsonArray("body")) {
                BlockPos at = BlockPos.containing(places.at(e));
                if (world.getBlockState(at).isAir()) cells.add(at.asLong());
            }
            game.putLongArray(BODY, cells);
            server.getCommandStorage().set(Maps.GAME, game); // first the note, then the blocks: a crash leaves nothing behind
            for (long at : cells) world.setBlock(BlockPos.of(at), Blocks.BARRIER.defaultBlockState(), 2 | 16);
        } else if (game.contains(BODY)) {
            for (long at : game.getLongArray(BODY)) if (world.getBlockState(BlockPos.of(at)).is(Blocks.BARRIER)) world.setBlock(BlockPos.of(at), Blocks.AIR.defaultBlockState(), 2 | 16);
            game.remove(BODY);
            server.getCommandStorage().set(Maps.GAME, game);
        }
    }

    // ---------------------------------------------------------------- commands

    /** Under /mcv cinematic (permission 2). match: only for round/start, 1 = the film runs. */
    static LiteralArgumentBuilder<CommandSourceStack> command() {
        return Commands.literal("intro").executes(c -> test(c.getSource(), false))
                .then(side("ct", false)).then(side("t", true))
                .then(Commands.literal("music").then(Commands.argument("number", IntegerArgumentType.integer(1, 2)).executes(c -> {
                    music = IntegerArgumentType.getInteger(c, "number");
                    c.getSource().sendSuccess(() -> Component.literal("The next intro plays music " + music), false);
                    return music;
                })))
                .then(Commands.literal("match").executes(c -> match(c.getSource().getServer()) ? 1 : 0))
                .then(Commands.literal("clear").executes(c -> {
                    if (on || Loot.matchRunning()) {
                        c.getSource().sendFailure(Component.literal("Not now: a match or the intro is running"));
                        return 0;
                    }
                    clear(c.getSource().getServer());
                    c.getSource().sendSuccess(() -> Component.literal("Truck, van and their barriers are gone"), false);
                    return 1;
                }));
    }

    /** intro ct|t [place] [number of CT] [number of T]: the others are doubles of the caller. */
    private static LiteralArgumentBuilder<CommandSourceStack> side(String name, boolean t) {
        var n = IntegerArgumentType.integer(1, 12);
        return Commands.literal(name).executes(c -> test(c.getSource(), t))
                .then(Commands.argument("place", n).executes(c -> test(c.getSource(), t, IntegerArgumentType.getInteger(c, "place"), FULL, FULL))
                        .then(Commands.argument("cts", n).then(Commands.argument("ts", n).executes(c -> test(c.getSource(), t,
                                IntegerArgumentType.getInteger(c, "place"), IntegerArgumentType.getInteger(c, "cts"), IntegerArgumentType.getInteger(c, "ts"))))));
    }

    private Intro() {}
}
