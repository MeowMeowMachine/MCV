package mcv.mcvfog.actor;

import com.mojang.authlib.GameProfile;
import com.mojang.logging.LogUtils;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.phys.Vec3;
import org.slf4j.Logger;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;

/**
 * The stage of a cutscene, server side: makes actors and vehicles and takes them all away again. See docs/plan_intro/INTERFACE.md.
 * ponytail: one stage for the whole server, clear() ends everything. Make it an object when two cutscenes must run at once.
 */
public final class Stage {
    private static final Logger LOG = LogUtils.getLogger();
    private static final List<Entity> CAST = new ArrayList<>();
    /** Made in this tick. They go into the world at its end, so the first picture shows them in the pose, the clothes and the seat they got since then. */
    private static final List<Entity> NEW = new ArrayList<>();
    private static final List<Vehicle> PARKED = new ArrayList<>();
    private static final List<Cue> CUES = new ArrayList<>();
    private static int now;

    private record Cue(int at, Runnable what) {}

    /** Double with skin and idle animation, nothing in the hands. */
    public static Actor spawnActor(ServerLevel level, GameProfile who, Vec3 at, float yaw) {
        Actor a = new Actor(Actors.ACTOR.get(), level);
        a.profile(who);
        return add(a.put(at, yaw));
    }

    /** Double of this player with armor and the item in the hand, in the level of the player. */
    public static Actor spawnActor(ServerPlayer who, Vec3 at, float yaw) {
        return spawnActor(who.serverLevel(), who.getGameProfile(), at, yaw).dress(who);
    }

    /** at: on the ground in the middle of the vehicle. */
    public static Vehicle spawnVehicle(Vehicle.Type type, ServerLevel level, Vec3 at, float yaw) {
        return add(new Vehicle(type(type), level, type).put(at, yaw));
    }

    /** Entity type of this kind: mcvfog:<id>. Map 2 kinds included. */
    @SuppressWarnings("unchecked")
    private static EntityType<Vehicle> type(Vehicle.Type kind) {
        return (EntityType<Vehicle>) net.minecraft.core.registries.BuiltInRegistries.ENTITY_TYPE.get(net.minecraft.resources.ResourceLocation.fromNamespaceAndPath("mcvfog", kind.id));
    }

    private static <T extends Entity> T add(T e) {
        CAST.add(e);
        NEW.add(e);
        return e;
    }

    /** A vehicle that stands there with open doors and the engine off until unpark(), clear() leaves it. No collision: put barrier blocks. */
    public static Vehicle park(Vehicle.Type type, ServerLevel level, Vec3 at, float yaw) { return park(spawnVehicle(type, level, at, yaw)); }

    /** Parks a vehicle of the running cutscene where it stands, without a flicker. Call it before clear(). Actors inside get off. */
    public static Vehicle park(Vehicle v) {
        CAST.remove(v);
        v.park();
        if (!PARKED.contains(v)) PARKED.add(v);
        return v;
    }

    /** Takes the parked vehicles away: end of the match. Also done when the server stops. */
    public static void unpark() {
        PARKED.forEach(Entity::discard);
        PARKED.clear();
    }

    /** The parked vehicles now (a parked one that came back with its chunk is a new object). Map 2 films. */
    public static List<Vehicle> parked() { return List.copyOf(PARKED); }

    /** Takes these parked vehicles away, the others stay. Map 2: its wrecks belong to the round, the Duomo vehicles to the match. */
    public static void unpark(java.util.function.Predicate<Vehicle> which) {
        PARKED.removeIf(v -> {
            if (!which.test(v)) return false;
            v.discard();
            return true;
        });
    }

    /** This actor stays when clear() comes: a body of map 2 (PassBodies), which takes care of it from now on. */
    public static Actor keep(Actor a) {
        CAST.remove(a);
        return a;
    }

    /** Takes all actors and vehicles away that are not parked and forgets all cues. Also done when the server stops. */
    public static void clear() {
        CAST.forEach(Entity::discard);
        CAST.clear();
        CUES.clear();
    }

    /** Runs something in so many ticks, unless clear() comes first. */
    public static void later(int ticks, Runnable what) { CUES.add(new Cue(now + ticks, what)); }

    /**
     * An actor gets up, walks to the door, jumps to the ground, runs to the place and goes on with the animation after (for example "kneel_aim").
     * exit: "exit", or "exit_back" on the van. Open the doors before. Returns the ticks until the actor is there.
     */
    public static int getOut(Actor actor, Vehicle from, String exit, Vec3 to, String after) {
        Vec3 ground = from.anchor(exit), door = from.doorway(exit);
        int walk = ticks(actor.position(), door, Actor.WALK * 1.4F), run = ticks(ground, to, Actor.RUN * 1.4F);
        actor.moveTo(door, walk).play("walk");
        later(walk, () -> actor.jump(ground, "run"));
        later(walk + 5, () -> actor.face(Route.yaw(to.subtract(ground)))); // in the air, towards the way on
        later(walk + Route.LANDED, () -> actor.moveTo(to, run).play("run").then(after));
        return walk + Route.LANDED + run;
    }

    /**
     * Same along a way of points (corners stay corners, a straight line between them) with a turn to yaw at its end. Faster than the one above.
     * The first point comes after the ground at the door.
     */
    public static int getOut(Actor actor, Vehicle from, String exit, List<Vec3> way, float yaw, String after) {
        Vec3 ground = from.anchor(exit), door = from.doorway(exit), at = ground;
        List<Vec3> fine = new ArrayList<>(); // a point per block: the curve through them cannot swing out
        double length = 0;
        for (Vec3 to : way) {
            double d = at.distanceTo(to);
            length += d;
            for (int i = 1, n = Math.max(1, (int) Math.ceil(d)); i <= n; i++) fine.add(at.lerp(to, i / (double) n));
            at = to;
        }
        int walk = ticks(actor.position(), door, Actor.WALK * 1.7F), all = walk + Route.JUMP + 1 + Math.max(1, (int) Math.round(length / (Actor.RUN * 1.6) * 20));
        // the landing takes its time, the run makes it up as far as the legs can
        int run = Math.max((int) Math.ceil(length / (Actor.RUN * 1.8) * 20), all - walk - Route.LANDED), there = walk + Route.LANDED + run;
        actor.moveTo(door, walk).play("walk");
        later(walk, () -> actor.jump(ground, "run"));
        if (!fine.isEmpty()) later(walk + 5, () -> actor.face(Route.yaw(fine.get(Math.min(2, fine.size() - 1)).subtract(ground)))); // in the air, towards the way on
        later(walk + Route.LANDED, () -> actor.moveAlong(fine, run).play("run").then(after));
        later(there + 2, () -> actor.face(yaw));
        return there + 2;
    }

    /** Forgets all cues, the actors and vehicles stay: before a cut that puts everybody somewhere else. */
    public static void drop() { CUES.clear(); }

    /** Ticks for a way at this speed in blocks per second. */
    private static int ticks(Vec3 from, Vec3 to, float speed) { return Math.max(1, (int) Math.round(from.distanceTo(to) / speed * 20)); }

    /** Latest living vehicle of this kind, for the test command. */
    static Vehicle vehicle(Vehicle.Type type) {
        Vehicle found = null;
        for (Entity e : CAST) if (e instanceof Vehicle v && v.kind == type && !v.isRemoved()) found = v;
        return found;
    }

    /** Test: comes around a bend, stops in front of the player, six doubles (as many as a side has) get out and kneel in a half circle. */
    static void demo(ServerPlayer p, Vehicle.Type type) {
        clear();
        if (type.projectile()) {
            shoot(p, type);
            return;
        }
        float look = p.getYRot();
        Vec3 front = Vec3.directionFromRotation(0, look), right = Vec3.directionFromRotation(0, look + 90), me = p.position();
        List<Vec3> path = new ArrayList<>();
        // from far on the left in a bend to the place 10 blocks in front; there it stands across the view
        for (double[] q : new double[][]{{34, -22}, {26, -20}, {18, -16}, {12, -9}, {10, -1}}) path.add(me.add(front.scale(q[0])).add(right.scale(q[1])));
        Vehicle v = spawnVehicle(type, p.serverLevel(), path.getFirst(), look).drive(path, 90, false, true);
        List<Actor> crew = new ArrayList<>();
        for (int i : type == Vehicle.Type.TRUCK ? new int[]{6, 12, 5, 11, 4, 10} : new int[]{12, 7, 1, 2, 8, 3}) crew.add(spawnActor(p, v.seat(i), look).stow().ride(v, i)); // nearest to the door
        spawnActor(p, v.seat(13), look).hold(ItemStack.EMPTY).ride(v, 13);
        later(38, () -> v.play("drift_left"));
        later(100, () -> v.play(type == Vehicle.Type.TRUCK ? "doors_open" : "side_door_open"));
        later(112, () -> {
            Vec3 exit = v.anchor("exit"), door = v.doorway("exit");
            crew.sort(Comparator.comparingDouble(a -> a.position().distanceToSqr(door))); // who sits at the door goes first
            Vec3 out = exit.subtract(v.position()).multiply(1, 0, 1).normalize(), side = new Vec3(-out.z, 0, out.x);
            for (int i = 0; i < crew.size(); i++) {
                Actor a = crew.get(i);
                double w = Math.PI * (i + 0.5) / crew.size() - Math.PI / 2;
                Vec3 to = exit.add(out.scale(1 + 5 * Math.cos(w))).add(side.scale(6 * Math.sin(w)));
                later(i * 14, () -> getOut(a, v, "exit", to, "kneel_aim"));
            }
        });
    }

    /** Test of a projectile: flies past 8 blocks in front, from 40 blocks left to 40 right in 3 s, on a flat arc (nose up, then down). */
    private static void shoot(ServerPlayer p, Vehicle.Type type) {
        float look = p.getYRot();
        Vec3 mid = p.getEyePosition().add(Vec3.directionFromRotation(0, look).scale(8)), right = Vec3.directionFromRotation(0, look + 90);
        int ticks = type == Vehicle.Type.FLARE ? 120 : 60;
        java.util.function.IntFunction<Vec3> at = t -> {
            double u = t / (double) ticks;
            return type == Vehicle.Type.FLARE ? mid.add(right.scale(u * 6 - 3)).add(0, 14 * u - 6 * u * u, 0) : mid.add(right.scale(80 * u - 40)).add(0, 6 * u * (1 - u), 0);
        };
        Vehicle v = spawnVehicle(type, p.serverLevel(), at.apply(0), look + 90);
        for (int t = 1; t <= ticks; t++) {
            int now = t;
            later(t, () -> {
                Vec3 a = at.apply(now), d = at.apply(now + 1).subtract(a);
                float yaw = Route.yaw(d);
                v.put(a, Float.isNaN(yaw) ? v.getYRot() : yaw, (float) -Math.toDegrees(Math.atan2(d.y, d.horizontalDistance())));
            });
        }
        later(ticks + 1, v::discard);
    }

    static void tick() {
        now++;
        for (Cue c : List.copyOf(CUES)) {
            if (c.at > now || !CUES.remove(c)) continue; // not yet, or a cue before this one cleared the stage
            try {
                c.what.run();
            } catch (RuntimeException e) {
                LOG.error("mcvfog: cue of a cutscene failed", e); // the show goes on
            }
        }
        CAST.removeIf(Entity::isRemoved);
        // nothing is saved, so a parked vehicle is gone when its chunk was unloaded: put it there again with the chunk
        if (now % 20 == 0) PARKED.replaceAll(v -> {
            ServerLevel level = (ServerLevel) v.level();
            if (!v.isRemoved() || !level.isPositionEntityTicking(v.blockPosition())) return v;
            Vehicle again = new Vehicle(type(v.kind), level, v.kind).like(v);
            NEW.add(again);
            return again;
        });
        for (Entity e : NEW) if (!e.isRemoved()) e.level().addFreshEntity(e);
        NEW.clear();
    }

    private Stage() {}
}
