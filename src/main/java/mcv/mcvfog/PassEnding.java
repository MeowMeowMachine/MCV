package mcv.mcvfog;

import mcv.mcvfog.actor.Actor;
import mcv.mcvfog.actor.Vehicle;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.core.BlockPos;
import net.minecraft.core.particles.BlockParticleOption;
import net.minecraft.core.particles.ParticleTypes;
import net.minecraft.network.chat.Component;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.util.Mth;
import net.minecraft.util.RandomSource;
import net.minecraft.world.entity.item.FallingBlockEntity;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;
import org.joml.Vector3f;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

import static mcv.mcvfog.PassFilm.at;

/**
 * Round endings of map 2 "Pass" (6-9 s, in the 200 ticks after the round is decided):
 * A: the bomb at the MLRS, its rockets cook off in a chain, the launcher flips; the burnt wreck stays (with a scorch mark and smoke) until the next round.
 * B: the bomb breaks the railway pier on B, the deck over B falls into the gorge; the pieces stay until the next round.
 * ELIM: T win by killing every CT, no plant: a living T (the bomb carrier when he lives, else a random one) walks to the MLRS on A,
 * kneels, plants the C4 beside its wheels, walks away; the camera holds on the beeping bomb, then the A ending runs from its blast on.
 * TIME and CT_ELIM (CT win with no plant: time is up, or every T is dead): the same reinforcement film. A Chinook comes in low over the west ridge
 * into the CT spawn basin, flares and lands, the ramp opens, six soldiers run out; "Reinforcements have arrived."; last shot: the living CTs with the
 * helicopter behind them. TIME only: the living T are there too, the soldiers close in round them and they raise their hands. Doubles of the
 * survivors stand on fixed marks at the landing zone (not where the players are). Nothing stays.
 * Blocks: every cell is remembered before it changes (PassFilm, with a file for a crash) and goes back at the next round, the end of the match,
 * the reset command and the next server start.
 */
final class PassEnding implements PassFilm.Script {
    enum Kind { A, B, TIME, ELIM, CT_ELIM }

    static final int LENGTH_A = 140, LENGTH_B = 140, LENGTH_TIME = 120, LENGTH_ELIM = 180, LENGTH_CT = 120; // short: a round won by time or kills needs no long film
    // ELIM: walk in, kneel, the bomb is down, stand up and away, close on the bomb, blast (= A_BLAST of the A ending; A runs on from there)
    static final int E_KNEEL = 24, E_BOMB = 34, E_UP = 42, E_CLOSE = 46, E_BOOM = 70;
    static final double[] GROUND_E0 = {279.5, 52, 171.5}, GROUND_E1 = {284.5, 52, 168.5}, GROUND_E2 = {273.5, 52, 173.5};
    static final double[] CAM_E1 = {279.8, 53.8, 174.2}, CAM_E1B = {280.4, 53.7, 173.6}, CAM_E2 = {287.5, 52.9, 169.8}, CAM_E2B = {287.2, 52.8, 169.4};
    /** The C4 on the ground at the MLRS wheels (local). */
    private static final double[] BOMB_E = {284.6, 52, 167.45};
    // A
    static final int A_BLAST = 4, A_COOK = 14, A_FLIP = 76;
    static final double[] CAM_A1 = {270, 56, 180}, CAM_A2 = {274, 57.5, 182}, CAM_A3 = {296, 57, 172}, CAM_A4 = {299, 58.5, 173};
    // B
    static final int B_BLAST = 4, B_BREAK = 40, B_FALL = 46;
    /** The deck falls over FALL_TICKS ticks; at most FALL_CAP real falling blocks (guests froze on ~1000), the rest is dust and lands as blocks LAND_DELAY ticks later. */
    static final int FALL_TICKS = 30, FALL_CAP = 150, LAND_DELAY = 24;
    static final double[] CAM_B1 = {306, 38.5, 254}, CAM_B2 = {305, 39.2, 253}, LOOK_B1 = {285, 60, 248}, CAM_B3 = {318, 92, 226}, CAM_B4 = {321, 94, 224}, LOOK_B3 = {285, 50, 248};
    /** Round 2 viaduct (pass_build.py railway, ANCHORS.md "Viaduct"): B pier x 283..287, z 246..250 up to the deck (foot under the gorge floor stays);
     * the two spans on it between the B north pier (z ..231) and S1 (z 264..): arches, spandrels, deck y 79..81, rails and parapet 82, wire 83..86.
     * DECK_MID: the deck folds from here. */
    static final int[] PIER = {283, 287, 246, 250, 31, 78}, DECK = {281, 289, 232, 263, 64, 86}, KEEP_B = {280, 290, 230, 265, 24, 88};
    static final int DECK_MID = 248;
    private static final double[] PIER_FOOT = {285.5, 33, 248.5}, PIER_MID = {285.5, 55, 248.5};
    // TIME and CT_ELIM: the Chinook (local coordinates, docs/plan_map2/ANCHORS.md "Reinforcement ending"). Cuts, ramp, soldiers out, text, hands up.
    static final int H_CUT2 = 36, H_RAMP = 46, H_LAND = 60, H_OUT = 60, H_FINAL = 78, H_TEXT = 82, H_HANDS = 86;
    /** Flight: tick, x, y, z, pitch (nose down +). Over the west ridge, drop into the basin past the rock at x 208..210, flare, touch down.
     * Rotors and body clear the rock on every half tick (checked on the schematic; front = east, yaw -90). */
    private static final double[][] HELI = {{0, 140, 126, 209, 10}, {16, 186, 110, 209, 10}, {30, 212, 98, 209, 4}, {40, 221, 84, 209, -8},
            {48, 224.6, 66, 209, -14}, {54, 225.8, 54.5, 209, -6}, {60, 226, 52, 209, 0}};
    private static final float HELI_YAW = -90;
    static final double[] CAM_H1 = {242.5, 54.2, 209.5}, CAM_H1B = {241.8, 54.4, 209.2}, CAM_H2 = {213.5, 53.4, 199.5}, CAM_H2B = {214.5, 53.3, 200.2},
            CAM_H3 = {244.5, 53.9, 211.5}, CAM_H3B = {243.6, 53.8, 211.3}, LOOK_H3 = {228, 55.5, 211}, LAND_H = {226, 52, 209};
    /** Living CTs (at most 5) and, in TIME, living T (at most 3); the soldiers' last places (CT_ELIM: guard both sides; TIME: round the T). */
    static final double[][] GROUND_C = {{238.5, 52, 204.5}, {238.5, 52, 212.5}, {239.5, 52, 206.5}, {239.5, 52, 214.5}, {237.5, 52, 216.5}};
    static final double[][] GROUND_T = {{229.5, 52, 220.5}, {231.5, 52, 219.5}, {227.5, 52, 219.5}};
    static final double[][] GROUND_S = {{228.5, 52, 202.5}, {228.5, 52, 216.5}, {231.5, 52, 201.5}, {231.5, 52, 217.5}, {225.5, 52, 201.5}, {225.5, 52, 217.5}};
    static final double[][] GROUND_R = {{225.5, 52, 218.5}, {228.5, 52, 217.5}, {225.5, 52, 221.5}, {233.5, 52, 217.5}, {231.5, 52, 222.5}, {234.5, 52, 221.5}};
    /** Round the heli from the ramp: south (even soldiers) and north (odd). */
    private static final double[] VIA_S = {219.5, 52, 203.5}, VIA_N = {219.5, 52, 214.5};
    /** Soldiers: one skin field each (textures value, "" = Steve). */
    static final String[] SKINS = {PassSkins.ct(16), PassSkins.ct(17), PassSkins.ct(18), PassSkins.ct(19), PassSkins.ct(20), PassSkins.ct(21)};
    static final String TEXT = "Reinforcements have arrived.";

    private static final Set<Long> MINE = new HashSet<>();          // cells the endings changed (the intro has its own)
    private static boolean wreckA;

    private final Kind kind;
    private final RandomSource rng = RandomSource.create();
    private Vehicle mlrs, heli;
    private final List<Actor> ts = new ArrayList<>(), cts = new ArrayList<>(), troops = new ArrayList<>();
    private final List<PassIntro.Shell> shells = new ArrayList<>();
    private int round;

    private PassEnding(Kind kind) { this.kind = kind; }

    // ---------------------------------------------------------------- start

    /** From PassFilm.watch: the round was decided this tick. */
    static void match(MinecraftServer server, Kind kind) {
        PassEnding e = new PassEnding(kind);
        e.round = Loot.score("mcv.game", "#round");
        if (!PassFilm.begin(server, e, null)) return;
        if (kind == Kind.TIME || kind == Kind.CT_ELIM) for (ServerPlayer p : PassFilm.players(server)) // the survivors of both sides
            if (p.isAlive() && !p.isSpectator()) PassFilm.role(p, PassFilm.isT(p), 0);
        if (kind == Kind.ELIM) { // the planter: the bomb carrier among the living T, else a random living T
            List<ServerPlayer> living = PassFilm.players(server).stream().filter(p -> PassFilm.isT(p) && p.isAlive() && !p.isSpectator()).toList();
            ServerPlayer pick = living.stream().filter(p -> p.getInventory().hasAnyMatching(i -> i.is(McvFog.C4.get()))).findFirst()
                    .orElse(living.isEmpty() ? null : living.get(e.rng.nextInt(living.size())));
            if (pick != null) PassFilm.role(pick, true, 0);
        }
    }

    static int test(CommandSourceStack s, Kind kind) {
        ServerPlayer p = s.getPlayer();
        if (p == null || Loot.matchRunning() || PassFilm.on() || !p.isAlive() || p.isSpectator()) return PassFilm.refuse(s);
        PassEnding e = new PassEnding(kind);
        if (!PassFilm.begin(p.server, e, p)) return PassFilm.refuse(s);
        PassFilm.role(p, kind != Kind.CT_ELIM, 0); // TIME: the tester is the living T (three doubles, two NPC CTs); CT_ELIM: the living CT (three doubles)
        s.sendSuccess(() -> Component.literal("Pass ending " + kind.name() + ": test. Reset: /mcv cinematic pass_end_a reset"), false);
        return 1;
    }

    @Override public String name() { return "pass_end_" + kind.name().toLowerCase(); }
    @Override public int length() { return switch (kind) { case A -> LENGTH_A; case B -> LENGTH_B; case TIME -> LENGTH_TIME; case ELIM -> LENGTH_ELIM; case CT_ELIM -> LENGTH_CT; }; }
    @Override public int load() { return 12; }                      // the post phase of the round is 200 ticks: wait + length + 1 <= 200
    @Override public boolean valid() { return Loot.score("mcv.game", "#state") >= 4 && Loot.score("mcv.game", "#round") == round; }

    @Override
    public List<Vec3[]> views() {
        double[][][] pairs = switch (kind) {
            case A -> new double[][][]{{CAM_A1, PassIntro.GROUND_MLRS}, {CAM_A3, PassIntro.GROUND_MLRS}};
            case B -> new double[][][]{{CAM_B1, LOOK_B1}, {CAM_B3, LOOK_B3}};
            case ELIM -> new double[][][]{{CAM_E1, PassIntro.GROUND_MLRS}, {CAM_E2, BOMB_E}, {CAM_A1, PassIntro.GROUND_MLRS}, {CAM_A3, PassIntro.GROUND_MLRS}};
            case TIME, CT_ELIM -> new double[][][]{{CAM_H1, {HELI[0][1], HELI[0][2], HELI[0][3]}}, {CAM_H2, LAND_H}, {CAM_H3, LOOK_H3}};
        };
        List<Vec3[]> v = new ArrayList<>();
        for (double[][] p : pairs) v.add(new Vec3[]{new Vec3(p[0][0], p[0][1], p[0][2]), new Vec3(p[1][0], p[1][1], p[1][2])});
        return v;
    }

    private static Vec3 w(double[] p) { return at(p[0], p[1], p[2]); }

    // ---------------------------------------------------------------- cast

    @Override
    public void cast() {
        switch (kind) {
            case A, ELIM -> {
                if (kind == Kind.ELIM) {
                    PassFilm.Role r = PassFilm.CAST.isEmpty() ? null : PassFilm.CAST.getFirst();
                    planter = r != null ? PassFilm.twin(r.skin, ground(GROUND_E0), -150) : PassFilm.npc(38, PassSkins.t(16), ground(GROUND_E0), -150);
                    planter.hold(new net.minecraft.world.item.ItemStack(McvFog.C4.get())).moveTo(ground(GROUND_E1), E_KNEEL).play("walk").then("kneel_steady");
                }
                mlrs = PassFilm.parked(Vehicle.Type.MLRS.id);
                if (mlrs == null) mlrs = PassFilm.swap(v -> v.kind.id.startsWith("pass_mlrs"), Vehicle.Type.MLRS.id, ground(PassIntro.GROUND_MLRS), PassIntro.YAW_MLRS);
            }
            case B -> {
                LAND.clear();
                fallen = 0;
                for (int x = KEEP_B[0]; x <= KEEP_B[1]; x++) for (int z = KEEP_B[2]; z <= KEEP_B[3]; z++) for (int y = KEEP_B[4]; y <= KEEP_B[5]; y++) keep(x, y, z);
            }
            case TIME, CT_ELIM -> {
                List<PassFilm.Role> living = new ArrayList<>(PassFilm.CAST);
                for (PassFilm.Role r : living) { // doubles on the marks, watching the heli come in (west); more than there are marks: not shown
                    double[][] marks = r.t ? GROUND_T : GROUND_C;
                    List<Actor> side = r.t ? ts : cts;
                    int n = PassFilm.testing() ? 3 : 1;
                    for (int i = 0; i < n && side.size() < marks.length; i++) side.add(PassFilm.twin(r.skin, ground(marks[side.size()]), 90).play("idle"));
                }
                if (kind == Kind.TIME && cts.isEmpty()) // test: two Steve CTs
                    for (int i = 0; i < 2; i++) cts.add(PassFilm.npc(46 + i, PassSkins.ct(22 + i), ground(GROUND_C[i]), 90).hold(PassFilm.gun("tacz:m4a1")).play("idle"));
                if (kind == Kind.TIME && ts.isEmpty()) ts.add(PassFilm.npc(39, PassSkins.t(17), ground(GROUND_T[0]), 90).hold(PassFilm.gun("tacz:ak47")).play("idle"));
                heli = PassFilm.vehicle(Vehicle.Type.CHINOOK.id, heliAt(0), HELI_YAW);
                if (heli != null) {
                    heli.play("drive");
                    PassFilm.sound("pass_chinook_rotor", heli, LENGTH_CT, true); // a real CH-47 (CREDITS_pass.txt): loudest 2-3.5 s in, at the flare and touchdown
                }
            }
        }
    }

    private static Vec3 ground(double[] p) { Vec3 l = at(p[0], 0, p[2]); return new Vec3(l.x, PassFilm.ground(p[0], p[1] + 2, p[2]), l.z); }

    private static void keep(int x, int y, int z) {
        BlockPos p = BlockPos.containing(at(x, y, z));
        PassFilm.keepCell(p);
        MINE.add(p.asLong());
    }

    // ---------------------------------------------------------------- play

    @Override
    public void play(int c) {
        shells.removeIf(s -> s.tick(c));
        switch (kind) {
            case A -> a(c);
            case B -> b(c);
            case TIME, CT_ELIM -> reinforce(c);
            case ELIM -> elim(c);
        }
    }

    private Actor planter;
    private net.minecraft.world.entity.Entity bomb;

    /** ELIM: the plant, then the A ending from its blast on (its tick = c - E_BOOM + A_BLAST). */
    private void elim(int c) {
        Vec3 at = w(BOMB_E);
        switch (c) {
            case 0 -> PassFilm.shot(CAM_E1, CAM_E1B, PassIntro.GROUND_MLRS, 58, E_CLOSE, 0, 0);
            case E_KNEEL -> planter.face(PassFilm.yaw(planter.position(), at)).play("kneel_steady");
            case E_BOMB -> {
                bomb = PassFilm.prop("item_display", "{" + Cinematic.C4 + "}", at, 0, 0);
                planter.hold(net.minecraft.world.item.ItemStack.EMPTY);
                PassFilm.sound("bomb_beep", at);
            }
            case E_UP -> planter.moveTo(ground(GROUND_E2), 30).play("walk").face(PassFilm.yaw(w(GROUND_E1), w(GROUND_E2)));
            case E_CLOSE -> PassFilm.shot(CAM_E2, CAM_E2B, BOMB_E, 48, E_BOOM - E_CLOSE, 0, 0);
            case E_BOOM -> {
                if (bomb != null) bomb.discard();
                if (planter != null) planter.discard();
                PassFilm.shot(CAM_A1, CAM_A2, PassIntro.GROUND_MLRS, 64, A_FLIP - 6 - A_BLAST, 0.6F, 0);
            }
            default -> {}
        }
        if (c > E_BOMB && c < E_BOOM && (c - E_BOMB) % (c > E_BOOM - 14 ? 3 : 8) == 0) PassFilm.sound("bomb_beep", at);
        if (c >= E_BOOM) a(c - E_BOOM + A_BLAST);
    }

    private void a(int c) {
        Vec3 at = mlrs != null ? mlrs.position() : ground(PassIntro.GROUND_MLRS);
        switch (c) {
            case 0 -> PassFilm.shot(CAM_A1, CAM_A2, PassIntro.GROUND_MLRS, 64, A_FLIP - 6, 0.6F, 0);
            case A_BLAST -> {
                PassIntro.boom(at.add(0, 1.5, 0), 2.2F, 18);
                PassFilm.sound("pass_blast", at);
                PassFilm.shake(0.8F, 16);
                scorch(at);
            }
            case A_FLIP - 6 -> PassFilm.shot(CAM_A3, CAM_A4, PassIntro.GROUND_MLRS, 70, LENGTH_A - A_FLIP + 6, 1.2F, 0);
            case A_FLIP -> { // the last pods go up together, the launcher flips over: the burnt model with the rolled launcher
                PassIntro.boom(at.add(0, 2.5, 0), 3F, 30);
                PassFilm.sound("pass_blast", at);
                PassFilm.sound("ult_impact", at);
                PassFilm.shake(1.2F, 20);
                Vec3 flip = at;
                float yaw = mlrs != null ? mlrs.getYRot() : PassIntro.YAW_MLRS;
                mlrs = PassFilm.swap(v -> v.kind.id.startsWith("pass_mlrs"), Vehicle.Type.MLRS_WRECK.id, flip, yaw);
                wreckA = true;
            }
            default -> {}
        }
        // cook-off: one rocket every 4 ticks, from the tubes, wild directions; some burst in the air, some hit the rock
        if (c >= A_COOK && c < A_FLIP && (c - A_COOK) % 4 == 0) {
            int tube = 1 + (c - A_COOK) / 4 % 12;
            Vec3 mouth = mlrs != null && mlrs.kind == Vehicle.Type.MLRS ? mlrs.anchor("tube_" + tube) : at.add(0, 2.5, 0);
            Vec3 to = mouth.add(rng.nextGaussian() * 25, 8 + rng.nextDouble() * 30, rng.nextGaussian() * 25);
            shells.add(new PassIntro.Shell(mouth, to, c, c + 10 + rng.nextInt(8)).model(Vehicle.Type.MLRS_ROCKET.id).fast());
            PassFilm.sound("pass_rpg", mouth);
            final Vec3 end = to;
            mcv.mcvfog.actor.Stage.later(12, () -> {
                PassIntro.boom(end, 0.8F, 4);
                PassFilm.sound("pass_pop", end); // firework blast: a real vanilla sound, alias in the report
            });
        }
        if (c > A_BLAST && c % 3 == 0) PassFilm.fx(ParticleTypes.LARGE_SMOKE, at.add(0, 2, 0), 4, 1, 0.04);
    }

    /** Black, burnt floor round the truck; remembered, back next round. */
    private static void scorch(Vec3 at) {
        for (int x = -4; x <= 4; x++) for (int z = -5; z <= 5; z++) {
            if (x * x + z * z * 0.6 > 18) continue;
            BlockPos p = BlockPos.containing(at.x + x, at.y - 1, at.z + z);
            BlockState s = PassFilm.level.getBlockState(p);
            BlockState up = PassFilm.level.getBlockState(p.above());
            if (!s.isSolid() || s.is(Blocks.BARRIER)) continue;
            MINE.add(p.asLong());
            PassFilm.set(p, (x + z & 1) == 0 ? Blocks.BLACKSTONE.defaultBlockState() : Blocks.COAL_BLOCK.defaultBlockState());
            if (up.is(Blocks.SNOW)) {
                MINE.add(p.above().asLong());
                PassFilm.set(p.above(), Blocks.AIR.defaultBlockState());
            }
        }
    }

    private void b(int c) {
        switch (c) {
            case 0 -> PassFilm.shot(CAM_B1, CAM_B2, LOOK_B1, 66, B_BREAK + 8, 0.6F, 0);
            case B_BLAST -> {
                Vec3 base = w(PIER_FOOT);
                PassIntro.boom(base, 2.4F, 20);
                PassFilm.sound("pass_blast", base);
                PassFilm.shake(0.8F, 16);
            }
            case B_BREAK -> { // the pier breaks in the middle
                PassFilm.sound("pass_rumble", 0, false, 3);
                PassFilm.sound("pass_blast", w(PIER_MID));
                breakPier();
                PassFilm.fx(new BlockParticleOption(ParticleTypes.BLOCK, Blocks.STONE.defaultBlockState()), w(PIER_MID), 300, 4, 0.3);
                PassFilm.shake(1F, 20);
            }
            case B_BREAK + 8 -> PassFilm.shot(CAM_B3, CAM_B4, LOOK_B3, 70, LENGTH_B - B_BREAK - 8, 1.2F, 0);
            default -> {}
        }
        if (c >= B_FALL && c < B_FALL + FALL_TICKS) fall(c, true);
        land(c);
        if (c >= B_FALL + 20 && c < LENGTH_B && c % 3 == 0)
            PassFilm.fx(ParticleTypes.CAMPFIRE_COSY_SMOKE, w(new double[]{285.5, 32, 248}).add(rng.nextGaussian() * 3, 0, rng.nextGaussian() * 10), 3, 2, 0.02);
        last = c;
    }

    private int last = -1;
    private boolean broken;

    private void breakPier() {
        broken = true;
        for (int x = PIER[0]; x <= PIER[1]; x++) for (int z = PIER[2]; z <= PIER[3]; z++) for (int y = PIER[4]; y <= PIER[5]; y++) {
            BlockPos p = BlockPos.containing(at(x, y, z));
            if (!PassFilm.level.getBlockState(p).isAir()) PassFilm.set(p, Blocks.AIR.defaultBlockState());
        }
    }

    /** The deck folds: the middle first, then out to both piers. Per tick at most ceil(cap left / ticks left) falling blocks. */
    private static void fall(int c, boolean show) {
        double mid = DECK_MID, step = 18.0 / FALL_TICKS, reach = (c - B_FALL + 1) * step;
        List<BlockPos> ring = new ArrayList<>();
        for (int x = DECK[0]; x <= DECK[1]; x++) for (int z = DECK[2]; z <= DECK[3]; z++) {
            double d = Math.abs(z - mid);
            if (d > reach || (c > B_FALL && d <= reach - step)) continue;
            for (int y = DECK[4]; y <= DECK[5]; y++) {
                BlockPos p = BlockPos.containing(at(x, y, z));
                BlockState s = PassFilm.level.getBlockState(p);
                if (!s.isAir() && !s.is(Blocks.BARRIER)) ring.add(p);
            }
        }
        int left = B_FALL + FALL_TICKS - c, quota = show ? Math.min(ring.size(), (FALL_CAP - fallen + left - 1) / left) : 0; // skipped: no entities, blocks only
        for (int i = 0; i < ring.size(); i++) {
            BlockPos p = ring.get(i);
            BlockState s = PassFilm.level.getBlockState(p);
            PassFilm.keepCell(p);
            if (quota > 0 && i * quota / ring.size() != (i + 1) * quota / ring.size()) { // evenly spread over the ring
                FallingBlockEntity f = FallingBlockEntity.fall(PassFilm.level, p, s);
                f.dropItem = false;
                fallen++;
            } else {
                PassFilm.set(p, Blocks.AIR.defaultBlockState());
                if (show && i % 3 == 0) PassFilm.fx(new BlockParticleOption(ParticleTypes.BLOCK, s), Vec3.atCenterOf(p), 6, 0.6, 0.1);
                LAND.add(new Landing(p, s, c + LAND_DELAY));
            }
        }
    }

    private record Landing(BlockPos from, BlockState state, int due) {}
    private static final List<Landing> LAND = new ArrayList<>();
    private static int fallen;

    /** Deck cells without an entity land straight below, on what is there. c = Integer.MAX_VALUE: all now. */
    private static void land(int c) {
        for (var it = LAND.iterator(); it.hasNext(); ) {
            Landing l = it.next();
            if (l.due > c) continue;
            it.remove();
            BlockPos p = l.from.below();
            int floor = BlockPos.containing(at(0, KEEP_B[4], 0)).getY();
            while (p.getY() > floor && PassFilm.level.getBlockState(p).isAir()) p = p.below();
            if (p.getY() <= floor) continue;
            BlockPos top = p.above();
            if (top.getY() >= l.from.getY()) continue;
            PassFilm.set(top, l.state);
            MINE.add(top.asLong());
            if (c != Integer.MAX_VALUE && top.getX() % 2 == 0) PassFilm.fx(new BlockParticleOption(ParticleTypes.BLOCK, l.state), Vec3.atCenterOf(top), 4, 0.5, 0.05);
        }
    }

    /** TIME and CT_ELIM: the Chinook lands in the CT spawn basin, soldiers run out of the ramp. */
    private void reinforce(int c) {
        if (heli != null && c <= H_LAND) heli.put(heliAt(c), HELI_YAW, (float) spline(c, 4));
        switch (c) {
            case 0 -> {
                if (heli != null) PassFilm.follow(CAM_H1, CAM_H1B, heli, 62, H_CUT2, 0, 0);
                else PassFilm.shot(CAM_H1, CAM_H1B, LAND_H, 62, H_CUT2, 0, 0);
            }
            case H_CUT2 -> {
                if (heli != null) PassFilm.follow(CAM_H2, CAM_H2B, heli, 66, H_FINAL - H_CUT2, 0.3F, 0);
                else PassFilm.shot(CAM_H2, CAM_H2B, LAND_H, 66, H_FINAL - H_CUT2, 0.3F, 0);
            }
            case H_RAMP -> { if (heli != null) heli.play("ramp_open"); }
            case H_LAND -> {
                if (heli != null) heli.play("idle_engine");
                PassFilm.sound("pass_rumble", 0, false, 3);
                PassFilm.shake(0.4F, 10);
            }
            case H_FINAL -> {
                PassFilm.shot(CAM_H3, CAM_H3B, LOOK_H3, 64, LENGTH_CT - H_FINAL, 0, 0);
                Vec3 cam = w(CAM_H3);
                for (Actor a : cts) a.turn(PassFilm.yaw(a.position(), cam)); // the survivors face the camera, the heli behind them
                for (Actor a : ts) a.turn(PassFilm.yaw(a.position(), cam));
            }
            case H_TEXT -> text();
            case H_HANDS -> {
                for (Actor a : ts) a.hold(net.minecraft.world.item.ItemStack.EMPTY).play("arms_wide");
            }
            default -> {}
        }
        if (c >= H_OUT && c < H_OUT + 3 * SKINS.length && (c - H_OUT) % 3 == 0) out((c - H_OUT) / 3);
        // downwash: snow and dust thrown up round the landing place while it comes down
        if (c >= H_LAND - 12 && c < H_LAND + 16 && c % 2 == 0) {
            Vec3 at = w(LAND_H);
            PassFilm.fx(new BlockParticleOption(ParticleTypes.BLOCK, Blocks.SNOW_BLOCK.defaultBlockState()), at.add(0, 0.3, 0), 24, 5, 0.25);
            PassFilm.fx(ParticleTypes.POOF, at.add(rng.nextGaussian() * 4, 0.3, rng.nextGaussian() * 4), 6, 2, 0.08);
        }
    }

    /** Soldier i comes out of the dark hold, down the ramp and round the heli to his place (CT_ELIM: guard, TIME: round the T). */
    private void out(int i) {
        if (heli == null) return;
        boolean time = kind == Kind.TIME;
        Vec3 to = ground((time ? GROUND_R : GROUND_S)[i]);
        Vec3 via = ground(time ? VIA_N : i % 2 == 0 ? VIA_S : VIA_N);
        Actor a = PassFilm.npc(40 + i, SKINS[i], heli.anchor("hold"), HELI_YAW + 180).hold(PassFilm.gun("tacz:m4a1"));
        a.moveAlong(List.of(heli.anchor("ramp"), via, to), 34 - i % 3 * 2).play("run").then(time ? "stand_aim" : "kneel_aim");
        Vec3 look = time && !ts.isEmpty() ? ts.get(i % ts.size()).position() : to.add(10, 0, 0); // TIME: at the T; else out to the east
        a.face(PassFilm.yaw(to, look));
        troops.add(a);
    }

    /** One line of text in the last shot, in front of its camera (a text display: titles are hidden in a film). */
    private void text() {
        Vec3 cam = w(CAM_H3B), dir = w(LOOK_H3).subtract(cam).normalize();
        Vec3 at = cam.add(dir.scale(4)).add(0, -0.85, 0);
        PassFilm.prop("text_display", "{text:'\"" + TEXT + "\"',billboard:\"center\",background:1073741824,shadow:1b,line_width:400,"
                + "brightness:{sky:15,block:15},transformation:{left_rotation:[0f,0f,0f,1f],right_rotation:[0f,0f,0f,1f],translation:[0f,0f,0f],scale:[0.6f,0.6f,0.6f]}}", at, 0, 0);
    }

    /** Heli place at tick c (world). */
    private static Vec3 heliAt(int c) { return at(spline(c, 1), spline(c, 2), spline(c, 3)); }

    /** Column k of HELI at tick c: monotone cubic (Fritsch-Carlson), so the flight never overshoots a key (no dip into the rock, no bounce). */
    static double spline(double c, int k) {
        int n = HELI.length;
        if (c <= HELI[0][0]) return HELI[0][k];
        if (c >= HELI[n - 1][0]) return HELI[n - 1][k];
        double[] d = new double[n - 1], m = new double[n];
        for (int i = 0; i < n - 1; i++) d[i] = (HELI[i + 1][k] - HELI[i][k]) / (HELI[i + 1][0] - HELI[i][0]);
        m[0] = d[0];
        m[n - 1] = d[n - 2];
        for (int i = 1; i < n - 1; i++) m[i] = d[i - 1] * d[i] <= 0 ? 0 : (d[i - 1] + d[i]) / 2;
        for (int i = 0; i < n - 1; i++) {
            if (d[i] == 0) { m[i] = m[i + 1] = 0; continue; }
            double a = m[i] / d[i], b = m[i + 1] / d[i], q = a * a + b * b;
            if (q > 9) { double t = 3 / Math.sqrt(q); m[i] = t * a * d[i]; m[i + 1] = t * b * d[i]; }
        }
        int i = 0;
        while (HELI[i + 1][0] < c) i++;
        double h = HELI[i + 1][0] - HELI[i][0], u = (c - HELI[i][0]) / h;
        return (2 * u * u * u - 3 * u * u + 1) * HELI[i][k] + (u * u * u - 2 * u * u + u) * h * m[i] + (-2 * u * u * u + 3 * u * u) * HELI[i + 1][k] + (u * u * u - u * u) * h * m[i + 1];
    }

    // ---------------------------------------------------------------- end and the next round

    /** End, skip, stop: the state that stays until the next round is complete (A: wreck; B: pier gone, the deck falls). */
    @Override
    public void done(boolean whole) {
        shells.clear();
        if ((kind == Kind.A || kind == Kind.ELIM) && !wreckA) {
            Vec3 at = mlrs != null ? mlrs.position() : ground(PassIntro.GROUND_MLRS);
            float yaw = mlrs != null ? mlrs.getYRot() : PassIntro.YAW_MLRS;
            scorch(at);
            PassFilm.swap(v -> v.kind.id.startsWith("pass_mlrs"), Vehicle.Type.MLRS_WRECK.id, at, yaw);
            wreckA = true;
        }
        if (kind == Kind.B) { // skipped or stopped early: the rest without picture and sound
            if (!broken) breakPier();
            for (int c = Math.max(last + 1, B_FALL); c < B_FALL + FALL_TICKS; c++) fall(c, false);
            land(Integer.MAX_VALUE);
        }
        ts.clear();
        cts.clear();
        troops.clear();
    }

    /** Every tick: smoke over the wreck of A while it stands. */
    static void after(MinecraftServer server) {
        if (!wreckA || server.getTickCount() % 8 != 0) return;
        Vehicle w = PassFilm.parked(Vehicle.Type.MLRS_WRECK.id);
        if (w != null) server.overworld().sendParticles(ParticleTypes.CAMPFIRE_COSY_SMOKE, w.getX(), w.getY() + 2, w.getZ(), 2, 0.8, 0.4, 0.8, 0.01);
    }

    /** Next round, end of the match, reset command: the MLRS whole again, the bridge and the floor back. */
    static void reset(MinecraftServer server) {
        if (!PassFilm.placed(server)) {
            MINE.clear();
            wreckA = false;
            return;
        }
        LAND.clear();
        if (!MINE.isEmpty()) {
            PassFilm.clearFalling(new AABB(KEEP_B[0], KEEP_B[4], KEEP_B[2], KEEP_B[1] + 1, KEEP_B[5] + 1, KEEP_B[3] + 1));
            PassFilm.undo(new ArrayList<>(MINE));
            MINE.clear();
        }
        if (wreckA) {
            Vehicle w = PassFilm.parked(Vehicle.Type.MLRS_WRECK.id);
            if (w != null) PassFilm.swap(v -> v.kind == Vehicle.Type.MLRS_WRECK, Vehicle.Type.MLRS.id, w.position(), w.getYRot());
            wreckA = false;
        }
    }
}
