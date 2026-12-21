package mcv.mcvfog;

import mcv.mcvfog.actor.Actor;
import mcv.mcvfog.actor.Stage;
import mcv.mcvfog.actor.Vehicle;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.core.BlockPos;
import net.minecraft.core.particles.BlockParticleOption;
import net.minecraft.core.particles.ParticleTypes;
import net.minecraft.network.chat.Component;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.util.RandomSource;
import net.minecraft.world.entity.item.FallingBlockEntity;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

import static mcv.mcvfog.PassFilm.at;

/**
 * Round endings of map 2 "Pass" (6-9 s, in the 200 ticks after the round is decided). Round 5 (FEEDBACK_r5 E1-E4, X2, T2):
 * A: the bomb at the MLRS blows (a small explosion), the fire takes the ammunition, which goes up in one huge explosion: fireball, shock,
 *    debris, a black smoke column; the launcher flips. No rockets fly. The burnt wreck stays (scorch mark, smoke) until the next round.
 * B: the bomb blows at the foot of the railway pier on B; the pier gives way and falls over, the deck over B follows in waves from the
 *    middle out to both piers. All of it as falling blocks; they land as a rubble field that stays until the next round.
 * ELIM: T win by killing every CT, no plant: a living T walks to the MLRS on A, kneels, plants, walks away; then the A ending from its blast.
 * TIME and CT_ELIM: a Chinook comes in slowly over the west ridge into the CT spawn basin, flares nose up, touches down softly, lowers the
 *    ramp; six soldiers move out in a file, weapons up, and take a knee covering their sectors. The survivors (doubles on fixed marks)
 *    watch it land; TIME: the living T are there too, the soldiers close round them and they raise their hands. No text. Nothing stays.
 * Cameras: tools/mcbuild/film_cam_check.py (ending part, run by pass_film_check.py) and the pictures of tools/mcbuild/pass_end_frames.py.
 * Blocks: every cell is remembered before it changes (PassFilm, with a file for a crash) and goes back at the next round, the end of the
 * match, the reset command and the next server start.
 */
final class PassEnding implements PassFilm.Script {
    enum Kind { A, B, TIME, ELIM, CT_ELIM }

    static final int LENGTH_A = 140, LENGTH_B = 140, LENGTH_TIME = 180, LENGTH_ELIM = 180, LENGTH_CT = 180; // load 12 + 1 + length <= 200
    // ELIM: walk in, kneel, the bomb is down, stand up and away, close on the bomb, blast (= A_BLAST of the A ending; A runs on from there)
    static final int E_KNEEL = 24, E_BOMB = 34, E_UP = 42, E_CLOSE = 46, E_BOOM = 70;
    static final double[] GROUND_E0 = {279.5, 52, 171.5}, GROUND_E1 = {284.5, 52, 168.5}, GROUND_E2 = {273.5, 52, 173.5};
    static final double[] CAM_E1 = {279.8, 53.8, 174.2}, CAM_E1B = {280.4, 53.7, 173.6}, CAM_E2 = {287.5, 52.9, 169.8}, CAM_E2B = {287.2, 52.8, 169.4};
    /** The C4 on the ground at the MLRS wheels (local). */
    static final double[] BOMB_E = {284.6, 52, 167.45};
    // A: the bomb (small), the ammunition cooks in the fire (pops, no rockets), the ammunition goes up at A_FLIP (huge), the launcher flips
    static final int A_BLAST = 4, A_POP = 12, A_FLIP = 40;
    /** Pops of the burning ammunition before it goes up: ticks after A_POP, closer and closer. */
    private static final int[] POPS = {0, 7, 12, 16, 19, 22, 24, 26};
    static final double[] CAM_A1 = {297.6, 54.5, 172.5}, CAM_A2 = {296.4, 54.3, 171.7}, LOOK_A1 = {285.2, 53.6, 166.2},
            CAM_A3 = {299.0, 56.5, 167.0}, CAM_A4 = {301.0, 58.5, 166.0}, LOOK_A3 = {285.5, 61, 165.5}, LOOK_A3_LOW = {285.5, 54.5, 165.5};
    /** A3 tilts from the truck (LOOK_A3_LOW) up to the fireball (LOOK_A3) over this many ticks from A_FLIP. */
    static final int A_TILT = 30;
    // B: the bomb, the pier breaks (B_BREAK) and falls over, the deck follows from the middle (B_FALL .. + FALL_TICKS)
    static final int B_BLAST = 4, B_BREAK = 28, B_FALL = 32, B_WIDE = 26, B_LAST = 100;
    /** Falling-block entities: the pier (its skin, every second cell) and the deck (spread over the waves). Guests froze on ~1000 at once. */
    static final int FALL_TICKS = 28, PIER_CAP = 240, DECK_CAP = 260;
    static final double[] CAM_B1 = {297.8, 34.6, 241.3}, CAM_B2 = {297.1, 35.2, 241.8}, LOOK_B1 = {285.5, 38, 248.5},
            CAM_B3 = {332.5, 80, 256.5}, CAM_B4 = {329.5, 78.5, 255.6}, LOOK_B3 = {285.5, 58, 248.5},
            CAM_B5 = {236.5, 87, 256.5}, CAM_B6 = {238.5, 88.5, 257}, LOOK_B5 = {285.5, 52, 248.5};
    /** Round 2 viaduct (pass_build.py railway, ANCHORS.md "Viaduct"): B pier x 283..287, z 246..250 up to the deck (foot under the gorge floor stays);
     * the two spans on it between the B north pier (z ..231) and S1 (z 264..): arches, spandrels, deck y 79..81, rails and parapet 82, wire 83..86.
     * DECK_MID: the deck folds from here. PIER_BASE: the bomb shatters the pier up to here; above it the pier falls over to the east. */
    static final int[] PIER = {283, 287, 246, 250, 31, 78}, DECK = {281, 289, 232, 263, 64, 86}, KEEP_B = {280, 290, 230, 265, 24, 88};
    static final int DECK_MID = 248, PIER_BASE = 35;
    static final double[] PIER_FOOT = {285.5, 33, 248.5}, PIER_MID = {285.5, 55, 248.5};
    /** R12: in B the MLRS stands on the gorge road just east of the pier (along the road, north-south); the bridge falls over onto it. */
    static final double[] MLRS_B = {293.5, 30, 244.5};
    static final float YAW_MLRS_B = 180;
    /** R12: from B_TRUCK the camera stands east of the road, out of the fall, and watches the bridge come down on the truck. */
    static final int B_TRUCK = 56;
    static final double[] CAM_B7 = {302, 47, 236}, CAM_B8 = {302.6, 47.6, 235.4}, LOOK_B7 = {291, 38, 246};
    // TIME and CT_ELIM: the Chinook (local coordinates, docs/plan_map2/ANCHORS.md "Reinforcement ending").
    // Cuts, touchdown, ramp, soldiers out (one every H_FILE ticks), last shot. The descent is slow (R14): at most 0.65 blocks a tick (was 1.0).
    static final int H_CUT2 = 70, H_LAND = 116, H_RAMP = 117, H_OUT = 120, H_FILE = 2, H_FINAL = 122;
    /** Flight: tick, x, y, z, pitch (nose down +). A long slow approach over the west ridge, the flare (nose up) over the basin, a soft touchdown.
     * Rotors and body clear the rock on every half tick (film_cam_check.heli: the schematic, the body as a box; front = east, yaw -90). */
    static final double[][] HELI = {{0, 160, 119.5, 209, 6}, {16, 184, 110.5, 209, 5}, {32, 204, 100.5, 209, 3}, {44, 215, 93.5, 209, 0},
            {58, 220.5, 85, 209, -5}, {72, 223.5, 76.5, 209, -9}, {86, 225.2, 68, 209, -10}, {98, 225.8, 61, 209, -6}, {108, 226, 55.8, 209, -2},
            {116, 226, 52, 209, 0}};
    private static final float HELI_YAW = -90;
    static final double[] CAM_H1 = {175, 104, 186}, CAM_H1B = {203, 90, 190}, CAM_H2 = {234, 84, 194}, CAM_H2B = {238, 56, 196},
            CAM_H3 = {219.5, 58.0, 197.5}, CAM_H3B = {219.6, 57.4, 199.0}, LOOK_H3 = {220, 53.5, 210}, LAND_H = {226, 52, 209};
    /** The soldiers' marks in a half ring 3.4 blocks round the ramp (west of it), one sector each. No player stand-ins here (R15). */
    static final double[][] GROUND_S = {{220.9, 52, 212.2}, {219.5, 52, 211.2}, {218.8, 52, 209.9}, {218.8, 52, 208.1}, {219.5, 52, 206.8}, {220.9, 52, 205.8}};
    /** Pace of the crouched file, blocks per tick: carry_ready_duck is 2.6 blocks/s (FX), so the feet match the ground. */
    static final double FILE_PACE = 0.13;
    /** Soldiers: one skin field each (textures value, "" = Steve). */
    static final String[] SKINS = {PassSkins.ct(16), PassSkins.ct(17), PassSkins.ct(18), PassSkins.ct(19), PassSkins.ct(20), PassSkins.ct(21)};

    private static final Set<Long> MINE = new HashSet<>();          // cells the endings changed (the intro has its own)
    private static boolean wreckA;

    private final Kind kind;
    private final RandomSource rng = RandomSource.create(7);
    private Vehicle mlrs, heli;
    private final List<Actor> troops = new ArrayList<>();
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
        double[] heli0 = {HELI[0][1], HELI[0][2], HELI[0][3]}, heliMid = {HELI[3][1], HELI[3][2], HELI[3][3]};
        double[][][] pairs = switch (kind) {
            case A -> new double[][][]{{CAM_A1, LOOK_A1}, {CAM_A3, LOOK_A3}};
            case B -> new double[][][]{{CAM_B1, LOOK_B1}, {CAM_B3, LOOK_B3}, {CAM_B7, LOOK_B7}, {CAM_B5, LOOK_B5}};
            case ELIM -> new double[][][]{{CAM_E1, LOOK_A1}, {CAM_E2, BOMB_E}, {CAM_A1, LOOK_A1}, {CAM_A3, LOOK_A3}};
            case TIME, CT_ELIM -> new double[][][]{{CAM_H1, heli0}, {CAM_H1, heliMid}, {CAM_H2, LAND_H}, {CAM_H3, LOOK_H3}};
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
                    planter.hold(new ItemStack(McvFog.C4.get())).moveTo(ground(GROUND_E1), E_KNEEL).play("walk").then("kneel_steady");
                }
                mlrs = PassFilm.parked(Vehicle.Type.MLRS.id);
                if (mlrs == null) mlrs = PassFilm.swap(v -> v.kind.id.startsWith("pass_mlrs"), Vehicle.Type.MLRS.id, ground(PassIntro.GROUND_MLRS), PassIntro.YAW_MLRS);
            }
            case B -> {
                FALLING.clear();
                dropped = 0;
                crushed = false;
                mlrs = PassFilm.swap(v -> v.kind.id.startsWith("pass_mlrs"), Vehicle.Type.MLRS.id, ground(MLRS_B), YAW_MLRS_B);
                for (int x = KEEP_B[0]; x <= KEEP_B[1]; x++) for (int z = KEEP_B[2]; z <= KEEP_B[3]; z++) for (int y = KEEP_B[4]; y <= KEEP_B[5]; y++) keep(x, y, z);
            }
            case TIME, CT_ELIM -> {
                // R15: no stand-ins of the players here: the soldiers come as support, the players are elsewhere on the map
                heli = PassFilm.vehicle(Vehicle.Type.CHINOOK.id, heliAt(0), HELI_YAW);
                if (heli != null) {
                    heli.play("drive");
                    PassFilm.sound("pass_chinook_rotor", heli, LENGTH_CT, true); // a real CH-47 (CREDITS_pass.txt)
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
        switch (kind) {
            case A -> a(c);
            case B -> b(c);
            case TIME, CT_ELIM -> reinforce(c);
            case ELIM -> elim(c);
        }
    }

    private Actor planter;
    private net.minecraft.world.entity.Entity bomb;
    /** Invisible aim point of A3 (an empty item display): the camera follows it from the truck up to the fireball. */
    private net.minecraft.world.entity.Entity aim;

    /** ELIM: the plant, then the A ending from its blast on (its tick = c - E_BOOM + A_BLAST). */
    private void elim(int c) {
        Vec3 at = w(BOMB_E);
        switch (c) {
            case 0 -> PassFilm.shot(CAM_E1, CAM_E1B, LOOK_A1, 58, E_CLOSE, 0, 0);
            case E_KNEEL -> planter.face(PassFilm.yaw(planter.position(), at)).play("kneel_steady");
            case E_BOMB -> {
                bomb = PassFilm.prop("item_display", "{" + Cinematic.C4 + "}", at, 0, 0);
                planter.hold(ItemStack.EMPTY);
                PassFilm.sound("bomb_beep", at);
            }
            case E_UP -> planter.moveTo(ground(GROUND_E2), 30).play("walk");
            case E_CLOSE -> PassFilm.shot(CAM_E2, CAM_E2B, BOMB_E, 34, E_BOOM - E_CLOSE, 0, 0);
            case E_BOOM -> {
                if (bomb != null) bomb.discard();
                if (planter != null) planter.discard();
                PassFilm.shot(CAM_A1, CAM_A2, LOOK_A1, 62, A_FLIP - 2 - A_BLAST, 0.3F, 0);
            }
            default -> {}
        }
        if (c > E_BOMB && c < E_BOOM && (c - E_BOMB) % (c > E_BOOM - 14 ? 3 : 8) == 0) PassFilm.sound("bomb_beep", at);
        if (c >= E_BOOM) a(c - E_BOOM + A_BLAST);
    }

    private void a(int c) {
        Vec3 at = mlrs != null ? mlrs.position() : ground(PassIntro.GROUND_MLRS);
        MinecraftServer server = PassFilm.level.getServer();
        if (aim != null && c > A_FLIP && c <= A_FLIP + A_TILT) { // the tilt rides up with the fireball, eased
            double u = (c - A_FLIP) / (double) A_TILT, e = u * u * (3 - 2 * u);
            Vec3 p = w(LOOK_A3_LOW).lerp(w(LOOK_A3), e).subtract(0, 1.4, 0);
            aim.teleportTo(p.x, p.y, p.z);
        }
        switch (c) {
            case 0 -> PassFilm.shot(CAM_A1, CAM_A2, LOOK_A1, 62, A_FLIP - 2, 0.3F, 0);
            case A_BLAST -> { // the C4: a small, sharp blast at the wheels; the truck stands, it starts to burn
                Vec3 b = w(BOMB_E).add(0, 0.4, 0);
                PassIntro.explode(b, 2F);
                PassIntro.blast(b, 2);
                PassFilm.sound("pass_blast", b);
                PassFilm.shake(0.6F, 12);
                PassFilm.fx(new BlockParticleOption(ParticleTypes.BLOCK, Blocks.BLACKSTONE.defaultBlockState()), b, 60, 1.2, 0.4);
                scorch(at);
            }
            case A_FLIP - 2 -> {
                aim = PassFilm.prop("item_display", "{teleport_duration:1}", w(LOOK_A3_LOW).subtract(0, 1.4, 0), 0, 0); // follow aims 1.4 over it
                if (aim != null) PassFilm.follow(CAM_A3, CAM_A4, aim, 70, LENGTH_A - A_FLIP + 2, 0.8F, 0);
                else PassFilm.shot(CAM_A3, CAM_A4, LOOK_A3, 70, LENGTH_A - A_FLIP + 2, 0.8F, 0);
            }
            case A_FLIP -> { // the ammunition goes up: one huge explosion, the launcher flips over (the burnt model with the rolled launcher)
                Vec3 core = at.add(0, 1.8, 0);
                PassIntro.blast(core, 9);
                PassIntro.explode(core, 8F);
                PassIntro.explode(core.add(0, 4, 0), 6F);
                PassIntro.boom(core, 4.5F, 40);
                PassFilm.sound("pass_blast", core);
                PassFilm.sound("ult_impact", core);
                PassFilm.sound("pass_metal_hit", core);
                PassFilm.shake(1.6F, 30);
                debris(core);
                PassSmoke.cloud(server, at.add(0, 5, 0), 6, LENGTH_A - A_FLIP + 40); // the black column: low, then higher and wider
                float yaw = mlrs != null ? mlrs.getYRot() : PassIntro.YAW_MLRS;
                mlrs = PassFilm.swap(v -> v.kind.id.startsWith("pass_mlrs"), Vehicle.Type.MLRS_WRECK.id, at, yaw);
                wreckA = true;
            }
            case A_FLIP + 3 -> PassIntro.explode(at.add(1.5, 6, -1), 6F);      // the fireball keeps growing for a moment
            case A_FLIP + 6 -> PassIntro.explode(at.add(-1, 10, 0.5), 5F);
            case A_FLIP + 12 -> PassSmoke.cloud(server, at.add(0, 13, 0), 8, LENGTH_A - A_FLIP + 30);
            case A_FLIP + 22 -> PassSmoke.cloud(server, at.add(0.5, 22, 0), 10, LENGTH_A - A_FLIP + 20);
            default -> {}
        }
        // the pops of the burning ammunition: small blasts inside the truck, closer and closer (no rockets leave the tubes)
        for (int p : POPS) if (c == A_POP + p) {
            Vec3 in = at.add(rng.nextGaussian() * 1.2, 1.4 + rng.nextDouble() * 1.4, rng.nextGaussian() * 0.6);
            PassIntro.explode(in, 0.9F + p / 20F);
            PassFilm.fx(ParticleTypes.LAVA, in, 6, 0.4, 0.2);
        }
        if (c > A_BLAST && c < A_FLIP) fire(at, (c - A_BLAST) / (double) (A_FLIP - A_BLAST)); // the fire grows from the bomb side over the truck
        if (c >= A_FLIP) fire(at, c < A_FLIP + 30 ? 1.6 : 1.0);                              // the wreck burns on
        if (c > A_BLAST && c % 3 == 0) PassFilm.fx(ParticleTypes.LARGE_SMOKE, at.add(0, 3, 0), 3 + (c > A_FLIP ? 6 : c / 8), 0.8, 0.05);
    }

    /** Flames over the truck: grow 0..1 (bomb side first), 1+ = the whole wreck burning hot. */
    private void fire(Vec3 at, double grow) {
        int n = 2 + (int) (grow * 7);
        for (int i = 0; i < n; i++) {
            double along = grow >= 1 ? rng.nextDouble() * 8 - 4 : (rng.nextDouble() - 0.5) * 8 * grow - 1;
            Vec3 p = at.add(along, 0.4 + rng.nextDouble() * 2.2, -0.2 + rng.nextGaussian() * 0.7);
            PassFilm.fx(ParticleTypes.FLAME, p, 3, 0.3, 0.02);
            if (rng.nextInt(3) == 0) PassFilm.fx(ParticleTypes.LAVA, p, 1, 0.2, 0);
        }
        PassFilm.fx(ParticleTypes.CAMPFIRE_COSY_SMOKE, at.add(0, 2.5, 0), 1 + (int) grow * 2, 0.9, 0.02);
    }

    /** Pieces of the truck thrown out of the fireball: blocks that fly and break where they land (no block stays). */
    private void debris(Vec3 core) {
        BlockState[] parts = {Blocks.BLACKSTONE.defaultBlockState(), Blocks.POLISHED_BASALT.defaultBlockState(), Blocks.COAL_BLOCK.defaultBlockState()};
        for (int i = 0; i < 18; i++) {
            double a = rng.nextDouble() * Math.PI * 2, out = 0.25 + rng.nextDouble() * 0.35;
            Vec3 v = new Vec3(Math.cos(a) * out, 0.55 + rng.nextDouble() * 0.6, Math.sin(a) * out);
            BlockPos at = BlockPos.containing(core.add(v.scale(2)).add(0, 2, 0));
            if (!PassFilm.level.getBlockState(at).isAir()) continue; // fall() empties its cell: never a barrier of a parked vehicle
            FallingBlockEntity f = FallingBlockEntity.fall(PassFilm.level, at, parts[i % parts.length]);
            f.dropItem = false;
            f.disableDrop();
            f.setDeltaMovement(v);
        }
        PassFilm.fx(new BlockParticleOption(ParticleTypes.BLOCK, Blocks.BLACKSTONE.defaultBlockState()), core, 220, 3, 0.9);
        PassFilm.fx(ParticleTypes.LAVA, core, 40, 2.5, 0.6);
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

    // ---------------------------------------------------------------- B: the pier and the deck fall

    private void b(int c) {
        MinecraftServer server = PassFilm.level.getServer();
        switch (c) {
            case 0 -> PassFilm.shot(CAM_B1, CAM_B2, LOOK_B1, 70, B_WIDE, 0.3F, 0);
            case B_BLAST -> {
                Vec3 base = w(PIER_FOOT);
                PassIntro.explode(base, 4F);
                PassIntro.blast(base, 4);
                PassIntro.boom(base, 2.4F, 20);
                PassFilm.sound("pass_blast", base);
                PassFilm.shake(0.8F, 16);
                PassSmoke.cloud(server, base.add(0, 2, 0), 5, 70);
                PassFilm.fx(new BlockParticleOption(ParticleTypes.BLOCK, Blocks.STONE_BRICKS.defaultBlockState()), base, 160, 2.5, 0.5);
            }
            case B_BREAK - 12, B_BREAK - 6 -> { // the pier cracks: grit runs down its faces
                PassFilm.sound("pass_gravel", w(PIER_MID));
                PassFilm.fx(new BlockParticleOption(ParticleTypes.FALLING_DUST, Blocks.STONE_BRICKS.defaultBlockState()), w(PIER_MID), 80, 3, 0);
            }
            case B_WIDE -> PassFilm.shot(CAM_B3, CAM_B4, LOOK_B3, 70, B_TRUCK - B_WIDE, 0.8F, 0);
            case B_TRUCK -> PassFilm.shot(CAM_B7, CAM_B8, LOOK_B7, 66, B_LAST - B_TRUCK, 0.8F, 0);
            case B_BREAK -> {
                PassFilm.sound("pass_rumble", 0, false, 3);
                PassFilm.sound("pass_blast", w(PIER_MID));
                PassFilm.shake(1F, 24);
                breakPier(true);
            }
            case B_LAST -> PassFilm.shot(CAM_B5, CAM_B6, LOOK_B5, 66, LENGTH_B - B_LAST, 0, 0);
            default -> {}
        }
        if (c >= B_FALL && c < B_FALL + FALL_TICKS) fall(c, true);
        if (c == B_FALL + 6 || c == B_FALL + 18) PassFilm.sound("pass_rumble", 0, false, 3);
        if (!crushed && c > B_BREAK && hitsTruck()) crush(true);
        if (crushed && mlrs != null) { // the buried truck burns
            Vec3 t = mlrs.position();
            for (int i = 0; i < 4; i++) PassFilm.fx(ParticleTypes.FLAME, t.add(rng.nextGaussian() * 0.8, 0.6 + rng.nextDouble() * 2, rng.nextGaussian() * 3), 3, 0.3, 0.02);
            if (c % 3 == 0) PassFilm.fx(ParticleTypes.LARGE_SMOKE, t.add(0, 3, 0), 5, 0.8, 0.05);
        }
        landed(false);
        if (c >= B_BREAK + 20 && c % 3 == 0) // the dust of the fall hangs in the gorge
            PassFilm.fx(ParticleTypes.CAMPFIRE_COSY_SMOKE, w(new double[]{287.5, 33, 248}).add(rng.nextGaussian() * 4, 0, rng.nextGaussian() * 10), 3, 2, 0.02);
        last = c;
    }

    private int last = -1;
    private boolean broken;
    private static boolean crushed;

    /** A falling piece of the bridge is in the truck (its box: 1.3 to the side, 4.2 along the road, 3.4 high). */
    private boolean hitsTruck() {
        if (mlrs == null) return false;
        Vec3 t = mlrs.position();
        for (Piece f : FALLING)
            if (!f.e.isRemoved() && Math.abs(f.e.getX() - t.x) < 1.8 && Math.abs(f.e.getZ() - t.z) < 4.7 && f.e.getY() < t.y + 3.6) return true;
        return false;
    }

    /** R12: the bridge comes down on the MLRS: its ammunition goes up under the rubble, the wreck stays buried and burning. */
    private void crush(boolean show) {
        crushed = true;
        Vec3 t = mlrs != null ? mlrs.position() : ground(MLRS_B);
        if (show) {
            Vec3 core = t.add(0, 1.8, 0);
            PassIntro.explode(core, 6F);
            PassIntro.blast(core, 6);
            PassIntro.boom(core, 3.5F, 30);
            PassFilm.sound("pass_blast", core);
            PassFilm.sound("pass_metal_hit", core);
            PassFilm.shake(1.2F, 20);
            PassSmoke.cloud(PassFilm.level.getServer(), core.add(0, 4, 0), 5, 80);
        }
        mlrs = PassFilm.swap(v -> v.kind.id.startsWith("pass_mlrs"), Vehicle.Type.MLRS_WRECK.id, t, YAW_MLRS_B);
        wreckA = true;                                   // reset() puts the MLRS back whole on A
    }

    /** Falling blocks of this ending that are still in the air, with what they are: where one lands, its block is put (rubble). */
    private record Piece(FallingBlockEntity e, BlockState state) {}
    private static final List<Piece> FALLING = new ArrayList<>();
    private static int dropped;

    /** One cell becomes a falling block (show) or is gone at once. The cell is remembered first. */
    private static void drop(BlockPos p, BlockState s, Vec3 v, boolean entity) {
        PassFilm.set(p, Blocks.AIR.defaultBlockState()); // no block updates: the neighbours do not fall by themselves
        if (!entity) return;
        FallingBlockEntity f = FallingBlockEntity.fall(PassFilm.level, p, s);
        f.dropItem = false;
        f.disableDrop();                                // it lands as rubble by landed(), which remembers the cell
        f.setDeltaMovement(v);
        FALLING.add(new Piece(f, s));
        dropped++;
    }

    /** The pier: the bomb has shattered the base up to PIER_BASE; above it the column drops and falls over to the east (higher = faster sideways). */
    private void breakPier(boolean show) {
        broken = true;
        Vec3 foot = w(PIER_FOOT);
        for (int y = PIER[4]; y <= PIER[5]; y++) for (int x = PIER[0]; x <= PIER[1]; x++) for (int z = PIER[2]; z <= PIER[3]; z++) {
            BlockPos p = BlockPos.containing(at(x, y, z));
            BlockState s = PassFilm.level.getBlockState(p);
            if (s.isAir() || s.is(Blocks.BARRIER)) {
                if (s.is(Blocks.BARRIER)) PassFilm.set(p, Blocks.AIR.defaultBlockState());
                continue;
            }
            boolean skin = x == PIER[0] || x == PIER[1] || z == PIER[2] || z == PIER[3];
            boolean piece = show && y > PIER_BASE && skin && (x + y + z & 1) == 0 && dropped < PIER_CAP;
            double h = y - PIER_BASE;
            drop(p, s, new Vec3(0.008 * h + rng.nextGaussian() * 0.02, -0.02, rng.nextGaussian() * 0.02), piece);
            if (show && y <= PIER_BASE && (x + z) % 2 == 0) PassFilm.fx(new BlockParticleOption(ParticleTypes.BLOCK, s), Vec3.atCenterOf(p), 8, 0.6, 0.3);
        }
        if (show) PassFilm.fx(new BlockParticleOption(ParticleTypes.BLOCK, Blocks.STONE_BRICKS.defaultBlockState()), foot.add(0, 3, 0), 200, 3, 0.4);
    }

    /** The deck folds: the middle first, then out to both piers. Per tick at most ceil(cap left / ticks left) falling blocks, spread over the ring. */
    private void fall(int c, boolean show) {
        double mid = DECK_MID, step = 18.0 / FALL_TICKS, reach = (c - B_FALL + 1) * step;
        List<BlockPos> ring = new ArrayList<>();
        for (int x = DECK[0]; x <= DECK[1]; x++) for (int z = DECK[2]; z <= DECK[3]; z++) {
            double d = Math.abs(z - mid);
            if (d > reach || (c > B_FALL && d <= reach - step)) continue;
            for (int y = DECK[4]; y <= DECK[5]; y++) {
                BlockPos p = BlockPos.containing(at(x, y, z));
                if (!PassFilm.level.getBlockState(p).isAir()) ring.add(p);
            }
        }
        int left = B_FALL + FALL_TICKS - c, cap = PIER_CAP + DECK_CAP, quota = show ? Math.min(ring.size(), Math.max(0, (cap - dropped + left - 1) / left)) : 0;
        for (int i = 0; i < ring.size(); i++) {
            BlockPos p = ring.get(i);
            BlockState s = PassFilm.level.getBlockState(p);
            if (s.is(Blocks.BARRIER)) {
                PassFilm.set(p, Blocks.AIR.defaultBlockState());
                continue;
            }
            boolean piece = quota > 0 && i * quota / ring.size() != (i + 1) * quota / ring.size(); // evenly spread over the ring
            double toMid = Math.signum(mid - (p.getZ() - at(0, 0, 0).z)) * 0.03;           // the spans fold in towards the gap
            drop(p, s, new Vec3(0.16 + rng.nextDouble() * 0.12, 0, toMid + rng.nextGaussian() * 0.02), piece); // R12: and over sideways onto the road (east)
            if (show && !piece && i % 4 == 0) PassFilm.fx(new BlockParticleOption(ParticleTypes.BLOCK, s), Vec3.atCenterOf(p), 6, 0.6, 0.1);
        }
    }

    /** Pieces that have landed become rubble where they lie (remembered, back next round). all: the rest lands now, straight down. */
    private static void landed(boolean all) {
        for (var it = FALLING.iterator(); it.hasNext(); ) {
            Piece f = it.next();
            if (!f.e.isRemoved() && !all) continue;
            it.remove();
            BlockPos p = f.e.blockPosition();
            if (!f.e.isRemoved()) { // still in the air: straight down onto what is there
                f.e.discard();
                int floor = p.getY() - 80;
                while (p.getY() > floor && PassFilm.level.getBlockState(p.below()).canBeReplaced()) p = p.below();
            }
            for (int up = 0; up < 3 && !PassFilm.level.getBlockState(p).canBeReplaced(); up++) p = p.above();
            if (!PassFilm.level.getBlockState(p).canBeReplaced()) continue;
            PassFilm.set(p, f.state);
            MINE.add(p.asLong());
        }
    }

    // ---------------------------------------------------------------- TIME and CT_ELIM: the Chinook

    private void reinforce(int c) {
        if (heli != null && c <= H_LAND) heli.put(heliAt(c), HELI_YAW, (float) spline(c, 4));
        switch (c) {
            case 0 -> {
                if (heli != null) PassFilm.follow(CAM_H1, CAM_H1B, heli, 44, H_CUT2, 0, 0);
                else PassFilm.shot(CAM_H1, CAM_H1B, LAND_H, 44, H_CUT2, 0, 0);
            }
            case H_CUT2 -> {
                if (heli != null) PassFilm.follow(CAM_H2, CAM_H2B, heli, 56, H_FINAL - H_CUT2, 0.3F, 0);
                else PassFilm.shot(CAM_H2, CAM_H2B, LAND_H, 56, H_FINAL - H_CUT2, 0.3F, 0);
            }
            case H_RAMP -> { if (heli != null) heli.play("ramp_open"); }
            case H_LAND -> {
                if (heli != null) heli.play("idle_engine");
                PassFilm.sound("pass_rumble", 0, false, 3);
                PassFilm.shake(0.3F, 8);
            }
            case H_FINAL -> PassFilm.shot(CAM_H3, CAM_H3B, LOOK_H3, 64, LENGTH_CT - H_FINAL, 0, 0);
            default -> {}
        }
        if (c >= H_OUT && c < H_OUT + H_FILE * SKINS.length && (c - H_OUT) % H_FILE == 0) out((c - H_OUT) / H_FILE);
        // downwash: snow and dust thrown up round the landing place while it comes down
        if (c >= H_LAND - 26 && c < H_LAND + 20 && c % 2 == 0) {
            Vec3 at = w(LAND_H);
            int k = c < H_LAND - 12 ? 10 : 24;
            PassFilm.fx(new BlockParticleOption(ParticleTypes.BLOCK, Blocks.SNOW_BLOCK.defaultBlockState()), at.add(0, 0.3, 0), k, 5, 0.25);
            PassFilm.fx(ParticleTypes.POOF, at.add(rng.nextGaussian() * 4, 0.3, rng.nextGaussian() * 4), 6, 2, 0.08);
        }
    }

    /** Soldier i comes out of the dark hold, down the ramp in a crouched file, rifle in both hands at low ready, to his mark; there he turns
     * to his sector (straight out from the ramp) and, in CT_ELIM, goes down on a knee. */
    private void out(int i) {
        if (heli == null) return;
        boolean time = kind == Kind.TIME;
        Vec3 to = ground(GROUND_S[i]), ramp = heli.anchor("ramp"), hold = heli.anchor("hold");
        Actor a = PassFilm.npc(40 + i, SKINS[i], hold, HELI_YAW + 180).hold(PassFilm.gun("tacz:m4a1"));
        int ticks = (int) Math.ceil((hold.distanceTo(ramp) + ramp.distanceTo(to)) / FILE_PACE);
        a.grounded(false).moveAlong(List.of(ramp, to), ticks).play("carry_ready_duck").then("carry_ready_idle"); // R13: two hands, low ready (FX)
        Vec3 look = to.add(to.subtract(ramp).normalize().scale(10));                                    // his sector: straight out from the ramp
        float sector = PassFilm.yaw(to, look);
        Stage.later(ticks + 1, () -> a.face(sector));
        if (!time) Stage.later(ticks + 5, () -> a.play("kneel_aim"));                                 // CT_ELIM: down on a knee, covering
        troops.add(a);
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

    /** End, skip, stop: the state that stays until the next round is complete (A: wreck; B: pier and deck down as rubble). */
    @Override
    public void done(boolean whole) {
        if ((kind == Kind.A || kind == Kind.ELIM) && !wreckA) {
            Vec3 at = mlrs != null ? mlrs.position() : ground(PassIntro.GROUND_MLRS);
            float yaw = mlrs != null ? mlrs.getYRot() : PassIntro.YAW_MLRS;
            scorch(at);
            PassFilm.swap(v -> v.kind.id.startsWith("pass_mlrs"), Vehicle.Type.MLRS_WRECK.id, at, yaw);
            wreckA = true;
        }
        if (kind == Kind.B) { // skipped or stopped early: the rest without picture and sound
            if (!broken) breakPier(false);
            for (int c = Math.max(last + 1, B_FALL); c < B_FALL + FALL_TICKS; c++) fall(c, false);
            landed(true);
            if (!crushed) crush(false);
            dropped = 0;
        }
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
        for (Piece f : FALLING) f.e.discard();
        FALLING.clear();
        dropped = 0;
        if (!MINE.isEmpty()) {
            PassFilm.clearFalling(new AABB(KEEP_B[0] - 20, KEEP_B[4], KEEP_B[2] - 20, KEEP_B[1] + 21, KEEP_B[5] + 1, KEEP_B[3] + 21));
            PassFilm.undo(new ArrayList<>(MINE));
            MINE.clear();
        }
        Vehicle moved = PassFilm.parked(Vehicle.Type.MLRS.id); // B stopped before the crush: the whole truck still on the gorge road
        if (moved != null && moved.position().distanceTo(ground(PassIntro.GROUND_MLRS)) > 1)
            PassFilm.swap(v -> v.kind == Vehicle.Type.MLRS, Vehicle.Type.MLRS.id, ground(PassIntro.GROUND_MLRS), PassIntro.YAW_MLRS);
        if (wreckA) {
            Vehicle w = PassFilm.parked(Vehicle.Type.MLRS_WRECK.id);
            if (w != null) PassFilm.swap(v -> v.kind == Vehicle.Type.MLRS_WRECK, Vehicle.Type.MLRS.id, ground(PassIntro.GROUND_MLRS), PassIntro.YAW_MLRS);
            wreckA = false;
            crushed = false;
        }
    }
}
