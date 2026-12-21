package mcv.mcvfog.actor;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import net.minecraft.core.particles.ParticleTypes;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.network.syncher.EntityDataAccessor;
import net.minecraft.network.syncher.EntityDataSerializers;
import net.minecraft.network.syncher.SynchedEntityData;
import net.minecraft.util.Mth;
import net.minecraft.world.damagesource.DamageSource;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.level.Explosion;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.material.PushReaction;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;
import org.joml.Matrix4f;
import software.bernie.geckolib.animatable.GeoEntity;
import software.bernie.geckolib.animatable.instance.AnimatableInstanceCache;
import software.bernie.geckolib.animation.AnimatableManager;
import software.bernie.geckolib.util.GeckoLibUtil;

import java.util.ArrayDeque;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * SWAT truck or T van for cutscenes. Drives on a given path (no physics, flat roads), actors sit on its seats.
 * Wheels, steering and light bar follow the real movement on the client. Not saved, no collision. Make it with Stage.spawnVehicle.
 */
public final class Vehicle extends Entity implements GeoEntity {
    public enum Type {
        TRUCK("swat_truck", Anim.TRUCK_DOORS), VAN("t_van", Anim.VAN_DOORS),
        TANK("pass_tank", Anim.TANK_PARTS), TANK_WRECK("pass_tank_wreck", Anim.NO_PARTS),
        MLRS("pass_mlrs", Anim.MLRS_PARTS), MLRS_WRECK("pass_mlrs_wreck", Anim.NO_PARTS),
        CARGO("pass_cargo_truck", Anim.TRUCK_DOORS), CARGO_WRECK("pass_cargo_truck_wreck", Anim.NO_PARTS),
        JET("pass_jet", Anim.JET_PARTS), AC130("pass_ac130", Anim.AC130_PARTS), PARACHUTE("pass_parachute", Anim.NO_PARTS),
        CHINOOK("pass_chinook", Anim.CHINOOK_PARTS), // map 2: CT reinforcements ending (tools/mcbuild/actors/chinook.py)
        // projectiles: the film moves them with put(at, yaw, pitch) every tick; the client draws their smoke trail (docs/plan_map2/MODELS_ROCKETS.md)
        RPG_ROCKET("pass_rpg_rocket", Anim.NO_PARTS), JET_MISSILE("pass_jet_missile", Anim.NO_PARTS), MLRS_ROCKET("pass_mlrs_rocket", Anim.NO_PARTS), FLARE("pass_flare", Anim.NO_PARTS),
        BULLET("pass_bullet", Anim.NO_PARTS);   // film rifle round with a tracer (PassGuns.round): no smoke, never a cut however fast

        /** Entity id and name of the geo, texture and animation files. */
        public final String id;
        final List<String> doors;
        private Map<String, Anchor> anchors;
        private List<Anchor> fires;

        Type(String id, List<String> doors) {
            this.id = id;
            this.doors = doors;
        }

        /** Rockets and missiles leave white smoke, the flare sparks and smoke. No shadow, no seats. */
        public boolean projectile() { return id.endsWith("rocket") || id.endsWith("missile") || this == FLARE || this == BULLET; }

        /** Where a burning one burns: bones fire_1, fire_2 ... if the model has them, else three points along the top part of its box. */
        private synchronized List<Anchor> fires() {
            if (fires != null) return fires;
            List<Anchor> own = anchors().entrySet().stream().filter(e -> e.getKey().startsWith("fire_")).map(Map.Entry::getValue).toList();
            if (!own.isEmpty()) return fires = own;
            double[] lo = {1e9, 1e9, 1e9}, hi = {-1e9, -1e9, -1e9};
            for (JsonElement e : Anim.json("geo/" + id + ".geo.json").getAsJsonArray("minecraft:geometry").get(0).getAsJsonObject().getAsJsonArray("bones")) {
                if (!e.getAsJsonObject().has("cubes")) continue;
                for (JsonElement c : e.getAsJsonObject().getAsJsonArray("cubes")) {
                    JsonArray o = c.getAsJsonObject().getAsJsonArray("origin"), z = c.getAsJsonObject().getAsJsonArray("size");
                    for (int i = 0; i < 3; i++) {
                        lo[i] = Math.min(lo[i], o.get(i).getAsDouble());
                        hi[i] = Math.max(hi[i], o.get(i).getAsDouble() + z.get(i).getAsDouble());
                    }
                }
            }
            double x = (lo[0] + hi[0]) / 32, y = (lo[1] + 0.75 * (hi[1] - lo[1])) / 16;
            return fires = List.of(0.3, 0.5, 0.75).stream().map(u -> new Anchor(x, y, -(lo[2] + u * (hi[2] - lo[2])) / 16, 0)).toList();
        }

        /** Bones without cubes of the geo file (it is in the jar, so the server can read it as well). */
        private synchronized Map<String, Anchor> anchors() {
            if (anchors != null) return anchors;
            Map<String, Anchor> m = new HashMap<>();
            for (JsonElement e : Anim.json("geo/" + id + ".geo.json").getAsJsonArray("minecraft:geometry").get(0).getAsJsonObject().getAsJsonArray("bones")) {
                JsonObject b = e.getAsJsonObject();
                if (b.has("cubes")) continue;
                JsonArray p = b.getAsJsonArray("pivot");
                float yaw = b.has("rotation") ? b.getAsJsonArray("rotation").get(1).getAsFloat() : 0;
                // file: pixels, +x is the left side, front is -z
                m.put(b.get("name").getAsString(), new Anchor(p.get(0).getAsDouble() / 16, p.get(1).getAsDouble() / 16, -p.get(2).getAsDouble() / 16, yaw));
            }
            return anchors = m;
        }
    }

    /** Place in the vehicle in blocks, yaw against the vehicle. */
    record Anchor(double left, double up, double front, float yaw) {}

    private static final EntityDataAccessor<String> BODY = SynchedEntityData.defineId(Vehicle.class, EntityDataSerializers.STRING);
    private static final EntityDataAccessor<String> DOORS = SynchedEntityData.defineId(Vehicle.class, EntityDataSerializers.STRING);
    private static final EntityDataAccessor<String> SIDE_DOOR = SynchedEntityData.defineId(Vehicle.class, EntityDataSerializers.STRING);
    private static final EntityDataAccessor<Float> YAW = SynchedEntityData.defineId(Vehicle.class, EntityDataSerializers.FLOAT);
    private static final EntityDataAccessor<Boolean> LIGHTS = SynchedEntityData.defineId(Vehicle.class, EntityDataSerializers.BOOLEAN);
    private static final EntityDataAccessor<Float> PITCH = SynchedEntityData.defineId(Vehicle.class, EntityDataSerializers.FLOAT);
    private static final EntityDataAccessor<Boolean> BURN = SynchedEntityData.defineId(Vehicle.class, EntityDataSerializers.BOOLEAN);
    /** Seat of a model without seats (tank, jet ...): in the middle, the actor is not drawn. */
    static final Anchor HIDDEN = new Anchor(0, 0, 0, 0);

    private final AnimatableInstanceCache cache = GeckoLibUtil.createInstanceCache(this);
    public final Type kind;

    // server
    private final Anim.Track body, doors, sideDoor;
    private Route route;
    private int routeTick;
    private boolean stops;

    // client: the places of the server, one per tick. They come in bunches (0 or 2 in a tick), played as they come a fast jet jitters.
    private final ArrayDeque<double[]> steps = new ArrayDeque<>();
    /** Last place from the server: x, y, z, yaw, pitch. */
    private double[] target;
    private boolean playing, cut;
    private int waited;
    private int still;
    /** Driven way in blocks and steering angle in degrees (right is positive). */
    float way, wayO, steer, steerO;
    /** Movement of the body (roll, dive, slip) against the entity in the last picture, for the actors inside. Blocks, GeckoLib space. */
    final Matrix4f sway = new Matrix4f();

    public Vehicle(EntityType<? extends Vehicle> type, Level level, Type kind) {
        super(type, level);
        this.kind = kind;
        body = new Anim.Track(this, kind.id, BODY, Anim.BODY, 4);
        doors = new Anim.Track(this, kind.id, DOORS, kind.doors, 2);
        sideDoor = new Anim.Track(this, kind.id, SIDE_DOOR, kind.doors, 2);
        noPhysics = true;
        setNoGravity(true);
        noCulling = true;
    }

    @Override
    protected void defineSynchedData(SynchedEntityData.Builder b) {
        b.define(BODY, "0|idle_engine");
        b.define(DOORS, "");
        b.define(SIDE_DOOR, "");
        b.define(YAW, 0F);
        b.define(LIGHTS, true);
        b.define(PITCH, 0F);
        b.define(BURN, false);
    }

    // ---------------------------------------------------------------- orders, server side

    /** Body: idle_engine, drive (loops), drift in a right bend, drift_left in a left one (then drive), brake_stop (then idle_engine). Doors run beside that and stay as they end. */
    public Vehicle play(String name) {
        if (name.contains("door") || name.startsWith("turret") || name.startsWith("launcher") || name.startsWith("ramp")) (name.startsWith("side") ? sideDoor : doors).play(name, "");
        else if (name.startsWith("fire") || name.startsWith("missile")) sideDoor.play(name, "");
        else if (name.equals("bank_left")) body.play(name, "orbit_left");
        else if (name.equals("collapse")) body.play(name, "");
        else body.play(name, Anim.LOOPS.contains(name) ? "" : name.endsWith("stop") || name.equals("hit") ? "idle_engine" : "drive");
        return this;
    }

    /** Even speed over the whole path: for a vehicle that comes into the picture driving and leaves it driving. */
    public Vehicle drive(List<Vec3> path, int ticks) { return drive(path, ticks, false, false); }

    /**
     * Smooth curve through the points at ground height; the first one is the start, put them at similar distances.
     * easeIn: pulls away from standing. easeOut: brakes to a stop, with brake_stop at the end.
     * Plays drive; call play("drift") in the moment the curve begins.
     */
    public Vehicle drive(List<Vec3> path, int ticks, boolean easeIn, boolean easeOut) {
        if (path.isEmpty()) return this;
        Route r = Route.curve(path, ticks, easeIn, easeOut, 1.8);
        float yaw = r.heading().apply(0);
        put(path.getFirst(), Float.isNaN(yaw) ? getYRot() : yaw);
        route = r;
        routeTick = 0;
        stops = easeOut;
        return play("drive");
    }

    /** At once, ends a drive. More than 8 blocks is a hard cut for the watchers. */
    public Vehicle put(Vec3 at, float yaw) { return put(at, yaw, getXRot()); }

    /** Same with the nose up or down (pitch like a player: positive is down). For projectiles: call it every tick, the clients play it smoothly. */
    public Vehicle put(Vec3 at, float yaw, float pitch) {
        route = null;
        setXRot(pitch);
        entityData.set(PITCH, pitch);
        move(at, yaw);
        return this;
    }

    private void move(Vec3 at, float yaw) {
        setPos(at);
        setYRot(yaw);
        entityData.set(YAW, yaw);
        getPassengers().forEach(this::positionRider);
    }

    /** Flames and black smoke from the fire points of the model (fire_N bones, or three along its top); clients only, no sound. */
    public Vehicle burn(boolean on) {
        entityData.set(BURN, on);
        return this;
    }

    /** Blinking light bar of the truck. On at the start. */
    public Vehicle lights(boolean on) {
        entityData.set(LIGHTS, on);
        return this;
    }

    public boolean moving() { return route != null; }

    /** Engine off, nobody inside, doors open: those that are open already, or all. See Stage.park. */
    void park() {
        route = null;
        ejectPassengers();
        body.stop();
        if ((doors.now() + sideDoor.now()).contains("_open")) return;
        if (kind != Type.TRUCK && kind != Type.VAN) return;
        doors.end(kind == Type.TRUCK ? "doors_open" : "back_doors_open");
        if (kind == Type.VAN) sideDoor.end("side_door_open");
    }

    /** Same look as another one, for a parked vehicle that went away with its chunk. */
    Vehicle like(Vehicle old) {
        for (var key : List.of(BODY, DOORS, SIDE_DOOR)) entityData.set(key, old.entityData.get(key));
        entityData.set(BURN, old.entityData.get(BURN));
        return lights(old.entityData.get(LIGHTS)).put(old.position(), old.getYRot());
    }

    /** Place on the floor below seat 1..12, 13 driver, 14 beside the driver, in the world now. */
    public Vec3 seat(int n) { return world(seatAnchor(n)); }

    /** Any bone without cubes: seat_1..seat_12, driver, codriver, exit (ground behind the truck or cargo truck, beside the side door of the van), exit_back (van). */
    public Vec3 anchor(String name) { return world(find(name)); }

    /** Model place in the world now, with yaw and pitch. */
    private Vec3 world(Anchor a) {
        float r = getYRot() * Mth.DEG_TO_RAD, p = getXRot() * Mth.DEG_TO_RAD;
        Vec3 flat = new Vec3(-Mth.sin(r), 0, Mth.cos(r)), left = new Vec3(Mth.cos(r), 0, Mth.sin(r));
        Vec3 front = flat.scale(Mth.cos(p)).add(0, -Mth.sin(p), 0), up = flat.scale(Mth.sin(p)).add(0, Mth.cos(p), 0); // nose down: the top leans forward
        return position().add(left.scale(a.left)).add(up.scale(a.up)).add(front.scale(a.front));
    }

    /** Place on the floor just inside the door that belongs to exit or exit_back. */
    Vec3 doorway(String exit) {
        Anchor e = find(exit);
        // away from the vehicle: to the side or to the back
        Vec3 out = Math.abs(e.left) > 0.5 ? Vec3.directionFromRotation(0, getYRot() - 90).scale(Math.signum(e.left)) : Vec3.directionFromRotation(0, getYRot() + 180);
        return anchor(exit).subtract(out.scale(1.5)).add(0, find("seat_1").up - e.up, 0); // the floor is as high as the seats
    }

    /** Where somebody on this anchor looks to. */
    public float anchorYaw(String name) { return getYRot() + find(name).yaw; }

    private Anchor find(String name) {
        Anchor a = kind.anchors().get(name);
        if (a == null) throw new IllegalArgumentException("no anchor " + name + " in " + kind.id);
        return a;
    }

    /** Seat anchor, or HIDDEN when the model has none (tank, jet ...): who rides there is inside and not drawn. */
    Anchor seatAnchor(int n) { return kind.anchors().getOrDefault(seatName(n), HIDDEN); }

    private static String seatName(int n) { return n == 13 ? "driver" : n == 14 ? "codriver" : "seat_" + Mth.clamp(n, 1, 12); }

    // ---------------------------------------------------------------- tick

    @Override
    public void tick() {
        super.tick();
        if (level().isClientSide) {
            wheels(step());
            if (kind.projectile() && kind != Type.BULLET) trail();
            if (entityData.get(BURN)) fire();
            return;
        }
        body.tick();
        doors.tick();
        sideDoor.tick();
        if (route != null) {
            double u = Math.min(1, ++routeTick / (double) route.ticks());
            float yaw = route.heading().apply(u);
            move(route.at().apply(u), Float.isNaN(yaw) ? getYRot() : yaw);
            if (stops && routeTick == Math.max(1, route.ticks() - 8)) play("brake_stop"); // the nose dives while it still rolls
            if (u >= 1) {
                route = null;
                if (!stops) play("idle_engine");
            }
        }
    }

    /** Client: next place of the server. One buffered, so a tick without a packet still moves. true: a cut (jump, no wheel turn). */
    private boolean step() {
        if (cut || tickCount < 2) {
            cut = playing = false;
            steps.clear();
            if (target != null) moveTo(target[0], target[1], target[2], (float) target[3], (float) target[4]); // the old place too: no smear
            else moveTo(getX(), getY(), getZ(), entityData.get(YAW), entityData.get(PITCH));
            return true;
        }
        while (steps.size() > 3) steps.poll(); // behind after a lag spike: catch up
        if (steps.size() >= 2) playing = true;
        double[] p = playing || ++waited > 2 ? steps.poll() : null;
        if (p == null) {
            playing = false;
            setYRot(getYRot() + Mth.wrapDegrees(entityData.get(YAW) - getYRot()) / 3); // turns on the spot
            setXRot(getXRot() + (entityData.get(PITCH) - getXRot()) / 3);
            return false;
        }
        waited = 0;
        setPos(p[0], p[1], p[2]);
        setYRot((float) p[3]);
        setXRot((float) p[4]);
        return false;
    }

    /** Smoke behind a projectile, spread over the way of this tick: a line, not dots. */
    private void trail() {
        Anchor smoke = kind.anchors().getOrDefault("smoke", HIDDEN);
        Vec3 now = world(smoke), old = now.subtract(position()).add(xo, yo, zo);
        var r = level().random;
        int n = Mth.clamp((int) (now.distanceTo(old) / 0.3), 1, 12);
        for (int i = 1; i <= n; i++) {
            Vec3 at = old.lerp(now, i / (double) n);
            level().addAlwaysVisibleParticle(ParticleTypes.CLOUD, true, at.x, at.y, at.z, 0, 0.01, 0);
            if (kind == Type.FLARE && i == n) {
                level().addAlwaysVisibleParticle(ParticleTypes.FLAME, true, at.x, at.y, at.z, r.nextGaussian() * 0.02, -0.02, r.nextGaussian() * 0.02);
                level().addAlwaysVisibleParticle(ParticleTypes.FIREWORK, true, at.x, at.y, at.z, r.nextGaussian() * 0.08, -0.05, r.nextGaussian() * 0.08);
            }
        }
    }

    /** burn(true): flames and smoke at the fire points; a high column now and then. */
    private void fire() {
        var r = level().random;
        for (Anchor f : kind.fires()) {
            Vec3 at = world(f);
            for (int i = 0; i < 2; i++)
                level().addParticle(ParticleTypes.FLAME, at.x + r.nextGaussian() * 0.35, at.y + r.nextDouble() * 0.3, at.z + r.nextGaussian() * 0.35, 0, 0.03 + r.nextDouble() * 0.03, 0);
            level().addAlwaysVisibleParticle(ParticleTypes.LARGE_SMOKE, true, at.x + r.nextGaussian() * 0.3, at.y + 0.4, at.z + r.nextGaussian() * 0.3, 0, 0.06, 0);
            if ((tickCount + f.hashCode()) % 4 == 0)
                level().addAlwaysVisibleParticle(ParticleTypes.CAMPFIRE_COSY_SMOKE, true, at.x + r.nextGaussian() * 0.2, at.y + 0.5, at.z + r.nextGaussian() * 0.2, 0, 0.07, 0);
        }
    }

    private void wheels(boolean cut) {
        wayO = way;
        steerO = steer;
        float r = getYRot() * Mth.DEG_TO_RAD;
        float go = cut ? 0 : (float) ((getX() - xo) * -Mth.sin(r) + (getZ() - zo) * Mth.cos(r)), turn = cut ? 0 : Mth.wrapDegrees(getYRot() - yRotO);
        still = Math.abs(go) < 1.0E-3F ? still + 1 : 0;
        if (still > 10 && body.now().equals("drive")) go = 0.45F; // /mcv vehicle truck drive: wheels turn on the spot
        way += go;
        float to = Math.abs(go) < 0.02F ? steer : (float) Math.toDegrees(Math.atan(5 * turn * Mth.DEG_TO_RAD / go)); // 5 = wheelbase
        if (body.now().startsWith("drift")) to = -to * 1.4F; // counter steering
        steer += (Mth.clamp(to, -33, 33) - steer) * 0.35F;
    }

    @Override
    protected void positionRider(Entity rider, MoveFunction move) {
        Anchor seat = seatAnchor(rider instanceof Actor a ? a.seat() : 1 + getPassengers().indexOf(rider));
        Vec3 at = world(seat);
        move.accept(rider, at.x, at.y, at.z);
        if (!(rider instanceof Actor a)) return;
        if (level().isClientSide) a.setYRot(getYRot() + seat.yaw);
        else a.turn(getYRot() + seat.yaw);
    }

    @Override
    protected boolean canAddPassenger(Entity rider) { return getPassengers().size() < 14; }

    /** Every place packet of the server lands here (more than 8 blocks: a cut). The turn comes with the synced YAW and PITCH, finer than the packet. */
    @Override
    public void lerpTo(double x, double y, double z, float yRot, float xRot, int ticks) {
        if (target != null && target[0] == x && target[1] == y && target[2] == z) return; // a packet with a turn alone: no step
        if (target != null && kind != Type.BULLET && Vec3.ZERO.distanceToSqr(x - target[0], y - target[1], z - target[2]) > 64) cut = true;
        target = new double[]{x, y, z, entityData.get(YAW), entityData.get(PITCH)};
        steps.add(target);
    }

    /** A packet with a turn alone asks for these and sends them back to lerpTo. */
    @Override
    public double lerpTargetX() { return target != null ? target[0] : getX(); }

    @Override
    public double lerpTargetY() { return target != null ? target[1] : getY(); }

    @Override
    public double lerpTargetZ() { return target != null ? target[2] : getZ(); }

    // ---------------------------------------------------------------- for the client

    /** On the stage it ticks and is drawn always (see Actor). A parked one does not move: it may be culled. */
    @Override
    public void onSyncedDataUpdated(EntityDataAccessor<?> key) {
        super.onSyncedDataUpdated(key);
        if (BODY.equals(key)) noCulling = !entityData.get(BODY).isEmpty();
        // the data of a server tick comes right after its place: the waiting step gets its turn
        if (target != null && YAW.equals(key)) target[3] = entityData.get(YAW);
        if (target != null && PITCH.equals(key)) target[4] = entityData.get(PITCH);
    }

    /** Red or blue lamp on in this moment: two flashes red, two flashes blue. */
    boolean lamp(boolean red) {
        int t = tickCount % 16 - (red ? 0 : 8);
        return entityData.get(LIGHTS) && (t == 0 || t == 1 || t == 4 || t == 5);
    }

    @Override
    public void registerControllers(AnimatableManager.ControllerRegistrar c) {
        c.add(Anim.controller(this, kind.id, "body", 4, () -> entityData.get(BODY), now -> 1));
        c.add(Anim.controller(this, kind.id, "doors", 2, () -> entityData.get(DOORS), now -> 1));
        c.add(Anim.controller(this, kind.id, "side_door", 2, () -> entityData.get(SIDE_DOOR), now -> 1));
    }

    @Override
    public AnimatableInstanceCache getAnimatableInstanceCache() { return cache; }

    /** The model is longer than the box, and it slips and opens doors. */
    @Override
    public AABB getBoundingBoxForCulling() { return getBoundingBox().inflate(8, 3, 8); }

    @Override
    public boolean shouldRenderAtSqrDistance(double d) { return d < 256 * 256; }

    // ---------------------------------------------------------------- not part of the world

    @Override
    public boolean hurt(DamageSource source, float amount) { return false; }

    @Override
    public boolean ignoreExplosion(Explosion e) { return true; }

    @Override
    public boolean isIgnoringBlockTriggers() { return true; }

    @Override
    public boolean canUsePortal(boolean passengers) { return false; }

    @Override
    public PushReaction getPistonPushReaction() { return PushReaction.IGNORE; }

    @Override
    protected void readAdditionalSaveData(CompoundTag tag) {}

    @Override
    protected void addAdditionalSaveData(CompoundTag tag) {}
}
