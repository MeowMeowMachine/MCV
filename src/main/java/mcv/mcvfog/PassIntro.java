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
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static mcv.mcvfog.PassFilm.at;

/**
 * Intro of map 2 "Pass" (90 s, round 1 of Bomb Defuse on alpine_pass): storyboard v3 (docs/plan_map2/storyboard/storyboard.md, frames 1..18).
 * The convoy drives in under a propped rock bridge; the players ride in cargo2, a recon carrier, with Glocks only. Scouts on a far perch say "Now":
 * the lead tank is hit, the rear RPG shoots the props and the rock bridge folds onto the last truck (cargo1), the players run to A back, the
 * Pulpit RPG burns the carrier, NPC 3 kills a T and is killed in a slow-motion sniper shot (bullet cam). P1 radios for air, the tank crew win
 * and die, P2 throws a red flare and is shot. The scouts guide a sniper, the jet comes in low (camera on its right wing), three cluster missiles
 * bring the viaduct down, hit the tank area and close the east exit; sonic boom. The scouts give up and go in, the CTs get ready; per viewer
 * the other team, then the own team; one rising view; MISSION STATUS: ACTIVE; the flight home into the own body (IntroClient).
 * Every death is on camera and the body stays (PassBodies); every hit makes black smoke (PassSmoke). Ticks = round(seconds * 20) of the sheet.
 * Places: local map coordinates (ANCHORS.md). The map is placed in the state after the film: the film puts the blocks of before in its black
 * wait (ambush.bin) and the after-state back at its ticks.
 */
final class PassIntro implements PassFilm.Script {
    // ---------------------------------------------------------------- timeline (ticks = round(s * 20) of the storyboard)
    /** Frames 1..18 of the storyboard (tools/mcbuild/pass_film_check.py compares them with the sheet). */
    static final int F01 = 0, F02 = 156, F03 = 268, F04 = 360, F05 = 414, F06 = 543, F07 = 663, F08 = 783, F09 = 851, F10 = 971, F11 = 1109,
            F12 = 1212, F13 = 1280, F14 = 1372, F15 = 1412, F16 = 1537, F17 = 1640, F18 = 1710, END = 1800;
    /** Cuts inside a frame (no cut on a death: each death happens inside one shot). */
    /** Round 5: INCOMING (the far rocket comes in to the props), MOUNT (missile 3 takes the mountain top with the rear RPG on it); LEADER later
     * (the scouts look round and down first, then run). */
    static final int ENTRANCE = 512, INCOMING = 486, CARRIER = 575, SCOPE = 640, MUZZLE = 679, BULLET = 700, FALLEN = 749, BACK1 = 765, THROWER = 1018,
            LANDED = 1058, BINO = 1118, LOOKUP = 1131, SIGNAL = 1137, PEEK = 1142, BACK2 = 1150, AIM = 1160, WING = 1224, MOUNT = 1346, LEADER = 1442,
            REGROUP = 1480, GROUP = 1575, OWN = 1675;
    static final int[] FRAMES = {F01, F02, F03, F04, F05, F06, F07, F08, F09, F10, F11, F12, F13, F14, F15, F16, F17, F18};
    static final int[] CUTS = {F01, F02, F03, F04, F05, INCOMING, ENTRANCE, F06, CARRIER, SCOPE, F07, MUZZLE, BULLET, FALLEN, BACK1, F08, F09, F10, THROWER, LANDED,
            F11, BINO, LOOKUP, SIGNAL, PEEK, BACK2, AIM, F12, WING, F13, MOUNT, F14, F15, LEADER, REGROUP, F16, GROUP, F17, OWN, F18};
    /** Events. HIT: the tank (music1's last beat). PROPS: the rear RPG hits the props (25.43), DROP: the bridge falls, PILE: it has landed (27.14). */
    static final int NOW = 330, STOP = 420, RPG = 390, HIT = 413, PROPS_RPG = 462, PROPS = 509, CLIMB = 506, DROP = 522, CRUSH = 536, PILE = 545,
            DOORS = 546, DOORS_OPEN = 531, TAIL_JUMP = 598, CARRIER_RPG = 596, CARRIER_HIT = 612, NPC3_KILL = 630, MUTE = 663, FIRE = 679, RADIO = 800, KILL1 = 851,
            P2_GO = 620, PUSH = 880, KILL2 = 903, SNIPE_TC1 = 937, SHOT_TC2 = 954, FLARE_UP = 1010, THROW = 1030, JET_SOUND = 1060, FLARE_LAND = 1052, RED = 1109,
            SCOUT_RADIO = 1126, SNIPE_CREW1 = 1143, JET_IN = 1158, RELEASE1 = 1224, RELEASE2 = 1242, RELEASE3 = 1258, GUN = 1262, OVERHEAD = 1270,
            GUN_KILL = 1292, IMPACT = 1321, IMPACT2 = 1338, IMPACT3 = 1355, BOOM = 1372, LOOK_DOWN = 1430, RUN = 1440, RACK = 1537, CT_HOME = 1640,
            STATUS = 1755, PING = 1764, FLY = 1764;
    /** The east slide (missile 3) falls as blocks for so many ticks (PassCollapse); the rear RPG's long rocket flies PROPS - PROPS_RPG ticks. */
    static final int COLLAPSE = 60; // the slide ends with the held MOUNT shot (F15)
    /** Turns: at most so many degrees a tick (Actor.face eases the rest), about 0.6 s for a quarter turn. */
    static final float TURN = 16;
    /** Slow motion of the sniper beat (frame 7): the server clock runs on, the clients tick at SLOW of their rate (PassIntroClient), actors at SLOW tempo. */
    static final int SLOW_FROM = FIRE, SLOW_TO = FALLEN;
    /** R5: where the round is at BULLET: even speed before, eased after, the same speed at the joint (d1/(BULLET-FIRE) = 2(1-d1)/(FALLEN-BULLET)). */
    static final double BULLET_SPLIT = 2.0 * (BULLET - FIRE) / (FALLEN - BULLET + 2.0 * (BULLET - FIRE));
    static final float SLOW = 0.2F;
    /** Music 2 is silent from MUTE to the bullet hit (PassIntroClient; the track runs on, so the beat stays). */
    static final int MUTE_TO = FALLEN;
    /** Track 2 starts at 21.0 s; track 1 plays its whole file from 0. */
    static final int MUSIC2 = 420;
    static final int HOMEWARD = 60;                                 // flight home in slow motion, as in the Duomo intro
    static final int MAIN = 5;                                      // doubles per side; more players watch without a double

    // ---------------------------------------------------------------- places (local; the check script reads CAM_, LOOK_, GROUND_ names)
    /** Frame 1: low beside the track east of the rock bridge; the convoy comes out of the arch towards the camera and passes it. */
    /** F01: above the track ahead of the convoy, the trucks come up the pass towards the camera and pass under it (round 5: no wall). */
    static final double[] CAM_F01A = {240, 64, 176}, CAM_F01B = {239.7, 63.8, 175.8}, LOOK_F01 = {222, 52, 173}; // R2: the whole column, the tank in frame to the end
    static final double[] CAM_F03A = {325.5, 95.12, 186.4}, CAM_F03B = {325.45, 95.12, 186.3}, LOOK_F03 = {282, 54, 159}; // the MLRS in the middle, the bridge pillar only at the rim of the spyglass
    /** Over the shoulders of the RPG east of Long (frame 4) and of the rear RPG on its ledge (frame 5). */
    static final double[] CAM_F04A = {379, 51.6, 187}, CAM_F04B = {378.7, 51.6, 186.8}, LOOK_F04 = {359.5, 52.6, 169.5};
    /** F05: behind the rear RPG on the mountain top, over his shoulder down the whole pass to the props (C11). */
    static final double[] CAM_F05A = {439.6, 101.8, 212.8}, CAM_F05Z = {439.4, 101.75, 212.75}, LOOK_F05 = {397.6, 96, 202.1};
    /** INCOMING: over the rock bridge from the east: the long rocket comes down onto its south root. */
    static final double[] CAM_INCA = {230, 92, 160}, CAM_INCB = {229.6, 91.9, 160.1}, LOOK_INC = {210.5, 87, 156.5};
    /** MOUNT: across the corridor, onto the mountain top: missile 3 takes the face under the rear RPG, the slide breaks off. */
    static final double[] CAM_MOUNTA = {399, 93, 198}, CAM_MOUNTB = {399.4, 93, 198.3}, CAM_MOUNTC = {399.6, 93, 198.5}, LOOK_MOUNT = {430, 95.5, 206};
    static final double[] CAM_F05B = {228, 59, 178}, CAM_F05C = {227.6, 59, 177.8}, LOOK_F05B = {205, 59, 174.5}; // R16: down the passage onto cargo1 under the rock bridge: the mass comes down on it
    static final double[] CAM_F06B = {268, 62, 178}, CAM_F06C = {268.4, 61.9, 177.6}, LOOK_F06B = {272, 54.5, 167}; // above the trees: carrier, tail, pulpit, crew
    /** The sniper beat: through MSN2's scope at NPC 3 (frame 7a), the sniper crouched from the side (7b), beside the barrel in slow motion (7c),
     * MLRS crew 2 fires back (7e). */
    static final double[] CAM_SCOPE = {314.9, 81.2, 158.6}, CAM_SCOPE2 = {314.88, 81.18, 158.62}, LOOK_SCOPE = {272.5, 53.3, 175.5};
    static final double[] CAM_F07A = {317.2, 82, 160.2}, CAM_F07B = {317.0, 82, 160.0}, LOOK_F07 = {315.5, 81.0, 158.5};
    static final double[] CAM_F07M = {314.6, 81.0, 159.8}, CAM_F07N = {314.55, 81.0, 159.85}, LOOK_F07M = {307.0, 81.2, 161.8};
    static final double[] CAM_BACK1A = {261.5, 54.5, 163.5}, CAM_BACK1B = {261.8, 54.5, 163.3}, LOOK_BACK1 = {273.5, 56.9, 161.1};
    static final double[] CAM_F07C = {269.5, 55.2, 179.5}, CAM_F07D = {269.6, 55.1, 179.4}, LOOK_F07C = {272.5, 52.6, 175.5};
    /** Frame 8: P1 kneels at the rocks and talks into the handset, close from the front. */
    static final double[] CAM_F08A = {250.8, 53.1, 182.8}, CAM_F08B = {250.6, 53.1, 182.9}, LOOK_F08 = {249, 53.2, 184};
    static final double[] CAM_F09A = {344.5, 56, 171}, CAM_F09B = {345.7, 56, 171.2}, LOOK_F09 = {358, 52.8, 171};
    static final double[] CAM_F10A = {349.5, 54.5, 168.5}, CAM_F10B = {349.4, 54.5, 168.8}, LOOK_F10 = {354.5, 53.4, 173.5};
    /** P2 throws the red flare (frame 10, R8): over his left shoulder, he is mid size; the swing, the red flare leaving the hand, its arc and the
     * landing among the assault Ts all in one held shot (THROWER to LANDED, past FLARE_LAND). */
    static final double[] CAM_THROWA = {351, 56.5, 171}, CAM_THROWB = {351.2, 56.4, 171.1}, LOOK_THROW = {360, 53.4, 172.8};
    /** The scout takedown (frame 11): a sweep over the battlefield onto MLRS crew 1, the binoculars, MSN1 looks up at the perch, the leader's
     * signal (CAM_F15B), MSN1 peeks and fires, MLRS crew 2 fires back at him. */
    static final double[] CAM_F11A = {295.1, 64.3, 170.7}, CAM_F11B = {282.7, 58.7, 168.9}, LOOK_F11A = {266.5, 53.3, 164.5};
    static final double[] LOOK_F11B = {266.5, 53, 164.5};
    static final double[] CAM_LOOKUPA = {265.6, 58.6, 147.2}, CAM_LOOKUPB = {265.4, 58.5, 147.0}, LOOK_LOOKUP = {300, 85, 175}; // low behind him, up past him to the bridge and the spotters
    static final double[] CAM_PEEKA = {266.3, 59.9, 147.45}, CAM_PEEKB = {266.5, 59.8, 147.75}, LOOK_PEEK = {266.5, 53.3, 164.5};
    static final double[] CAM_BACK2A = {268, 54.5, 167.5}, CAM_BACK2B = {268, 54.4, 167.2}, LOOK_BACK2 = {267.5, 56.1, 155};
    static final double[] CAM_AIMA = {318, 83.3, 158.6}, CAM_AIMB = {317.8, 83.2, 158.7}, LOOK_AIM = {285, 55, 170};
    static final double[] CAM_F12A = {281.5, 62, 178.5}, CAM_F12B = {281.6, 62.1, 178.6}, LOOK_F12 = {240, 62, 172};
    static final double[] CAM_F13A = {345, 168, 290}, CAM_F13B = {348, 172, 286}, LOOK_F13 = {350, 78, 192};
    static final double[] CAM_F15A = {327, 95.5, 193}, CAM_F15Z = {326.6, 95.5, 192.7}, LOOK_F15A = {326.5, 94.6, 185.5};
    static final double[] CAM_F15B = {329.5, 94.4, 183.5}, CAM_F15C = {329.3, 94.4, 183.7}, LOOK_F15B = {325.5, 94.4, 186.5};
    /** LEADER: down the slope, the scouts come down towards the camera. */
    static final double[] CAM_LEADA = {340, 90, 193}, CAM_LEADB = {340.3, 90, 193.3}, LOOK_LEAD = {330, 90.2, 187.9};
    static final double[] CAM_F15D = {259.5, 56, 181.5}, CAM_F15E = {259.2, 56, 181.8}, LOOK_F15D = {251, 53.4, 185.3}; // from the east, between the trunks
    /** Frame 16 at the CT spawn: P1 racks the Glock (side close-up, third person), then the group. */
    static final double[] CAM_F16A = {246, 53.5, 185}, CAM_F16B = {246.2, 53.45, 184.85}, LOOK_F16 = {249, 52.8, 184};
    static final double[] CAM_F16C = {245, 55, 185}, CAM_F16D = {245.3, 54.9, 184.6}, LOOK_F16C = {250.5, 53.3, 185};
    static final double[] CAM_F17A = {258, 57, 183}, CAM_F17B = {257.7, 57, 183.2}, LOOK_F17A = {250.5, 53.4, 184.8}; // K2: the CTs still at the rocks
    static final double[] CAM_F17C = {384, 50, 196}, CAM_F17D = {384.4, 50.1, 195.6}, LOOK_F17C = {376.5, 47.3, 200.3};
    static final double[] CAM_F18A = {296, 72, 258}, CAM_F18B = {298, 128, 286}, LOOK_F18 = {290, 60, 190};
    /** Play state of the vehicles (the schematic holds the barrier bodies of the GROUND_ ones). Yaw: front = (-sin, cos). CARGO1 and CARGO3 stand
     * intact (they were parked on the pass before), CARGO2 is the burnt carrier on A; WRECK_CARGO1 is the last truck under the fallen rock bridge. */
    static final double[] GROUND_MLRS = {285.5, 52, 165.5}, GROUND_TANK = {359.5, 51, 169.5}, GROUND_CARGO1 = {241.5, 52, 165.5}, GROUND_CARGO2 = {273.5, 52, 165.5},
            GROUND_CARGO3 = {221.5, 52, 185.5};
    static final double[] WRECK_CARGO1 = {204.5, 52, 174.5};
    static final float YAW_MLRS = -90, YAW_ROAD = -90, YAW_CARGO2 = 180, YAW_CARGO3 = 180;
    /** Lasting plumes of the wrecks (PassSmoke.wreck): film and playState use the same places, a second call there is skipped. Cargo1's comes out of the pile. */
    static final double[] SMOKE_TANK = {359.5, 54, 169.5}, SMOKE_CARRIER = {273.5, 54.5, 165.5}; // no plume over cargo1: it lies under the pile (M4)
    static final double[] GROUND_CT_SPAWN = {236, 52, 214}, GROUND_T_SPAWN = {388, 46, 204}, SITE_A = {285, 52, 165}, SITE_B = {285, 30, 245};
    /** Where the CTs get ready at their spawn (frame 16; P1 first, facing east). */
    static final double[][] GROUND_CT_READY = {{236.5, 52, 210.5}, {237.5, 52, 212.5}, {235.5, 52, 212.5}, {238.5, 52, 210.5}, {234.5, 52, 210.5}};
    /** The jet: in over the pile, over A at OVERHEAD, out east, climbing; 8+ blocks from the map all the way (film_cam_check.py). */
    static final double[][] JET_PATH = {{40, 150, 164}, {285, 108, 176}, {445, 118, 186}, {605, 155, 192}};
    /** Cover of the players at A back (by rider: P1, P2, P3, more players). */
    static final double[][] GROUND_COVER = {{249, 52, 184}, {250.5, 52, 182.5}, {252, 52, 186}, {247.5, 52, 185.5}, {253.5, 52, 183.5}};
    /** Ways off the carrier to the cover, and P2's run along the convoy to the tank. */
    static final double[][] GROUND_OUT = {{266, 52, 174}, {259, 52, 180}};
    static final double[][] GROUND_P2_RUN = {{262, 52, 178}, {278, 52, 173}, {300, 55, 171}, {322, 54, 168}, {342, 53, 170}, {348, 52, 171}};
    /** T ambushers (feet): the two mountain snipers, the Pulpit RPG, the RPG east of Long, and the rear RPG on the very top of the T-spawn
     * mountain (C11: one long rocket onto the props, 225 blocks; missile 3 kills him there, his body stays on the top = GROUND_BODY[REAR]). */
    static final double[] GROUND_MSN1 = {267, 58, 148}, GROUND_MSN2 = {315.5, 80.0, 158.5}, GROUND_PULPIT = {270, 58, 150}, GROUND_REAR = {436.5, 98, 211.5},
            GROUND_CREW2 = {267.5, 52, 161.5};
    /** Missile 3 (MAP API b9): the crown of the north face of the T-spawn mountain, 6.4 blocks from the rear RPG's perch (REAR_PERCH); the slide
     * (east_slide) breaks off here and slides north-west into the track. The perch stays in the post state: his body lies on rock. */
    static final double[] SLIDE_HIT = {431.5, 93, 207.5};
    /** The rear RPG's long rocket: no line from the summit reaches the props under the rock bridge (MAP API), so he lobs it onto the bridge's
     * south root (top of the rock, open to the sky); the root breaks and the bridge comes down on the last truck. REAR_ARC: blocks of climb. */
    static final double[] ROOT_HIT = {210.5, 86.2, 156.5};
    /** R3 (round 6): the rear rocket hits the rock bridge itself, on its top right over the props, so the cause of the fall is plain. */
    static final double[] BRIDGE_HIT = {208.5, 73.2, 181.5};
    static final double REAR_ARC = 14; // R3: clears the pass and comes down onto the bridge top from above
    /** The pushing assault Ts start here (east of the tank). */
    static final double[][] GROUND_PUSH_FROM = {{370, 50, 176}, {372, 50, 178}, {368, 50, 179}};
    /** The scouts on the perch outside the map (leader first) and their way down to the T spawn. */
    static final double[][] GROUND_SCOUT = {{325.5, 93, 186.5}, {325, 93, 188}, {328, 93, 185}, {325, 93, 185}, {328, 93, 188}};
    static final double[][] SCOUT_WAY = {{336, 0, 190}, {352, 0, 196}, {372, 0, 200}};
    /** R9 (round 6): one way per scout on the real surface (A* over the rock, steps of at most 1 up and 3 down, kept 2 blocks from the ways
     * found before), a point on every block (feet height), from GROUND_SCOUT[i] to the T spawn. Walked with grounded(false): the snap to the ground
     * (2 up, 1 down) would lift them onto an overhang. Made by an A* over the post-state blocks; film_preview checks them (check_scouts). */
    static final double[][][] SCOUT_PATHS = {
            {{325.5, 93, 186.5}, {326.5, 93, 186.5}, {327.5, 93, 186.5}, {328.5, 93, 186.5}, {329.5, 93, 185.5}, {330, 93, 185.5}, {330.5, 90, 185.5}, {330.5, 90, 186}, {330.5, 89, 186.5}, {331, 89, 186.5}, {331.5, 88, 186.5}, {331.5, 88, 186}, {331.5, 87, 185.5}, {332, 87, 185.5}, {332.5, 85, 185.5}, {332.5, 85, 186}, {332.5, 84, 186.5}, {333, 84, 186.5}, {333.5, 82, 186.5}, {334.5, 82, 186.5}, {335, 82, 186.5}, {335.5, 81, 186.5}, {336, 81, 186.5}, {336.5, 80, 186.5}, {337, 80, 187}, {337.5, 79, 187.5}, {338.5, 79, 187.5}, {339, 79, 188}, {339.5, 78, 188.5}, {340, 78, 188.5}, {340.5, 77, 188.5}, {341, 77, 188.5}, {341.5, 76, 188.5}, {342, 76, 188.5}, {342.5, 75, 188.5}, {343.5, 75, 188.5}, {344.5, 75, 188.5}, {345.5, 75, 188.5}, {346, 75, 188}, {346.5, 74, 187.5}, {347.5, 74, 187.5}, {348, 74, 187}, {348.5, 73, 186.5}, {349, 73, 186.5}, {349.5, 72, 186.5}, {350.5, 72, 186.5}, {351.5, 72, 186.5}, {352.5, 72, 186.5}, {353, 72, 186.5}, {353.5, 71, 186.5}, {354.5, 71, 186.5}, {355, 71, 186.5}, {355.5, 70, 186.5}, {356.5, 70, 186.5}, {357, 70, 186.5}, {357.5, 69, 186.5}, {357.5, 69, 186}, {357.5, 68, 185.5}, {358, 68, 185.5}, {358.5, 67, 185.5}, {359, 67, 185.5}, {359.5, 66, 185.5}, {360, 66, 185.5}, {360.5, 65, 185.5}, {361, 65, 185.5}, {361.5, 64, 185.5}, {362, 64, 185.5}, {362.5, 63, 185.5}, {363, 63, 185.5}, {363.5, 62, 185.5}, {364, 62, 185.5}, {364.5, 61, 185.5}, {365, 61, 185.5}, {365.5, 60, 185.5}, {366, 60, 185.5}, {366.5, 59, 185.5}, {367, 59, 185.5}, {367.5, 58, 185.5}, {368, 58, 185}, {368.5, 57, 184.5}, {369, 57, 184.5}, {369.5, 56, 184.5}, {370, 56, 184.5}, {370.5, 55, 184.5}, {371, 55, 185}, {371.5, 54, 185.5}, {372, 54, 185.5}, {372.5, 52, 185.5}, {373, 52, 185.5}, {373.5, 49, 185.5}, {374, 49, 186}, {374.5, 48, 186.5}, {374.5, 48, 187.5}, {374.5, 48, 188.5}, {375.5, 48, 189.5}, {376, 48, 190}, {376.5, 47, 190.5}, {377.5, 47, 191.5}, {378.5, 47, 192.5}, {379, 47, 193}, {379.5, 46, 193.5}, {380.5, 46, 194.5}, {381.5, 46, 195.5}, {382.5, 46, 196.5}},
            {{325.5, 93, 188.5}, {326, 93, 189}, {326.5, 92, 189.5}, {326.5, 92, 190}, {326.5, 91, 190.5}, {327, 91, 190.5}, {327.5, 90, 190.5}, {328, 90, 190.5}, {328.5, 88, 190.5}, {329, 88, 190.5}, {329.5, 87, 190.5}, {330.5, 87, 190.5}, {330.5, 88, 190}, {330.5, 88, 189.5}, {330.5, 88, 188.5}, {330.5, 89, 188}, {330.5, 89, 187.5}, {331, 89, 187}, {331.5, 88, 186.5}, {331.5, 88, 186}, {331.5, 87, 185.5}, {332, 87, 185.5}, {332.5, 85, 185.5}, {332.5, 85, 186}, {332.5, 84, 186.5}, {332.5, 84, 187.5}, {332.5, 84, 188}, {332.5, 81, 188.5}, {332.5, 81, 189}, {332.5, 80, 189.5}, {332.5, 80, 190}, {332.5, 79, 190.5}, {333, 79, 191}, {333.5, 78, 191.5}, {334, 78, 191.5}, {334.5, 77, 191.5}, {335, 77, 192}, {335.5, 76, 192.5}, {336, 76, 193}, {336.5, 75, 193.5}, {337, 75, 194}, {337.5, 74, 194.5}, {338, 74, 194.5}, {338.5, 73, 194.5}, {339, 73, 194.5}, {339.5, 72, 194.5}, {340.5, 72, 194.5}, {341.5, 72, 194.5}, {342, 72, 194.5}, {342.5, 71, 194.5}, {343, 71, 194.5}, {343.5, 70, 194.5}, {343.5, 70, 195}, {343.5, 69, 195.5}, {344, 69, 195.5}, {344.5, 68, 195.5}, {345.5, 68, 195.5}, {346.5, 68, 195.5}, {347, 68, 195.5}, {347.5, 67, 195.5}, {348, 67, 195.5}, {348.5, 66, 195.5}, {349.5, 66, 195.5}, {350.5, 66, 195.5}, {351.5, 66, 195.5}, {352.5, 66, 195.5}, {353, 66, 195.5}, {353.5, 65, 195.5}, {354.5, 65, 195.5}, {355.5, 65, 195.5}, {356, 65, 195.5}, {356.5, 64, 195.5}, {357, 64, 195.5}, {357.5, 63, 195.5}, {358, 63, 195.5}, {358.5, 62, 195.5}, {359, 62, 195.5}, {359.5, 61, 195.5}, {360, 61, 195.5}, {360.5, 60, 195.5}, {360.5, 60, 196}, {360.5, 59, 196.5}, {361, 59, 196.5}, {361.5, 58, 196.5}, {361.5, 58, 197}, {361.5, 57, 197.5}, {362, 57, 197}, {362.5, 56, 196.5}, {362.5, 56, 195.5}, {362.5, 56, 194.5}, {362.5, 56, 193.5}, {363, 56, 193.5}, {363.5, 54, 193.5}, {364, 54, 193.5}, {364.5, 53, 193.5}, {365, 53, 193}, {365.5, 52, 192.5}, {366, 52, 193}, {366.5, 51, 193.5}, {367, 51, 194}, {367.5, 50, 194.5}, {367.5, 50, 195.5}, {367.5, 50, 196.5}, {368, 50, 196.5}, {368.5, 49, 196.5}, {369, 49, 196.5}, {369.5, 46, 196.5}, {370.5, 46, 196.5}, {371.5, 46, 196.5}, {372.5, 46, 196.5}, {373.5, 46, 196.5}, {374.5, 46, 196.5}, {375.5, 46, 196.5}, {376.5, 46, 196.5}, {377.5, 46, 196.5}, {378.5, 46, 196.5}, {379.5, 46, 196.5}, {380.5, 46, 197.5}, {381.5, 46, 198.5}},
            {{328.5, 93, 185.5}, {329, 93, 185}, {329.5, 92, 184.5}, {330, 92, 184.5}, {330.5, 89, 184.5}, {331, 89, 184.5}, {331.5, 87, 184.5}, {331.5, 87, 185.5}, {332, 87, 185.5}, {332.5, 85, 185.5}, {332.5, 85, 185}, {332.5, 82, 184.5}, {333, 82, 184}, {333.5, 81, 183.5}, {334.5, 81, 183.5}, {335, 81, 184}, {335.5, 80, 184.5}, {336, 80, 184.5}, {336.5, 79, 184.5}, {337, 79, 184.5}, {337.5, 78, 184.5}, {338, 78, 184.5}, {338.5, 76, 184.5}, {339, 76, 184.5}, {339.5, 74, 184.5}, {340, 74, 184.5}, {340.5, 72, 184.5}, {341, 72, 184.5}, {341.5, 71, 184.5}, {342, 71, 184.5}, {342.5, 70, 184.5}, {343, 70, 184.5}, {343.5, 69, 184.5}, {344.5, 69, 184.5}, {345.5, 69, 184.5}, {346, 69, 184.5}, {346.5, 68, 184.5}, {347.5, 68, 184.5}, {348.5, 68, 184.5}, {349.5, 68, 184.5}, {350.5, 68, 184.5}, {351.5, 68, 184.5}, {352.5, 68, 184.5}, {353.5, 68, 184.5}, {354.5, 68, 184.5}, {355, 68, 184.5}, {355.5, 67, 184.5}, {355.5, 67, 184}, {355.5, 65, 183.5}, {356.5, 65, 183.5}, {357.5, 65, 183.5}, {358.5, 65, 183.5}, {359, 65, 183.5}, {359.5, 64, 183.5}, {360, 64, 183.5}, {360.5, 63, 183.5}, {361, 63, 183.5}, {361.5, 61, 183.5}, {362, 61, 183.5}, {362.5, 60, 183.5}, {363, 60, 183.5}, {363.5, 59, 183.5}, {364, 59, 183.5}, {364.5, 58, 183.5}, {365, 58, 183.5}, {365.5, 57, 183.5}, {366, 57, 183}, {366.5, 56, 182.5}, {367, 56, 182.5}, {367.5, 55, 182.5}, {368.5, 55, 182.5}, {369, 55, 182.5}, {369.5, 54, 182.5}, {370.5, 54, 182.5}, {371.5, 54, 183.5}, {372, 54, 184}, {372.5, 52, 184.5}, {373, 52, 184.5}, {373.5, 49, 184.5}, {374, 50, 184}, {374.5, 50, 183.5}, {375, 50, 184}, {375.5, 49, 184.5}, {376.5, 49, 185.5}, {377, 49, 186}, {377.5, 48, 186.5}, {377.5, 48, 187.5}, {377.5, 48, 188.5}, {377, 48, 189}, {376.5, 47, 189.5}, {375.5, 47, 190.5}, {374.5, 47, 191.5}, {375.5, 47, 192.5}, {376, 47, 193}, {376.5, 46, 193.5}, {377.5, 46, 194.5}, {378.5, 46, 195.5}, {379.5, 46, 196.5}},
            {{325.5, 93, 185.5}, {326.5, 93, 184.5}, {327.5, 93, 184.5}, {328.5, 93, 185.5}, {329.5, 93, 185.5}, {330, 93, 185.5}, {330.5, 90, 185.5}, {331, 90, 185.5}, {331.5, 87, 185.5}, {332, 87, 185.5}, {332.5, 85, 185.5}, {333, 85, 185.5}, {333.5, 82, 185.5}, {334.5, 82, 186.5}, {334.5, 82, 187.5}, {334.5, 82, 188}, {334.5, 81, 188.5}, {335, 81, 189}, {335.5, 80, 189.5}, {336, 80, 190}, {336.5, 79, 190.5}, {337, 79, 190.5}, {337.5, 78, 190.5}, {338, 78, 191}, {338.5, 77, 191.5}, {338.5, 77, 192}, {338.5, 75, 192.5}, {337.5, 75, 193.5}, {337, 75, 194}, {336.5, 74, 194.5}, {336, 74, 195}, {335.5, 73, 195.5}, {335.5, 73, 196}, {335.5, 71, 196.5}, {336, 71, 196.5}, {336.5, 70, 196.5}, {337.5, 70, 196.5}, {338, 70, 196.5}, {338.5, 69, 196.5}, {339, 69, 196.5}, {339.5, 68, 196.5}, {340, 68, 196.5}, {340.5, 67, 196.5}, {341.5, 67, 196.5}, {341.5, 67, 197}, {341.5, 65, 197.5}, {342.5, 65, 197.5}, {343, 65, 197.5}, {343.5, 64, 197.5}, {344.5, 64, 197.5}, {345, 64, 197.5}, {345.5, 63, 197.5}, {346.5, 63, 197.5}, {347, 63, 197.5}, {347.5, 62, 197.5}, {348, 62, 197.5}, {348.5, 61, 197.5}, {348.5, 61, 198}, {348.5, 59, 198.5}, {349, 59, 198.5}, {349.5, 58, 198.5}, {350.5, 58, 198.5}, {351.5, 58, 198.5}, {352.5, 58, 198.5}, {353.5, 58, 198.5}, {354.5, 58, 198.5}, {355.5, 58, 198.5}, {356, 58, 198.5}, {356.5, 57, 198.5}, {357.5, 57, 198.5}, {358, 57, 198.5}, {358.5, 55, 198.5}, {359.5, 55, 198.5}, {360, 55, 199}, {360.5, 54, 199.5}, {361.5, 54, 199.5}, {362.5, 54, 199.5}, {363.5, 54, 199.5}, {364, 54, 199.5}, {364.5, 52, 199.5}, {365.5, 52, 199.5}, {366.5, 52, 199.5}, {367, 52, 199.5}, {367.5, 51, 199.5}, {367.5, 51, 199}, {367.5, 50, 198.5}, {367.5, 50, 197.5}, {367.5, 50, 196.5}, {368, 50, 196.5}, {368.5, 49, 196.5}, {368.5, 49, 197}, {368.5, 46, 197.5}, {369.5, 46, 198.5}, {370.5, 46, 198.5}, {371.5, 46, 198.5}, {372.5, 46, 198.5}, {373.5, 46, 198.5}, {374.5, 46, 198.5}, {375.5, 46, 198.5}, {376.5, 46, 198.5}, {377.5, 46, 198.5}, {378.5, 46, 198.5}},
            {{328.5, 93, 188.5}, {329, 93, 188.5}, {329.5, 91, 188.5}, {330, 91, 188.5}, {330.5, 88, 188.5}, {330.5, 89, 188}, {330.5, 89, 187.5}, {330.5, 89, 186.5}, {331, 89, 186}, {331.5, 87, 185.5}, {332, 87, 185.5}, {332.5, 85, 185.5}, {333, 85, 185.5}, {333.5, 82, 185.5}, {334.5, 82, 185.5}, {335, 82, 186}, {335.5, 81, 186.5}, {336, 81, 187}, {336.5, 80, 187.5}, {337, 80, 188}, {337.5, 79, 188.5}, {338.5, 79, 189.5}, {339, 79, 190}, {339.5, 78, 190.5}, {340, 78, 191}, {340.5, 77, 191.5}, {341, 77, 191.5}, {341.5, 76, 191.5}, {342, 76, 191.5}, {342.5, 75, 191.5}, {343.5, 75, 191.5}, {344.5, 75, 191.5}, {345, 75, 192}, {345.5, 74, 192.5}, {346, 74, 192.5}, {346.5, 73, 192.5}, {346.5, 73, 193}, {346.5, 72, 193.5}, {347, 72, 193.5}, {347.5, 71, 193.5}, {348.5, 71, 193.5}, {349.5, 71, 193.5}, {350, 71, 193.5}, {350.5, 70, 193.5}, {351.5, 70, 193.5}, {352.5, 70, 193.5}, {353.5, 70, 193.5}, {354.5, 70, 193.5}, {355, 70, 193.5}, {355.5, 69, 193.5}, {356, 69, 193.5}, {356.5, 68, 193.5}, {357, 68, 193.5}, {357.5, 67, 193.5}, {357.5, 68, 193}, {357.5, 68, 192.5}, {357.5, 68, 191.5}, {358, 68, 191.5}, {358.5, 66, 191.5}, {359, 66, 191.5}, {359.5, 64, 191.5}, {359.5, 64, 190.5}, {360, 64, 190.5}, {360.5, 62, 190.5}, {361, 62, 190.5}, {361.5, 60, 190.5}, {362, 60, 190.5}, {362.5, 59, 190.5}, {363, 59, 190.5}, {363.5, 57, 190.5}, {364, 57, 190.5}, {364.5, 55, 190.5}, {365, 55, 190.5}, {365.5, 54, 190.5}, {366, 54, 190.5}, {366.5, 53, 190.5}, {367, 53, 191}, {367.5, 52, 191.5}, {367.5, 52, 192.5}, {367.5, 52, 193}, {367.5, 50, 193.5}, {367.5, 50, 194.5}, {366.5, 50, 195.5}, {367.5, 50, 196.5}, {368, 50, 196.5}, {368.5, 49, 196.5}, {368.5, 49, 196}, {368.5, 46, 195.5}, {369.5, 46, 194.5}, {370.5, 46, 194.5}, {371.5, 46, 194.5}, {372.5, 46, 194.5}, {373.5, 46, 194.5}, {374.5, 46, 194.5}, {375.5, 46, 195.5}, {376.5, 46, 196.5}}
    };
    /** The rock bridge's props (target of the rear RPG), the three missile targets, where the red flare lands. */
    static final double[] PROPS_AT = {206.5, 57, 180.5}, PILLAR_HIT = {285.5, 60, 210.6}, TANK_AREA = {360, 52, 174}, SLIDE = {425, 0, 185},
            FLARE_AT = {366, 51, 172};
    /**
     * Every body that stays (feet, local) with its yaw and the NPC skin index: the film kills each actor on this spot (it stands or ends its way
     * there) and playState lays the same, so skip, pause and a restart give the same bodies (PassBodies skips a second one within 0.75 blocks).
     * None on a plant area (checked by pass_film_check). Buried bodies (cargo1, inside the carrier) are not here: they go with the wrecks.
     */
    static final int NPC3 = 0, CREW1 = 1, TC1 = 2, TC2 = 3, P2 = 4, TAIL = 5, ALT = 6, A1 = 7, A2 = 8, A3 = 9, A4 = 10, RPG_FRONT = 11, PU1 = 12, PU2 = 13, PU3 = 14,
            REAR = 15;
    static final double[][] GROUND_BODY = {{272.5, 52, 175.5}, {266.5, 52, 164.5}, {352.5, 52, 172.5}, {352.5, 52, 168.5}, {354.5, 52, 173.5},
            {273.5, 52, 171.5}, {299.5, 52, 168.5}, {370.5, 50, 173.5}, {368.5, 63, 170.5}, {372.5, 50, 181.5}, {369.5, 50, 176.5}, {377.5, 51, 178.5},
            {350.5, 52, 175.5}, {348.5, 52, 174.5}, {346.5, 52, 173.5}, {436.5, 98, 211.5}};
    static final float[] YAW_BODY = {-90, -60, -90, -90, -100, 0, 90, 90, 90, 90, 90, 135, 90, 90, 90, 90};
    static final int[] BODY_SKIN = {11, 12, 14, 15, 0, 1, 21, 22, 23, 24, 25, 19, 26, 27, 28, 20};
    static final String[] BODY_GUN = {"tacz:m4a1", "tacz:m4a1", "tacz:m4a1", "tacz:m4a1", "tacz:glock_17", "tacz:glock_17", "tacz:ak47", "tacz:ak47",
            "tacz:ak47", "tacz:ak47", "tacz:ak47", "tacz:rpg7", "tacz:ak47", "tacz:ak47", "tacz:ak47", "tacz:rpg7"};
    /** Track (unpaved, local x z), west to Long; x rises along it. Round 5: north of the two boulders at x 148 and 160, and one bend left after the
     * rock bridge (no right swing before it): the convoy never turns one way and then the other. */
    private static final double[] TRACK_X = {86, 100, 116, 130, 140, 148, 162, 176, 188, 200, 212, 220, 228, 236, 244, 252, 267, 285, 300, 306, 316, 326, 338, 348, 362},
            TRACK_Z = {158, 161.5, 163.8, 166, 169.5, 174.6, 175.2, 173.8, 173.6, 174.4, 175.4, 175.6, 172.6, 168.4, 165.4, 164.2, 164.2, 165, 168, 171, 172, 167, 166, 173, 172};
    /** Seats of the cargo truck (1..6 right bench front to back, 7..12 left): players by the tailgate, NPCs deeper in. */
    private static final int[] SEATS_PLAYERS = {6, 12, 5, 11, 4}, SEATS_NPC = {10, 3, 9, 2, 8, 1, 7}, SEATS_CARGO1 = {6, 12, 5, 11};
    /** Wide Steve for every NPC: one skin field each (textures value, "" = Steve; skins TBD, the user sends a list). Fixed index per part (see cast). */
    static final String[] SKINS = new String[32];
    static { java.util.Arrays.setAll(SKINS, i -> i < 16 ? PassSkins.ct(i) : PassSkins.t(i - 16)); } // 0-15 CT crews, 16-31 Ts: each unique
    private static final int SKIN_CARRIER = 1, SKIN_CARGO1 = 7, SKIN_CREW2 = 13, SKIN_MSN1 = 16, SKIN_MSN2 = 17, SKIN_PULPIT = 18, SKIN_REAR = 20,
            SKIN_SCOUT = 29;
    static final String GLOCK = "tacz:glock_17", RIFLE = "tacz:m4a1", AK = "tacz:ak47", AWP = "tacz:ai_awp", LAUNCHER = "tacz:rpg7";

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

    /** One player as P1 (CT) or the scout leader (T); every other place is an NPC with its own face (no row of twins of the tester). */
    static int test(CommandSourceStack s, boolean t) {
        ServerPlayer p = s.getPlayer();
        if (p == null || Loot.matchRunning() || PassFilm.on() || !p.isAlive() || p.isSpectator() || !PassFilm.begin(p.server, FILM, p)) return PassFilm.refuse(s);
        PassFilm.Role me = PassFilm.role(p, t, 0);
        me.home = null; // set in cast: the spawn of the side
        s.sendSuccess(() -> Component.literal("Pass intro: test as " + (t ? "T" : "CT")), false);
        return 1;
    }

    // ---------------------------------------------------------------- script

    private Vehicle tank, mlrs, cargo1, cargo2, jet;
    /** riders: the CTs who leave the carrier (P1, P2, P3, more players; P2 may be an NPC); inside: the carrier NPCs who die in it. */
    private final List<Actor> riders = new ArrayList<>(), inside = new ArrayList<>(), cargo1Crew = new ArrayList<>(), scouts = new ArrayList<>(),
            all = new ArrayList<>(), ctFire = new ArrayList<>(), tFire = new ArrayList<>();
    private final List<PassFilm.Role> ctRoles = new ArrayList<>(), tRoles = new ArrayList<>();
    private final List<Shell> shells = new ArrayList<>();
    private final List<Piece> pieces = new ArrayList<>();
    /** Actors by body index (GROUND_BODY), the dead ones, and the ones a scripted beat holds (no random turns by the fight). */
    private final Actor[] victims = new Actor[GROUND_BODY.length];
    private final Set<Actor> dead = new HashSet<>(), busy = new HashSet<>();
    private Actor p1, p2, tail, npc3, crew1, crew2, tc1, tc2, msn1, msn2, pulpit, rpgFront, rear, alt;
    private PassFilm.Role p2Role;
    private Shell bullet;
    private Vec3 fireFrom, fireDir;
    private Vec3 jetWas = Vec3.ZERO, jetSpeed = Vec3.ZERO;
    private boolean prepared;
    private final RandomSource rng = RandomSource.create(7);

    @Override public String name() { return "pass_intro"; }
    @Override public int length() { return END; }
    @Override public boolean moveBodies() { return true; }
    @Override public boolean valid() { return PassFilm.testing() || Loot.score("mcv.game", "#round") == 1 && Loot.score("mcv.game", "#state") == 1; }

    @Override
    public List<Vec3[]> views() {
        List<Vec3[]> v = new ArrayList<>();
        double[][][] pairs = {{CAM_F01A, LOOK_F01}, {CAM_F03A, LOOK_F03}, {CAM_F04A, LOOK_F04}, {CAM_F05A, LOOK_F05}, {CAM_F05B, LOOK_F05B}, {CAM_F06B, LOOK_F06B},
                {CAM_SCOPE, LOOK_SCOPE}, {CAM_F07A, LOOK_F07}, {CAM_F07M, LOOK_F07M}, {CAM_F07C, LOOK_F07C}, {CAM_BACK1A, LOOK_BACK1}, {CAM_F08A, LOOK_F08},
                {CAM_F09A, LOOK_F09}, {CAM_F10A, LOOK_F10}, {CAM_THROWA, LOOK_THROW}, {CAM_F11A, LOOK_F11A}, {CAM_F03A, LOOK_F11B}, {CAM_LOOKUPA, GROUND_SCOUT[0]},
                {CAM_PEEKA, LOOK_PEEK}, {CAM_BACK2A, LOOK_BACK2}, {CAM_AIMA, LOOK_AIM}, {CAM_F12A, LOOK_F12}, {JET_PATH[0], JET_PATH[1]}, {JET_PATH[1], JET_PATH[2]},
                {JET_PATH[2], JET_PATH[3]}, {CAM_F13A, LOOK_F13}, {CAM_F15A, LOOK_F15A}, {CAM_F15B, LOOK_F15B}, {CAM_LEADA, LOOK_LEAD}, {CAM_F15D, LOOK_F15D},
                {CAM_F16A, LOOK_F16}, {CAM_F16C, LOOK_F16C}, {CAM_F17A, LOOK_F17A}, {CAM_F17C, LOOK_F17C}, {CAM_F18B, LOOK_F18},
                {CAM_INCA, LOOK_INC}, {CAM_MOUNTA, LOOK_MOUNT}, {GROUND_REAR, BRIDGE_HIT}};
        for (double[][] p : pairs) v.add(new Vec3[]{new Vec3(p[0][0], p[0][1], p[0][2]), new Vec3(p[1][0], p[1][1], p[1][2])});
        return v;
    }

    /** Black wait: bodies and smoke of an earlier state go, the blocks of before the film go in (remembered first, PassFilm puts them back). */
    @Override
    public boolean prepare() {
        if (prepared) return true;
        prepared = true;
        MinecraftServer server = PassFilm.level.getServer();
        PassBodies.clearAll(server);
        PassSmoke.clearAll(server);
        var a = PassFilm.ambush();
        for (List<long[]> cells : a.groups().values()) for (long[] c : cells) PassFilm.later(local(c[0]), a.palette().get((int) c[1]));
        return true;
    }

    private static BlockPos local(long packed) {
        BlockPos l = BlockPos.of(packed);
        return BlockPos.containing(at(l.getX(), l.getY(), l.getZ()));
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

    /** Feet on the floor under a local height (perch, shelf, under the rock bridge). */
    static Vec3 on(double[] p) { Vec3 w = at(p[0], 0, p[2]); return new Vec3(w.x, PassFilm.ground(p[0], p[1] + 2, p[2]), w.z); }

    /** Top of the ground from high up (slopes, piles). */
    private static Vec3 top(double x, double z) { Vec3 w = at(x, 0, z); return new Vec3(w.x, PassFilm.ground(x, 120, z), w.z); }

    private static Vec3 w(double[] p) { return at(p[0], p[1], p[2]); }

    /** Points every step blocks of x on the track, each on the floor under the one before (+3): never on top of the rock bridge (V1). */
    private static List<Vec3> road(double x0, double x1, int step) {
        List<Vec3> l = new ArrayList<>();
        int n = Math.max(1, (int) Math.round(Math.abs(x1 - x0) / step));
        double y = 60, base = at(0, 0, 0).y;
        for (int i = 0; i <= n; i++) {
            double x = Mth.lerp(i / (double) n, x0, x1), z = roadZ(x);
            Vec3 w = at(x, 0, z);
            double floor = PassFilm.ground(x, y + 3, z);
            y = floor - base;
            l.add(new Vec3(w.x, floor, w.z));
        }
        return l;
    }

    /** R2: from tick 0 to F02 the convoy rolls as one column, COLUMN_GAP blocks apart at COLUMN_SPEED blocks a tick (place 0 = the lead);
     * at F02 each drives on to its own stop (onward). */
    static final double COLUMN_X = 182, COLUMN_GAP = 14, COLUMN_SPEED = 0.35;
    static final int CARGO1_BRAKE = 60;

    private Vehicle column(Vehicle.Type kind, int place) {
        double x = COLUMN_X - place * COLUMN_GAP;
        List<Vec3> path = road(x, x + COLUMN_SPEED * F02, 4);
        Vehicle v = PassFilm.vehicle(kind.id, path.getFirst(), YAW_ROAD);
        if (v != null) v.drive(path, F02);
        return v;
    }

    /** From its column place at F02 on the track to x1, then through the end places; ease: brakes to a stop (else it is hit while driving). */
    private static void onward(Vehicle v, int place, double x1, int ticks, boolean ease, double[]... end) {
        if (v == null) return;
        double x0 = COLUMN_X - place * COLUMN_GAP + COLUMN_SPEED * F02;
        List<Vec3> path = road(x0, x1, ROAD_STEP);
        for (double[] p : end) path.add(on(p));
        v.drive(path, ticks, false, ease);
    }

    private static final int ROAD_STEP = 8;

    @Override
    public void cast() {
        MapWeather.film(PassFilm.level.getServer(), true); // light snow, soft wind, light fog, a little shake (MapWeather, the lead's)
        // from the west on the track, under the propped rock bridge: tank, MLRS, the carrier, cargo1 last, one column (R2); onward() at F02
        tank = column(Vehicle.Type.TANK, 0);
        mlrs = column(Vehicle.Type.MLRS, 1);
        cargo2 = column(Vehicle.Type.CARGO, 2);
        cargo1 = column(Vehicle.Type.CARGO, 3);
        for (PassFilm.Role r : PassFilm.CAST) (r.t ? tRoles : ctRoles).add(r);
        if (PassFilm.testing()) for (PassFilm.Role r : PassFilm.CAST) { // homes on the spawns of the sides, a step apart
            double[] s = r.t ? GROUND_T_SPAWN : GROUND_CT_SPAWN;
            r.home = on(new double[]{s[0] + (r.t ? -1 : 1) * (r.place % 3) * 1.5, s[1], s[2] + (r.place / 3 - 0.5) * 2});
            r.yaw = r.t ? 90 : -90;
        }
        ItemStack glock = PassFilm.gun(GLOCK);
        // the carrier: P1, P2, P3 (and more players) by the tailgate with Glocks; P2 is an NPC with fewer than 2 players, a missing P3 is one more NPC who dies
        PassFilm.Role[] byPlace = new PassFilm.Role[MAIN];
        for (PassFilm.Role r : ctRoles) if (r.place < MAIN) byPlace[r.place] = r;
        Vec3 bed = cargoAt(cargo2, GROUND_CARGO2);
        for (int place = 0; place < MAIN && riders.size() < SEATS_PLAYERS.length; place++) {
            PassFilm.Role r = byPlace[place];
            Actor a;
            if (r != null) a = r.actor = PassFilm.twin(r.skin, bed, YAW_ROAD);
            else if (place <= 1) a = npc(place == 0 ? 6 : 0, bed, YAW_ROAD); // no CT player: P1 is an NPC too (never P1 and P2 in one)
            else continue;
            a.hold(glock.copy());
            rider(a, cargo2, SEATS_PLAYERS[riders.size()]);
            riders.add(a);
            if (place == 0) p1 = a;
            if (place == 1) { p2 = a; p2Role = r; }
        }
        int carrierNpc = 5 + (byPlace[2] == null ? 1 : 0);
        for (int i = 0; i < carrierNpc; i++) {
            Actor a = rider(npc(SKIN_CARRIER + i, bed, YAW_ROAD).hold(glock.copy()), cargo2, SEATS_NPC[i]);
            if (i == 0) tail = a; // jumps out and dies at the tailgate
            else inside.add(a);
        }
        for (int i = 0; i < SEATS_CARGO1.length; i++)
            cargo1Crew.add(rider(npc(SKIN_CARGO1 + i, cargoAt(cargo1, WRECK_CARGO1), YAW_ROAD).hold(PassFilm.gun(RIFLE)), cargo1, SEATS_CARGO1[i]));
        // T: snipers on the mountain, three RPGs, the A long T, the assault Ts east of the tank's stop and the pushers behind them
        msn1 = ambusher(SKIN_MSN1, GROUND_MSN1, AWP, GROUND_CARGO2);
        msn2 = ambusher(SKIN_MSN2, GROUND_MSN2, AWP, GROUND_BODY[NPC3]);
        pulpit = ambusher(SKIN_PULPIT, GROUND_PULPIT, LAUNCHER, GROUND_CARGO2);
        rear = victim(REAR, GROUND_BODY[REAR], BRIDGE_HIT); // on the summit of the T-spawn mountain, 228 blocks out (C11)
        rpgFront = victim(RPG_FRONT, GROUND_BODY[RPG_FRONT], GROUND_TANK);
        alt = victim(ALT, GROUND_BODY[ALT], GROUND_CARGO2);
        for (int b : new int[]{A1, A2, A3, A4}) tFire.add(victim(b, GROUND_BODY[b], GROUND_TANK));
        for (int i = 0; i < 3; i++) {
            Actor a = npc(BODY_SKIN[PU1 + i], on(GROUND_PUSH_FROM[i]), 90).hold(PassFilm.gun(AK)).play("kneel_steady");
            victims[PU1 + i] = a;
        }
        tFire.add(alt);
        tFire.add(msn1);
        // the scouts: the T players' doubles (leader first), NPCs up to three; they only watch
        for (PassFilm.Role r : tRoles) if (r.place < MAIN && scouts.size() < GROUND_SCOUT.length) {
            r.actor = scout(PassFilm.twin(r.skin, on(GROUND_SCOUT[scouts.size()]), 90));
        }
        while (scouts.size() < 3) scout(npc(SKIN_SCOUT + scouts.size(), on(GROUND_SCOUT[scouts.size()]), 90));
        busy.addAll(List.of(msn2, pulpit, rear, rpgFront));
        fixed.addAll(List.of(msn1, msn2, pulpit, rear, rpgFront));
        busy.addAll(scouts);
    }

    private Actor npc(int i, Vec3 at, float yaw) {
        Actor a = PassFilm.npc(i, SKINS[i % SKINS.length], at, yaw);
        all.add(a);
        return a;
    }

    private Actor ambusher(int skin, double[] p, String gun, double[] target) {
        Actor a = npc(skin, on(p), 0).hold(PassFilm.gun(gun));
        a.face(PassFilm.yaw(a.position(), w(target)));
        return a.play("kneel_steady");
    }

    private Actor victim(int body, double[] p, double[] target) {
        Actor a = ambusher(BODY_SKIN[body], p, BODY_GUN[body], target);
        victims[body] = a;
        return a;
    }

    private Actor scout(Actor a) {
        if (!all.contains(a)) all.add(a);
        a.hold(new ItemStack(Items.SPYGLASS)).play("binoculars").face(PassFilm.yaw(a.position(), w(LOOK_F03)));
        scouts.add(a);
        return a;
    }

    /** Sits on a bench of the truck (rides with it); without the truck: stands where it would stop. */
    private Actor rider(Actor a, Vehicle v, int seat) {
        if (!all.contains(a)) all.add(a);
        if (v == null) return a.play("idle");
        return a.ride(v, seat);
    }

    /** NPCs that get out when the convoy has stopped and the camera is elsewhere (frame 5 looks west): tank crew, MLRS crew, NPC 3. */
    private void crews() {
        tc1 = victim(TC1, GROUND_BODY[TC1], GROUND_BODY[A1]);
        tc2 = victim(TC2, GROUND_BODY[TC2], GROUND_BODY[A2]);
        npc3 = victim(NPC3, GROUND_BODY[NPC3], GROUND_BODY[ALT]);
        crew1 = victim(CREW1, GROUND_BODY[CREW1], GROUND_PULPIT);
        crew2 = ambusher(SKIN_CREW2, GROUND_CREW2, RIFLE, GROUND_PULPIT);
        for (Actor a : new Actor[]{tc1, tc2, npc3, crew1, crew2}) a.play("kneel_aim");
        ctFire.addAll(List.of(tc1, tc2, npc3, crew1, crew2));
    }

    // ---------------------------------------------------------------- play

    @Override
    public void play(int c) {
        if (c % 20 == 0 || c >= SLOW_FROM - 1 && c <= SLOW_TO + 1) PassFilm.track(c); // the slow motion follows the server clock closely
        if (c == SLOW_FROM) for (Actor a : all) if (!dead.contains(a)) a.tempo(SLOW);
        if (c == SLOW_TO) for (Actor a : all) if (!dead.contains(a)) a.tempo(1);
        if (c >= FLY) for (PassFilm.Role r : PassFilm.CAST) if (r.actor != null) r.actor.tempo(Intro.pace((c - FLY) / (float) HOMEWARD));
        if (jet != null) { jetSpeed = jet.position().subtract(jetWas); jetWas = jet.position(); }
        shells.removeIf(s -> s.tick(c));
        pieces.removeIf(p -> p.tick(c));
        if (c == 0) PassFilm.sound("pass_music1", -1, false, 3);
        if (c == MUSIC2) PassFilm.sound("pass_music2", -1, false, 3);
        shots(c);
        fight(c);
        idle(c);
        bridge(c);
        viaduct(c);
        switch (c) {
            case 0 -> {
                PassFilm.sound("intro_wind", END + 100, true, 10);
                for (Vehicle v : java.util.stream.Stream.of(tank, mlrs, cargo1, cargo2).filter(v -> v != null).toList()) PassFilm.sound("intro_engine_idle", v, STOP + 40, true);
                PassFilm.sound("pass_tracks", tank, STOP, true);
            }
            case F02 -> { // R2: the column breaks up: the tank pulls ahead (hit while driving), the carrier hooks onto A, cargo1 brakes under the rock bridge
                onward(tank, 0, 348, HIT - F02, false, new double[]{354, 51, 170.5}, GROUND_TANK);
                onward(mlrs, 1, 279, STOP - F02, true, GROUND_MLRS);
                onward(cargo2, 2, 260, STOP - F02, true, new double[]{264.5, 52, 165.4}, new double[]{268.6, 52, 167.4}, new double[]{272, 52, 168.6},
                        new double[]{273.5, 52, 166.9}, GROUND_CARGO2);
                onward(cargo1, 3, 196, CARGO1_BRAKE, true, new double[]{204.5, 55, 174.5}); // brakes from column speed: 2 * 10 blocks / 0.35
            }
            case F04 -> { // the two trucks that stood on the pass before (their barrier bodies are in the map), out of the picture
                PassFilm.vehicle(Vehicle.Type.CARGO.id, on(GROUND_CARGO1), YAW_ROAD);
                PassFilm.vehicle(Vehicle.Type.CARGO.id, on(GROUND_CARGO3), YAW_CARGO3);
            }
            case F04 + 6 -> { rpgFront.play("stand_aim"); turn(rpgFront, PassFilm.yaw(rpgFront.position(), tankAt())); }
            case RPG -> rocket(rpgFront, on(GROUND_TANK).add(0, 1.6, 0), RPG, HIT, 0); // R3: where the tank is at HIT (it drives on meanwhile)
            case HIT -> { // music1's last beat: the tank burns under black smoke
                Vec3 at = tankAt().add(0, 1.6, 0);
                impact(at, 4, 3.2F);
                PassFilm.sound("pass_metal_hit", tankAt());
                tank = swap(tank, Vehicle.Type.TANK_WRECK, on(GROUND_TANK), YAW_ROAD);
                if (tank != null) tank.burn(true);
                PassSmoke.fire(server(), w(SMOKE_TANK), 2.5F, 0);
                smoke(at, 6, 160);
                PassSmoke.wreck(server(), w(SMOKE_TANK), 2);
                rpgFront.play("kneel_steady");
            }
            case F05 -> crews();
            case PROPS_RPG - 24 -> { rear.play("stand_aim"); turn(rear, PassFilm.yaw(rear.position(), w(BRIDGE_HIT))); } // up on the top, the launcher on the shoulder
            case PROPS_RPG -> rocket(rear, w(BRIDGE_HIT), PROPS_RPG, PROPS, REAR_ARC); // one very long lobbed shot over the whole pass
            case PROPS -> {
                impact(w(BRIDGE_HIT), 4, 2.6F); // the root of the rock bridge; the props under it give way (bridge())
                smoke(w(BRIDGE_HIT), 5, 120);
                PassFilm.sound("pass_rumble", 0, false, 3);
                rear.play("kneel_steady");
            }
            case CLIMB -> climb();
            case CRUSH -> { // they fall under the slab; no PassBodies body: the pile buries them at PILE (a kept body would come back inside the rock)
                for (int i = 0; i < 2 && i < cargo1Crew.size(); i++) {
                    Actor a = cargo1Crew.get(i);
                    if (!alive(a)) continue;
                    dead.add(a);
                    busy.add(a);
                    a.play("fall_dead>dead");
                }
            }
            case PILE -> { // the pile is the west edge of the map now; cargo1 and its crew lie under it
                for (Actor a : cargo1Crew) { dead.add(a); a.discard(); }
                cargo1 = swap(cargo1, Vehicle.Type.CARGO_WRECK, w(WRECK_CARGO1), YAW_ROAD);
                smoke(w(PROPS_AT).add(0, 6, -4), 12, 240);
            }
            case DOORS_OPEN -> { if (cargo2 != null) cargo2.play("doors_open"); } // open before F06 looks out through the tailgate (R1: a shut hull is a grey wall)
            case DOORS -> {
                PassFilm.sound("pass_gravel", cargoAt(cargo2, GROUND_CARGO2));
                out();
            }
            case CARRIER_RPG - 16 -> { busy.add(pulpit); pulpit.play("stand_aim"); turn(pulpit, PassFilm.yaw(pulpit.position(), cargoAt(cargo2, GROUND_CARGO2))); }
            case CARRIER_RPG -> {
                rocket(pulpit, cargoAt(cargo2, GROUND_CARGO2).add(0, 1.6, 0), CARRIER_RPG, CARRIER_HIT, 0);
            }
            case TAIL_JUMP -> { if (tail != null) { busy.add(tail); tail.jump(on(GROUND_BODY[TAIL]), "kneel_steady"); } }
            case CARRIER_HIT -> { // the carrier goes up with the NPCs inside; the one at the tailgate falls
                Vec3 at = cargoAt(cargo2, GROUND_CARGO2);
                impact(at.add(0, 1.2, 0), 6, 3.6F);
                for (Actor a : inside) { dead.add(a); a.discard(); }
                die(tail);
                victims[TAIL] = tail;
                cargo2 = swap(cargo2, Vehicle.Type.CARGO_WRECK, on(GROUND_CARGO2), YAW_CARGO2);
                if (cargo2 != null) cargo2.burn(true);
                PassSmoke.fire(server(), w(SMOKE_CARRIER), 2F, 0);
                smoke(at.add(0, 1.5, 0), 7, 200);
                PassSmoke.wreck(server(), w(SMOKE_CARRIER), 1);
                pulpit.play("kneel_steady");
            }
            case NPC3_KILL - 14 -> { ready(npc3, alt); if (alive(alt)) alt.play("stand_aim"); } // both come up; NPC 3 is faster
            case NPC3_KILL -> shoot(npc3, alt, true);
            case SCOPE - 4 -> { busy.add(msn2); msn2.play("kneel_aim"); turn(msn2, PassFilm.yaw(msn2.position(), npc3.position())); }
            case F07 -> msn2.play("nod"); // cheek on the stock; the music goes silent here (PassIntroClient)
            case FIRE -> { // slow motion: the TaCZ shot, the flash blooms, the round (PassGuns, our own model) crawls down to A behind its tracer
                Vec3 from = muzzle(msn2), to = npc3.getEyePosition();
                // R5: our round (pass_bullet) in two parts with one speed at the joint: even to BULLET (the muzzle shot), then slowing with the
                // bullet camera's own ease u(2-u), so the camera rides beside it and it stays in the middle of the frame
                Vec3 mid = from.lerp(to, BULLET_SPLIT);
                shells.add(new Shell(from, mid, FIRE, BULLET).model(Vehicle.Type.BULLET.id).trail(ParticleTypes.WHITE_SMOKE, 1));
                bullet = new Shell(mid, to, BULLET, FALLEN).model(Vehicle.Type.BULLET.id).easeOut().trail(ParticleTypes.WHITE_SMOKE, 1);
                shells.add(bullet);
                fireFrom = from;
                fireDir = to.subtract(from);
                PassFilm.gun(msn2, "shoot_3p", 400, true);
                msn2.play("recoil");
                Vec3 out = fireDir.normalize();
                PassFilm.fx(ParticleTypes.CAMPFIRE_COSY_SMOKE, from.add(out.scale(0.4)), 8, 0.15, 0.015);
                PassFilm.fx(ParticleTypes.POOF, from.add(out.scale(0.3)), 12, 0.12, 0.04);
                PassFilm.fx(ParticleTypes.FLAME, from.add(out.scale(0.2)), 8, 0.06, 0.02);
                PassFilm.fx(ParticleTypes.LARGE_SMOKE, from, 6, 0.3, 0.01);
            }
            case FALLEN -> { // the hit: music back, normal speed
                die(npc3);
                PassFilm.fx(ParticleTypes.CRIT, npc3.getEyePosition(), 12, 0.2, 0.3);
                PassFilm.fx(new BlockParticleOption(ParticleTypes.BLOCK, Blocks.REDSTONE_BLOCK.defaultBlockState()), npc3.getEyePosition(), 10, 0.15, 0.1);
                PassFilm.sound("pass_bullet", npc3.getEyePosition());
                busy.remove(msn2);
                bullet = null;
            }
            case BACK1 - 10 -> { if (alive(crew2)) { busy.add(crew2); turn(crew2, PassFilm.yaw(crew2.position(), msn2.position())); } } // turns to the flash first
            case BACK1 + 1 -> { if (alive(crew2)) crew2.play("stand_aim"); }
            case F08 - 8 -> { busy.add(p1); p1.play("kneel_aim"); turn(p1, PassFilm.yaw(p1.position(), w(GROUND_PULPIT))); }
            case F08 -> { // P1 fires at the Pulpit, falls back behind the rocks and radios
                busy.remove(crew2);
                if (alive(crew2)) crew2.play("kneel_aim");
                fire(p1, w(GROUND_PULPIT).add(0, 1.4, 0), true);
            }
            case F08 + 5 -> fire(p1, w(GROUND_PULPIT).add(0.6, 1.2, 0), true);
            case F08 + 12 -> { if (p1 != null) p1.hold(new ItemStack(UltimateItems.FIELD_RADIO.get())).play("radio_low"); } // handset at the chin (F3)
            case F08 + 14 -> { if (p1 != null) p1.play("talk"); } // the handset at the ear, he talks
            case RADIO -> { if (p1 != null) p1.play("nod"); }
            case RADIO + 46 -> { if (p1 != null) p1.calm().play("look_around"); }
            case KILL1 - 14 -> ready(tc1, victims[A1]);
            case KILL1 - 8 -> { if (alive(victims[A1])) victims[A1].play("stand_aim"); } // he comes up out of cover to shoot, and is hit
            case KILL1 -> shoot(tc1, victims[A1], true);
            case P2_GO -> p2Run();
            case PUSH -> push();
            case KILL2 - 14 -> ready(tc2, victims[A2]);
            case KILL2 - 8 -> { if (alive(victims[A2])) victims[A2].play("stand_aim"); }
            case KILL2 -> shoot(tc2, victims[A2], true);
            case SNIPE_TC1 - 14 -> ready(msn2, tc1);
            case SNIPE_TC1 -> snipe(msn2, tc1);
            case SHOT_TC2 - 14 -> ready(victims[PU1], tc2);
            case SHOT_TC2 -> shoot(victims[PU1], tc2, true);
            case FLARE_UP -> { // he strikes the flare: it burns red in his right hand (sparks) until the throw
                if (alive(p2)) {
                    p2.hold(Actor.prop(Actor.FLARE)).play("stand_aim");
                    turn(p2, PassFilm.yaw(p2.position(), w(FLARE_AT)));
                }
            }
            case THROW - 12 -> { if (alive(p2)) p2.play("throw_flare>stand_aim"); } // overhand: the flare leaves the hand at tick 12 of it (THROW)
            case THROW - 14 -> ready(victims[A4], p2);
            case THROW -> { // P2 throws the flare and is shot a moment later
                if (alive(p2)) {
                    Vec3 from = hand(p2);
                    p2.hold(ItemStack.EMPTY);
                    shells.add(new Shell(from, on(FLARE_AT).add(0, 0.2, 0), THROW, FLARE_LAND).model(Vehicle.Type.FLARE.id).arc(5)
                            .trail(new DustParticleOptions(new Vector3f(1, 0.08F, 0.05F), 2.4F), 8).flare()); // R8: a bright red trail
                    PassFilm.sound("pass_gravel", p2.position());
                }
            }
            case THROW + 2 -> {
                shoot(victims[A4], p2, true);
                if (p2Role != null) p2Role.actor = null; // no walk home for the dead double; the player's body goes home on its own
            }
            case JET_SOUND -> PassFilm.sound("pass_jet", 360, false, 20); // one 18 s flyby, loudest 10.5 s in = OVERHEAD; heard in the ears so the far build-up counts
            case FLARE_LAND -> PassFilm.fx(ParticleTypes.FLAME, on(FLARE_AT).add(0, 0.3, 0), 12, 0.2, 0.02); // it lies among the assault Ts, burning
            case RED -> { // music hit 55.43: the red smoke rises, like the artillery strike's flare
                Vec3 at = on(FLARE_AT);
                Ultimate.Fx fx = new Ultimate.Fx(Ultimate.ARTILLERY, Ultimate.FX_START, Ultimate.FX_TEST, at.x, at.y, at.z, 4, IMPACT2 - RED);
                for (ServerPlayer p : PassFilm.viewers()) PacketDistributor.sendToPlayer(p, fx);
            }
            // the scout takedown: the leader has MLRS crew 1 in his glasses, MSN1 looks up to him, gets the signal, peeks and fires
            case SCOUT_RADIO -> { if (!scouts.isEmpty()) turn(scouts.getFirst(), PassFilm.yaw(scouts.getFirst().position(), crew1.position())); }
            case LOOKUP - 2 -> {
                if (alive(msn1)) {
                    busy.add(msn1);
                    msn1.play("kneel_aim").lookAt(scouts.isEmpty() ? w(GROUND_SCOUT[0]) : scouts.getFirst().getEyePosition());
                }
            }
            case LOOKUP + 1 -> { if (!scouts.isEmpty()) scouts.getFirst().hold(ItemStack.EMPTY).play("hand_signal_forward>kneel_steady"); }
            case SIGNAL + 1 -> { if (alive(msn1)) turn(msn1, PassFilm.yaw(msn1.position(), crew1.position())); } // turns to the target while still down
            case PEEK -> { if (alive(msn1)) msn1.lookStraight().play("stand_aim").play("peek"); }
            case SNIPE_CREW1 -> shoot(msn1, crew1, true);
            case BACK2 - 5 -> { if (alive(crew2)) { busy.add(crew2); turn(crew2, PassFilm.yaw(crew2.position(), msn1.position())); } }
            case BACK2 -> { if (alive(crew2)) crew2.play("stand_aim"); }
            case AIM -> {
                busy.remove(crew2);
                busy.remove(msn1);
                if (alive(crew2)) crew2.play("kneel_aim");
                if (alive(msn1)) msn1.play("kneel_aim");
                if (!scouts.isEmpty()) scouts.getFirst().hold(new ItemStack(Items.SPYGLASS)).play("binoculars");
            }
            case JET_IN -> {
                List<Vec3> path = new ArrayList<>();
                for (double[] p : JET_PATH) path.add(w(p));
                jet = PassFilm.vehicle(Vehicle.Type.JET.id, path.getFirst(), YAW_ROAD);
                if (jet != null) jet.drive(path, (OVERHEAD - JET_IN) * 3, false, false); // from far west behind the mountains, out of view: about 1.7 blocks a tick
            }
            case RELEASE1 -> missile("hardpoint_r", w(PILLAR_HIT), RELEASE1, IMPACT);
            case RELEASE2 -> missile("hardpoint_l", w(TANK_AREA), RELEASE2, IMPACT2);
            case RELEASE3 -> missile("hardpoint_r", w(SLIDE_HIT), RELEASE3, IMPACT3);
            case GUN -> PassFilm.sound("pass_ac130_guns", 0, false, 3);
            case GUN_KILL -> { die(victims[PU1]); die(victims[PU2]); }
            case IMPACT -> cluster(w(PILLAR_HIT), 9F);
            case IMPACT2 -> {
                cluster(w(TANK_AREA), 9F);
                PassSmoke.fire(server(), on(TANK_AREA), 3F, 200); // F6: the ground there stays
                for (int b : new int[]{A3, A4, RPG_FRONT, PU3}) die(victims[b]);
            }
            case IMPACT3 - 40 -> { if (alive(rear)) { rear.play("stand_aim"); turn(rear, PassFilm.yaw(rear.position(), w(JET_PATH[1]))); } } // he hears the jet, swings round to it
            case IMPACT3 - 30 -> { if (alive(rear) && jet != null) rear.lookAt(jet.position()); }
            case IMPACT3 -> { // missile 3 hits the face under the rear RPG: he dies on the top, the rock breaks off and slides into the path
                cluster(w(SLIDE_HIT), 6F);
                impact(w(SLIDE_HIT), 4, 1.6F);
                die(rear);
                PassCollapse.start(PassFilm.level, "east_slide", w(SLIDE_HIT), COLLAPSE);
            }
            case IMPACT3 + COLLAPSE + 2 -> reveal(List.of("east_slide"), s -> true); // whatever PassCollapse has not landed (nothing, once it runs)
            case BOOM -> { PassFilm.shake(2.4F, 18); PassFilm.sound("pass_sonic_boom", 0, false, 0); } // a real jet sonic boom (CREDITS_pass.txt)
            case F15 -> pan();
            case LOOK_DOWN -> { // they look down the slope to the way they will take, then they run
                for (int i = 0; i < scouts.size(); i++) {
                    Actor a = scouts.get(i);
                    Vec3 down = top(SCOUT_WAY[0][0] + i, SCOUT_WAY[0][2]);
                    cue(i * 3, a, () -> { turn(a, PassFilm.yaw(a.position(), down)); a.lookAt(down); a.play("look_down"); });
                }
            }
            case RUN -> scoutsDown();
            case RACK -> { // P1 chambers the Glock behind the rocks at A back: the rack animation with the real Glock slide sound (CREDITS_pass.txt)
                if (alive(p1)) {
                    busy.add(p1);
                    p1.hold(PassFilm.gun(GLOCK)).play("glock_rack");
                    PassFilm.sound("pass_glock_rack", p1.getEyePosition());
                }
                for (Actor a : riders) if (alive(a)) ctFire.remove(a);
            }
            case RACK + 30 -> { // then they look round a little, each on his own time (K2: no run to the spawn)
                int i = 0;
                for (Actor a : riders) if (alive(a)) {
                    busy.add(a);
                    Actor b = a;
                    float yaw = PassFilm.yaw(a.position(), w(GROUND_PULPIT)) + (i % 2 == 0 ? -35 : 30);
                    cue(i++ * 7, a, () -> { b.play("look_around"); turn(b, yaw); });
                }
            }
            case GROUP + 10 -> { if (alive(p1)) p1.play("hand_signal_forward").then("kneel_aim"); }
            case CT_HOME -> ctHome();
            case F15 + 1 -> { if (jet != null) jet.discard(); jet = null; } // far east, out of the picture
            case STATUS -> PassFilm.status(25); // the card comes last, just before the players play
            case PING -> {
                PassFilm.sound("intro_status", 0, false, 20);
                for (double[] s : new double[][]{SITE_A, SITE_B}) PassFilm.fx(ParticleTypes.END_ROD, w(s).add(0, 3, 0), 40, 0.6, 0.05);
            }
            case FLY - 40 -> home();
            default -> {}
        }
        // NPC 3 keeps fighting in the scope (frame 7a); MLRS crew 2 answers the snipers in bursts (7e, 11e)
        if (c >= SCOPE && c < F07 && (c - SCOPE) % 7 == 3 && alive(npc3)) fire(npc3, pick(tFire, false) instanceof Actor t ? t.getEyePosition() : w(GROUND_PULPIT), true);
        if (c >= BACK1 + 3 && c <= BACK1 + 15 && (c - BACK1) % 3 == 0 && alive(msn2)) fire(crew2, msn2.getEyePosition().add(rng.nextGaussian() * 0.8, rng.nextGaussian() * 0.5, 0), true);
        if (c >= BACK2 + 2 && c <= BACK2 + 9 && (c - BACK2) % 3 == 2 && alive(msn1)) fire(crew2, msn1.getEyePosition().add(rng.nextGaussian() * 0.6, rng.nextGaussian() * 0.4, 0), true);
        // the muzzle flash of the sniper blooms and fades in the slow motion (one marker a tick: each lives 0.12 s of real time)
        if (c > FIRE && c < BULLET + 6 && fireFrom != null) flash(fireFrom, fireDir, 1 + 8.5F * Mth.sin(Mth.PI * (c - FIRE) / (BULLET + 6 - FIRE)));
        if (c >= IMPACT3 && c < IMPACT3 + COLLAPSE) dust(397, 432, 171, 212, 3); // scar and fan (MAP API b9)
        grenades(c);
        if (c > FLARE_UP + 3 && c < THROW && alive(p2) && c % 2 == 0) { // the lit flare in his hand
            PassFilm.fx(new DustParticleOptions(new Vector3f(1, 0.08F, 0.05F), 1.2F), hand(p2), 3, 0.05, 0.01);
            PassFilm.fx(ParticleTypes.FLAME, hand(p2), 1, 0.03, 0.005);
        }
    }

    private MinecraftServer server() { return PassFilm.level.getServer(); }

    /** R10: three M67s from assault T 3 at the CT cover rocks during the push: thrown, they lie 2 s, then the vanilla explosion (picture and
     * sound) and smoke; each lands 5 blocks or more from every actor (film_preview --grenades checks it). {throw tick, x, y, z} */
    static final double[][] GRENADES = {{885, 363, 51, 169}, {920, 361, 58, 181}, {945, 358, 61, 178}};
    static final int GRENADE_FLY = 16, GRENADE_FUSE = 40;

    private void grenades(int c) {
        for (double[] g : GRENADES) {
            int t = (int) g[0];
            Vec3 at = w(new double[]{g[1], g[2], g[3]}).add(0, 0.15, 0);
            if (c == t) {
                Vec3 from = alive(victims[A3]) ? victims[A3].getEyePosition() : w(GROUND_BODY[A3]).add(0, 1.6, 0);
                Shell s = new Shell(from, at, t, t + GRENADE_FLY).arc(3);
                s.item = GRENADE_ITEM;
                s.scale = 0.5F;
                shells.add(s);
            }
            if (c == t + GRENADE_FLY) { // it lies there until the fuse is out
                Shell lie = new Shell(at, at, c, t + GRENADE_FUSE);
                lie.item = GRENADE_ITEM;
                lie.scale = 0.5F;
                shells.add(lie);
            }
            if (c == t + GRENADE_FUSE) {
                explode(at, 2);
                boom(at, 1.5F, 3);
                PassFilm.shake(0.6F, 8);
            }
        }
    }

    // ---------------------------------------------------------------- shots

    private void shots(int c) {
        switch (c) {
            case F01 -> PassFilm.shot(CAM_F01A, CAM_F01B, LOOK_F01, 64, F02 - F01, 0.3F, 0);
            // R1: outside the carrier, behind its right rear corner and above it, riding with it: the carrier fills the frame, MLRS and tank ahead
            // (the old camera sat inside the shut canvas: a grey wall in the game)
            case F02 -> inside(cargo2, new Vector3f(1.4F, 4.0F, -7.5F), new Vector3f(1.3F, 3.9F, -6.5F), new Vector3f(-0.3F, 1.4F, 10), 62, F03 - F02);
            case F03 -> PassFilm.shot(CAM_F03A, CAM_F03B, LOOK_F03, 16, F04 - F03, 0, 0); // binoculars of the scout leader (spyglass overlay: PassIntroClient)
            case F04 -> PassFilm.shot(CAM_F04A, CAM_F04B, LOOK_F04, 55, F05 - F04, 0, 0);
            case F05 -> PassFilm.shot(CAM_F05A, CAM_F05Z, LOOK_F05, 58, INCOMING - F05, 0, 0);
            case INCOMING -> PassFilm.shot(CAM_INCA, CAM_INCB, LOOK_INC, 62, ENTRANCE - INCOMING, 0, 0);
            case ENTRANCE -> PassFilm.shot(CAM_F05B, CAM_F05C, LOOK_F05B, 64, F06 - ENTRANCE, 0.4F, 0);
            case F06 -> inside(cargo2, new Vector3f(0.2F, 2.7F, 2.0F), new Vector3f(0.1F, 2.65F, 1.2F), new Vector3f(0, 1.8F, -12), 68, CARRIER - F06);
            case CARRIER -> PassFilm.shot(CAM_F06B, CAM_F06C, LOOK_F06B, 66, SCOPE - CARRIER, 0.2F, 0);
            case SCOPE -> PassFilm.shot(CAM_SCOPE, CAM_SCOPE2, LOOK_SCOPE, 7, F07 - SCOPE, 0, 0); // through the sniper's scope (PassIntroClient draws it)
            case F07 -> PassFilm.shot(CAM_F07A, CAM_F07B, LOOK_F07, 50, MUZZLE - F07, 0, 0);
            // beside the barrel: the flash blooms in slow motion, the bullet leaves; the client counts slowed ticks, so the shot is SLOW of its server length
            case MUZZLE -> PassFilm.shot(CAM_F07M, CAM_F07N, LOOK_F07M, 44, slow(BULLET - MUZZLE), 0, 0);
            case BULLET -> { // R5: just behind and beside the round, looking along its flight; the same ease as the round (Shell.easeOut)
                if (bullet != null) {
                    Vec3 d = bullet.b.subtract(bullet.a).normalize(), side = d.cross(new Vec3(0, 1, 0)).normalize();
                    Vec3 off = d.scale(-1.3).add(side.scale(0.12)).add(0, 0.15, 0);
                    PassFilm.send(new Intro.Shot(bullet.a.add(off).toVector3f(), bullet.b.add(off).toVector3f(), bullet.b.add(d.scale(20)).toVector3f(), 50, 50,
                            slow(FALLEN - BULLET), -1, -1, 0, 0)); // world places, no fov change

                } else PassFilm.shot(CAM_F07C, CAM_F07D, LOOK_F07C, 50, slow(FALLEN - BULLET), 0, 0);
            }
            case FALLEN -> PassFilm.shot(CAM_F07C, CAM_F07D, LOOK_F07C, 58, BACK1 - FALLEN, 0, 0);
            case BACK1 -> PassFilm.shot(CAM_BACK1A, CAM_BACK1B, LOOK_BACK1, 48, F08 - BACK1, 0.2F, 0);
            case F08 -> PassFilm.shot(CAM_F08A, CAM_F08B, LOOK_F08, 56, F09 - F08, 0, 0);
            case F09 -> PassFilm.shot(CAM_F09A, CAM_F09B, LOOK_F09, 62, F10 - F09, 0.2F, 0);
            case F10 -> PassFilm.shot(CAM_F10A, CAM_F10B, LOOK_F10, 60, THROWER - F10, 0.2F, 0);
            case THROWER -> PassFilm.shot(CAM_THROWA, CAM_THROWB, LOOK_THROW, 66, LANDED - THROWER, 0, 0);
            case LANDED -> PassFilm.shot(CAM_F10A, CAM_F10B, LOOK_F10, 60, F11 - LANDED, 0.2F, 0);
            case F11 -> PassFilm.shot(CAM_F11A, CAM_F11B, LOOK_F11A, 72, BINO - F11, 0.3F, 0); // a fast sweep over the battlefield onto MLRS crew 1
            case BINO -> PassFilm.shot(CAM_F03A, CAM_F03B, LOOK_F11B, 9, LOOKUP - BINO, 0, 0);
            case LOOKUP -> PassFilm.shot(CAM_LOOKUPA, CAM_LOOKUPB, LOOK_LOOKUP, 52, SIGNAL - LOOKUP, 0, 0);
            case SIGNAL -> PassFilm.shot(CAM_F15B, CAM_F15C, LOOK_F15B, 55, PEEK - SIGNAL, 0, 0);
            case PEEK -> PassFilm.shot(CAM_PEEKA, CAM_PEEKB, LOOK_PEEK, 46, BACK2 - PEEK, 0, 0);
            case BACK2 -> PassFilm.shot(CAM_BACK2A, CAM_BACK2B, LOOK_BACK2, 50, AIM - BACK2, 0.2F, 0);
            case AIM -> PassFilm.shot(CAM_AIMA, CAM_AIMB, LOOK_AIM, 40, F12 - AIM, 0, 0);
            case F12 -> {
                if (jet != null) PassFilm.follow(CAM_F12A, CAM_F12B, jet, 60, WING - F12, 0.3F, 0);
                else PassFilm.shot(CAM_F12A, CAM_F12B, LOOK_F12, 60, WING - F12, 0.3F, 0);
            }
            case WING -> wing(F13 - WING);
            case F13 -> PassFilm.shot(CAM_F13A, CAM_F13B, LOOK_F13, 70, MOUNT - F13, 0.6F, 0);
            // X1: the summit RPG, missile 3 coming in, his death and the whole slide in one held shot (no cut while PassCollapse runs)
            case MOUNT -> PassFilm.shot(CAM_MOUNTA, CAM_MOUNTB, LOOK_MOUNT, 52, F14 - MOUNT, 0.3F, 0);
            case F14 -> PassFilm.shot(CAM_MOUNTB, CAM_MOUNTC, LOOK_MOUNT, 52, F15 - F14, 0, 0); // the same view held on: the slide runs out
            case F15 -> PassFilm.shot(CAM_F15A, CAM_F15Z, LOOK_F15A, 55, LEADER - F15, 0, 0); // S2: beside the scouts, they look round and down
            case LEADER -> PassFilm.shot(CAM_LEADA, CAM_LEADB, LOOK_LEAD, 58, REGROUP - LEADER, 0, 0);
            // the CTs leave the rocks for their spawn and run past the camera
            case REGROUP -> PassFilm.shot(CAM_F15D, CAM_F15E, LOOK_F15D, 60, F16 - REGROUP, 0, 0);
            case F16 -> PassFilm.shot(CAM_F16A, CAM_F16B, LOOK_F16, 45, GROUP - F16, 0, 0); // P1 racks the Glock behind the rocks: third person, from the side
            case GROUP -> PassFilm.shot(CAM_F16C, CAM_F16D, LOOK_F16C, 60, F17 - GROUP, 0, 0);
            case F17 -> ending(false, OWN - F17);
            case OWN -> ending(true, F18 - OWN);
            case F18 -> PassFilm.shot(CAM_F18A, CAM_F18B, LOOK_F18, 70, FLY - F18 + HOMEWARD, 0, 0);
            default -> {}
        }
    }

    /** Ticks of a shot in the slow motion as the client counts them. */
    private static int slow(int serverTicks) { return Math.max(1, Math.round(serverTicks * SLOW)); }

    private static void inside(Entity e, Vector3f from, Vector3f to, Vector3f look, float fov, int ticks) {
        if (e != null) PassFilm.inside(e, from, to, look, fov, ticks, 0, 0);
        else PassFilm.shot(CAM_F01B, CAM_F01B, LOOK_F01, fov, ticks, 0, 0);
    }

    /** Frame 17, per viewer: the other team first (own false), then the own team. The shared shot (PassFilm.last) stays the one before. */
    private static void ending(boolean own, int ticks) {
        for (ServerPlayer p : PassFilm.viewers()) {
            boolean t = PassFilm.side(p) == own; // own: a T sees the Ts; other: a T sees the CTs
            double[] from = t ? CAM_F17C : CAM_F17A, to = t ? CAM_F17D : CAM_F17B, look = t ? LOOK_F17C : LOOK_F17A;
            PacketDistributor.sendToPlayer(p, new Intro.Shot(PassFilm.v(from[0], from[1], from[2]), PassFilm.v(to[0], to[1], to[2]),
                    PassFilm.v(look[0], look[1], look[2]), 58, 55, ticks, -1, -1, 0, 0));
        }
    }

    /** Frame 12: a camera fixed on the right wing, inboard of the missile, looking forward and down past it. */
    private void wing(int ticks) {
        if (jet == null) {
            PassFilm.shot(new double[]{250, 64, 170}, new double[]{290, 63, 171}, new double[]{360, 52, 174}, 60, ticks, 0.4F, 0);
            return;
        }
        Vector3f hp = frame(jet, "hardpoint_r", new Vec3(-2.75, -0.4, -1.3));
        // R11: under the wing, behind the missile on the hardpoint and a little inboard; the wing is above the lens, never around it
        PassFilm.inside(jet, new Vector3f(hp.x + 0.6F, hp.y - 0.55F, hp.z - 2.4F), new Vector3f(hp.x + 0.55F, hp.y - 0.6F, hp.z - 2.1F),
                new Vector3f(hp.x - 0.5F, hp.y - 34, hp.z + 40), 66, ticks, 0.5F, 0); // 40 degrees down: only loaded map in the picture, no horizon
    }

    /** An anchor of a vehicle in its own frame (left, up, front); fallback when the model has no such bone. */
    private static Vector3f frame(Vehicle v, String anchor, Vec3 fallback) {
        Vec3 rel;
        try { rel = v.anchor(anchor).subtract(v.position()); } catch (RuntimeException e) { return fallback.toVector3f(); }
        double r = Math.toRadians(v.getYRot()), fx = -Math.sin(r), fz = Math.cos(r);
        return new Vector3f((float) (rel.x * fz - rel.z * fx), (float) rel.y, (float) (rel.x * fx + rel.z * fz));
    }

    private Vec3 hardpoint(String name) {
        if (jet == null) return w(new double[]{250, 62, 170});
        try { return jet.anchor(name); } catch (RuntimeException e) { return jet.position().add(0, -1, 0); }
    }

    // ---------------------------------------------------------------- action

    private Vec3 tankAt() { return tank != null ? tank.position() : on(GROUND_TANK); }

    private static Vec3 cargoAt(Vehicle v, double[] p) { return v != null ? v.position() : on(p); }

    /** The burnt model in its place of the play state (the same place playState parks it). */
    private static Vehicle swap(Vehicle v, Vehicle.Type kind, Vec3 at, float yaw) {
        Vehicle w = PassFilm.vehicle(kind.id, at, yaw);
        if (w == null) return v;
        if (v != null) v.discard();
        return w;
    }

    /** A cue that is dropped when the actor has died meanwhile (bodies are never moved again). */
    private void cue(int ticks, Actor a, Runnable r) { Stage.later(ticks, () -> { if (a != null && !dead.contains(a) && !a.isRemoved()) r.run(); }); }

    private boolean alive(Actor a) { return a != null && !dead.contains(a) && !a.isRemoved(); }

    /** Falls hard where it stands and stays (PassBodies); out of every list of the fight. */
    private void die(Actor a) {
        if (!alive(a)) return;
        dead.add(a);
        busy.add(a);
        a.tempo(1);
        PassBodies.fromActor(a);
    }

    /** Frame 5: two of the cargo1 crew stand up, go to the tailgate and jump; the slab is on them before they get away. */
    private void climb() {
        for (int i = 0; i < 2 && i < cargo1Crew.size(); i++) {
            Actor a = cargo1Crew.get(i);
            Vec3 to;
            try { to = cargo1.anchor("exit").add(0, 0, i == 0 ? -0.7 : 0.7); } catch (RuntimeException e) { to = cargoAt(cargo1, WRECK_CARGO1).add(-4.6, 0, i); }
            final Vec3 land = to;
            cue(i * 5, a, () -> a.jump(land, "kneel_steady"));
        }
    }

    /** R7: real gaits in blocks per second (Actor.GAITS: the feet do not slide), and the ticks for a way at one of them. */
    static final float GAIT_WALK = 1.23F, GAIT_RUN = 3.58F, GAIT_SPRINT = 5.6F, GAIT_DUCK = 2.6F;
    private static final int LANDED_TICKS = 16; // Route.LANDED

    static int gait(Vec3 from, List<Vec3> way, float speed) {
        double len = 0;
        for (Vec3 p : way) { len += from.distanceTo(p); from = p; }
        return Math.max(1, (int) Math.ceil(len / speed * 20));
    }

    /** R7: off the carrier like Stage.getOut, but the run at the real run speed (Stage runs 1.6 to 1.8 times faster). */
    private static int getOut(Actor a, Vehicle from, List<Vec3> way, float yaw) {
        Vec3 ground = from.anchor("exit"), in = from.position().subtract(ground).multiply(1, 0, 1).normalize();
        Vec3 door = new Vec3(ground.x + in.x * 1.5, a.getY(), ground.z + in.z * 1.5), at = ground; // like Vehicle.doorway: 1.5 in, at the bench floor
        List<Vec3> fine = new ArrayList<>();
        for (Vec3 to : way) {
            int n = Math.max(1, (int) Math.ceil(at.distanceTo(to)));
            for (int i = 1; i <= n; i++) fine.add(at.lerp(to, i / (double) n));
            at = to;
        }
        int walk = gait(a.position(), List.of(door), GAIT_WALK), run = gait(ground, fine, GAIT_RUN), there = walk + LANDED_TICKS + run;
        a.moveTo(door, walk).play("walk");
        Stage.later(walk, () -> a.jump(ground, "run"));
        if (!fine.isEmpty()) Stage.later(walk + 5, () -> a.face(PassFilm.yaw(ground, fine.get(Math.min(2, fine.size() - 1)))));
        Stage.later(walk + LANDED_TICKS, () -> a.moveAlong(fine, run).play("run").then("kneel_aim"));
        Stage.later(there + 2, () -> a.face(yaw));
        return there + 2;
    }

    /** Frame 6: the players jump off the carrier with Glocks and run for the rocks at A back, ducked under fire; there they turn to the Pulpit. */
    private void out() {
        for (int i = 0; i < riders.size(); i++) {
            Actor a = riders.get(i);
            List<Vec3> way = new ArrayList<>();
            for (double[] o : GROUND_OUT) way.add(floor(o[0] - i * 0.5, o[2] + i * 0.4));
            way.add(on(GROUND_COVER[Math.min(i, GROUND_COVER.length - 1)]));
            float yaw = PassFilm.yaw(way.getLast(), w(GROUND_PULPIT));
            busy.add(a); // no shot before he is in cover and has turned round (C5)
            boolean slips = i % 2 == 1;
            cue(2 + i * 4 + rng.nextInt(3), a, () -> {
                int there = gait(a.position(), way, GAIT_RUN);
                try {
                    if (cargo2 != null) there = getOut(a, cargo2, way, yaw);
                    else a.moveAlong(way, there).play("run").then("kneel_aim");
                } catch (RuntimeException e) { // no "exit" anchor: the actor runs from its seat
                    a.moveAlong(way, there).play("run").then("kneel_aim");
                }
                cue(14, a, () -> { if (a.moving()) a.play("duck_run"); });            // head down past the burning carrier
                if (slips) cue(24, a, () -> { if (a.moving()) a.play("stumble>run"); }); // a slip on the ice
                cue(there + 4, a, () -> { if (a.moving()) return; turn(a, yaw); busy.remove(a); }); // P2 may be on his long run already
            });
            ctFire.add(a);
        }
    }

    /** P2 leaves the rocks behind the convoy and works his way east to the tank corner in sprints, low runs and a stumble (frames 7-9, mostly
     * off camera); about a sprint's speed, so nobody seems to glide. There he turns to the assault Ts and lights the flare (FLARE_UP). */
    private void p2Run() {
        if (!alive(p2)) return;
        busy.add(p2);
        ctFire.remove(p2);
        List<Vec3> way = new ArrayList<>();
        for (double[] p : GROUND_P2_RUN) way.add(on(p));
        way.add(on(GROUND_BODY[P2]));
        int run = gait(p2.position(), way, GAIT_SPRINT); // R7: a real sprint the whole way (about 19 s), the stumble is short
        p2.moveAlong(way, run).play("sprint").then("kneel_aim");
        int[] at = {120, 128, 200};
        String[] how = {"stumble", "sprint", "sprint"};
        for (int k = 0; k < at.length; k++) {
            String now = how[k];
            cue(at[k], p2, () -> { if (p2.moving()) p2.play(now); });
        }
        cue(run + 4, p2, () -> turn(p2, PassFilm.yaw(p2.position(), w(FLARE_AT))));
    }

    /** Frame 9: the pushers come past the south side of the tank to their places (they die there later), one after the other, low. */
    private void push() {
        for (int k = 0; k < 3; k++) {
            int i = k;
            Actor a = victims[PU1 + i];
            if (!alive(a)) continue;
            Vec3 to = on(GROUND_BODY[PU1 + i]);
            List<Vec3> way = List.of(on(new double[]{360, 52, 174.5 + i * 0.6}), to);
            int run = gait(a.position(), way, GAIT_SPRINT); // R7: a real sprint, no faster
            cue(i * 9, a, () -> a.moveAlong(way, run).play("sprint").then("kneel_aim"));
            cue(i * 9 + run + 4, a, () -> turn(a, PassFilm.yaw(a.position(), w(GROUND_COVER[0]))));
            tFire.add(a);
        }
    }

    /** Frame 15 (S2): the scouts stand up and look round over the pass, each his own way and time (no binocular picture any more). */
    private void pan() {
        for (int i = 0; i < scouts.size(); i++) {
            Actor a = scouts.get(i);
            busy.add(a);
            float base = PassFilm.yaw(a.position(), w(TANK_AREA));
            int d = i * 4 + rng.nextInt(3);
            cue(d, a, () -> a.hold(PassFilm.gun(a == scouts.getFirst() ? AK : "tacz:p320")).play("idle"));
            cue(d + 2, a, () -> { turn(a, base - 35 + rng.nextInt(10)); a.play("look_around"); });
            cue(d + 11, a, () -> turn(a, base + 25 + rng.nextInt(15)));
        }
    }

    /** Frame 15 (S2, S4): after the look down the scouts go down to the T spawn: a few steps, then running, a slip on the snow, running on. */
    private void scoutsDown() {
        for (int i = 0; i < scouts.size(); i++) {
            Actor a = scouts.get(i);
            List<Vec3> way = new ArrayList<>();
            for (double[] p : SCOUT_PATHS[Math.min(i, SCOUT_PATHS.length - 1)]) way.add(w(p)); // R9: own way on the surface, no overlap
            PassFilm.Role r = roleOf(a);
            if (r != null && r.home != null) way.add(r.home);
            int walk = 8, run = gait(a.position(), way, GAIT_SPRINT), go = i * 12 + rng.nextInt(3); // R7: the real sprint, about 100 blocks in 18 s
            a.calm().lookStraight().grounded(false);
            cue(go, a, () -> a.moveAlong(way, run).play("walk").then("idle"));
            cue(go + walk, a, () -> { if (a.moving()) a.play("sprint"); });
            if (i == 1) { cue(go + 60, a, () -> { if (a.moving()) a.play("stumble"); }); cue(go + 72, a, () -> { if (a.moving()) a.play("sprint"); }); }
        }
    }

    /** CT survivors walk back to their spawn through the gully south-west of the rocks (frame 17 shows them on the way), one behind the other. */
    private void ctHome() {
        int i = 0;
        for (PassFilm.Role r : ctRoles) {
            Actor a = r.actor;
            if (!alive(a) || r.home == null) continue;
            busy.add(a);
            List<Vec3> way = new ArrayList<>();
            for (double[] p : CT_WAY) way.add(on(new double[]{p[0] - (i % 2) * 0.8, p[1], p[2] + (i % 2) * 0.6}));
            way.add(r.home.add(1.5, 0, 1));
            // K2: no run to the spawn on camera. They stay at the rocks through frame 17 (the CT side shows them there) and leave only under
            // the far aerial of frame 18; the flight home slows them (tempo), so they are home when the player gets his body
            // R7: a real sprint (5.6 blocks a second): they break cover late in the own-team shot and are home at FLY + 24
            int n = gait(a.position(), way, GAIT_SPRINT), go = Math.max(0, FLY + 24 - CT_HOME - n) + i++ * 4;
            cue(go, a, () -> a.calm().hold(PassFilm.pistolOf(r)).moveAlong(way, n).play("sprint").then("idle"));
        }
        if (alive(crew2)) { busy.add(crew2); crew2.moveTo(floor(262, 176), gait(crew2.position(), List.of(floor(262, 176)), GAIT_WALK)).play("walk").then("kneel_steady"); }
    }

    /** The CTs' way home from the rocks at A back: the gully between the two rock walls, then the open snow to the spawn. */
    static final double[][] CT_WAY = {{245.5, 52, 186}, {241.5, 52, 190}, {239.5, 52, 194.5}, {238, 52, 200}};

    private static PassFilm.Role roleOf(Actor a) {
        for (PassFilm.Role r : PassFilm.CAST) if (r.actor == a) return r;
        return null;
    }

    /** Doubles go the last steps to their places, stand up with the pistol and look where the player looks. At most a walk: nobody glides. */
    private void home() {
        for (PassFilm.Role r : PassFilm.CAST) {
            if (!alive(r.actor) || r.home == null || r.actor.moving()) continue; // the CTs on their way home (ctHome) get there in time
            boolean far = r.actor.position().distanceTo(r.home) > 3; // R7: the last steps walked, a longer way run, both at the real gait
            int ticks = gait(r.actor.position(), List.of(r.home), far ? GAIT_RUN : GAIT_WALK);
            r.actor.hold(PassFilm.pistolOf(r)).moveTo(r.home, ticks).play(far ? "run" : "walk").then("idle");
            r.actor.face(r.yaw);
        }
    }

    // ---------------------------------------------------------------- turns and planned animations

    /** A smooth turn (C9): eased over as many ticks as it needs at about TURN degrees a tick, at least 5. */
    private int turn(Actor a, float yaw) {
        if (a == null) return 0;
        int ticks = Math.max(5, Math.round(Math.abs(Mth.wrapDegrees(yaw - a.getYRot())) / TURN * 1.6F));
        a.face(yaw, ticks);
        return ticks;
    }

    /** True when the actor looks within a few degrees of this place. */
    private static boolean facing(Actor a, Vec3 at, float within) { return Math.abs(Mth.wrapDegrees(PassFilm.yaw(a.position(), at) - a.getYRot())) <= within; }

    /** The right hand of a standing actor, up by the shoulder (the flare). */
    private static Vec3 hand(Actor a) {
        double r = Math.toRadians(a.getYRot());
        Vec3 front = new Vec3(-Math.sin(r), 0, Math.cos(r)), left = new Vec3(Math.cos(r), 0, Math.sin(r));
        return a.position().add(0, 1.45, 0).add(left.scale(-0.38)).add(front.scale(0.2));
    }

    /** Before a scripted kill: the shooter comes up and turns to his target 14 ticks ahead, so he never fires where he does not look (C1, C5). */
    private void ready(Actor shooter, Actor target) {
        if (!alive(shooter) || !alive(target)) return;
        busy.add(shooter);
        shooter.play("stand_aim");
        turn(shooter, PassFilm.yaw(shooter.position(), target.position()));
        cue(30, shooter, () -> { if (!fixed.contains(shooter)) { busy.remove(shooter); shooter.play("kneel_aim"); } });
    }

    /** Actors a scripted beat keeps for good (snipers on their scopes, the RPGs, the scouts): ready() does not give them back to the fight. */
    private final Set<Actor> fixed = new HashSet<>();

    // ---------------------------------------------------------------- the fight: nobody waits for the camera

    /** The next small action of each NPC, on its own clock: separate people, never in step. */
    private final java.util.Map<Actor, Integer> nextIdle = new java.util.HashMap<>();

    /** Idle life between bursts, always with a reason: small aim shifts at the enemy side, a reload, a look over the cover; nobody turns away (C7). */
    private void idle(int c) {
        if (c < 10 || c >= FLY - 40 || c >= SLOW_FROM && c < SLOW_TO) return;
        for (Actor a : all) {
            if (!alive(a) || busy.contains(a) || a.isPassenger() || a.moving()) continue;
            Integer at = nextIdle.get(a);
            if (at == null) { nextIdle.merge(a, c + 5 + Math.floorMod(a.getId() * 37, 70), (o, n) -> n); continue; }
            if (c < at) continue;
            nextIdle.merge(a, c + 26 + rng.nextInt(60), (o, n) -> n);
            switch (rng.nextInt(5)) {
                case 0 -> a.play("peek");
                case 1 -> a.play("peek");
                case 2 -> { a.play("nod"); PassFilm.gun(a, "reload_tactical", 40, false); }
                case 3 -> { if (Math.abs(a.getYRot() - a.yBodyRot) < 1) turn(a, a.getYRot() + (rng.nextBoolean() ? 6 : -6)); } // a small aim shift
                default -> a.play("nod");
            }
        }
    }

    /** Each shooter's own clock (C4, C8): {next tick, rounds left in the burst}. */
    private final Map<Actor, int[]> clocks = new HashMap<>();
    private final Map<Actor, Actor> targets = new HashMap<>();

    /**
     * The exchange of fire (C1, C4, C5, C8): every living shooter fires bursts of 2-4 rounds at an enemy he can see from standing (a block ray),
     * comes up out of cover for it, turns to him first and fires only when he faces him; between bursts he goes down again, now and then moves a
     * step. Nobody fires at nothing. Slow motion: one burst at a time, slower.
     */
    private void fight(int c) {
        boolean on = c > F05 && c < GUN_KILL + 20 || c >= F14 && c < F15 + 20;
        if (!on) return;
        boolean slow = c >= SLOW_FROM && c < SLOW_TO;
        for (List<Actor> side : List.of(tFire, ctFire)) for (Actor a : List.copyOf(side)) {
            if (!alive(a) || busy.contains(a) || a.isPassenger() || a.moving()) continue;
            int[] k = clocks.computeIfAbsent(a, x -> new int[]{c + 4 + rng.nextInt(40), 2 + rng.nextInt(3)});
            if (c < k[0]) continue;
            Actor b = targets.get(a);
            if (!alive(b) || !seen(a, b)) {
                b = enemy(a, side == tFire ? ctFire : tFire);
                if (b == null) { targets.remove(a); k[0] = c + 20 + rng.nextInt(30); continue; } // nothing to see: he stays down
                targets.merge(a, b, (was, now) -> now);
                a.play("stand_aim");                                         // up out of cover
                k[0] = c + turn(a, PassFilm.yaw(a.position(), b.position())) + 2;
                continue;
            }
            Vec3 aim = b.position().add(rng.nextGaussian() * 0.25, 0.9 + rng.nextDouble() * 0.6, rng.nextGaussian() * 0.25);
            if (!facing(a, aim, 8)) { k[0] = c + turn(a, PassFilm.yaw(a.position(), aim)) + 1; continue; }
            fire(a, aim, true); // R6: every shot is heard (TaCZ shoot_3p at the shooter)
            PassFilm.fx(new BlockParticleOption(ParticleTypes.BLOCK, Blocks.SNOW_BLOCK.defaultBlockState()), aim.add(0, -0.6, 0), 4, 0.15, 0.1);
            if (--k[1] > 0) { k[0] = c + (slow ? 12 : 3 + rng.nextInt(3)); continue; }
            k[1] = 2 + rng.nextInt(3);
            k[0] = c + (slow ? 60 : 24 + rng.nextInt(40));
            targets.remove(a);
            Actor me = a;
            boolean up = rng.nextInt(3) == 0, right = rng.nextBoolean();
            cue(4 + rng.nextInt(5), a, () -> { if (!busy.contains(me)) me.play(up ? (right ? "aim_shift_r>stand_aim" : "aim_shift_l>stand_aim") : "kneel_aim"); }); // a step aside, or down
            if (!up) cue(22 + rng.nextInt(10), a, () -> { if (!busy.contains(me) && !targets.containsKey(me)) me.play("aim_shift_kneel>kneel_aim"); }); // a lean out and back
            if (rng.nextInt(4) == 0) sidestep(a);
        }
    }

    /** The nearest living enemy he can see from standing (within 110 blocks). */
    private Actor enemy(Actor a, List<Actor> them) {
        Actor best = null;
        double d = 110 * 110;
        for (Actor b : them) {
            if (!alive(b) || b.isPassenger()) continue;
            double e = a.distanceToSqr(b);
            if (e < d && seen(a, b)) { d = e; best = b; }
        }
        return best;
    }

    /** A clear block line from a's standing eye to b's chest. */
    private static boolean seen(Actor a, Actor b) {
        Vec3 from = a.position().add(0, 1.55, 0), to = b.position().add(0, 1.1, 0);
        var hit = PassFilm.level.clip(new net.minecraft.world.level.ClipContext(from, to, net.minecraft.world.level.ClipContext.Block.COLLIDER,
                net.minecraft.world.level.ClipContext.Fluid.NONE, net.minecraft.world.phys.shapes.CollisionContext.empty()));
        return hit.getType() == net.minecraft.world.phys.HitResult.Type.MISS || hit.getLocation().distanceToSqr(to) < 0.8;
    }

    /** A step to the side in cover, on the same floor (C8). */
    private void sidestep(Actor a) {
        Vec3 l = a.position().subtract(at(0, 0, 0));
        double r = Math.toRadians(a.getYRot()), side = rng.nextBoolean() ? 1.2 : -1.2;
        double x = l.x + Math.cos(r) * side, z = l.z + Math.sin(r) * side, y = PassFilm.ground(x, l.y + 1.5, z);
        if (Math.abs(y - a.getY()) > 0.6) return;
        Vec3 to = new Vec3(at(x, 0, z).x, y, at(x, 0, z).z);
        float yaw = a.getYRot();
        a.moveTo(to, 20).play("walk").then("kneel_aim"); // R7: 1.2 blocks at the walk's 1.23 blocks a second
        cue(22, a, () -> turn(a, yaw));
    }

    private Actor pick(List<Actor> from, boolean shooter) {
        List<Actor> ok = new ArrayList<>();
        for (Actor a : from) if (alive(a) && !a.isPassenger() && (!shooter || !busy.contains(a))) ok.add(a);
        return ok.isEmpty() ? null : ok.get(rng.nextInt(ok.size()));
    }

    private static Vec3 muzzle(Actor a) {
        double r = Math.toRadians(a.getYRot());
        return a.position().add(0, 1.35, 0).add(new Vec3(-Math.sin(r), 0, Math.cos(r)).scale(0.9));
    }

    /** One shot from a at a place he faces: flash, tracer, sound (heard from the camera). Turns him first if he is far off (scripted beats). */
    private void fire(Actor a, Vec3 at, boolean sound) {
        if (!alive(a)) return;
        if (!facing(a, at, 20)) a.turn(PassFilm.yaw(a.position(), at)); // ponytail: a late scripted shot snaps the last bit; ready() avoids it
        Vec3 m = muzzle(a);
        round(m, at);
        flash(m, at.subtract(m), a.getMainHandItem().isEmpty() ? 1 : 1.6F);
        PassFilm.gun(a, sound ? "shoot_3p" : "", 160, true); // the gun pack's own shot and TaCZ's flash (PassGunsClient)
        a.play("recoil");
    }

    /** A kill on camera: a fires at b's chest, b falls. */
    private void shoot(Actor a, Actor b, boolean sound) {
        if (!alive(b)) return;
        if (alive(a)) fire(a, b.position().add(0, 1.3, 0), sound);
        PassFilm.fx(ParticleTypes.CRIT, b.position().add(0, 1.3, 0), 8, 0.2, 0.2);
        die(b);
    }

    /** A mountain sniper: the crack in the ears, a big flash, the victim falls. */
    private void snipe(Actor sniper, Actor b) {
        if (!alive(b)) return;
        Vec3 m = muzzle(sniper), at = b.getEyePosition();
        if (!facing(sniper, at, 20)) sniper.face(PassFilm.yaw(sniper.position(), at));
        round(m, at);
        flash(m, at.subtract(m), 4);
        PassFilm.gun(sniper, "shoot_3p", 400, true);
        sniper.play("recoil");
        PassFilm.sound("pass_bullet", at);
        die(b);
    }

    private static void flash(Vec3 at, Vec3 dir, float size) {
        McvFog.Tracer t = MuzzleFlash.flash(at, dir, size);
        for (ServerPlayer p : PassFilm.viewers()) PacketDistributor.sendToPlayer(p, t);
    }

    /** A flying round (PassGuns: our own bullet with its tracer), 25 blocks a tick. */
    private static void round(Vec3 from, Vec3 to) { PassGuns.round(PassFilm.level, from, to, Math.max(1, (int) Math.ceil(from.distanceTo(to) / 25))); }

    static void tracer(Vec3 from, Vec3 to) {
        McvFog.Tracer t = new McvFog.Tracer(from.toVector3f(), to.toVector3f(), false, false); // the visible streak
        for (ServerPlayer p : PassFilm.viewers()) PacketDistributor.sendToPlayer(p, t);
    }

    /** Black smoke of an impact (PassSmoke): thick, gone at the end of the film. */
    private void smoke(Vec3 at, float radius, int ticks) { PassSmoke.cloud(server(), at, radius, Math.min(ticks, END + 40)); }

    /** A missile off the jet: it leaves with the jet's speed, climbs a little and dives onto its target at an angle (cubic curve). */
    private void missile(String hardpoint, Vec3 to, int from, int hit) {
        if (jet != null) jet.play("missile_release");
        Vec3 v = jetSpeed.lengthSqr() > 0.01 ? jetSpeed : new Vec3(2, 0, 0);
        Vec3 a = hardpoint(hardpoint).add(v).add(0, -0.6, 0); // where the rail is next tick, under the wing (V3)
        shells.add(new Shell(a, to, from + 1, hit).model(Vehicle.Type.JET_MISSILE.id).curve(v, 12));
        PassFilm.sound("pass_missile", 0, false, 3);
    }

    /** A cluster impact: a ring of blasts over a few ticks, black smoke that stays for the rest of the film. */
    private void cluster(Vec3 at, float radius) { // no fire here: these hits are on rock that falls away (a flame would float)
        boom(at, 3F, 30);
        blast(at, 9);
        PassFilm.sound("pass_blast", 0, false, 3);
        PassFilm.sound("ult_impact", at);
        PassFilm.sound("pass_rumble", 0, false, 3);
        PassFilm.shake(3.6F, 30);
        explode(at, 6);
        for (int i = 0; i < 5; i++) {
            double r = Math.toRadians(i * 72 + rng.nextInt(30)), d = radius * (0.4 + rng.nextDouble() * 0.5);
            Vec3 p = at.add(Math.cos(r) * d, 0.5, Math.sin(r) * d);
            Stage.later(2 + i * 2, () -> { boom(p, 1.8F, 10); blast(p, 5); explode(p, 3); });
        }
        smoke(at.add(0, 2, 0), 12, END + 40);
    }

    /** An RPG-7 shot: TaCZ's rocket in flight with its smoke trail, the gun pack's launch sound and flash, the back blast. */
    private void rocket(Actor a, Vec3 to, int from, int hit, double arc) {
        if (!alive(a)) return;
        if (!facing(a, to, 20)) a.face(PassFilm.yaw(a.position(), to)); // ready beats turn him earlier; this only covers a late call
        Vec3 m = muzzle(a), back = a.getLookAngle().scale(-1.6);
        // the projectile model points along its flight (C3: no sideways item); arc 0 = a straight line
        shells.add(new Shell(m, to, from, hit).model(Vehicle.Type.RPG_ROCKET.id).arc(arc).trail(ParticleTypes.CAMPFIRE_COSY_SMOKE, 2));
        PassFilm.gun(a, "shoot_3p", 220, true);
        a.play("recoil");
        // F2: TaCZ draws the warhead on the tube after the shot; he lowers the spent tube and takes his rifle, so the loaded look never shows
        cue(8, a, () -> a.play("kneel_aim"));
        cue(12, a, () -> a.hold(PassFilm.gun(AK)));
        PassFilm.fx(ParticleTypes.CAMPFIRE_COSY_SMOKE, a.getEyePosition().add(back), 16, 0.5, 0.03);
        PassFilm.fx(ParticleTypes.POOF, a.getEyePosition().add(back), 14, 0.4, 0.08);
    }

    /** The rocket's hit: the mod's artillery blast and debris, Explosive Enhancement's explosion, a felt shake, the blast in the ears. */
    private void impact(Vec3 at, int size, float shake) { // F6 fire only on ground that stays: the wrecks burn (tank, carrier), the bridge and slide hits fall away
        boom(at, size * 0.45F, size * 2);
        blast(at, size);
        explode(at, size);
        PassFilm.sound("pass_blast", 0, false, 3);
        PassFilm.sound("ult_impact", at);
        PassFilm.shake(shake, 22);
        PassFilm.fx(new BlockParticleOption(ParticleTypes.BLOCK, Blocks.ANDESITE.defaultBlockState()), at, size * 12, size * 0.5, 0.5);
    }

    /** The picture of a vanilla explosion (Explosive Enhancement draws its own), no blocks and no damage; the sound is vanilla's. */
    static void explode(Vec3 at, float power) {
        var packet = new net.minecraft.network.protocol.game.ClientboundExplodePacket(at.x, at.y, at.z, power, List.of(), null,
                net.minecraft.world.level.Explosion.BlockInteraction.KEEP, ParticleTypes.EXPLOSION, ParticleTypes.EXPLOSION_EMITTER,
                net.minecraft.sounds.SoundEvents.GENERIC_EXPLODE);
        for (ServerPlayer p : PassFilm.viewers()) p.connection.send(packet);
    }

    /** A TaCZ round as an item (tacz:ammo with its AmmoId) for item displays. */
    static String ammo(String id) {
        return "{id:\"tacz:ammo\",count:1,components:{\"minecraft:custom_data\":{AmmoId:\"" + id + "\"}}}";
    }

    static void boom(Vec3 at, float size, int smoke) {
        PassFilm.fx(size >= 2 ? ParticleTypes.EXPLOSION_EMITTER : ParticleTypes.EXPLOSION, at, Math.max(1, (int) size), size * 0.6, 0);
        PassFilm.fx(ParticleTypes.FLAME, at, smoke * 2, size * 0.7, 0.08);
        PassFilm.fx(ParticleTypes.LARGE_SMOKE, at, smoke * 3, size, 0.04);
        PassFilm.fx(new BlockParticleOption(ParticleTypes.BLOCK, Blocks.SNOW_BLOCK.defaultBlockState()), at, smoke * 4, size, 0.4);
    }

    /** The mod's own explosion (the artillery impact of the ultimates: fireball, debris, flash). size: radius. b 1: no ear ring (the film has many). */
    static void blast(Vec3 at, int size) {
        Ultimate.Fx fx = new Ultimate.Fx(Ultimate.ARTILLERY, Ultimate.FX_HIT, Ultimate.FX_TEST, at.x, at.y, at.z, size, 1);
        for (ServerPlayer p : PassFilm.viewers()) PacketDistributor.sendToPlayer(p, fx);
    }

    private void dust(double x0, double x1, double z0, double z1, int n) {
        for (int i = 0; i < n; i++) {
            Vec3 at = top(Mth.lerp(rng.nextDouble(), x0, x1), Mth.lerp(rng.nextDouble(), z0, z1)).add(0, 2 + rng.nextDouble() * 6, 0);
            PassFilm.fx(new BlockParticleOption(ParticleTypes.FALLING_DUST, Blocks.STONE.defaultBlockState()), at, 8, 2, 0);
            PassFilm.fx(ParticleTypes.POOF, at, 4, 2, 0.05);
        }
        if (rng.nextInt(3) == 0) PassFilm.sound("pass_gravel", top(Mth.lerp(rng.nextDouble(), x0, x1), Mth.lerp(rng.nextDouble(), z0, z1)));
    }

    // ---------------------------------------------------------------- falling rock (ambush.bin groups of pass_film_blocks.py)

    private final Map<String, List<long[]>> sorted = new HashMap<>();

    /** One group of the ambush back to the state as played, in slices (part of n), bottom up. */
    private void reveal(String group, int part, int parts) {
        List<long[]> cells = sorted.computeIfAbsent(group, g -> {
            List<long[]> l = new ArrayList<>(PassFilm.ambush().groups().getOrDefault(g, List.of()));
            l.sort(java.util.Comparator.comparingInt(c -> BlockPos.getY(c[0])));
            return l;
        });
        List<Long> slice = new ArrayList<>();
        for (int i = cells.size() * part / parts, to = cells.size() * (part + 1) / parts; i < to; i++) slice.add(local(cells.get(i)[0]).asLong());
        PassFilm.undo(slice);
    }

    /** Cells of groups to the played state, chosen by their state before (solid: the rock that goes; air: the pile that comes; logs: the props). */
    private void reveal(List<String> groups, java.util.function.Predicate<BlockState> before) {
        var a = PassFilm.ambush();
        List<Long> slice = new ArrayList<>();
        for (String g : groups) for (long[] c : a.groups().getOrDefault(g, List.of())) if (before.test(a.palette().get((int) c[1]))) slice.add(local(c[0]).asLong());
        PassFilm.undo(slice);
    }

    private static boolean prop(BlockState s) { return BuiltInRegistries.BLOCK.getKey(s.getBlock()).getPath().contains("log"); }

    /** Frame 5: the RPG takes the props, the bridge sags; at DROP the whole rock falls as one mass (block displays) onto cargo1; at PILE it lies. */
    private void bridge(int c) {
        List<String> west = List.of("west_arch");
        if (c == PROPS) reveal(west, PassIntro::prop);
        if (c > PROPS && c < DROP && c % 3 == 0) {
            dust(196, 214, 168, 184, 2);
            PassFilm.fx(new BlockParticleOption(ParticleTypes.FALLING_DUST, Blocks.STONE.defaultBlockState()), w(PROPS_AT).add(0, 8, -4), 30, 5, 0);
        }
        if (c == DROP) {
            fall(west, 1.0, 150); // R4/R16: lands about CRUSH + 4, inside the ENTRANCE shot
            reveal(west, s -> !s.isAir() && !prop(s));
            PassFilm.sound("pass_rumble", 0, false, 3);
            PassFilm.shake(0.8F, 30);
        }
        if (c == CRUSH) { PassFilm.sound("pass_blast", 0, false, 3); PassFilm.sound("pass_metal_hit", cargoAt(cargo1, WRECK_CARGO1)); PassFilm.shake(1.3F, 24); }
        if (c == PILE) {
            reveal(west, BlockState::isAir);
            PassFilm.sound("pass_gravel", w(PROPS_AT));
        }
        if (c > CRUSH && c < PILE + 40 && c % 2 == 0) dust(190, 220, 165, 185, 3);
        if (c == PILE + 12) clearPieces();
    }

    /** Frame 13: missile 1 takes the central pillar; pillar and both spans fall at once as one mass, the rubble lies in the Ford. */
    private void viaduct(int c) {
        List<String> bridge = List.of("pillar_hi", "pillar_lo", "deck_mid", "span_n", "span_s", "chains");
        if (c == IMPACT) {
            fall(bridge, 0.15, 220);
            reveal(bridge, s -> !s.isAir());
            PassFilm.sound("pass_metal_hit", w(new double[]{285, 80, 214}));
        }
        if (c == IMPACT + 24) {
            reveal(List.of("land"), s -> true);
            PassFilm.sound("pass_blast", 0, false, 3);
            PassFilm.shake(1.1F, 20);
        }
        if (c > IMPACT && c < IMPACT + 50 && c % 2 == 0) dust(276, 296, 196, 232, 3);
        if (c == IMPACT + 34) clearPieces();
    }

    private void clearPieces() {
        for (Piece p : pieces) p.e.discard();
        pieces.clear();
    }

    /** Block displays (3 x 3 x 3 blocks each, every third cell of the solid rock) that fall together with a start speed down; each stops on the
     * top of the pile of its column (cells that are air before and solid after), else on the ground. */
    private void fall(List<String> groups, double push, int budget) {
        var a = PassFilm.ambush();
        Map<Long, Integer> pile = new HashMap<>(), low = new HashMap<>();
        Map<Long, List<Long>> under = new HashMap<>(); // R4: the pile cells of each column, shown when a piece lands on them
        List<long[]> solid = new ArrayList<>();
        for (String g : groups.contains("west_arch") ? groups : List.of("land")) for (long[] c : a.groups().getOrDefault(g, List.of())) {
            BlockPos l = BlockPos.of(c[0]);
            if (a.palette().get((int) c[1]).isAir()) {
                pile.merge(BlockPos.asLong(l.getX(), 0, l.getZ()), l.getY(), Math::max);
                under.computeIfAbsent(BlockPos.asLong(l.getX(), 0, l.getZ()), k -> new ArrayList<>()).add(local(c[0]).asLong());
            }
        }
        for (String g : groups) for (long[] c : a.groups().getOrDefault(g, List.of())) {
            BlockPos l = BlockPos.of(c[0]);
            BlockState s = a.palette().get((int) c[1]);
            if (s.isAir() || prop(s)) continue;
            low.merge(BlockPos.asLong(l.getX(), 0, l.getZ()), l.getY(), Math::min);
            if (Math.floorMod(l.getX(), 3) == 0 && Math.floorMod(l.getY(), 3) == 0 && Math.floorMod(l.getZ(), 3) == 0) solid.add(c);
        }
        int every = Math.max(1, (solid.size() + budget - 1) / budget), n = 0;
        for (long[] c : solid) {
            if (n++ % every != 0) continue;
            BlockPos l = BlockPos.of(c[0]);
            long col = BlockPos.asLong(l.getX(), 0, l.getZ());
            Integer top = pile.get(col);
            double floor = top != null ? at(0, top + 1, 0).y : PassFilm.ground(l.getX() + 0.5, low.getOrDefault(col, l.getY()) - 1, l.getZ() + 0.5);
            Vec3 at = at(l.getX() - 1, l.getY() - 1, l.getZ() - 1);
            String snbt = "{block_state:{Name:\"" + BuiltInRegistries.BLOCK.getKey(a.palette().get((int) c[1]).getBlock()) + "\"},teleport_duration:1,"
                    + "transformation:{left_rotation:[0f,0f,0f,1f],right_rotation:[0f,0f,0f,1f],translation:[0f,0f,0f],scale:[3f,3f,3f]}}";
            Entity e = PassFilm.prop("block_display", snbt, at, 0, 0);
            List<Long> cells = new ArrayList<>();
            for (int dx = -1; dx <= 1; dx++) for (int dz = -1; dz <= 1; dz++) cells.addAll(under.getOrDefault(BlockPos.asLong(l.getX() + dx, 0, l.getZ() + dz), List.of()));
            if (e != null) pieces.add(new Piece(e, floor - 1, push, cells));
        }
    }

    /** A falling piece: gravity from its start speed until it lies on its floor, then it waits there until the blocks take over. */
    private static final class Piece {
        final Entity e;
        final double floor;
        final List<Long> pile;
        double vy;

        Piece(Entity e, double floor, double push, List<Long> pile) {
            this.e = e;
            this.floor = floor;
            this.pile = pile;
            vy = push;
        }

        boolean tick(int c) {
            if (e.isRemoved()) return true;
            if (vy == 0) return false;
            vy = Math.min(vy + 0.07, 2.2);
            Vec3 p = e.position().add(0, -vy, 0);
            if (p.y <= floor) {
                p = new Vec3(p.x, floor, p.z);
                vy = 0;
                PassFilm.fx(ParticleTypes.POOF, p.add(1.5, 1, 1.5), 4, 0.8, 0.03);
                if (!pile.isEmpty()) PassFilm.undo(pile); // R4: the pile under it is there the moment it lands (no piece hangs over air)
            }
            e.moveTo(p.x, p.y, p.z, e.getYRot(), e.getXRot());
            return false;
        }
    }

    // ---------------------------------------------------------------- flying things

    /** The real grenade of the pack (id lrtactical:m67 still to be checked in game). */
    static final String GRENADE_ITEM = "{id:\"lrtactical:throwable\",count:1,components:{\"minecraft:custom_data\":{ThrowableId:\"lrtactical:m67\"}}}";

    /** A rocket, missile, flare, grenade or bullet from a to b between two ticks. model: a projectile vehicle (pass_rpg_rocket, pass_jet_missile,
     * pass_flare: their client draws the smoke trail); else an item display (item: SNBT of the item). */
    static final class Shell {
        final Vec3 a, b;
        final int from, to;
        double arc;
        boolean fast, flare, slowing;
        String model, item = "{id:\"minecraft:iron_nugget\",count:1}";
        float scale = 0.8F;
        net.minecraft.core.particles.ParticleOptions trail;
        int trailCount;
        Vec3 via, c1, c2;
        Entity e;

        Shell(Vec3 a, Vec3 b, int from, int to) {
            this.a = a;
            this.b = b;
            this.from = from;
            this.to = Math.max(from + 1, to);
        }

        /** Climbs, then dips onto b (h blocks over the straight line at the middle). */
        Shell arc(double h) { arc = h; return this; }

        Shell fast() { fast = true; return this; }

        /** Slows down like a camera shot eases (u(2-u)): the bullet camera keeps it in the middle (R5). */
        Shell easeOut() { slowing = true; return this; }

        Shell flare() { flare = true; return this; }

        /** Nothing to see: an empty item display as the carrier of a camera (the bullet: PassGuns draws the round). */
        Shell hidden() { item = null; return this; }

        Shell model(String id) { model = id; return this; }

        /** Leaves with this speed (blocks per tick, e.g. the jet's) and curves onto b: a quadratic curve with that start tangent. */
        Shell leave(Vec3 speed) {
            Vec3 flat = new Vec3(speed.x, 0, speed.z), toB = new Vec3(b.x - a.x, 0, b.z - a.z);
            Vec3 dir = flat.lengthSqr() > 1e-4 ? flat.normalize() : toB.normalize();
            via = a.add(dir.scale(Math.max(8, toB.length() * 0.6)));
            return this;
        }

        /** Cubic curve: leaves with speed v (blocks per tick), sinks a little off the rail, comes down onto b at an angle from climb blocks above. */
        Shell curve(Vec3 v, double climb) {
            int n = to - from;
            c1 = a.add(v.scale(n / 3.0)).add(0, -2, 0); // drops off the rail first, then dives on (never up through the wing)
            Vec3 back = new Vec3(a.x - b.x, 0, a.z - b.z);
            back = back.lengthSqr() > 1e-4 ? back.normalize() : Vec3.ZERO;
            c2 = b.add(back.scale(climb * 1.2)).add(0, climb, 0);
            return this;
        }

        Shell item(String snbt) { item = snbt; return this; }

        Shell size(float s) { scale = s; return this; }

        /** Particles left behind every tick (rocket smoke, the flare's fire, the bullet's wake). */
        Shell trail(net.minecraft.core.particles.ParticleOptions p, int n) { trail = p; trailCount = n; return this; }

        Vec3 at(float u) {
            if (c1 != null) {
                float v = 1 - u;
                return a.scale(v * v * v).add(c1.scale(3 * v * v * u)).add(c2.scale(3 * v * u * u)).add(b.scale(u * u * u));
            }
            if (via != null) return a.scale((1 - u) * (1 - u)).add(via.scale(2 * u * (1 - u))).add(b.scale(u * u));
            float s = fast ? u * u : slowing ? u * (2 - u) : u;
            return a.lerp(b, s).add(0, arc * 4 * s * (1 - s), 0);
        }

        /** True: done (removed). */
        boolean tick(int c) {
            if (c < from) return false;
            float u = Mth.clamp((c - from) / (float) (to - from), 0, 1);
            Vec3 p = at(u), next = at(Math.min(1, u + 0.05F));
            if (next.distanceToSqr(p) < 1e-6) next = p.add(b.subtract(a).normalize().scale(0.1));
            float yaw = PassFilm.yaw(p, next), pitch = (float) -Math.toDegrees(Math.atan2(next.y - p.y, Math.hypot(next.x - p.x, next.z - p.z)));
            if (e == null && model != null) e = PassFilm.vehicle(model, p, yaw);
            if (e == null) {
                e = PassFilm.prop("item_display", "{" + (item == null ? "" : "item:" + item + ",") + "teleport_duration:1,transformation:{left_rotation:[0f,0f,0f,1f],right_rotation:[0f,0f,0f,1f],translation:[0f,0f,0f],scale:[" + scale + "f," + scale + "f," + scale + "f]}}", p, yaw, pitch);
                model = null;
            } else if (e instanceof Vehicle v) v.put(p, yaw, pitch);
            else e.moveTo(p.x, p.y, p.z, yaw, pitch);
            if (e == null && item != null) PassFilm.fx(ParticleTypes.SMOKE, p, 3, 0.05, 0.01); // nothing to show: at least the trail
            if (trail != null) PassFilm.fx(trail, p, trailCount, 0.06, 0.005);
            if (flare && c >= to - 2) PassFilm.fx(ParticleTypes.FLAME, p, 30, 0.6, 0.02);
            if (u < 1) return false;
            if (e != null) e.discard();
            return true;
        }
    }

    // ---------------------------------------------------------------- end

    /**
     * The map as played after the film: vehicles parked (old ones of map 2 go first), every body of GROUND_BODY lying, the wrecks smoking.
     * Also from PassFilm.watch when a match runs without them (after a restart): bodies and plumes skip the ones that are there already.
     */
    static void playState() {
        MinecraftServer server = PassFilm.level.getServer();
        PassFilm.unparkAll(server);
        List<Vehicle> park = new ArrayList<>();
        park.add(PassFilm.vehicle(Vehicle.Type.MLRS.id, on(GROUND_MLRS), YAW_MLRS));
        park.add(PassFilm.vehicle(Vehicle.Type.TANK_WRECK.id, on(GROUND_TANK), YAW_ROAD));
        park.add(PassFilm.vehicle(Vehicle.Type.CARGO.id, on(GROUND_CARGO1), YAW_ROAD));
        park.add(PassFilm.vehicle(Vehicle.Type.CARGO_WRECK.id, on(GROUND_CARGO2), YAW_CARGO2));
        park.add(PassFilm.vehicle(Vehicle.Type.CARGO.id, on(GROUND_CARGO3), YAW_CARGO3));
        park.add(PassFilm.vehicle(Vehicle.Type.CARGO_WRECK.id, w(WRECK_CARGO1), YAW_ROAD));
        PassFilm.park(park.stream().filter(v -> v != null).toList());
        for (int i = 0; i < GROUND_BODY.length; i++)
            PassBodies.lay(PassFilm.level, on(GROUND_BODY[i]), YAW_BODY[i], SKINS[BODY_SKIN[i]], PassFilm.gun(BODY_GUN[i]));
        PassSmoke.wreck(server, w(SMOKE_TANK), 2);
        PassSmoke.wreck(server, w(SMOKE_CARRIER), 1);
        PassSmoke.fire(server, w(SMOKE_TANK), 2.5F, 0); // the wrecks burn on (F6); same places as in the film, so a second call is skipped
        PassSmoke.fire(server, w(SMOKE_CARRIER), 2F, 0);
    }

    /** End, skip, pause: the play state (vehicles, bodies, wreck smoke), the ambush and the fallen viaduct are back. Match stop: only the blocks. */
    @Override
    public void done(boolean whole) {
        MinecraftServer server = PassFilm.level.getServer();
        prepared = false;
        PassFilm.undoAll();
        shells.clear();
        pieces.clear(); // their displays are props: PassFilm.clearProps takes them
        sorted.clear();
        MapWeather.film(server, false);
        PassSmoke.clearFilm(server); // impact clouds go, the wreck plumes stay
        if (whole) playState();
        else {
            PassBodies.clearAll(server);
            PassSmoke.clearAll(server);
        }
        tank = mlrs = cargo1 = cargo2 = jet = null;
        for (List<Actor> l : List.of(riders, inside, cargo1Crew, scouts, all, ctFire, tFire)) l.clear();
        java.util.Arrays.fill(victims, null);
        dead.clear();
        busy.clear();
        ctRoles.clear();
        tRoles.clear();
        p1 = p2 = tail = npc3 = crew1 = crew2 = tc1 = tc2 = msn1 = msn2 = pulpit = rpgFront = rear = alt = null;
        p2Role = null;
        bullet = null;
        fireFrom = fireDir = null;
    }
}
