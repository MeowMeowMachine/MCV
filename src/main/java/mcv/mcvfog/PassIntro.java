package mcv.mcvfog;

import mcv.mcvfog.actor.Actor;
import mcv.mcvfog.actor.Vehicle;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.core.BlockPos;
import net.minecraft.core.particles.BlockParticleOption;
import net.minecraft.core.particles.DustParticleOptions;
import net.minecraft.core.particles.ParticleTypes;
import net.minecraft.network.chat.Component;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.util.Mth;
import net.minecraft.util.RandomSource;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.phys.Vec3;
import net.neoforged.neoforge.network.PacketDistributor;
import org.joml.Vector3f;

import java.util.ArrayList;
import java.util.List;

import static mcv.mcvfog.PassFilm.at;

/**
 * Intro of map 2 "Pass" (about 80 s, round 1 of Bomb Defuse on alpine_pass): a convoy (CT) runs into an ambush (T); RPG, firefight, rockfall
 * behind, laser, jet strike in front, debris in the middle; STATUS ACTIVE, then the flight home into the own body (IntroClient).
 * Ticks from docs/plan_map2/audio_markers.json (tools/mcbuild/pass_film_check.py compares them). Places: local map coordinates (ANCHORS.md).
 * The map is placed in the state after the ambush: the film puts the blocks of before in its black wait and the ambush back at ROCK and IMPACT.
 */
final class PassIntro implements PassFilm.Script {
    // ---------------------------------------------------------------- timeline (ticks; S01..S19 of audio_markers.json)
    static final int CONVOY = 102, CLOSE = 249, FACE = 299, LAUNCHER = 349, LIFT = 397, RPG = 432, HIT = 440, FIGHT = 474, SNIPER = 509, BULLET = 520,
            BULLET_HIT = 536, GRENADE = 543, ROCK = 612, LASER = 715, FLARE = 790, JET = 852, MISSILE = 920, INCOMING = 950, IMPACT = 990, SMOKE = 1127,
            LAST = 1333, STING1 = 1368, STING2 = 1437, STATUS = 1497, PING = 1557, FLY = 1557, END = 1593;
    /** Track 2 starts here (AUDIO.md: its first transient lands on HIT); track 1 plays its whole file from 0. Track 2 ends itself at 1587. */
    static final int MUSIC2 = 385, MUSIC2_END = 1587;
    /** Cuts in order, for the check script. */
    static final int[] CUTS = {0, CONVOY, CLOSE, FACE, LAUNCHER, LIFT, RPG, HIT, FIGHT, SNIPER, BULLET, BULLET_HIT, GRENADE, ROCK, LASER, FLARE, JET, MISSILE,
            INCOMING, IMPACT, SMOKE, LAST, STING1, STING2, STATUS};
    static final int HOMEWARD = 60;                                 // flight home in slow motion, as in the Duomo intro
    static final int MAIN = 5;                                      // doubles per side; more players watch without a double
    /** Radio beat (text track): the commander on the field radio from LASER, then he marks with the laser. No voice, no radio sound in the pack. */
    static final int RADIO = LASER, RADIO_END = LASER + 30;
    private ItemStack held = ItemStack.EMPTY;
    private static final int STOP = 440, ROCK_HIT = ROCK + 14, ROCK_FALL = 30, GONE = STATUS - 1;

    // ---------------------------------------------------------------- places (local; the check script reads CAM_ and GROUND_ names)
    // layout V2b (pass_build.py, ANCHORS.md "Layout V2 (built)"): the convoy comes from the west on the track over A back to A, the tank leads
    // up the trail to Long; T wait on the Pulpit, the Hump, Outside long and in the T spawn; rockfall west (x 186..228), crater east (x 392..432)
    static final double[] CAM_S01A = {290, 90, 168}, CAM_S01B = {270, 72, 166}, LOOK_S01 = {200, 55, 170};
    static final double[] CAM_S02A = {292, 54.2, 174}, CAM_S02B = {294, 54.4, 174.5};
    static final double[] CAM_S05 = {377.5, 51.5, 187.5}, CAM_S06A = {368, 54, 176}, CAM_S06B = {371, 55.5, 178};
    static final double[] CAM_S07A = {258, 53.8, 165.5}, CAM_S07B = {261, 54.2, 165.5}, LOOK_S07 = {262, 58, 150};
    static final double[] CAM_S08 = {267.2, 60.2, 147.3}, CAM_S08END = {266.2, 54.5, 162.5}, CAM_S08HIT = {263.5, 53.3, 164.5};
    static final double[] CAM_S09A = {280, 53.6, 158}, CAM_S09B = {281, 54, 158.5};
    static final double[] CAM_S10A = {236, 60, 171}, CAM_S10B = {233, 61, 171.5}, LOOK_S10 = {200, 62, 172};
    static final double[] CAM_S11B = {226, 53.4, 178}, CAM_S12A = {292, 54.5, 172}, CAM_S12B = {288, 55, 176};
    static final double[] CAM_S13A = {312, 58, 205}, CAM_S13B = {318, 60, 203}, CAM_S13C = {456, 56, 190};
    static final double[] CAM_S14A = {448, 56, 192}, CAM_S14B = {452, 58, 194}, LOOK_S14 = {412, 50, 186};
    static final double[] CAM_S15A = {246, 90, 236}, CAM_S15M = {300, 88, 244}, CAM_S15B = {372, 92, 240}, LOOK_S15A = {285, 64, 168}, LOOK_S15B = {380, 52, 186};
    static final double[] CAM_S16A = {350, 54, 171}, CAM_S16B = {351, 54.2, 171.5};
    static final double[] CAM_S17A = {288, 54.5, 176}, CAM_S17B = {289.5, 54.7, 176};
    static final double[] CAM_S18A = {236, 76, 166}, CAM_S18B = {236.1, 76, 166.2}, LOOK_S18 = {267, 59.5, 148};
    static final double[] CAM_S19 = {300, 110, 280}, LOOK_S19 = {300, 64, 205};
    /** Play state of the vehicles (ANCHORS.md "Layout V2 (built)", vehicle placements; the schematic holds their barrier bodies): parked at the end
     * of the film and whenever a match runs on the map without them. Yaw: front = (-sin, cos). CARGO1 and CARGO3 are intact, CARGO2 is the wreck on A. */
    static final double[] GROUND_MLRS = {285.5, 52, 165.5}, GROUND_TANK = {359.5, 51, 169.5}, GROUND_CARGO1 = {241.5, 52, 165.5}, GROUND_CARGO2 = {273.5, 52, 165.5},
            GROUND_CARGO3 = {221.5, 52, 185.5};
    static final float YAW_MLRS = -90, YAW_ROAD = -90, YAW_CARGO2 = 180, YAW_CARGO3 = 180;
    static final double[] GROUND_CT_SPAWN = {236, 52, 214}, GROUND_T_SPAWN = {388, 46, 204}, SITE_A = {285, 52, 165}, SITE_B = {285, 30, 245};
    /** Track (unpaved, local x z), west to Long; x rises along it. */
    private static final double[] TRACK_X = {90, 130, 158, 186, 226, 236, 252, 267, 285, 300, 306, 316, 326, 338, 348, 362},
            TRACK_Z = {160, 166, 174, 173, 177, 168, 164, 164, 165, 168, 171, 172, 167, 166, 173, 172};
    /** T places over the track: 0 sniper and 1 thrower on the Pulpit, 2 RPG at Outside long, 3 on A long, 4 on the Hump, 5 RPG on the south rim over the west track. */
    static final double[][] SHELF = {{267, 58, 148}, {270, 58, 150}, {376, 49, 185}, {304, 52, 170}, {338, 55, 166}, {212, 65, 186}};
    static final double[][] GALLERY = {{372.5, 46, 197.5}, {374, 46, 200}, {376, 46, 196.5}, {378, 46, 202}, {380, 46, 198}, {382, 46, 200},
            {384, 46, 196.5}, {385, 46, 202}, {387, 46, 198}, {389, 46, 200}, {390, 46, 196.5}};
    private static final double[] RPG2_TARGET = {205, 71, 164.5}, LAST_TARGET = {367, 57, 170}, SECOND = {426, 52, 196};
    /** Wide Steve for every NPC: one skin field each (textures value, "" = Steve). 0..7 CT, 8..13 T on the shelf, 14..19 T in the gallery. */
    static final String[] SKINS = {"", "", "", "", "", "", "", "", "", "", "", "", "", "", "", "", "", "", "", ""};
    static final int CT_NPC = 8, SHELF_NPC = 6, GALLERY_NPC = 6;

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
    private final List<Actor> ct = new ArrayList<>(), shelf = new ArrayList<>(), gallery = new ArrayList<>(), npcs = new ArrayList<>();
    private final List<PassFilm.Role> ctRoles = new ArrayList<>(), tRoles = new ArrayList<>();
    private final List<Shell> shells = new ArrayList<>();
    private Actor rpgman, sniper, thrower, rpg2, commander;
    private boolean prepared;
    private final RandomSource rng = RandomSource.create(7);

    @Override public String name() { return "pass_intro"; }
    @Override public int length() { return END; }
    @Override public boolean moveBodies() { return true; }
    @Override public boolean valid() { return PassFilm.testing() || Loot.score("mcv.game", "#round") == 1 && Loot.score("mcv.game", "#state") == 1; }

    @Override
    public List<Vec3[]> views() {
        List<Vec3[]> v = new ArrayList<>();
        double[][][] pairs = {{CAM_S01A, LOOK_S01}, {CAM_S02A, {150, 52, 168}}, {CAM_S06A, GROUND_TANK}, {CAM_S07A, LOOK_S07}, {CAM_S08, CAM_S08END},
                {CAM_S10A, LOOK_S10}, {CAM_S11B, {240, 90, 180}}, {CAM_S12A, {120, 98, 168}}, {CAM_S13C, LOOK_S14}, {CAM_S14A, LOOK_S14},
                {CAM_S15A, LOOK_S15A}, {CAM_S15B, LOOK_S15B}, {CAM_S16A, LAST_TARGET}, {CAM_S17A, GROUND_CARGO2}, {CAM_S18A, LOOK_S18}, {CAM_S19, LOOK_S19}};
        for (double[][] p : pairs) v.add(new Vec3[]{new Vec3(p[0][0], p[0][1], p[0][2]), new Vec3(p[1][0], p[1][1], p[1][2])});
        return v;
    }

    /** Black wait: the blocks of before the ambush go in (remembered first, PassFilm puts them back). */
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

    /** Puts one group of the ambush back (as the map was before the film) in slices: part of n. */
    private static void reveal(String group, int part, int parts) {
        List<long[]> cells = PassFilm.ambush().groups().getOrDefault(group, List.of());
        List<Long> slice = new ArrayList<>();
        int from = cells.size() * part / parts, to = cells.size() * (part + 1) / parts;
        // bottom up: the pile grows
        List<long[]> sorted = new ArrayList<>(cells);
        sorted.sort((x, y) -> Integer.compare(BlockPos.getY(x[0]), BlockPos.getY(y[0])));
        for (int i = from; i < to; i++) slice.add(local(sorted.get(i)[0]).asLong());
        PassFilm.undo(slice);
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
        // from the west on the track: the tank leads up the trail to Long, the MLRS onto A, a truck that swerves across the track on A, a truck that
        // stops on A back; one more truck stands parked at the corner of A back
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
        // CT: doubles first, then NPCs, beside the convoy
        double[] starts = {150, 150, 162, 162, 172, 172, 186, 186, 200, 200, 210, 210, 144};
        int k = 0;
        for (PassFilm.Role r : ctRoles) if (r.place < MAIN && k < starts.length) { r.actor = walker(PassFilm.twin(r.skin, floor(starts[k], roadZ(starts[k])), YAW_ROAD), starts[k], k); ct.add(r.actor); k++; }
        for (int i = 0; i < CT_NPC && k < starts.length; i++, k++) {
            Actor a = walker(npc(i, floor(starts[k], roadZ(starts[k])), YAW_ROAD).hold(PassFilm.gun("tacz:m4a1")), starts[k], k);
            ct.add(a);
        }
        // T: T spawn under the rock (doubles first), places over the track (NPCs)
        k = 0;
        for (PassFilm.Role r : tRoles) if (r.place < MAIN && k < GALLERY.length) { r.actor = hide(PassFilm.twin(r.skin, on(GALLERY[k]), 90), GALLERY[k]); gallery.add(r.actor); k++; }
        for (int i = 0; i < GALLERY_NPC && k < GALLERY.length; i++, k++) gallery.add(hide(npc(14 + i, on(GALLERY[k]), 90).hold(PassFilm.gun("tacz:ak47")), GALLERY[k]));
        for (int i = 0; i < SHELF_NPC; i++) shelf.add(hide(npc(8 + i, on(SHELF[i]), 0).hold(PassFilm.gun(i == 0 ? "tacz:ai_awp" : "tacz:ak47")), i == 2 ? GROUND_TANK : new double[]{270, 52, 166}));
        rpgman = shelf.get(2);
        sniper = shelf.get(0);
        thrower = shelf.get(1);
        rpg2 = shelf.get(5);
        commander = ct.isEmpty() ? null : ct.getFirst();
    }

    private Actor npc(int i, Vec3 at, float yaw) {
        Actor a = PassFilm.npc(i, SKINS[i], at, yaw);
        npcs.add(a);
        return a;
    }

    private static Actor walker(Actor a, double x0, int k) {
        double side = k % 2 == 0 ? 2.5 : -2.5;
        List<Vec3> path = road(x0, x0 + 80, side, 10);
        a.put(path.getFirst(), YAW_ROAD);
        return a.moveAlong(path.subList(1, path.size()), STOP).play("walk").then("idle");
    }

    /** Hidden T: kneeling, facing the track. */
    private static Actor hide(Actor a, double[] target) {
        a.face(PassFilm.yaw(a.position(), w(target)));
        return a.play("kneel_steady");
    }

    // ---------------------------------------------------------------- play

    @Override
    public void play(int c) {
        if (c % 20 == 0) PassFilm.track(c);
        if (c >= FLY) for (PassFilm.Role r : PassFilm.CAST) if (r.actor != null) r.actor.tempo(Intro.pace((c - FLY) / (float) HOMEWARD));
        shells.removeIf(s -> s.tick(c));
        sounds(c);
        shots(c);
        fight(c);
        switch (c) {
            case 0 -> {
                PassFilm.sound("intro_wind", END + 100, true, 10);
                for (Vehicle v : convoy()) PassFilm.sound("intro_engine_idle", v, STOP + 40, true);
                PassFilm.sound("pass_tracks", tank, STOP, true); // TODO hook: no real track clank in the pack (AUDIO.md, missing)
            }
            case LIFT -> {
                rpgman.hold(PassFilm.gun("tacz:rpg7")).play("stand_aim").face(PassFilm.yaw(rpgman.position(), tank == null ? w(GROUND_TANK) : tank.position()));
            }
            case RPG -> {
                Vec3 from = rpgman.getEyePosition();
                shells.add(new Shell(from, tankAt().add(0, 1.6, 0), RPG, HIT, "firework_rocket", true));
                PassFilm.sound("pass_rpg", from);
            }
            case HIT -> {
                boom(tankAt().add(0, 1.6, 0), 1.2F, 8);
                if (tank != null) tank.play("hit");
                PassFilm.sound("pass_metal_hit", tankAt());
                PassFilm.sound("pass_blast", tankAt());
                rpgman.play("kneel_steady");
                cover();
            }
            case FIGHT + 6 -> { // MLRS on to its place on A
                if (mlrs != null) mlrs.drive(List.of(mlrs.position(), floor(282, 165.5), on(GROUND_MLRS)), 80, true, true);
            }
            case BULLET -> {
                Vec3 from = sniper.getEyePosition(), to = victim().getEyePosition();
                shells.add(new Shell(from, to, BULLET, BULLET_HIT, "iron_nugget", false));
                PassFilm.sound("pass_sniper", from); // TODO hook: TaCZ shots are not reachable from sounds.json (AUDIO.md)
            }
            case BULLET_HIT -> {
                Vec3 at = victim().getEyePosition();
                PassFilm.fx(ParticleTypes.CRIT, at, 12, 0.2, 0.3);
                PassFilm.sound("pass_bullet", at);
                victim().play("kneel_steady");
            }
            case GRENADE + 6 -> {
                thrower.play("hand_signal_forward").then("kneel_steady");
                shells.add(new Shell(thrower.getEyePosition(), cargoAt(cargo2, GROUND_CARGO2).add(0, 1, 0), GRENADE + 10, GRENADE + 34, "firework_star", false).arc(6));
            }
            case GRENADE + 34 -> {
                Vec3 at = cargoAt(cargo2, GROUND_CARGO2);
                boom(at.add(0, 1, 0), 1.6F, 10);
                PassFilm.sound("ult_impact", at);
                cargo2 = wreck(cargo2, Vehicle.Type.CARGO_WRECK);
            }
            case ROCK -> {
                rpg2.hold(PassFilm.gun("tacz:rpg7")).play("stand_aim").face(PassFilm.yaw(rpg2.position(), w(RPG2_TARGET)));
                Vec3 from = rpg2.getEyePosition();
                shells.add(new Shell(from, w(RPG2_TARGET), ROCK + 1, ROCK_HIT, "firework_rocket", true));
                PassFilm.sound("pass_rpg", from);
            }
            case ROCK_HIT -> {
                boom(w(RPG2_TARGET), 1.4F, 12);
                PassFilm.sound("pass_blast", w(RPG2_TARGET));
                PassFilm.sound("pass_rumble", 0, false, 3);
                rpg2.play("kneel_steady");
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
                    shells.add(new Shell(from, from.add(4, 34, 6), FLARE + 2, FLARE + 40, "firework_rocket", true).flare());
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
                Vec3 from = jet != null ? jet.position().add(0, -1, 0) : w(new double[]{330, 98, 180});
                shells.add(new Shell(from, w(LOOK_S14), MISSILE + 5, IMPACT, "firework_rocket", true).fast());
                shells.add(new Shell(from.add(0, 0, 2), w(SECOND), MISSILE + 13, IMPACT + 3, "firework_rocket", true).fast());
                PassFilm.sound("pass_rpg", from);
                PassFilm.sound("pass_missile", 0, false, 3); // TODO hook: missile whistle missing (AUDIO.md)
                for (Actor a : gallery) a.moveTo(dive(a), 30).play("run").then("kneel_steady");
            }
            case IMPACT -> {
                boom(w(LOOK_S14), 3F, 30);
                boom(w(SECOND), 2F, 16);
                PassFilm.sound("pass_blast", 0, false, 3);
                PassFilm.sound("ult_impact", w(LOOK_S14));
                PassFilm.sound("pass_rumble", 0, false, 3);
                PassFilm.shake(1.2F, 30);
            }
            case LAST + 2 -> {
                if (tank != null) tank.play("fire");
                Vec3 muzzle = tank == null ? tankAt().add(6, 2.1, 0) : tank.anchor("muzzle");
                PassFilm.fx(ParticleTypes.EXPLOSION, muzzle, 2, 0.3, 0);
                PassFilm.sound("ult_artillery", muzzle);
                shells.add(new Shell(muzzle, w(LAST_TARGET), LAST + 3, LAST + 8, "iron_nugget", false));
            }
            case LAST + 8 -> { boom(w(LAST_TARGET), 1.2F, 8); PassFilm.sound("ult_impact", w(LAST_TARGET)); }
            case LAST + 14 -> {
                Vec3 from = rpgman.getEyePosition();
                shells.add(new Shell(from, tankAt().add(0, 1.6, 0), LAST + 15, LAST + 24, "firework_rocket", true));
                PassFilm.sound("pass_rpg", from);
            }
            case LAST + 24 -> {
                boom(tankAt().add(0, 1.6, 0), 2F, 16);
                PassFilm.sound("pass_blast", tankAt());
                PassFilm.shake(0.6F, 14);
                tank = wreck(tank, Vehicle.Type.TANK_WRECK);
            }
            case STING1 + 4 -> shells.add(new Shell(w(SHELF[3]).add(0, 1.6, 0), cargoAt(cargo2, GROUND_CARGO2).add(0, 1, 0), STING1 + 4, STING1 + 22, "firework_star", false).arc(5));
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
            case IMPACT + 1 -> { // far east, out of the picture: before it leaves the chunks of the film
                if (jet != null) jet.discard();
                jet = null;
            }
            case STATUS -> PassFilm.status(PING - STATUS);
            case PING -> {
                PassFilm.sound("intro_status", 0, false, 20);
                for (double[] s : new double[][]{SITE_A, SITE_B}) PassFilm.fx(ParticleTypes.END_ROD, w(s).add(0, 3, 0), 40, 0.6, 0.05);
            }
            case FLY - 40 -> home();
            default -> {}
        }
        if (c >= ROCK_HIT && c < ROCK_HIT + ROCK_FALL) { // rockfall: the pile grows in a second and a half
            reveal("west", c - ROCK_HIT, ROCK_FALL);
            dust(186, 228, 164, 182, 6);
        }
        if (c >= IMPACT && c < IMPACT + 20) {
            reveal("east", c - IMPACT, 20);
            dust(392, 432, 172, 200, 4);
        }
        if (c >= IMPACT + 8 && c < IMPACT + 38) dust(316, 368, 178, 198, 2); // thrown rock comes down on the avalanche debris
        if (c >= IMPACT && c < LAST && c % 4 == 0) { // smoke over the crater and the debris
            PassFilm.fx(ParticleTypes.CAMPFIRE_COSY_SMOKE, w(LOOK_S14).add(rng.nextGaussian() * 6, 2, rng.nextGaussian() * 6), 3, 1.5, 0.02);
            PassFilm.fx(ParticleTypes.CAMPFIRE_COSY_SMOKE, w(new double[]{342, 82, 188}).add(rng.nextGaussian() * 10, 0, rng.nextGaussian() * 6), 2, 1.5, 0.02);
        }
        if (c >= HIT && c < STATUS && c % 3 == 0) PassFilm.fx(ParticleTypes.LARGE_SMOKE, tankAt().add(0, 2.5, 0), 2, 0.4, 0.02);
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
            case CLOSE -> inside(tank, new Vector3f(3.2F, 0.7F, 0.8F), new Vector3f(3.1F, 0.8F, 2.6F), new Vector3f(0, 0.3F, -3), 55, FACE - CLOSE);
            case FACE -> inside(commander, new Vector3f(0.5F, 1.65F, 1.7F), new Vector3f(0.4F, 1.62F, 1.35F), new Vector3f(0, 1.6F, 0), 45, LAUNCHER - FACE);
            case LAUNCHER -> inside(mlrs, new Vector3f(2.6F, 3.4F, 3.2F), new Vector3f(2.4F, 3.7F, 1.2F), new Vector3f(0, 2.6F, -1), 55, LIFT - LAUNCHER);
            case LIFT -> inside(rpgman, new Vector3f(0.75F, 1.85F, -2.2F), new Vector3f(0.6F, 1.78F, -1.5F), new Vector3f(0, 1.5F, 14), 55, RPG - LIFT);
            case RPG -> PassFilm.shot(CAM_S05, CAM_S05, xyz(tankAt().add(0, 1.6, 0)), 60, HIT - RPG, 0, 0);
            case HIT -> PassFilm.shot(CAM_S06A, CAM_S06B, xyz(tankAt().add(0, 1.6, 0)), 66, FIGHT - HIT, 0.8F, Intro.FLASH);
            case FIGHT -> PassFilm.shot(CAM_S07A, CAM_S07B, LOOK_S07, 64, SNIPER - FIGHT, 0.2F, 0);
            case SNIPER -> PassFilm.shot(CAM_S08, CAM_S08, xyz(victim().getEyePosition()), 40, BULLET - SNIPER, 0, 0);
            case BULLET -> PassFilm.shot(CAM_S08, CAM_S08END, xyz(victim().getEyePosition()), 34, BULLET_HIT - BULLET, 0, 0);
            case BULLET_HIT -> PassFilm.shot(CAM_S08HIT, CAM_S08HIT, xyz(victim().getEyePosition()), 50, GRENADE - BULLET_HIT, 0.3F, Intro.FLASH);
            case GRENADE -> PassFilm.shot(CAM_S09A, CAM_S09B, xyz(thrower.position().add(0, 1, 0)), 66, ROCK - GRENADE, 0, 0);
            case ROCK -> PassFilm.shot(CAM_S10A, CAM_S10B, LOOK_S10, 66, LASER - ROCK, 0.4F, 0);
            case LASER -> inside(commander, new Vector3f(-0.7F, 1.8F, -2.4F), new Vector3f(-0.6F, 1.75F, -1.8F), new Vector3f(0, 1.6F, 20), 50, FLARE - LASER);
            case FLARE -> PassFilm.shot(CAM_S11B, CAM_S11B, xyz(commander == null ? w(CAM_S11B).add(4, 20, -6) : commander.getEyePosition().add(4, 22, 6)), 70, JET - FLARE, 0, 0);
            case JET -> {
                if (jet != null) PassFilm.follow(CAM_S12A, CAM_S12B, jet, 60, MISSILE - JET, 0, 0);
                else PassFilm.shot(CAM_S12A, CAM_S12B, new double[]{200, 96, 172}, 60, MISSILE - JET, 0, 0);
            }
            case MISSILE -> {
                if (jet != null) PassFilm.follow(CAM_S13A, CAM_S13B, jet, 64, INCOMING - MISSILE, 0.3F, 0);
                else PassFilm.shot(CAM_S13A, CAM_S13B, LOOK_S14, 64, INCOMING - MISSILE, 0, 0);
            }
            case INCOMING -> PassFilm.shot(CAM_S13C, CAM_S13C, LOOK_S14, 62, IMPACT - INCOMING, 0, 0);
            case IMPACT -> PassFilm.shot(CAM_S14A, CAM_S14B, LOOK_S14, 72, SMOKE - IMPACT, 1.5F, Intro.FLASH);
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

    private static double[] xyz(Vec3 world) { return new double[]{world.x - at(0, 0, 0).x, world.y - at(0, 0, 0).y, world.z - at(0, 0, 0).z}; }

    // ---------------------------------------------------------------- action

    private List<Vehicle> convoy() { return java.util.stream.Stream.of(tank, mlrs, cargo1, cargo2).filter(v -> v != null).toList(); }

    private Vec3 tankAt() { return tank != null ? tank.position() : on(GROUND_TANK); }

    private static Vec3 cargoAt(Vehicle v, double[] p) { return v != null ? v.position() : on(p); }

    private Actor victim() { return ct.size() > 6 ? ct.get(6) : ct.isEmpty() ? sniper : ct.getLast(); }

    /** The same place, the burnt model. */
    private static Vehicle wreck(Vehicle v, Vehicle.Type kind) {
        if (v == null) return null;
        Vehicle w = PassFilm.vehicle(kind.id, v.position(), v.getYRot());
        if (w == null) return v;
        v.discard();
        return w;
    }

    /** After the hit: CT run to the south edge of the track and kneel, facing the Pulpit. */
    private void cover() {
        for (int i = 0; i < ct.size(); i++) {
            Actor a = ct.get(i);
            double x = a.position().x - at(0, 0, 0).x + (i % 3) * 0.7;
            Vec3 to = floor(x, roadZ(x) + 2 + (i % 2) * 0.8);
            a.moveTo(to, 12 + i % 4 * 3).play("run").then("kneel_steady");
            a.face(PassFilm.yaw(to, w(LOOK_S07)));
        }
    }

    /** CT pull back over A back: doubles to their places, NPCs down the B ramp (out of the picture). */
    private void retreat() {
        int npc = 0;
        for (int i = 0; i < ct.size(); i++) {
            Actor a = ct.get(i);
            PassFilm.Role r = roleOf(a);
            List<Vec3> way = new ArrayList<>();
            way.add(floor(244, 186));
            way.add(floor(238, 198));
            if (r != null) way.add(r.home.add(1.5, 0, 0));
            else {
                way.add(floor(236, 216));
                way.add(on(new double[]{240, 48, 229 + (npc++ % 4)}));
            }
            final int delay = i * 3;
            final Actor who = a;
            mcv.mcvfog.actor.Stage.later(delay, () -> who.moveAlong(way, 150 + delay).play("run").then("kneel_steady"));
        }
    }

    private static PassFilm.Role roleOf(Actor a) {
        for (PassFilm.Role r : PassFilm.CAST) if (r.actor == a) return r;
        return null;
    }

    /** T of the T spawn dive under the rock: doubles to their places, NPCs deeper in. */
    private static Vec3 dive(Actor a) {
        PassFilm.Role r = roleOf(a);
        if (r != null) return r.home.add(-1.2, 0, 0);
        return on(new double[]{386 + (a.getId() % 3) * 2, 46, 196 + (a.getId() % 5) * 1.5});
    }

    /** Doubles go to their places, stand up with the pistol and look where the player looks. */
    private void home() {
        for (PassFilm.Role r : PassFilm.CAST) {
            if (r.actor == null || r.home == null) continue;
            r.actor.hold(PassFilm.pistolOf(r)).moveTo(r.home, 34).play("walk").then("idle");
            r.actor.face(r.yaw);
        }
    }

    /** Gunfire of both sides: tracers from the muzzles, a crack at the camera. */
    private void fight(int c) {
        boolean on = c > HIT + 10 && c < ROCK + 60 || c > SMOKE && c < LAST;
        if (!on || c % 3 != 0) return;
        List<Actor> from = rng.nextBoolean() ? shelf : gallery.isEmpty() ? shelf : gallery;
        List<Actor> to = ct;
        if (rng.nextInt(3) == 0 && !ct.isEmpty()) { from = ct; to = rng.nextBoolean() ? shelf : gallery; }
        if (from.isEmpty() || to.isEmpty()) return;
        Actor a = from.get(rng.nextInt(from.size())), b = to.get(rng.nextInt(to.size()));
        Vec3 muzzle = a.getEyePosition().add(a.getLookAngle().scale(0.8)).add(0, -0.25, 0);
        Vec3 hit = b.position().add(rng.nextGaussian() * 1.5, 0.3 + rng.nextDouble() * 1.4, rng.nextGaussian() * 1.5);
        tracer(muzzle, hit);
        PassFilm.fx(new BlockParticleOption(ParticleTypes.BLOCK, Blocks.SNOW_BLOCK.defaultBlockState()), hit, 6, 0.15, 0.1);
        if (c % 9 == 0) PassFilm.sound("pass_gunfire", muzzle); // TODO hook: TaCZ 3p shots are not reachable from sounds.json (AUDIO.md)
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

    // ---------------------------------------------------------------- flying things (item displays)

    /** A rocket, grenade or bullet from a to b between two ticks; smoke trail. */
    static final class Shell {
        final Vec3 a, b;
        final int from, to;
        final boolean trail;
        double arc;
        boolean fast, flare;
        Entity e;
        final String item;

        Shell(Vec3 a, Vec3 b, int from, int to, String item, boolean trail) {
            this.a = a;
            this.b = b;
            this.from = from;
            this.to = Math.max(from + 1, to);
            this.item = item;
            this.trail = trail;
        }

        Shell arc(double h) { arc = h; return this; }

        Shell fast() { fast = true; return this; }

        Shell flare() { flare = true; return this; }

        Vec3 at(float u) {
            float s = fast ? u * u : u;
            return a.lerp(b, s).add(0, arc * 4 * s * (1 - s), 0);
        }

        /** True: done (removed). */
        boolean tick(int c) {
            if (c < from) return false;
            float u = Mth.clamp((c - from) / (float) (to - from), 0, 1);
            Vec3 p = at(u), next = at(Math.min(1, u + 0.05F));
            float yaw = PassFilm.yaw(p, next), pitch = (float) -Math.toDegrees(Math.atan2(next.y - p.y, Math.hypot(next.x - p.x, next.z - p.z)));
            if (e == null) e = PassFilm.prop("item_display", "{item:{id:\"minecraft:" + item + "\",count:1},teleport_duration:1,transformation:{left_rotation:[0f,0f,0f,1f],right_rotation:[0f,0f,0f,1f],translation:[0f,0f,0f],scale:[0.8f,0.8f,0.8f]}}", p, yaw, pitch);
            else e.moveTo(p.x, p.y, p.z, yaw, pitch);
            if (trail) PassFilm.fx(flare ? ParticleTypes.FIREWORK : ParticleTypes.SMOKE, p, 3, 0.05, 0.01);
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

    /** End, skip, pause: the vehicles stand where they stand in play (for the match), the ambush is back. Match stop: only the ambush. */
    @Override
    public void done(boolean whole) {
        prepared = false;
        PassFilm.undoAll();
        shells.clear();
        if (whole) {
            playState();
        }
        tank = mlrs = cargo1 = cargo2 = jet = parkedCargo = null;
        ct.clear();
        shelf.clear();
        gallery.clear();
        npcs.clear();
        ctRoles.clear();
        tRoles.clear();
        rpgman = sniper = thrower = rpg2 = commander = null;
    }
}
