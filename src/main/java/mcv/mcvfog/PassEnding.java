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
 * TIME: no plant, time is up (CT win): an AC-130 comes over the north ridge, banks into an orbit and fires its side guns at the living T,
 * paratroopers drop and close in round them, hands up. Nothing stays.
 * Blocks: every cell is remembered before it changes (PassFilm, with a file for a crash) and goes back at the next round, the end of the match,
 * the reset command and the next server start.
 */
final class PassEnding implements PassFilm.Script {
    enum Kind { A, B, TIME, ELIM }

    static final int LENGTH_A = 140, LENGTH_B = 140, LENGTH_TIME = 180, LENGTH_ELIM = 180;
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
    // TIME
    static final int T_BANK = 40, T_GUNS = 52, T_GROUND = 80, T_DROP = 104, T_CHUTES = 120, T_LAND = 154, T_HANDS = 164;
    static final double[] CAM_T1 = {362, 49, 207}, CAM_T1B = {364, 49.4, 207}, CAM_T2 = {362, 112, 150}, CAM_T2B = {352, 114, 152};
    /** AC-130 way: in over the north ridge, then the orbit round the T spawn and Mid. */
    private static final double[][] ORBIT = {{450, 135, 135}, {400, 132, 136}, {330, 130, 135}, {276, 128, 160}, {261, 128, 217}, {295, 130, 266}};
    /** Paratroopers: one skin field each (textures value, "" = Steve). */
    static final String[] SKINS = {"", "", "", "", "", "", "", "", ""};
    /** AC-130 guns, rest pose (left, up, front) from INTERFACE.md, and the bank of orbit_left. */
    private static final double[][] MUZZLES = {{2.14, -0.36, 3.88}, {2.45, -0.41, -2.12}, {2.82, -0.41, -3.0}};
    private static final double BANK = Math.toRadians(25);

    private static final Set<Long> MINE = new HashSet<>();          // cells the endings changed (the intro has its own)
    private static boolean wreckA;

    private final Kind kind;
    private final RandomSource rng = RandomSource.create();
    private Vehicle mlrs, plane;
    private final List<Actor> ts = new ArrayList<>(), troops = new ArrayList<>();
    private final List<Vehicle> chutes = new ArrayList<>();
    private final List<PassIntro.Shell> shells = new ArrayList<>();
    private int round;

    private PassEnding(Kind kind) { this.kind = kind; }

    // ---------------------------------------------------------------- start

    /** From PassFilm.watch: the round was decided this tick. */
    static void match(MinecraftServer server, Kind kind) {
        PassEnding e = new PassEnding(kind);
        e.round = Loot.score("mcv.game", "#round");
        if (!PassFilm.begin(server, e, null)) return;
        if (kind == Kind.TIME) for (ServerPlayer p : PassFilm.players(server))
            if (PassFilm.isT(p) && p.isAlive() && !p.isSpectator()) PassFilm.role(p, true, 0);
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
        PassFilm.role(p, true, 0); // TIME: the tester stands as the living T in the T spawn, with two more doubles
        s.sendSuccess(() -> Component.literal("Pass ending " + kind.name() + ": test. Reset: /mcv cinematic pass_end_a reset"), false);
        return 1;
    }

    @Override public String name() { return "pass_end_" + kind.name().toLowerCase(); }
    @Override public int length() { return switch (kind) { case A -> LENGTH_A; case B -> LENGTH_B; case TIME -> LENGTH_TIME; case ELIM -> LENGTH_ELIM; }; }
    @Override public int load() { return 12; }                      // the post phase of the round is 200 ticks: wait + length + 1 <= 200
    @Override public boolean valid() { return Loot.score("mcv.game", "#state") >= 4 && Loot.score("mcv.game", "#round") == round; }

    @Override
    public List<Vec3[]> views() {
        double[][][] pairs = switch (kind) {
            case A -> new double[][][]{{CAM_A1, PassIntro.GROUND_MLRS}, {CAM_A3, PassIntro.GROUND_MLRS}};
            case B -> new double[][][]{{CAM_B1, LOOK_B1}, {CAM_B3, LOOK_B3}};
            case ELIM -> new double[][][]{{CAM_E1, PassIntro.GROUND_MLRS}, {CAM_E2, BOMB_E}, {CAM_A1, PassIntro.GROUND_MLRS}, {CAM_A3, PassIntro.GROUND_MLRS}};
            case TIME -> new double[][][]{{CAM_T1, ORBIT[0]}, {CAM_T2, {300, 60, 190}}, {CAM_T1, {375, 46, 200}}, {{330, 60, 215}, {375, 46, 200}}};
        };
        List<Vec3[]> v = new ArrayList<>();
        for (double[][] p : pairs) v.add(new Vec3[]{new Vec3(p[0][0], p[0][1], p[0][2]), new Vec3(p[1][0], p[1][1], p[1][2])});
        return v;
    }

    private static Vec3 w(double[] p) { return at(p[0], p[1], p[2]); }

    private static Vec3 floor(double x, double z) { Vec3 l = at(x, 0, z); return new Vec3(l.x, PassFilm.ground(x, 49, z), l.z); }

    // ---------------------------------------------------------------- cast

    @Override
    public void cast() {
        switch (kind) {
            case A, ELIM -> {
                if (kind == Kind.ELIM) {
                    PassFilm.Role r = PassFilm.CAST.isEmpty() ? null : PassFilm.CAST.getFirst();
                    planter = r != null ? PassFilm.twin(r.skin, ground(GROUND_E0), -150) : PassFilm.npc(38, "", ground(GROUND_E0), -150);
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
            case TIME -> {
                List<PassFilm.Role> living = new ArrayList<>(PassFilm.CAST);
                if (PassFilm.testing()) { // the tester and two more doubles in the T spawn, west of the rock overhang
                    PassFilm.Role me = living.getFirst();
                    for (double[] p : new double[][]{{372, 46, 198}, {375, 46, 202}, {378, 46, 206}}) ts.add(PassFilm.twin(me.skin, floor(p[0], p[2]), 90).play("kneel_steady"));
                } else for (PassFilm.Role r : living) ts.add(PassFilm.twin(r.skin, r.skin.position(), r.skin.getYRot()).play("idle"));
                if (ts.isEmpty()) ts.add(PassFilm.npc(39, "", floor(372, 198), 90).hold(PassFilm.gun("tacz:ak47")).play("kneel_steady"));
                List<Vec3> orbit = new ArrayList<>();
                for (double[] p : ORBIT) orbit.add(w(p));
                plane = PassFilm.vehicle(Vehicle.Type.AC130.id, orbit.getFirst(), 90);
                if (plane != null) {
                    plane.drive(orbit, LENGTH_TIME + 10, false, false);
                    PassFilm.sound("pass_ac130_engine", plane, LENGTH_TIME, true); // TODO hook: no prop-plane engine in the pack (report)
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
            case TIME -> time(c);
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

    private void time(int c) {
        switch (c) {
            case 0 -> {
                if (plane != null) PassFilm.follow(CAM_T1, CAM_T1B, plane, 58, T_BANK, 0, 0);
                else PassFilm.shot(CAM_T1, CAM_T1B, ORBIT[0], 58, T_BANK, 0, 0);
            }
            case T_BANK -> {
                if (plane != null) {
                    plane.play("bank_left");
                    PassFilm.follow(CAM_T2, CAM_T2B, plane, 50, T_GROUND - T_BANK, 0, 0);
                } else PassFilm.shot(CAM_T2, CAM_T2B, ORBIT[2], 50, T_GROUND - T_BANK, 0, 0);
            }
            case T_GUNS -> { if (plane != null) plane.play("fire_guns"); }
            case T_GROUND -> PassFilm.shot(new double[]{tsAt().x - at(0, 0, 0).x - 14, tsAt().y - at(0, 0, 0).y + 2, tsAt().z - at(0, 0, 0).z + 10},
                    new double[]{tsAt().x - at(0, 0, 0).x - 13, tsAt().y - at(0, 0, 0).y + 2.3, tsAt().z - at(0, 0, 0).z + 10.5},
                    local(tsAt().add(0, 1, 0)), 62, T_CHUTES - T_GROUND, 0.6F, 0);
            case T_GROUND + 6 -> { // T dive for cover
                for (Actor a : ts) a.moveTo(a.position().add(rng.nextGaussian() * 2, 0, rng.nextGaussian() * 2), 10).play("run").then("kneel_steady");
            }
            case T_DROP -> drop();
            case T_CHUTES -> PassFilm.shot(new double[]{tsAt().x - at(0, 0, 0).x + 12, tsAt().y - at(0, 0, 0).y + 3, tsAt().z - at(0, 0, 0).z + 12},
                    new double[]{tsAt().x - at(0, 0, 0).x + 10, tsAt().y - at(0, 0, 0).y + 2.5, tsAt().z - at(0, 0, 0).z + 10},
                    local(tsAt().add(0, 8, 0)), 70, LENGTH_TIME - T_CHUTES, 0, 0);
            case T_LAND -> {
                for (Vehicle v : chutes) v.play("collapse");
                for (int i = 0; i < troops.size(); i++) {
                    Actor a = troops.get(i);
                    Actor t = ts.get(i % ts.size());
                    double ang = i * 2.4;
                    Vec3 to = t.position().add(Math.cos(ang) * 3.5, 0, Math.sin(ang) * 3.5);
                    to = new Vec3(to.x, PassFilm.ground(to.x - at(0, 0, 0).x, t.position().y - at(0, 0, 0).y + 3, to.z - at(0, 0, 0).z), to.z);
                    a.moveTo(to, 12).play("run").then("stand_aim");
                    a.face(PassFilm.yaw(to, t.position()));
                }
            }
            case T_HANDS -> { for (Actor a : ts) a.play("arms_wide"); }
            default -> {}
        }
        // side guns: tracers walk over the ground round the T, snow and dust where they hit; never on them
        if (plane != null && c >= T_GUNS && c < T_DROP + 10) {
            if (c % 2 == 0) {
                int gun = c % 6 == 0 ? 2 : c % 4 == 0 ? 1 : 0;
                Vec3 muzzle = muzzle(gun);
                Vec3 t = tsAt();
                double sweep = (c - T_GUNS) / (double) (T_DROP + 10 - T_GUNS);
                Vec3 hit = t.add(Mth.lerp(sweep, -22, 10) + rng.nextGaussian() * 2, 0, 6 + rng.nextGaussian() * 3);
                hit = new Vec3(hit.x, PassFilm.ground(hit.x - at(0, 0, 0).x, t.y - at(0, 0, 0).y + 6, hit.z - at(0, 0, 0).z), hit.z);
                PassIntro.tracer(muzzle, hit);
                PassFilm.fx(ParticleTypes.FLASH, muzzle, 1, 0, 0);
                PassFilm.fx(new BlockParticleOption(ParticleTypes.BLOCK, Blocks.SNOW_BLOCK.defaultBlockState()), hit, 14, 0.4, 0.3);
                PassFilm.fx(ParticleTypes.POOF, hit, 4, 0.5, 0.05);
                if (gun == 2) {
                    PassIntro.boom(hit, 0.8F, 4);
                    PassFilm.sound("ult_impact", hit);
                }
                if (c % 8 == 0) PassFilm.sound("pass_ac130_guns", plane, 0, false); // TODO hook: no autocannon in the pack (report)
            }
        }
    }

    /** World place of a gun of the banked plane (anchors are rest pose: rolled 25 deg, left wing down). */
    private Vec3 muzzle(int i) {
        double[] m = MUZZLES[i];
        double left = m[0] * Math.cos(BANK) + m[1] * Math.sin(BANK), up = m[1] * Math.cos(BANK) - m[0] * Math.sin(BANK), front = m[2];
        float r = plane.getYRot() * Mth.DEG_TO_RAD, sin = Mth.sin(r), cos = Mth.cos(r);
        return new Vec3(plane.getX() + left * cos - front * sin, plane.getY() + up, plane.getZ() + left * sin + front * cos);
    }

    private Vec3 tsAt() { return ts.isEmpty() ? floor(375, 202) : ts.getFirst().position(); }

    private static double[] local(Vec3 w) { Vec3 o = at(0, 0, 0); return new double[]{w.x - o.x, w.y - o.y, w.z - o.z}; }

    /** Three paratroopers per living T (at most 9), high above them; chutes open at once and they come down. */
    private void drop() {
        int n = Math.min(SKINS.length, Math.max(3, ts.size() * 3));
        for (int i = 0; i < n; i++) {
            Actor t = ts.get(i % ts.size());
            double ang = i * 2.4 + 0.5, r = 7 + i % 3 * 2.5;
            Vec3 land = t.position().add(Math.cos(ang) * r, 0, Math.sin(ang) * r);
            land = new Vec3(land.x, PassFilm.ground(land.x - at(0, 0, 0).x, t.position().y - at(0, 0, 0).y + 8, land.z - at(0, 0, 0).z), land.z);
            if (land.y - t.position().y > 3) { // the T is under a roof (rock over the T spawn): land in the open to the west and run in
                land = t.position().add(-14 - i % 3 * 2, 0, (i % 3 - 1) * 3);
                land = new Vec3(land.x, PassFilm.ground(land.x - at(0, 0, 0).x, t.position().y - at(0, 0, 0).y + 8, land.z - at(0, 0, 0).z), land.z);
            }
            Vec3 high = land.add(-3, 34 + i % 3 * 3, 2);
            float yaw = PassFilm.yaw(land, t.position());
            Actor a = PassFilm.npc(40 + i, SKINS[i], high, yaw).hold(PassFilm.gun("tacz:m4a1"));
            a.moveTo(land, T_LAND - T_DROP - i % 3).play("idle");
            troops.add(a);
            Vehicle c = PassFilm.vehicle(Vehicle.Type.PARACHUTE.id, high, yaw);
            if (c != null) {
                c.drive(List.of(high, land), T_LAND - T_DROP - i % 3, false, false);
                c.play("deploy");
                chutes.add(c);
            }
        }
        PassFilm.sound("pass_chute", tsAt().add(0, 30, 0)); // canvas: a real vanilla sound, alias in the report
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
        troops.clear();
        chutes.clear();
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
