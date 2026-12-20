package mcv.mcvfog;

import mcv.mcvfog.actor.Actor;
import mcv.mcvfog.actor.Stage;
import mcv.mcvfog.actor.Vehicle;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.core.BlockPos;
import net.minecraft.core.particles.BlockParticleOption;
import net.minecraft.core.particles.DustParticleOptions;
import net.minecraft.core.particles.ParticleTypes;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.network.chat.Component;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.util.Mth;
import net.minecraft.util.RandomSource;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.Vec3;
import net.neoforged.neoforge.network.PacketDistributor;
import org.joml.Vector3f;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static mcv.mcvfog.PassFilm.at;

/**
 * Intro of map 2 "Pass" (about 80 s, round 1 of Bomb Defuse on alpine_pass). Round 2 story (2026-12-21, docs/plan_map2/REWORK_2026-12-21.md):
 * high view over the pass and the railway viaduct, the convoy comes in from the west; inside the cargo truck the player CTs sit by the tailgate,
 * NPCs deeper in; the T players watch from the slope at their spawn with spyglasses. RPG on the tank, the convoy stops, the tailgate drops and the
 * player CTs run out to the rocks of A back; a far sniper; the NPCs who try to get out die when a second RPG blows the truck up. A rocket brings
 * the central pillar of the viaduct down (staged: pieces break off, the deck sags and falls, the spans follow). The CT commander radios from
 * cover and marks with the laser; a jet (short cockpit view) fires two missiles on the T side, the Ts run, their leader waves them in.
 * STATUS ACTIVE, then the flight home into the own body (IntroClient).
 * Ticks from docs/plan_map2/audio_markers.json (tools/mcbuild/pass_film_check.py compares them). Places: local map coordinates (ANCHORS.md).
 * The map is placed in the state after the film: the film puts the blocks of before in its black wait (ambush.bin: rockfall west, crater east,
 * viaduct) and the after-state back at its ticks.
 */
final class PassIntro implements PassFilm.Script {
    // ---------------------------------------------------------------- timeline (ticks; S01..S19 of audio_markers.json)
    static final int CONVOY = 102, CLOSE = 249, FACE = 299, LAUNCHER = 349, LIFT = 397, RPG = 432, HIT = 440, FIGHT = 474, SNIPER = 509, BULLET = 520,
            BULLET_HIT = 536, GRENADE = 543, ROCK = 612, LASER = 715, FLARE = 790, JET = 852, MISSILE = 920, INCOMING = 950, IMPACT = 990, SIGNAL = 1060,
            SMOKE = 1127, LAST = 1333, STING1 = 1368, STING2 = 1437, STATUS = 1497, PING = 1557, FLY = 1557, END = 1593;
    /** Track 2 starts here (AUDIO.md: its first transient lands on HIT); track 1 plays its whole file from 0. Track 2 ends itself at 1587. */
    static final int MUSIC2 = 385, MUSIC2_END = 1587;
    /** Cuts in order, for the check script. Round 2: fewer cuts (the truck shot holds over FACE, the sniper shot over BULLET and BULLET_HIT). */
    static final int[] CUTS = {0, CONVOY, CLOSE, LAUNCHER, LIFT, RPG, HIT, FIGHT, SNIPER, GRENADE, ROCK, LASER, FLARE, JET, MISSILE,
            INCOMING, IMPACT, SIGNAL, SMOKE, LAST, STING1, STING2, STATUS};
    static final int HOMEWARD = 60;                                 // flight home in slow motion, as in the Duomo intro
    static final int MAIN = 5;                                      // doubles per side; more players watch without a double
    /** Radio beat (text track): the commander on the field radio from LASER, then he marks with the laser. No voice, no radio sound in the pack. */
    static final int RADIO = LASER, RADIO_END = LASER + 30;
    private ItemStack held = ItemStack.EMPTY;
    private static final int STOP = 440, ROCK_HIT = ROCK + 14, GONE = STATUS - 1, T_HOME = SMOKE + 120;
    /** Truck: doors open, the players get out (one every OUT_STEP), the NPCs try, the second RPG (TRUCK_HIT). */
    private static final int DOORS = HIT + 12, OUT = FIGHT - 6, OUT_STEP = 5, NPC_OUT = GRENADE + 4, TRUCK_RPG = GRENADE + 16, TRUCK_HIT = GRENADE + 24;
    /** Falling pieces of the collapse: block displays, at most this many in all. */
    private static final int PIECES = 140;

    // ---------------------------------------------------------------- places (local; the check script reads CAM_ and GROUND_ names)
    // layout V2b + viaduct (pass_build.py, ANCHORS.md): the convoy comes from the west on the track over A, the tank leads up the trail to Long;
    // T ambushers on the Pulpit, Outside long, A long, the Hump; T players in the gallery under the T spawn rock; rockfall west, crater east;
    // the viaduct x 282..288 N-S, central pillar x 281..289, z 211..217 in the Ford
    static final double[] CAM_S01A = {300, 118, 135}, CAM_S01B = {282, 106, 152}, LOOK_S01 = {205, 52, 170};
    static final double[] CAM_S02A = {292, 54.2, 174}, CAM_S02B = {294, 54.4, 174.5};
    static final double[] CAM_S04A = {368.5, 48.2, 199.5}, CAM_S04B = {369.5, 48.4, 200.5}, LOOK_S04 = {378, 47.6, 199};
    static final double[] CAM_S05 = {377.5, 51.5, 187.5}, CAM_S06A = {368, 54, 176}, CAM_S06B = {371, 55.5, 178};
    static final double[] CAM_S07A = {275.5, 54.6, 177.5}, CAM_S07B = {274.5, 54.9, 178.5}, LOOK_S07 = {270, 53, 170};
    static final double[] CAM_S09A = {281, 55, 176}, CAM_S09B = {281.5, 55.4, 176.6};
    static final double[] CAM_S10A = {334, 84, 238}, CAM_S10B = {330, 86, 233}, LOOK_S10 = {285, 60, 212};
    static final double[] CAM_S11B = {238, 53.4, 194};
    static final double[] CAM_S12A = {292, 54.5, 172}, CAM_S12B = {291, 55, 171};
    static final double[] CAM_S13C = {456, 56, 190};
    static final double[] CAM_S14A = {448, 56, 192}, CAM_S14B = {452, 58, 194}, LOOK_S14 = {412, 50, 186};
    static final double[] CAM_S14S = {364.5, 48.5, 206.5}, CAM_S14T = {365.5, 48.8, 207.5}, LOOK_S14S = {376, 47.5, 200};
    static final double[] CAM_S15A = {246, 90, 236}, CAM_S15M = {300, 90, 244}, CAM_S15B = {372, 92, 240}, LOOK_S15A = {285, 64, 205}, LOOK_S15B = {380, 52, 186};
    static final double[] CAM_S16A = {350, 54, 171}, CAM_S16B = {351, 54.2, 171.5};
    static final double[] CAM_S17A = {288, 54.5, 173}, CAM_S17B = {289.5, 54.7, 173};
    static final double[] CAM_S18A = {236, 76, 166}, CAM_S18B = {236.1, 76, 166.2}, LOOK_S18 = {267, 59.5, 148};
    static final double[] CAM_S19 = {300, 110, 280}, LOOK_S19 = {300, 64, 205};
    /** Play state of the vehicles (ANCHORS.md "Layout V2 (built)", vehicle placements; the schematic holds their barrier bodies): parked at the end
     * of the film and whenever a match runs on the map without them. Yaw: front = (-sin, cos). CARGO1 and CARGO3 are intact, CARGO2 is the wreck on A. */
    static final double[] GROUND_MLRS = {285.5, 52, 165.5}, GROUND_TANK = {359.5, 51, 169.5}, GROUND_CARGO1 = {241.5, 52, 165.5}, GROUND_CARGO2 = {273.5, 52, 165.5},
            GROUND_CARGO3 = {221.5, 52, 185.5};
    static final float YAW_MLRS = -90, YAW_ROAD = -90, YAW_CARGO2 = 180, YAW_CARGO3 = 180;
    static final double[] GROUND_CT_SPAWN = {236, 52, 214}, GROUND_T_SPAWN = {388, 46, 204}, SITE_A = {285, 52, 165}, SITE_B = {285, 30, 245};
    /** Cover of the player CTs after the truck (A back, behind the rock of the A back corner) and of the cargo1 crew (south of their truck). */
    static final double[] GROUND_COVER = {249, 52, 184}, GROUND_COVER1 = {239, 52, 169};
    /** Ways (floors checked by pass_film_check): players off cargo2 to GROUND_COVER, the doomed NPCs off cargo2, the pull back over A back. */
    static final double[][] GROUND_OUT = {{267, 52, 173}, {261, 52, 179}, {255, 52, 182}}, GROUND_NPC_OUT = {{271, 52, 174}, {266, 52, 178}},
            GROUND_BACK = {{244, 52, 186}, {238, 52, 198}, {236, 52, 216}};
    /** The sniper's mark: the rock at the cover of the players, just as they come (a near miss, they duck). */
    static final double[] SNIPE = {249.5, 53.5, 184.5};
    /** Gallery Ts (by GALLERY index): away from the missiles (GROUND_RUN), then, when their leader waves them in, down the slope towards the sites (GROUND_RUSH). */
    static final double[][] GROUND_RUN = {{369.5, 46, 197.5}, {371, 46, 200}, {373, 46, 196.5}, {375, 46, 202}, {377, 46, 198}, {379, 46, 200}, {381, 46, 196.5}, {382, 46, 202}, {384, 46, 198}, {386, 46, 200}, {387, 46, 196.5}},
            GROUND_RUSH = {{369.5, 46, 197.5}, {368, 46, 200}, {370, 46, 196.5}, {370, 46, 202}, {372, 46, 198}, {374, 46, 200}, {376, 46, 196.5}, {377, 46, 202}, {379, 46, 198}, {381, 46, 200}, {382, 46, 196.5}};
    /** Where the rocket hits the central pillar (its north face, upper half). */
    static final double[] PILLAR_HIT = {285.5, 60, 210.6};
    /** Track (unpaved, local x z), west to Long; x rises along it. */
    private static final double[] TRACK_X = {90, 130, 158, 186, 226, 236, 252, 267, 285, 300, 306, 316, 326, 338, 348, 362},
            TRACK_Z = {160, 166, 174, 173, 177, 168, 164, 164, 165, 168, 171, 172, 167, 166, 173, 172};
    /** T ambushers: 0 rifle and 1 RPG on the Pulpit, 2 RPG at Outside long, 3 RPG on A long (the pillar), 4 sniper up on the ridge east of A (62 blocks from his mark, clear line: pass_film_check), 5 rifle on the south rim. */
    static final double[][] SHELF = {{267, 58, 148}, {270, 58, 150}, {376, 49, 185}, {304, 52, 170}, {308, 67, 164}, {212, 65, 186}};
    static final double[][] GALLERY = {{372.5, 46, 197.5}, {374, 46, 200}, {376, 46, 196.5}, {378, 46, 202}, {380, 46, 198}, {382, 46, 200},
            {384, 46, 196.5}, {385, 46, 202}, {387, 46, 198}, {389, 46, 200}, {390, 46, 196.5}};
    private static final double[] LAST_TARGET = {367, 57, 170}, SECOND = {426, 52, 196};
    /** Seats of the cargo truck (MODELS_ROCKETS.md: 1..6 right bench front to back, 7..12 left bench): players by the tailgate, NPCs deeper in. */
    private static final int[] SEATS_PLAYERS = {6, 12, 5, 11, 4}, SEATS_NPC = {10, 3, 9, 2, 8, 1, 7};
    /** Wide Steve for every NPC: one skin field each (textures value, "" = Steve). 0..7 CT, 8..13 T ambushers, 14..19 T in the gallery. */
    static final String[] SKINS = {"", "", "", "", "", "", "", "", "", "", "", "", "", "", "", "", "", "", "", ""};
    static final int CT_NPC = 8, SHELF_NPC = 6, GALLERY_NPC = 6, DOOMED = 4;

    // ---------------------------------------------------------------- start

    private static final PassIntro FILM = new PassIntro();

    /** round/start of round 1 (line for the coordinator): true when the film runs, then mcv:intro/buy opens the buy phase after it. */
    static boolean match(MinecraftServer server) {
        var game = server.getCommandStorage().get(Maps.GAME);
        if (!Loot.matchRunning() || Loot.score("mcv.game", "#round") != 1 || Loot.score("mcv.game", "#state") != 1
                || !game.getString("mode").equals("defuse") || !game.getString("map").equals(PassFilm.KEY)) return false;
        List<ServerPlayer> in = PassFilm.players(server);
        if (in.isEmpty() || !PassFilm.begin(server, FILM, null)) return false;
        int ct = 0, t = 0;
        for (ServerPlayer p : in) {
            boolean side = PassFilm.isT(p);
            PassFilm.role(p, side, side ? t++ : ct++);
        }
        Maps.open(server);
        return true;
    }

    /** One player; all other main places are doubles of the same player. */
    static int test(CommandSourceStack s, boolean t) {
        ServerPlayer p = s.getPlayer();
        if (p == null || Loot.matchRunning() || PassFilm.on() || !p.isAlive() || p.isSpectator() || !PassFilm.begin(p.server, FILM, p)) return PassFilm.refuse(s);
        PassFilm.Role me = PassFilm.role(p, t, 0);
        me.home = null; // set in cast: the spawn of the side
        for (int i = 1; i < MAIN; i++) PassFilm.CAST.add(new PassFilm.Role(t, i, p, null, 0));
        for (int i = 0; i < MAIN; i++) PassFilm.CAST.add(new PassFilm.Role(!t, i, p, null, 0));
        s.sendSuccess(() -> Component.literal("Pass intro: test as " + (t ? "T" : "CT")), false);
        return 1;
    }

    // ---------------------------------------------------------------- script

    private Vehicle tank, mlrs, cargo1, cargo2, jet;
    /** ct: all CT actors that live to the end (players + cargo1 crew); players: the CT doubles; doomed: the NPCs in cargo2; crew: the cargo1 NPCs. */
    private final List<Actor> ct = new ArrayList<>(), players = new ArrayList<>(), doomed = new ArrayList<>(), crew = new ArrayList<>(),
            shelf = new ArrayList<>(), gallery = new ArrayList<>(), npcs = new ArrayList<>();
    private final List<ItemStack> galleryGuns = new ArrayList<>();
    private final List<PassFilm.Role> ctRoles = new ArrayList<>(), tRoles = new ArrayList<>();
    private final List<Shell> shells = new ArrayList<>();
    private final List<Piece> pieces = new ArrayList<>();
    private int pieceCount;
    private Vec3 jetWas = Vec3.ZERO, jetSpeed = Vec3.ZERO;
    /** Lowest removed cell per column of the viaduct (local x, z packed): the pieces fall to the ground under it. */
    private final Map<Long, Integer> lowest = new HashMap<>();
    private Actor rpgman, sniper, thrower, pillarman, commander;
    private boolean prepared;
    private final RandomSource rng = RandomSource.create(7);

    @Override public String name() { return "pass_intro"; }
    @Override public int length() { return END; }
    @Override public boolean moveBodies() { return true; }
    @Override public boolean valid() { return PassFilm.testing() || Loot.score("mcv.game", "#round") == 1 && Loot.score("mcv.game", "#state") == 1; }

    @Override
    public List<Vec3[]> views() {
        List<Vec3[]> v = new ArrayList<>();
        double[][][] pairs = {{CAM_S01A, LOOK_S01}, {CAM_S02A, {150, 52, 168}}, {CAM_S04A, LOOK_S04}, {CAM_S06A, GROUND_TANK}, {CAM_S07A, LOOK_S07},
                {SHELF[4], SNIPE}, {CAM_S09A, GROUND_CARGO2}, {CAM_S10A, LOOK_S10}, {CAM_S11B, {240, 90, 180}}, {CAM_S12A, {120, 98, 168}},
                {CAM_S13C, LOOK_S14}, {CAM_S14A, LOOK_S14}, {CAM_S14S, LOOK_S14S}, {CAM_S15A, LOOK_S15A}, {CAM_S15B, LOOK_S15B}, {CAM_S16A, LAST_TARGET},
                {CAM_S17A, GROUND_CARGO2}, {CAM_S18A, LOOK_S18}, {CAM_S19, LOOK_S19}};
        for (double[][] p : pairs) v.add(new Vec3[]{new Vec3(p[0][0], p[0][1], p[0][2]), new Vec3(p[1][0], p[1][1], p[1][2])});
        return v;
    }

    /** Black wait: the blocks of before the film go in (remembered first, PassFilm puts them back). */
    @Override
    public boolean prepare() {
        if (prepared) return true;
        prepared = true;
        var a = PassFilm.ambush();
        for (List<long[]> cells : a.groups().values()) for (long[] c : cells) PassFilm.later(local(c[0]), a.palette().get((int) c[1]));
        return true;
    }

    private static BlockPos local(long packed) {
        BlockPos l = BlockPos.of(packed);
        return BlockPos.containing(at(l.getX(), l.getY(), l.getZ()));
    }

    private static final Comparator<long[]> BOTTOM_UP = Comparator.comparingInt(c -> BlockPos.getY(c[0]));
    /** Deck: the middle over the pillar first, then out to the neighbour piers (the deck sags, breaks and the break runs outwards). */
    private static final Comparator<long[]> FROM_PILLAR = Comparator.<long[]>comparingInt(c -> Math.abs(BlockPos.getZ(c[0]) - 214)).thenComparingInt(c -> -BlockPos.getY(c[0]));
    private final Map<String, List<long[]>> sorted = new HashMap<>();

    /** Puts one group of the ambush back (the state as played) in slices: part of n. Returns the cells of the slice (local packed + palette index). */
    private List<long[]> reveal(String group, int part, int parts, Comparator<long[]> order) {
        List<long[]> cells = sorted.computeIfAbsent(group, g -> {
            List<long[]> l = new ArrayList<>(PassFilm.ambush().groups().getOrDefault(g, List.of()));
            l.sort(order);
            return l;
        });
        List<long[]> out = new ArrayList<>();
        List<Long> slice = new ArrayList<>();
        int from = cells.size() * part / parts, to = cells.size() * (part + 1) / parts;
        for (int i = from; i < to; i++) {
            out.add(cells.get(i));
            slice.add(local(cells.get(i)[0]).asLong());
        }
        PassFilm.undo(slice);
        return out;
    }

    // ---------------------------------------------------------------- cast

    /** Middle of the track at x (straight between the TRACK points). */
    private static double roadZ(double x) {
        int i = 1;
        while (i < TRACK_X.length - 1 && x > TRACK_X[i]) i++;
        return Mth.lerp(Mth.clamp((x - TRACK_X[i - 1]) / (TRACK_X[i] - TRACK_X[i - 1]), 0, 1), TRACK_Z[i - 1], TRACK_Z[i]);
    }

    /** Feet on the open ground (track, A, Long, CT spawn; under the cliffs round them). */
    private static Vec3 floor(double x, double z) { Vec3 w = at(x, 0, z); return new Vec3(w.x, PassFilm.ground(x, 66, z), w.z); }

    /** Feet on the floor under a local height (shelf, gallery under the T spawn rock). */
    private static Vec3 on(double[] p) { Vec3 w = at(p[0], 0, p[2]); return new Vec3(w.x, PassFilm.ground(p[0], p[1] + 2, p[2]), w.z); }

    private static Vec3 w(double[] p) { return at(p[0], p[1], p[2]); }

    private static List<Vec3> road(double x0, double x1, double side, int step) {
        List<Vec3> l = new ArrayList<>();
        int n = Math.max(1, (int) Math.round(Math.abs(x1 - x0) / step));
        for (int i = 0; i <= n; i++) {
            double x = Mth.lerp(i / (double) n, x0, x1);
            l.add(floor(x, roadZ(x) + side));
        }
        return l;
    }

    /** Drives east on the track from x0 to x1 (side: off the middle), then through the end places; stops at STOP. */
    private Vehicle convoy(Vehicle.Type kind, double x0, double x1, double side, double[]... end) {
        List<Vec3> path = road(x0, x1, side, 10);
        for (double[] p : end) path.add(on(p));
        Vehicle v = PassFilm.vehicle(kind.id, path.getFirst(), YAW_ROAD);
        if (v != null) v.drive(path, STOP, false, true);
        return v;
    }

    private Vehicle parkedCargo;

    @Override
    public void cast() {
        MapWeather.film(PassFilm.level.getServer(), true); // light snow, soft wind, light fog, a little shake (MapWeather, the lead's)
        // from the west on the track: the tank leads up the trail to Long, the MLRS onto A, the truck with the players that swerves across the
        // track on A (it burns there in play), a truck that stops on A back; one more truck stands parked at the corner of A back
        tank = convoy(Vehicle.Type.TANK, 259, 348, 0, new double[]{354, 51, 170.5}, GROUND_TANK);
        mlrs = convoy(Vehicle.Type.MLRS, 196, 279, 0);
        cargo2 = convoy(Vehicle.Type.CARGO, 184, 266, 0, new double[]{272.5, 52, 167.5}, new double[]{273.5, 52, 166}, GROUND_CARGO2); // swerves, front north
        cargo1 = convoy(Vehicle.Type.CARGO, 150, 234, 0, GROUND_CARGO1);
        parkedCargo = PassFilm.vehicle(Vehicle.Type.CARGO.id, on(GROUND_CARGO3), YAW_CARGO3);
        for (PassFilm.Role r : PassFilm.CAST) (r.t ? tRoles : ctRoles).add(r);
        if (PassFilm.testing()) for (PassFilm.Role r : PassFilm.CAST) { // homes on the spawns of the sides, a step apart
            double[] s = r.t ? GROUND_T_SPAWN : GROUND_CT_SPAWN;
            r.home = on(new double[]{s[0] + (r.t ? -1 : 1) * (r.place % 3) * 1.5, s[1], s[2] + (r.place / 3 - 0.5) * 2});
            r.yaw = r.t ? 90 : -90;
        }
        // CT: the players by the tailgate of cargo2, NPCs deeper in it (they die there) and in cargo1 (they live)
        int seat = 0;
        for (PassFilm.Role r : ctRoles) if (r.place < MAIN && seat < SEATS_PLAYERS.length) {
            r.actor = rider(PassFilm.twin(r.skin, cargoAt(cargo2, GROUND_CARGO2), YAW_ROAD), cargo2, SEATS_PLAYERS[seat++]);
            players.add(r.actor);
            ct.add(r.actor);
        }
        for (int i = 0; i < CT_NPC; i++) {
            boolean dies = i < DOOMED;
            Vehicle in = dies ? cargo2 : cargo1;
            Actor a = rider(npc(i, cargoAt(in, dies ? GROUND_CARGO2 : GROUND_CARGO1), YAW_ROAD).hold(PassFilm.gun("tacz:m4a1")), in, SEATS_NPC[dies ? i : i - DOOMED]);
            (dies ? doomed : crew).add(a);
            if (!dies) ct.add(a);
        }
        // T players: on the slope at their spawn (the gallery under the rock), far from both sites; NPCs as ambushers over the track
        int k = 0;
        for (PassFilm.Role r : tRoles) if (r.place < MAIN && k < GALLERY.length) { r.actor = hide(PassFilm.twin(r.skin, on(GALLERY[k]), 90), LOOK_S07); gallery.add(r.actor); k++; }
        for (int i = 0; i < GALLERY_NPC && k < GALLERY.length; i++, k++) gallery.add(hide(npc(14 + i, on(GALLERY[k]), 90).hold(PassFilm.gun("tacz:ak47")), LOOK_S07));
        for (Actor a : gallery) galleryGuns.add(a.getMainHandItem().copy());
        String[] guns = {"tacz:ak47", "tacz:ak47", "tacz:ak47", "tacz:ak47", "tacz:ai_awp", "tacz:ak47"};
        for (int i = 0; i < SHELF_NPC; i++) shelf.add(hide(npc(8 + i, on(SHELF[i]), 0).hold(PassFilm.gun(guns[i])), i == 2 ? GROUND_TANK : i == 4 ? SNIPE : GROUND_CARGO2));
        rpgman = shelf.get(2);
        thrower = shelf.get(1);
        pillarman = shelf.get(3);
        sniper = shelf.get(4);
        commander = !players.isEmpty() ? players.getFirst() : crew.isEmpty() ? null : crew.getFirst();
    }

    private Actor npc(int i, Vec3 at, float yaw) {
        Actor a = PassFilm.npc(i, SKINS[i], at, yaw);
        npcs.add(a);
        return a;
    }

    /** Sits on a bench of the truck (rides with it); without the truck: stands where it would stop. */
    private static Actor rider(Actor a, Vehicle v, int seat) {
        if (v == null) return a.play("idle");
        return a.ride(v, seat);
    }

    /** Hidden T: kneeling, facing a place. */
    private static Actor hide(Actor a, double[] target) {
        a.face(PassFilm.yaw(a.position(), w(target)));
        return a.play("kneel_steady");
    }

    /** Off the truck through the tailgate along a way, then kneels aiming; without the tailgate anchors (old model): runs from where it sits. */
    private static void out(Actor a, Vehicle v, List<Vec3> way, float yaw) {
        try {
            if (v != null) {
                Stage.getOut(a, v, "exit", way, yaw, "kneel_aim");
                return;
            }
        } catch (RuntimeException e) { // no "exit" anchor in this model: the actor runs from its seat
        }
        a.moveAlong(way, 12 + 10 * way.size()).play("run").then("kneel_aim");
        a.face(yaw);
    }

    // ---------------------------------------------------------------- play

    @Override
    public void play(int c) {
        if (c % 20 == 0) PassFilm.track(c);
        if (c >= FLY) for (PassFilm.Role r : PassFilm.CAST) if (r.actor != null) r.actor.tempo(Intro.pace((c - FLY) / (float) HOMEWARD));
        if (jet != null) { jetSpeed = jet.position().subtract(jetWas); jetWas = jet.position(); }
        shells.removeIf(s -> s.tick(c));
        pieces.removeIf(Piece::tick);
        sounds(c);
        shots(c);
        fight(c);
        collapse(c);
        switch (c) {
            case 0 -> {
                PassFilm.sound("intro_wind", END + 100, true, 10);
                for (Vehicle v : convoy()) PassFilm.sound("intro_engine_idle", v, STOP + 40, true);
                PassFilm.sound("pass_tracks", tank, STOP, true); // TODO hook: no real track clank in the pack (AUDIO.md, missing)
            }
            case LAUNCHER -> { // the T players look through their spyglasses at the convoy
                for (Actor a : gallery) a.hold(new ItemStack(Items.SPYGLASS)).play("stand_aim").face(PassFilm.yaw(a.position(), w(GROUND_CARGO2)));
            }
            case LIFT -> {
                rpgman.hold(PassFilm.gun("tacz:rpg7")).play("stand_aim").face(PassFilm.yaw(rpgman.position(), tank == null ? w(GROUND_TANK) : tank.position()));
                for (int i = 0; i < gallery.size(); i++) gallery.get(i).hold(galleryGuns.get(i)).play("kneel_steady");
            }
            case RPG -> {
                Vec3 from = rpgman.getEyePosition();
                shells.add(new Shell(from, tankAt().add(0, 1.6, 0), RPG, HIT).model(Vehicle.Type.RPG_ROCKET.id));
                PassFilm.sound("pass_rpg", from);
            }
            case HIT -> {
                boom(tankAt().add(0, 1.6, 0), 1.2F, 8);
                blast(tankAt().add(0, 1.6, 0), 4);
                if (tank != null) tank.play("hit").burn(true);
                PassFilm.sound("pass_metal_hit", tankAt());
                PassFilm.sound("pass_blast", 0, false, 3); // in the ears: loud in the foreground
                rpgman.play("kneel_steady");
            }
            case DOORS -> {
                for (Vehicle v : new Vehicle[]{cargo2, cargo1}) if (v != null) v.play("doors_open");
                PassFilm.sound("pass_gravel", cargoAt(cargo2, GROUND_CARGO2));
            }
            case DOORS + 10 -> crewOut();
            case FIGHT + 6 -> { // MLRS on to its place on A; a grenade from the Pulpit into the way of the players
                if (mlrs != null) mlrs.drive(List.of(mlrs.position(), floor(282, 165.5), on(GROUND_MLRS)), 80, true, true);
                thrower.play("hand_signal_forward").then("kneel_steady");
                shells.add(new Shell(thrower.getEyePosition(), floor(262, 175).add(0, 0.2, 0), FIGHT + 8, FIGHT + 26).item(GRENADE_ITEM).arc(5));
            }
            case FIGHT + 30 -> {
                Vec3 at = floor(262, 175);
                boom(at.add(0, 0.5, 0), 1F, 6);
                PassFilm.sound("ult_impact", at);
            }
            case BULLET -> {
                Vec3 from = sniper.getEyePosition(), to = w(SNIPE);
                shells.add(new Shell(from, to, BULLET, BULLET_HIT).item("{id:\"minecraft:iron_nugget\",count:1}"));
                PassFilm.fx(ParticleTypes.FLAME, from.add(sniper.getLookAngle().scale(1.2)), 6, 0.05, 0.02);
                PassFilm.fx(ParticleTypes.SMOKE, from.add(sniper.getLookAngle().scale(1.2)), 8, 0.1, 0.02);
                PassFilm.sound("pass_sniper", 0, false, 0); // TODO hook: TaCZ shots are not reachable from sounds.json (AUDIO.md)
                tracer(from, to);
            }
            case BULLET_HIT -> {
                Vec3 at = w(SNIPE);
                PassFilm.fx(ParticleTypes.CRIT, at, 12, 0.2, 0.3);
                PassFilm.fx(new BlockParticleOption(ParticleTypes.BLOCK, Blocks.STONE.defaultBlockState()), at, 16, 0.2, 0.15);
                PassFilm.sound("pass_bullet", at);
                for (Actor a : players) if (a.position().distanceTo(at) < 8) a.play("kneel_steady");
            }
            case NPC_OUT -> { // the NPCs in the truck stand up and try to get out
                for (int i = 0; i < doomed.size(); i++) {
                    Actor a = doomed.get(i);
                    final int n = i;
                    Stage.later(i * 4, () -> out(a, cargo2, List.of(floor(GROUND_NPC_OUT[0][0] - n, GROUND_NPC_OUT[0][2]), floor(GROUND_NPC_OUT[1][0] - n, GROUND_NPC_OUT[1][2])), 0));
                }
            }
            case TRUCK_RPG -> {
                thrower.hold(PassFilm.gun("tacz:rpg7")).play("stand_aim").face(PassFilm.yaw(thrower.position(), cargoAt(cargo2, GROUND_CARGO2)));
                Vec3 from = thrower.getEyePosition();
                shells.add(new Shell(from, cargoAt(cargo2, GROUND_CARGO2).add(0, 1.6, 0), TRUCK_RPG, TRUCK_HIT).model(Vehicle.Type.RPG_ROCKET.id));
                PassFilm.sound("pass_rpg", from);
            }
            case TRUCK_HIT -> { // the truck goes up with the NPCs in and at it
                Vec3 at = cargoAt(cargo2, GROUND_CARGO2);
                boom(at.add(0, 1.2, 0), 2.4F, 16);
                blast(at.add(0, 1.2, 0), 6);
                for (Actor a : doomed) { PassFilm.fx(ParticleTypes.LARGE_SMOKE, a.position().add(0, 1, 0), 6, 0.4, 0.05); a.discard(); }
                doomed.clear();
                PassFilm.sound("pass_blast", 0, false, 3);
                PassFilm.sound("ult_impact", at);
                PassFilm.shake(0.9F, 18);
                cargo2 = wreck(cargo2, Vehicle.Type.CARGO_WRECK);
                if (cargo2 != null) cargo2.burn(true);
                thrower.play("kneel_steady");
            }
            case ROCK -> {
                pillarman.hold(PassFilm.gun("tacz:rpg7")).play("stand_aim").face(PassFilm.yaw(pillarman.position(), w(PILLAR_HIT)));
                Vec3 from = pillarman.getEyePosition();
                shells.add(new Shell(from, w(PILLAR_HIT), ROCK + 1, ROCK_HIT).model(Vehicle.Type.RPG_ROCKET.id));
                PassFilm.sound("pass_rpg", from);
            }
            case RADIO -> {
                if (commander != null) {
                    held = commander.getMainHandItem().copy();
                    commander.hold(new ItemStack(UltimateItems.FIELD_RADIO.get())).play("salute").face(PassFilm.yaw(commander.position(), w(LOOK_S14)));
                }
            }
            case RADIO_END -> { if (commander != null) commander.hold(held).play("stand_aim").face(PassFilm.yaw(commander.position(), w(LOOK_S14))); }
            case FLARE -> {
                if (commander != null) {
                    Vec3 from = commander.getEyePosition();
                    shells.add(new Shell(from, from.add(4, 34, 6), FLARE + 2, FLARE + 40).model(Vehicle.Type.FLARE.id).flare());
                    PassFilm.sound("ult_flare", from);
                }
            }
            case FLARE + 25 -> retreat();
            case JET - 1 -> {
                List<Vec3> path = new ArrayList<>();
                for (double[] p : new double[][]{{100, 100, 165}, {220, 96, 172}, {330, 98, 180}, {440, 100, 186}, {520, 108, 190}, {580, 116, 192}}) path.add(w(p));
                jet = PassFilm.vehicle(Vehicle.Type.JET.id, path.getFirst(), YAW_ROAD);
                if (jet != null) {
                    jet.drive(path, IMPACT + 20 - JET, false, false);
                    PassFilm.sound("pass_jet", jet, IMPACT + 20 - JET, true); // TODO hook: no jet sound in the pack (AUDIO.md, missing)
                }
            }
            case MISSILE -> {
                if (jet != null) jet.play("missile_release");
                PassFilm.sound("pass_missile", 0, false, 3); // TODO hook: missile whistle missing (AUDIO.md)
                for (int i = 0; i < gallery.size(); i++) gallery.get(i).moveTo(on(GROUND_RUN[i]), 16).play("run").then("kneel_steady"); // the Ts see them come and run
            }
            case MISSILE + 5 -> shells.add(new Shell(hardpoint("hardpoint_l"), w(LOOK_S14), MISSILE + 5, IMPACT).model(Vehicle.Type.JET_MISSILE.id).leave(jetSpeed));
            case MISSILE + 13 -> {
                shells.add(new Shell(hardpoint("hardpoint_r"), w(SECOND), MISSILE + 13, IMPACT + 3).model(Vehicle.Type.JET_MISSILE.id).leave(jetSpeed));
                PassFilm.sound("pass_rpg", hardpoint("hardpoint_r"));
            }
            case IMPACT -> {
                boom(w(LOOK_S14), 3F, 30);
                blast(w(LOOK_S14), 9);
                PassFilm.sound("pass_blast", 0, false, 3);
                PassFilm.sound("ult_impact", w(LOOK_S14));
                PassFilm.sound("pass_rumble", 0, false, 3);
                PassFilm.shake(1.2F, 30);
            }
            case IMPACT + 3 -> { boom(w(SECOND), 2F, 16); blast(w(SECOND), 6); }
            case SIGNAL + 6 -> { // the leader of the Ts waves them in: down the slope towards the sites
                if (!gallery.isEmpty()) gallery.getFirst().play("hand_signal_forward").face(PassFilm.yaw(gallery.getFirst().position(), w(SITE_A)));
            }
            case SIGNAL + 22 -> {
                for (int i = 0; i < gallery.size(); i++) {
                    Actor a = gallery.get(i);
                    Vec3 to = on(GROUND_RUSH[i]);
                    a.face(PassFilm.yaw(a.position(), to));
                    Stage.later(i * 2, () -> a.moveTo(to, 26).play("run").then("kneel_aim"));
                }
            }
            case LAST + 2 -> {
                if (tank != null) tank.play("fire");
                Vec3 muzzle = muzzle();
                PassFilm.fx(ParticleTypes.EXPLOSION, muzzle, 2, 0.3, 0);
                PassFilm.sound("ult_artillery", muzzle);
                shells.add(new Shell(muzzle, w(LAST_TARGET), LAST + 3, LAST + 8).item("{id:\"minecraft:iron_nugget\",count:1}"));
            }
            case LAST + 8 -> { boom(w(LAST_TARGET), 1.2F, 8); PassFilm.sound("ult_impact", w(LAST_TARGET)); }
            case LAST + 14 -> {
                Vec3 from = rpgman.getEyePosition();
                shells.add(new Shell(from, tankAt().add(0, 1.6, 0), LAST + 15, LAST + 24).model(Vehicle.Type.RPG_ROCKET.id));
                PassFilm.sound("pass_rpg", from);
            }
            case LAST + 24 -> {
                boom(tankAt().add(0, 1.6, 0), 2F, 16);
                blast(tankAt().add(0, 1.6, 0), 6);
                PassFilm.sound("pass_blast", 0, false, 3);
                PassFilm.shake(0.6F, 14);
                tank = wreck(tank, Vehicle.Type.TANK_WRECK);
                if (tank != null) tank.burn(true);
            }
            case STING1 + 4 -> shells.add(new Shell(w(SHELF[3]).add(0, 1.6, 0), cargoAt(cargo2, GROUND_CARGO2).add(0, 1, 0), STING1 + 4, STING1 + 22).item(GRENADE_ITEM).arc(5));
            case STING1 + 22 -> { // the wreck on A goes up a second time
                Vec3 at = cargoAt(cargo2, GROUND_CARGO2);
                boom(at.add(0, 1, 0), 1.6F, 10);
                PassFilm.sound("ult_impact", at);
            }
            case STING2 + 8 -> {
                Vec3 from = w(CAM_S18A).add(1.2, -0.4, 0.6), to = w(SHELF[0]).add(0, 1.4, 0);
                PassFilm.sound("pass_sniper", from);
                tracer(from, to);
                PassFilm.fx(ParticleTypes.CRIT, to, 10, 0.2, 0.3);
            }
            case GONE -> npcs.forEach(Entity::discard); // the cut to STATUS: NPCs go, only the doubles stay
            case IMPACT + 20 -> { // far east, out of the picture: before it leaves the chunks of the film
                if (jet != null) jet.discard();
                jet = null;
            }
            case STATUS -> PassFilm.status(PING - STATUS);
            case PING -> {
                PassFilm.sound("intro_status", 0, false, 20);
                for (double[] s : new double[][]{SITE_A, SITE_B}) PassFilm.fx(ParticleTypes.END_ROD, w(s).add(0, 3, 0), 40, 0.6, 0.05);
            }
            case T_HOME -> { // the T players jog back up to their spawn while the camera is far (the flight home starts there)
                for (PassFilm.Role r : tRoles) if (r.actor != null && r.home != null) r.actor.moveTo(r.home, FLY - 40 - T_HOME).play("walk").then("idle");
            }
            case FLY - 40 -> home();
            default -> {}
        }
        if (c >= LASER && c < LASER + 30) reveal("west", c - LASER, 30, BOTTOM_UP); // the rockfall behind the convoy, out of the picture (commander shot)
        if (c >= IMPACT && c < IMPACT + 20) {
            reveal("east", c - IMPACT, 20, BOTTOM_UP);
            dust(392, 432, 172, 200, 4);
        }
        if (c >= IMPACT + 8 && c < IMPACT + 38) dust(316, 368, 178, 198, 2); // thrown rock comes down on the avalanche debris
        if (c >= IMPACT && c < LAST && c % 4 == 0) { // smoke over the crater and the debris
            PassFilm.fx(ParticleTypes.CAMPFIRE_COSY_SMOKE, w(LOOK_S14).add(rng.nextGaussian() * 6, 2, rng.nextGaussian() * 6), 3, 1.5, 0.02);
            PassFilm.fx(ParticleTypes.CAMPFIRE_COSY_SMOKE, w(new double[]{342, 82, 188}).add(rng.nextGaussian() * 10, 0, rng.nextGaussian() * 6), 2, 1.5, 0.02);
        }
        if (c >= ROCK_HIT + 60 && c < STATUS && c % 5 == 0) // dust over the fallen viaduct
            PassFilm.fx(ParticleTypes.CAMPFIRE_COSY_SMOKE, w(new double[]{285, 40, 212}).add(rng.nextGaussian() * 4, 0, rng.nextGaussian() * 8), 1, 1.5, 0.01);
        if (c >= RADIO_END && c < IMPACT && c % 2 == 0 && commander != null) laser(c);
    }

    private void sounds(int c) {
        if (c == 0) PassFilm.sound("pass_music1", -1, false, 3);
        if (c == MUSIC2) PassFilm.sound("pass_music2", -1, false, 3);
    }

    // ---------------------------------------------------------------- shots

    private void shots(int c) {
        switch (c) {
            case 0 -> PassFilm.shot(CAM_S01A, CAM_S01B, LOOK_S01, 70, CONVOY, 0, 0);
            case CONVOY -> {
                if (tank != null) PassFilm.follow(CAM_S02A, CAM_S02B, tank, 62, CLOSE - CONVOY, 0, 0);
                else PassFilm.shot(CAM_S02A, CAM_S02B, new double[]{290, 53, 166}, 62, CLOSE - CONVOY, 0, 0);
            }
            // in the truck: from the tailgate along the benches; the players sit in front, the NPCs behind them
            case CLOSE -> inside(cargo2, new Vector3f(0.3F, 2.75F, -3.1F), new Vector3f(0.1F, 2.7F, -2.5F), new Vector3f(0, 2.1F, 2.5F), 64, LAUNCHER - CLOSE);
            case LAUNCHER -> PassFilm.shot(CAM_S04A, CAM_S04B, LOOK_S04, 58, LIFT - LAUNCHER, 0, 0);
            case LIFT -> inside(rpgman, new Vector3f(0.75F, 1.85F, -2.2F), new Vector3f(0.6F, 1.78F, -1.5F), new Vector3f(0, 1.5F, 14), 55, RPG - LIFT);
            case RPG -> PassFilm.shot(CAM_S05, CAM_S05, xyz(tankAt().add(0, 1.6, 0)), 60, HIT - RPG, 0, 0);
            case HIT -> PassFilm.shot(CAM_S06A, CAM_S06B, xyz(tankAt().add(0, 1.6, 0)), 66, FIGHT - HIT, 0.8F, Intro.FLASH);
            case FIGHT -> PassFilm.shot(CAM_S07A, CAM_S07B, LOOK_S07, 66, SNIPER - FIGHT, 0.2F, 0);
            case SNIPER -> inside(sniper, new Vector3f(0.45F, 1.78F, -0.9F), new Vector3f(0.4F, 1.74F, -0.6F), new Vector3f(0, 1.55F, 40), 22, GRENADE - SNIPER);
            case GRENADE -> PassFilm.shot(CAM_S09A, CAM_S09B, xyz(cargoAt(cargo2, GROUND_CARGO2).add(0, 1.4, 0)), 64, ROCK - GRENADE, 0, 0);
            case ROCK -> PassFilm.shot(CAM_S10A, CAM_S10B, LOOK_S10, 62, LASER - ROCK, 0.4F, 0);
            case LASER -> inside(commander, new Vector3f(-0.7F, 1.8F, -2.4F), new Vector3f(-0.6F, 1.75F, -1.8F), new Vector3f(0, 1.6F, 20), 50, FLARE - LASER);
            case FLARE -> PassFilm.shot(CAM_S11B, CAM_S11B, xyz(commander == null ? w(CAM_S11B).add(4, 20, -6) : commander.getEyePosition().add(4, 22, 6)), 70, JET - FLARE, 0, 0);
            case JET -> {
                if (jet != null) PassFilm.follow(CAM_S12A, CAM_S12B, jet, 60, MISSILE - JET, 0, 0);
                else PassFilm.shot(CAM_S12A, CAM_S12B, new double[]{200, 96, 172}, 60, MISSILE - JET, 0, 0);
            }
            case MISSILE -> cockpit(INCOMING - MISSILE);
            case INCOMING -> PassFilm.shot(CAM_S13C, CAM_S13C, LOOK_S14, 62, IMPACT - INCOMING, 0, 0);
            case IMPACT -> PassFilm.shot(CAM_S14A, CAM_S14B, LOOK_S14, 72, SIGNAL - IMPACT, 1.5F, Intro.FLASH);
            case SIGNAL -> PassFilm.shot(CAM_S14S, CAM_S14T, LOOK_S14S, 60, SMOKE - SIGNAL, 0, 0);
            case SMOKE -> PassFilm.way(new double[][]{CAM_S15A, LOOK_S15A, CAM_S15M, LOOK_S15B, CAM_S15B, LOOK_S15B}, 66, LAST - SMOKE, 0);
            case LAST -> PassFilm.shot(CAM_S16A, CAM_S16B, LAST_TARGET, 58, STING1 - LAST, 0.5F, 0);
            case STING1 -> PassFilm.shot(CAM_S17A, CAM_S17B, GROUND_CARGO2, 60, STING2 - STING1, 0.5F, 0);
            case STING2 -> PassFilm.shot(CAM_S18A, CAM_S18B, LOOK_S18, 40, STATUS - STING2, 0, 0);
            case STATUS -> PassFilm.shot(CAM_S19, CAM_S19, LOOK_S19, 70, PING - STATUS + HOMEWARD, 0, 0);
            default -> {}
        }
    }

    private static void inside(Entity e, Vector3f from, Vector3f to, Vector3f look, float fov, int ticks) {
        if (e != null) PassFilm.inside(e, from, to, look, fov, ticks, 0, 0);
        else PassFilm.shot(CAM_S02A, CAM_S02B, new double[]{290, 53, 166}, fov, ticks, 0, 0);
    }

    /** From the jet: over the cockpit, forward and down onto the T side; the missiles drop away under the wings. */
    private void cockpit(int ticks) {
        if (jet == null) {
            PassFilm.shot(new double[]{330, 98, 180}, new double[]{360, 99, 182}, LOOK_S14, 60, ticks, 0, 0);
            return;
        }
        Vec3 seat;
        try { seat = jet.anchor("cockpit"); } catch (RuntimeException e) { seat = jet.position().add(0, 1.5, 0); }
        Vec3 rel = seat.subtract(jet.position());
        double r = Math.toRadians(jet.getYRot()), fx = -Math.sin(r), fz = Math.cos(r);
        float front = (float) (rel.x * fx + rel.z * fz), left = (float) (rel.x * fz - rel.z * fx), up = (float) rel.y;
        PassFilm.inside(jet, new Vector3f(left, up + 0.9F, front - 2.2F), new Vector3f(left, up + 0.85F, front - 1.4F), new Vector3f(left, up - 7, front + 40), 70, ticks, 0.2F, 0);
    }

    private Vec3 hardpoint(String name) {
        if (jet == null) return w(new double[]{330, 97, 180});
        try { return jet.anchor(name); } catch (RuntimeException e) { return jet.position().add(0, -1, 0); }
    }

    private Vec3 muzzle() {
        if (tank == null) return tankAt().add(6, 2.1, 0);
        try { return tank.anchor("muzzle"); } catch (RuntimeException e) { return tankAt().add(0, 2.1, 0); }
    }

    private static double[] xyz(Vec3 world) { return new double[]{world.x - at(0, 0, 0).x, world.y - at(0, 0, 0).y, world.z - at(0, 0, 0).z}; }

    // ---------------------------------------------------------------- action

    private List<Vehicle> convoy() { return java.util.stream.Stream.of(tank, mlrs, cargo1, cargo2).filter(v -> v != null).toList(); }

    private Vec3 tankAt() { return tank != null ? tank.position() : on(GROUND_TANK); }

    private static Vec3 cargoAt(Vehicle v, double[] p) { return v != null ? v.position() : on(p); }

    /** The same place, the burnt model. */
    private static Vehicle wreck(Vehicle v, Vehicle.Type kind) {
        if (v == null) return null;
        Vehicle w = PassFilm.vehicle(kind.id, v.position(), v.getYRot());
        if (w == null) return v;
        v.discard();
        return w;
    }

    /** After the hit: the cargo1 crew takes cover south of their truck; the players jump off cargo2 and run to the rocks of A back. */
    private void crewOut() {
        for (int i = 0; i < crew.size(); i++) {
            Actor a = crew.get(i);
            Vec3 to = floor(GROUND_COVER1[0] + i * 1.6, GROUND_COVER1[2] + (i % 2) * 0.6);
            Stage.later(i * 4, () -> out(a, cargo1, List.of(to), PassFilm.yaw(to, w(SHELF[0]))));
        }
        for (int i = 0; i < players.size(); i++) {
            Actor a = players.get(i);
            List<Vec3> way = new ArrayList<>();
            for (double[] o : GROUND_OUT) way.add(floor(o[0] - i * 0.4, o[2] + i * 0.3));
            way.add(floor(GROUND_COVER[0] + (i % 3) * 1.4, GROUND_COVER[2] + (i / 3) * 1.4));
            Stage.later(OUT - DOORS - 10 + i * OUT_STEP, () -> out(a, cargo2, way, PassFilm.yaw(way.getLast(), w(SHELF[0]))));
        }
    }

    /** CT pull back over A back: doubles to their places, NPCs down the B ramp (out of the picture). */
    private void retreat() {
        int npc = 0;
        for (int i = 0; i < ct.size(); i++) {
            Actor a = ct.get(i);
            PassFilm.Role r = roleOf(a);
            List<Vec3> way = new ArrayList<>();
            way.add(floor(GROUND_BACK[0][0], GROUND_BACK[0][2]));
            way.add(floor(GROUND_BACK[1][0], GROUND_BACK[1][2]));
            if (r != null) way.add(r.home.add(1.5, 0, 0));
            else {
                way.add(floor(GROUND_BACK[2][0], GROUND_BACK[2][2]));
                way.add(on(new double[]{240, 48, 229 + (npc++ % 4)}));
            }
            final int delay = i * 3;
            final Actor who = a;
            Stage.later(delay, () -> who.moveAlong(way, 150 + delay).play("run").then("kneel_steady"));
        }
    }

    private static PassFilm.Role roleOf(Actor a) {
        for (PassFilm.Role r : PassFilm.CAST) if (r.actor == a) return r;
        return null;
    }

    /** Doubles go to their places, stand up with the pistol and look where the player looks. */
    private void home() {
        for (PassFilm.Role r : PassFilm.CAST) {
            if (r.actor == null || r.home == null) continue;
            r.actor.hold(PassFilm.pistolOf(r)).moveTo(r.home, 34).play("walk").then("idle");
            r.actor.face(r.yaw);
        }
    }

    /** Gunfire of both sides: muzzle flash, tracer, hit puff; a crack at the camera now and then. */
    private void fight(int c) {
        boolean on = c > HIT + 10 && c < ROCK + 60 || c > SMOKE && c < LAST;
        if (!on || c % 2 != 0) return;
        List<Actor> from = shelf, to = ct;
        if (rng.nextInt(3) == 0 && !ct.isEmpty()) { from = ct; to = shelf; }
        if (from.isEmpty() || to.isEmpty()) return;
        Actor a = from.get(rng.nextInt(from.size())), b = to.get(rng.nextInt(to.size()));
        if (a == sniper || a.isRemoved() || b.isRemoved() || a.isPassenger()) return;
        Vec3 muzzle = a.getEyePosition().add(a.getLookAngle().scale(0.9)).add(0, -0.25, 0);
        Vec3 hit = b.position().add(rng.nextGaussian() * 1.5, 0.3 + rng.nextDouble() * 1.4, rng.nextGaussian() * 1.5);
        a.face(PassFilm.yaw(a.position(), b.position()));
        tracer(muzzle, hit);
        PassFilm.fx(ParticleTypes.FLAME, muzzle, 2, 0.04, 0.01);
        PassFilm.fx(ParticleTypes.SMOKE, muzzle, 3, 0.06, 0.02);
        PassFilm.fx(new BlockParticleOption(ParticleTypes.BLOCK, Blocks.SNOW_BLOCK.defaultBlockState()), hit, 6, 0.15, 0.1);
        if (c % 6 == 0) PassFilm.sound("pass_gunfire", muzzle); // TODO hook: TaCZ 3p shots are not reachable from sounds.json (AUDIO.md)
    }

    static void tracer(Vec3 from, Vec3 to) {
        McvFog.Tracer t = new McvFog.Tracer(from.toVector3f(), to.toVector3f(), true, false);
        for (ServerPlayer p : PassFilm.viewers()) PacketDistributor.sendToPlayer(p, t);
    }

    private void laser(int c) {
        Vec3 eye = commander.getEyePosition().add(commander.getLookAngle().scale(0.6));
        float pulse = c >= FLARE - 20 ? 1 : 0.6F;
        Vec3 dot = PassFilm.level.clip(new net.minecraft.world.level.ClipContext(eye, w(LOOK_S14).add(0, 0.5, 0), net.minecraft.world.level.ClipContext.Block.COLLIDER,
                net.minecraft.world.level.ClipContext.Fluid.NONE, commander)).getLocation(); // the dot sits on the first rock in the way
        PassFilm.line(new DustParticleOptions(new Vector3f(1, 0.08F, 0.05F), pulse), eye, dot, 1.6);
        if (c < FLARE && c % (c >= FLARE - 30 ? 4 : 12) == 0) PassFilm.sound("bomb_beep", commander, 0, false);
    }

    private void dust(double x0, double x1, double z0, double z1, int n) {
        for (int i = 0; i < n; i++) {
            Vec3 at = top(Mth.lerp(rng.nextDouble(), x0, x1), Mth.lerp(rng.nextDouble(), z0, z1)).add(0, 2 + rng.nextDouble() * 6, 0);
            PassFilm.fx(new BlockParticleOption(ParticleTypes.FALLING_DUST, Blocks.STONE.defaultBlockState()), at, 8, 2, 0);
            PassFilm.fx(ParticleTypes.POOF, at, 4, 2, 0.05);
        }
        if (rng.nextInt(3) == 0) PassFilm.sound("pass_gravel", top(Mth.lerp(rng.nextDouble(), x0, x1), Mth.lerp(rng.nextDouble(), z0, z1)));
    }

    /** Top of the ground from high up (piles, debris). */
    private static Vec3 top(double x, double z) { Vec3 w = at(x, 0, z); return new Vec3(w.x, PassFilm.ground(x, 110, z), w.z); }

    static void boom(Vec3 at, float size, int smoke) {
        PassFilm.fx(size >= 2 ? ParticleTypes.EXPLOSION_EMITTER : ParticleTypes.EXPLOSION, at, Math.max(1, (int) size), size * 0.6, 0);
        PassFilm.fx(ParticleTypes.FLAME, at, smoke * 2, size * 0.7, 0.08);
        PassFilm.fx(ParticleTypes.LARGE_SMOKE, at, smoke * 3, size, 0.04);
        PassFilm.fx(new BlockParticleOption(ParticleTypes.BLOCK, Blocks.SNOW_BLOCK.defaultBlockState()), at, smoke * 4, size, 0.4);
    }

    /** The mod's own explosion (the artillery impact of the ultimates: fireball, debris, flash and ear ring near the camera). size: radius. */
    static void blast(Vec3 at, int size) {
        Ultimate.Fx fx = new Ultimate.Fx(Ultimate.ARTILLERY, Ultimate.FX_HIT, Ultimate.FX_TEST, at.x, at.y, at.z, size, 0);
        for (ServerPlayer p : PassFilm.viewers()) PacketDistributor.sendToPlayer(p, fx);
    }

    // ---------------------------------------------------------------- the viaduct comes down (ambush.bin groups of pass_film_blocks.py)

    /** Staged: the rocket hits the pillar, its upper half breaks off in pieces, the deck over it sags and falls, the rest of the pillar and the
     * spans follow out to the neighbour piers, the rubble lands in the Ford; chains swing at the broken ends. */
    private void collapse(int c) {
        int t = c - ROCK_HIT;
        if (t < 0 || t > 80) return;
        if (t == 0) {
            Vec3 at = w(PILLAR_HIT);
            boom(at, 2.2F, 14);
            blast(at, 6);
            PassFilm.sound("pass_blast", 0, false, 3);
            PassFilm.sound("pass_blast", at);
            PassFilm.shake(1F, 16);
            pillarman.play("kneel_steady");
        }
        if (t == 12) { PassFilm.sound("pass_rumble", 0, false, 3); PassFilm.shake(0.6F, 50); }
        if (t == 30) PassFilm.sound("pass_metal_hit", w(new double[]{285, 80, 214}));
        if (t == 44) { PassFilm.sound("pass_blast", 0, false, 3); PassFilm.shake(1.1F, 20); } // the deck hits the Ford
        stage("pillar_hi", t, 3, 21, BOTTOM_UP, 40);
        stage("deck_mid", t, 14, 30, FROM_PILLAR, 40);
        stage("pillar_lo", t, 24, 40, BOTTOM_UP, 20);
        stage("span_n", t, 26, 50, FROM_PILLAR, 25);
        stage("span_s", t, 30, 48, FROM_PILLAR, 15);
        stage("land", t, 40, 70, BOTTOM_UP, 0);
        stage("chains", t, 54, 56, BOTTOM_UP, 0);
        if (t >= 4 && t % 2 == 0) dust(276, 296, 196, 232, 3);
    }

    /** One stage: its cells go to the played state in slices between from and to; some of them fall as pieces (budget per stage). */
    private void stage(String group, int t, int from, int to, Comparator<long[]> order, int budget) {
        if (t < from || t >= to) return;
        List<long[]> slice = reveal(group, t - from, to - from, order);
        if (budget <= 0 || slice.isEmpty()) return;
        int all = PassFilm.ambush().groups().getOrDefault(group, List.of()).size(), every = Math.max(1, all / budget);
        var palette = PassFilm.ambush().palette();
        for (long[] cell : slice) {
            if (pieceCount >= PIECES || Math.floorMod(BlockPos.of(cell[0]).hashCode(), every) != 0) continue;
            BlockState s = palette.get((int) cell[1]);
            if (s.isAir()) continue;
            BlockPos l = BlockPos.of(cell[0]);
            double floor = PassFilm.ground(l.getX() + 0.5, low(l.getX(), l.getZ(), l.getY()) - 1, l.getZ() + 0.5);
            Vec3 at = at(l.getX(), l.getY(), l.getZ());
            String snbt = "{block_state:{Name:\"" + BuiltInRegistries.BLOCK.getKey(s.getBlock()) + "\"},teleport_duration:1}";
            Entity e = PassFilm.prop("block_display", snbt, at, rng.nextFloat() * 20 - 10, 0);
            if (e == null) continue;
            pieceCount++;
            double out = Math.signum(l.getZ() - 214 + 0.5) * 0.04;
            pieces.add(new Piece(e, floor, rng.nextGaussian() * 0.04, out + rng.nextGaussian() * 0.03));
            PassFilm.fx(new BlockParticleOption(ParticleTypes.BLOCK, s), at.add(0.5, 0.5, 0.5), 6, 0.5, 0.1);
        }
    }

    /** Lowest cell of the column that the collapse takes away (the ground under it is where the pieces land). */
    private int low(int x, int z, int y) {
        if (lowest.isEmpty()) for (String g : new String[]{"pillar_hi", "pillar_lo", "deck_mid", "span_n", "span_s"})
            for (long[] c : PassFilm.ambush().groups().getOrDefault(g, List.of())) {
                BlockPos l = BlockPos.of(c[0]);
                lowest.merge(BlockPos.asLong(l.getX(), 0, l.getZ()), l.getY(), Math::min);
            }
        return lowest.getOrDefault(BlockPos.asLong(x, 0, z), y);
    }

    /** A falling piece: gravity until it reaches the ground under it, then gone (the rubble that stays is the "land" group). */
    private static final class Piece {
        final Entity e;
        final double floor, vx, vz;
        double vy;

        Piece(Entity e, double floor, double vx, double vz) {
            this.e = e;
            this.floor = floor;
            this.vx = vx;
            this.vz = vz;
        }

        boolean tick() {
            vy = Math.min(vy + 0.07, 1.8);
            Vec3 p = e.position().add(vx, -vy, vz);
            if (p.y <= floor || e.isRemoved()) {
                if (!e.isRemoved()) {
                    PassFilm.fx(ParticleTypes.POOF, p.add(0.5, 0.5, 0.5), 3, 0.4, 0.03);
                    e.discard();
                }
                return true;
            }
            e.moveTo(p.x, p.y, p.z, e.getYRot() + 3, e.getXRot());
            return false;
        }
    }

    // ---------------------------------------------------------------- flying things

    /** The real grenade of the pack (MODELS_ROCKETS.md; id lrtactical:m67 still to be checked in game). */
    static final String GRENADE_ITEM = "{id:\"lrtactical:throwable\",count:1,components:{\"minecraft:custom_data\":{ThrowableId:\"lrtactical:m67\"}}}";

    /** A rocket, missile, flare, grenade or bullet from a to b between two ticks. model: a projectile vehicle (pass_rpg_rocket, pass_jet_missile,
     * pass_flare: their client draws the smoke trail); else an item display (item: SNBT of the item). */
    static final class Shell {
        final Vec3 a, b;
        final int from, to;
        double arc;
        boolean fast, flare;
        String model, item = "{id:\"minecraft:iron_nugget\",count:1}";
        Vec3 via;
        Entity e;

        Shell(Vec3 a, Vec3 b, int from, int to) {
            this.a = a;
            this.b = b;
            this.from = from;
            this.to = Math.max(from + 1, to);
        }

        Shell arc(double h) { arc = h; return this; }

        Shell fast() { fast = true; return this; }

        Shell flare() { flare = true; return this; }

        Shell model(String id) { model = id; return this; }

        /** Leaves with this speed (blocks per tick, e.g. the jet's) and curves onto b: a quadratic curve with that start tangent. */
        Shell leave(Vec3 speed) { via = a.add(speed.scale((to - from) / 2.0)); return this; }

        Shell item(String snbt) { item = snbt; return this; }

        Vec3 at(float u) {
            if (via != null) return a.scale((1 - u) * (1 - u)).add(via.scale(2 * u * (1 - u))).add(b.scale(u * u));
            float s = fast ? u * u : u;
            return a.lerp(b, s).add(0, arc * 4 * s * (1 - s), 0);
        }

        /** True: done (removed). */
        boolean tick(int c) {
            if (c < from) return false;
            float u = Mth.clamp((c - from) / (float) (to - from), 0, 1);
            Vec3 p = at(u), next = at(Math.min(1, u + 0.05F));
            float yaw = PassFilm.yaw(p, next), pitch = (float) -Math.toDegrees(Math.atan2(next.y - p.y, Math.hypot(next.x - p.x, next.z - p.z)));
            if (e == null && model != null) e = PassFilm.vehicle(model, p, yaw);
            if (e == null) {
                e = PassFilm.prop("item_display", "{item:" + item + ",teleport_duration:1,transformation:{left_rotation:[0f,0f,0f,1f],right_rotation:[0f,0f,0f,1f],translation:[0f,0f,0f],scale:[0.8f,0.8f,0.8f]}}", p, yaw, pitch);
                model = null;
            } else if (e instanceof Vehicle v) v.put(p, yaw, pitch);
            else e.moveTo(p.x, p.y, p.z, yaw, pitch);
            if (e == null) PassFilm.fx(ParticleTypes.SMOKE, p, 3, 0.05, 0.01); // nothing to show: at least the trail
            if (flare && c >= to - 2) PassFilm.fx(ParticleTypes.FLAME, p, 30, 0.6, 0.02);
            if (u < 1) return false;
            if (e != null) e.discard();
            return true;
        }
    }

    // ---------------------------------------------------------------- end

    /** The vehicles as they stand in play, parked (old ones of map 2 go first). Also from PassFilm.watch when a match runs without them. */
    static void playState() {
        PassFilm.unparkAll(PassFilm.level.getServer());
        List<Vehicle> park = new ArrayList<>();
        park.add(PassFilm.vehicle(Vehicle.Type.MLRS.id, on(GROUND_MLRS), YAW_MLRS));
        park.add(PassFilm.vehicle(Vehicle.Type.TANK_WRECK.id, on(GROUND_TANK), YAW_ROAD));
        park.add(PassFilm.vehicle(Vehicle.Type.CARGO.id, on(GROUND_CARGO1), YAW_ROAD));
        park.add(PassFilm.vehicle(Vehicle.Type.CARGO_WRECK.id, on(GROUND_CARGO2), YAW_CARGO2));
        park.add(PassFilm.vehicle(Vehicle.Type.CARGO.id, on(GROUND_CARGO3), YAW_CARGO3));
        PassFilm.park(park.stream().filter(v -> v != null).toList());
    }

    /** End, skip, pause: the vehicles stand where they stand in play (for the match), the ambush and the fallen viaduct are back. Match stop: only the blocks. */
    @Override
    public void done(boolean whole) {
        prepared = false;
        PassFilm.undoAll();
        shells.clear();
        pieces.clear(); // their displays are props: PassFilm.clearProps takes them
        pieceCount = 0;
        sorted.clear();
        lowest.clear();
        jet = null;
        MapWeather.film(PassFilm.level.getServer(), false);
        if (whole) {
            playState();
        }
        tank = mlrs = cargo1 = cargo2 = jet = parkedCargo = null;
        ct.clear();
        players.clear();
        doomed.clear();
        crew.clear();
        shelf.clear();
        gallery.clear();
        galleryGuns.clear();
        npcs.clear();
        ctRoles.clear();
        tRoles.clear();
        rpgman = sniper = thrower = pillarman = commander = null;
    }
}
