package mcv.mcvfog.actor;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.mojang.logging.LogUtils;
import net.minecraft.network.syncher.EntityDataAccessor;
import net.minecraft.world.entity.Entity;
import org.slf4j.Logger;
import software.bernie.geckolib.animatable.GeoAnimatable;
import software.bernie.geckolib.animation.AnimationController;
import software.bernie.geckolib.animation.PlayState;
import software.bernie.geckolib.animation.RawAnimation;

import java.io.IOException;
import java.io.InputStreamReader;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayDeque;
import java.util.Deque;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Supplier;
import java.util.function.ToDoubleFunction;

/**
 * Names of all animations and the way they travel: a synced text "81234|wave" = wave, ordered at this game time.
 * The time makes a second play("wave") start again, and who comes later sees only the end of it. What follows is a new order of the server.
 */
final class Anim {
    private static final Logger LOG = LogUtils.getLogger();

    /** Over and over. All others run once. */
    static final Set<String> LOOPS = Set.of("idle", "walk", "run", "sit_bench", "kneel_aim", "kneel_steady", "stand_aim", "lean_table", "pack_bag", "drive", "idle_engine",
            "look_around", "sit_sway_1", "sit_sway_2", "sit_sway_3", "sit_sway_4", "talk",
            "orbit_left", "fire_guns", "sway",   // map 2: AC-130 orbit and guns, parachute
            "dead",                               // map 2 bodies (PassBodies): lying still
            "sprint", "duck_run", "radio_low", "binoculars", // map 2 round 5 (FX)
            "carry_ready", "carry_ready_duck", "carry_ready_idle"); // round 6: two-hand low ready (heli soldiers)

    /** Actor, whole body. */
    static final List<String> BASE = List.of("idle", "walk", "run", "sit_bench", "kneel_aim", "kneel_steady", "stand_aim", "lean_table", "pack_bag", "point_at_map",
            "hand_signal_forward", "wave", "halt_hand", "jump_down", "arms_wide", "salute", "fall_dead", "dead",
            "glock_rack",                         // map 2 intro: chambers the pistol (only as glock_rack_pistol)
            "sprint", "duck_run", "stumble", "throw_flare", "aim_shift_l", "aim_shift_r", "aim_shift_kneel", "radio_low", "binoculars", // round 5 (FX)
            "carry_ready", "carry_ready_duck", "carry_ready_idle");
    /** Actor, small movements of the upper body and head on top of the base. */
    static final List<String> OVERLAY = List.of("look_around", "nod", "sit_sway_1", "sit_sway_2", "sit_sway_3", "sit_sway_4", "recoil", "talk", "peek", "look_down");
    /** Base animations that also exist as name_free: nothing in the hands. Same legs, same length. */
    static final List<String> FREE = List.of("idle", "walk", "run", "sit_bench", "kneel_aim", "stand_aim", "hand_signal_forward", "wave", "halt_hand", "jump_down", "arms_wide", "salute",
            "throw_flare", "radio_low", "binoculars"); // prop poses: the _free copy is the same pose
    /** The same with a pistol in the hand: name_pistol. idle_reach: the hand goes to the thigh. */
    static final List<String> PISTOL = List.of("idle", "walk", "run", "kneel_aim", "stand_aim", "hand_signal_forward", "wave", "halt_hand", "glock_rack");
    /** Vehicle body. */
    static final List<String> BODY = List.of("idle_engine", "drive", "drift", "drift_left", "brake_stop", "hit", "bank_left", "orbit_left", "deploy", "sway", "collapse");
    static final List<String> TRUCK_DOORS = List.of("doors_open", "doors_close");
    static final List<String> TANK_PARTS = List.of("turret_turn_left", "turret_turn_right", "fire");   // map 2 "Pass" vehicles
    static final List<String> MLRS_PARTS = List.of("launcher_raise", "fire_salvo");
    static final List<String> JET_PARTS = List.of("missile_release");
    static final List<String> NO_PARTS = List.of();
    static final List<String> AC130_PARTS = List.of("ramp_open", "fire_guns");
    static final List<String> CHINOOK_PARTS = List.of("ramp_open");
    static final List<String> VAN_DOORS = List.of("side_door_open", "side_door_close", "back_doors_open", "back_doors_close");

    /** Ticks of every animation of a model, from the file in the jar: the server needs them as well. */
    private static final Map<String, Map<String, Integer>> TICKS = new ConcurrentHashMap<>();

    private static int ticks(String model, String name) {
        return TICKS.computeIfAbsent(model, m -> {
            JsonObject all = json("animations/" + m + ".animation.json").getAsJsonObject("animations");
            Map<String, Integer> t = new ConcurrentHashMap<>();
            for (String n : all.keySet()) t.put(n, (int) Math.ceil(all.getAsJsonObject(n).get("animation_length").getAsDouble() * 20));
            return t;
        }).getOrDefault(name, 20);
    }

    static JsonObject json(String path) {
        try (var in = Anim.class.getResourceAsStream("/assets/mcvfog/" + path)) {
            if (in == null) throw new IOException("missing in the jar: " + path);
            return JsonParser.parseReader(new InputStreamReader(in, StandardCharsets.UTF_8)).getAsJsonObject();
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    /** Ticks in which the pose before turns into the new one. The jump must not wait: the actor leaves the ground at tick 5. A death falls at once. */
    private static int blend(String name, int normal) { return name.equals("recoil") ? 1 : name.equals("jump_down") || name.equals("fall_dead") ? 2 : normal; }

    /** Client: this animation was ordered just now, not long before the entity came into sight. */
    static boolean fresh(String order, String name, long time) {
        return name(order).equals(name) && Math.abs(time - Long.parseLong(order.substring(0, order.indexOf('|')))) < 10;
    }

    /** Client: the order with the arms that fit what is in the hand. Changes when the hand changes, then the controller blends over. */
    static String arms(String order, boolean free, boolean reach, boolean pistol) {
        String n = name(order);
        return pistol && PISTOL.contains(n) ? order + "_pistol" : reach && n.equals("idle") ? order + "_reach" : free && FREE.contains(n) ? order + "_free" : order;
    }

    private static String plain(String name) { return name.replaceFirst("_(free|reach|pistol)$", ""); }

    private static String name(String order) { return order.substring(order.indexOf('|') + 1); }

    /** Orders for one controller, server side. */
    static final class Track {
        private final Entity e;
        private final String model;
        private final EntityDataAccessor<String> key;
        private final List<String> known;
        private final int blend;
        private final Deque<String> next = new ArrayDeque<>();
        private int left;

        Track(Entity e, String model, EntityDataAccessor<String> key, List<String> known, int blend) {
            this.e = e;
            this.model = model;
            this.key = key;
            this.known = known;
            this.blend = blend;
        }

        /** chain: one animation or "jump_down>kneel_aim". then: follows on a chain that does not end in a loop, empty: it stays as it ends. */
        void play(String chain, String then) {
            List<String> parts = List.of(chain.split(">"));
            if (!known.containsAll(parts)) {
                LOG.error("mcvfog: unknown animation in '{}', known: {}", chain, known);
                return; // a typo in a cutscene must not stop the server
            }
            next.clear();
            next.addAll(parts);
            if (!then.isEmpty() && !LOOPS.contains(next.getLast())) next.add(then);
            start();
        }

        private void start() {
            String name = next.poll();
            e.getEntityData().set(key, e.level().getGameTime() + "|" + name);
            left = ticks(model, name) + blend(name, blend);
        }

        /** True when the next one of the chain begins. */
        boolean tick() {
            if (next.isEmpty() || --left > 0) return false;
            start();
            return true;
        }

        /** The pose at the end of this animation, without the way there. */
        void end(String name) {
            next.clear();
            e.getEntityData().set(key, e.level().getGameTime() - 10000 + "|" + name);
        }

        void stop() {
            next.clear();
            e.getEntityData().set(key, "");
        }

        /** What it plays when all that is ordered is over. */
        String last() { return next.isEmpty() ? now() : next.getLast(); }

        /** What it plays now, also on the client. Empty: nothing. */
        String now() { return name(e.getEntityData().get(key)); }
    }

    /** Controller that plays the synced order. An empty order stops it, the bones go back to their place. */
    static <T extends Entity & GeoAnimatable> AnimationController<T> controller(T entity, String model, String id, int blend, Supplier<String> order, ToDoubleFunction<String> speed) {
        String[] last = {null};
        RawAnimation[] raw = {null};
        return new AnimationController<>(entity, id, blend, state -> {
            String now = order.get();
            if (!now.equals(last[0])) {
                String name = name(now);
                // a door that moved long ago: its end pose at once
                boolean over = name.contains("door") && entity.level().getGameTime() - Long.parseLong(now.substring(0, now.indexOf('|'))) > ticks(model, name) + 10;
                raw[0] = now.isEmpty() ? null : over ? RawAnimation.begin().thenLoop(name + "_end") : LOOPS.contains(plain(name)) ? RawAnimation.begin().thenLoop(name) : RawAnimation.begin().thenPlayAndHold(name);
                // the very first pose does not grow out of the standing model
                state.getController().transitionLength(last[0] == null || over ? 0 : blend(plain(name), blend));
                state.getController().forceAnimationReset();
                last[0] = now;
            }
            return raw[0] == null ? PlayState.STOP : state.setAndContinue(raw[0]);
        }).setAnimationSpeedHandler(e -> speed.applyAsDouble(plain(name(order.get()))));
    }

    private Anim() {}
}
