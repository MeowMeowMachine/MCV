package mcv.mcvfog.actor;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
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
        CARGO("pass_cargo_truck", Anim.NO_PARTS), CARGO_WRECK("pass_cargo_truck_wreck", Anim.NO_PARTS),
        JET("pass_jet", Anim.JET_PARTS), AC130("pass_ac130", Anim.AC130_PARTS), PARACHUTE("pass_parachute", Anim.NO_PARTS);

        /** Entity id and name of the geo, texture and animation files. */
        public final String id;
        final List<String> doors;
        private Map<String, Anchor> anchors;

        Type(String id, List<String> doors) {
            this.id = id;
            this.doors = doors;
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

    private final AnimatableInstanceCache cache = GeckoLibUtil.createInstanceCache(this);
    public final Type kind;

    // server
    private final Anim.Track body, doors, sideDoor;
    private Route route;
    private int routeTick;
    private boolean stops;

    // client
    private final Actor.Glide glide = new Actor.Glide(this);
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
    public Vehicle put(Vec3 at, float yaw) {
        route = null;
        move(at, yaw);
        return this;
    }

    private void move(Vec3 at, float yaw) {
        setPos(at);
        setYRot(yaw);
        entityData.set(YAW, yaw);
        getPassengers().forEach(this::positionRider);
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
        return lights(old.entityData.get(LIGHTS)).put(old.position(), old.getYRot());
    }

    /** Place on the floor below seat 1..12, 13 driver, 14 beside the driver, in the world now. */
    public Vec3 seat(int n) { return anchor(seatName(n)); }

    /** Any bone without cubes: seat_1..seat_12, driver, codriver, exit (ground behind the truck, beside the side door of the van), exit_back (van). */
    public Vec3 anchor(String name) {
        Anchor a = find(name);
        float r = getYRot() * Mth.DEG_TO_RAD, sin = Mth.sin(r), cos = Mth.cos(r); // front = (-sin, cos), left = (cos, sin)
        return new Vec3(getX() + a.left * cos - a.front * sin, getY() + a.up, getZ() + a.left * sin + a.front * cos);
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

    private static String seatName(int n) { return n == 13 ? "driver" : n == 14 ? "codriver" : "seat_" + Mth.clamp(n, 1, 12); }

    // ---------------------------------------------------------------- tick

    @Override
    public void tick() {
        super.tick();
        if (level().isClientSide) {
            boolean cut = glide.tick(entityData.get(YAW));
            wheels(cut);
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
        String seat = seatName(rider instanceof Actor a ? a.seat() : 1 + getPassengers().indexOf(rider));
        Vec3 at = anchor(seat);
        move.accept(rider, at.x, at.y, at.z);
        if (!(rider instanceof Actor a)) return;
        if (level().isClientSide) a.setYRot(anchorYaw(seat));
        else a.turn(anchorYaw(seat));
    }

    @Override
    protected boolean canAddPassenger(Entity rider) { return getPassengers().size() < 14; }

    @Override
    public void lerpTo(double x, double y, double z, float yRot, float xRot, int steps) { glide.to(x, y, z); }

    /** A packet with a turn alone asks for these: without them the glide would end too early. */
    @Override
    public double lerpTargetX() { return glide.on ? glide.x : getX(); }

    @Override
    public double lerpTargetY() { return glide.on ? glide.y : getY(); }

    @Override
    public double lerpTargetZ() { return glide.on ? glide.z : getZ(); }

    // ---------------------------------------------------------------- for the client

    /** On the stage it ticks and is drawn always (see Actor). A parked one does not move: it may be culled. */
    @Override
    public void onSyncedDataUpdated(EntityDataAccessor<?> key) {
        super.onSyncedDataUpdated(key);
        if (BODY.equals(key)) noCulling = !entityData.get(BODY).isEmpty();
    }

    /** Red or blue lamp on in this moment: two flashes red, two flashes blue. */
    boolean lamp(boolean red) {
        int t = tickCount % 16 - (red ? 0 : 8);
        return entityData.get(LIGHTS) && (t == 0 || t == 1 || t == 4 || t == 5);
    }

    Anchor seatAnchor(int n) { return find(seatName(n)); }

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
