package mcv.mcvfog.actor;

import com.mojang.authlib.GameProfile;
import com.tacz.guns.api.TimelessAPI;
import com.tacz.guns.api.item.IGun;
import mcv.mcvfog.Kit;
import net.minecraft.core.NonNullList;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.NbtOps;
import net.minecraft.network.syncher.EntityDataAccessor;
import net.minecraft.network.syncher.EntityDataSerializers;
import net.minecraft.network.syncher.SynchedEntityData;
import net.minecraft.util.Mth;
import net.minecraft.world.damagesource.DamageSource;
import net.minecraft.world.effect.MobEffectInstance;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.EquipmentSlot;
import net.minecraft.world.entity.HumanoidArm;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.component.ResolvableProfile;
import net.minecraft.world.level.Explosion;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.material.PushReaction;
import net.minecraft.world.phys.Vec3;
import org.joml.Vector3f;
import software.bernie.geckolib.animatable.GeoEntity;
import software.bernie.geckolib.animatable.instance.AnimatableInstanceCache;
import software.bernie.geckolib.animation.AnimatableManager;
import software.bernie.geckolib.util.GeckoLibUtil;

import java.util.ArrayList;
import java.util.List;

/**
 * Double of a player for cutscenes: skin, armor and item of the player, knees and elbows, no will of its own.
 * The server gives orders (play, moveTo, lookAt, ...), the clients draw. Not saved, cannot be hit, pushed or hurt.
 * A LivingEntity only because armor layers and guns ask for one. Make it with Stage.spawnActor.
 */
public final class Actor extends LivingEntity implements GeoEntity {
    private static final EntityDataAccessor<CompoundTag> PROFILE = SynchedEntityData.defineId(Actor.class, EntityDataSerializers.COMPOUND_TAG);
    private static final EntityDataAccessor<String> BASE = SynchedEntityData.defineId(Actor.class, EntityDataSerializers.STRING);
    private static final EntityDataAccessor<String> OVERLAY = SynchedEntityData.defineId(Actor.class, EntityDataSerializers.STRING);
    /** Exact yaw, the normal packets only know steps of 1.4 degrees. */
    private static final EntityDataAccessor<Float> YAW = SynchedEntityData.defineId(Actor.class, EntityDataSerializers.FLOAT);
    private static final EntityDataAccessor<Boolean> LOOKS = SynchedEntityData.defineId(Actor.class, EntityDataSerializers.BOOLEAN);
    private static final EntityDataAccessor<Vector3f> LOOK_AT = SynchedEntityData.defineId(Actor.class, EntityDataSerializers.VECTOR3);
    /** Speed of walk and run, fixed for one movement: GeckoLib would make the legs jump when it changes on the way. */
    private static final EntityDataAccessor<Float> PACE = SynchedEntityData.defineId(Actor.class, EntityDataSerializers.FLOAT);
    /** Where the running jump ends: the client flies the same curve by itself, in time with the animation. */
    private static final EntityDataAccessor<Vector3f> LAND = SynchedEntityData.defineId(Actor.class, EntityDataSerializers.VECTOR3);
    private static final EntityDataAccessor<Integer> SEAT = SynchedEntityData.defineId(Actor.class, EntityDataSerializers.INT);

    /** Pistol at the right thigh, empty: none. */
    private static final EntityDataAccessor<ItemStack> HOLSTER = SynchedEntityData.defineId(Actor.class, EntityDataSerializers.ITEM_STACK);
    /** What the arms do with a pistol: 0 nothing, REACH, DRAWN. */
    private static final EntityDataAccessor<Byte> GRIP = SynchedEntityData.defineId(Actor.class, EntityDataSerializers.BYTE);
    private static final byte REACH = 1, DRAWN = 2;
    /** Ticks of standing before the hand goes to the thigh, and until the pistol is out. */
    private static final int STANDS = 6, OUT = 12;

    /** Prop models on mcvfog:empty (custom_model_data, models/item/empty.json overrides): what actors hold in the films. */
    public static final int FLARE = 1, BINOCULARS = 2;

    /** A prop to hold(): FLARE (a burning road flare) or BINOCULARS (lenses forward). Actors holding a redstone torch or a spyglass show these too. */
    public static ItemStack prop(int which) {
        ItemStack s = new ItemStack(net.minecraft.core.registries.BuiltInRegistries.ITEM.get(net.minecraft.resources.ResourceLocation.fromNamespaceAndPath("mcvfog", "empty")));
        s.set(net.minecraft.core.component.DataComponents.CUSTOM_MODEL_DATA, new net.minecraft.world.item.component.CustomModelData(which));
        return s;
    }

    /** Ground speed in blocks per second at which the feet do not slide, from actor_anims.py. */
    static final float WALK = 1.23F, RUN = 3.58F;
    /** The same for the other gaits (actor_anims.py): sprint, duck_run (crouched under fire), stumble (a misstep while running). */
    static final java.util.Map<String, Float> GAITS = java.util.Map.of("walk", WALK, "run", RUN, "sprint", 5.6F, "duck_run", 2.6F, "stumble", 3.0F,
            "carry_ready", WALK, "carry_ready_duck", 2.6F);

    private final AnimatableInstanceCache cache = GeckoLibUtil.createInstanceCache(this);
    private final NonNullList<ItemStack> hands = NonNullList.withSize(2, ItemStack.EMPTY), armor = NonNullList.withSize(4, ItemStack.EMPTY);

    // server
    private final Anim.Track base = new Anim.Track(this, "actor", BASE, Anim.BASE, 5), overlay = new Anim.Track(this, "actor", OVERLAY, Anim.OVERLAY, 8);
    private Route route;
    private float routeTick, tempo = 1;
    /** Yaw to turn to, NaN: none. */
    private float aim = Float.NaN;
    private float turnFrom, turnBy;                 // face(yaw, ticks): eased turn, turnT of turnTicks done
    private float turnT, turnTicks;
    private String then = "";
    private int stood;

    // client
    private final Glide glide = new Glide(this);
    private Route hop;
    /** Ticks since the order of the jump, -1: no jump. */
    private int hopTick = -1;
    private GameProfile profile;
    /** Turn of the head against the body in degrees, right and down are positive. */
    float lookYaw, lookYawO, lookPitch, lookPitchO;

    public Actor(EntityType<? extends Actor> type, Level level) {
        super(type, level);
        noPhysics = true;
        setNoGravity(true);
        noCulling = true; // the mod EntityCulling stops the tick of what is off camera, then it would come into the picture late and at the wrong place
        blocksBuilding = false;
    }

    @Override
    protected void defineSynchedData(SynchedEntityData.Builder b) {
        super.defineSynchedData(b);
        b.define(PROFILE, new CompoundTag());
        b.define(BASE, "0|idle");
        b.define(OVERLAY, "");
        b.define(YAW, 0F);
        b.define(LOOKS, false);
        b.define(LOOK_AT, new Vector3f());
        b.define(PACE, 1F);
        b.define(LAND, new Vector3f());
        b.define(SEAT, 0);
        b.define(HOLSTER, ItemStack.EMPTY);
        b.define(GRIP, (byte) 0);
    }

    // ---------------------------------------------------------------- orders, server side

    /**
     * Starts an animation, also the same one again. A one-time animation goes on with idle (point_at_map: with lean_table).
     * Chains: "wave>walk". look_around, nod and sit_sway_1..4 play on top of the pose; nod goes back to the overlay before it.
     */
    public Actor play(String name) {
        if (Anim.OVERLAY.contains(name)) {
            String before = overlay.last();
            overlay.play(name, Anim.LOOPS.contains(before) ? before : "");
        } else {
            base.play(name, name.endsWith("point_at_map") ? "lean_table" : "idle");
            pace();
        }
        return this;
    }

    /** Ends look_around or sit_sway. */
    public Actor calm() {
        overlay.stop();
        return this;
    }

    /** Goes straight to the place and turns there. The animation is your choice: play("walk") or play("run"), its speed follows the ground. */
    public Actor moveTo(Vec3 to, int ticks) { return moveAlong(List.of(to), ticks); }

    /** Same on a smooth curve. It starts at the place of the actor, put only the points after that. */
    public Actor moveAlong(List<Vec3> points, int ticks) {
        if (points.isEmpty()) return this;
        List<Vec3> all = new ArrayList<>(points);
        all.addFirst(position());
        go(Route.curve(all, ticks, false, false, 0.3));
        onFeet = grounded;
        return this;
    }

    /** Animation for the moment the running movement ends, for example moveTo(p, 40).play("run").then("kneel_aim"). Not for jump. */
    public Actor then(String name) {
        then = name;
        return this;
    }

    /** Leaves the vehicle or an edge with jump_down (1 s, on the ground after 0.55 s), then goes on with the animation after. */
    public Actor jump(Vec3 to, String after) {
        go(Route.jump(position(), to));
        onFeet = false;
        entityData.set(LAND, to.toVector3f());
        return play("jump_down>" + after);
    }

    /** Slow motion, 1 = normal: movement and turns. The animation follows the clock of the client, which has to be as slow. */
    public Actor tempo(float tempo) {
        this.tempo = tempo;
        return this;
    }

    /** Client: at the ordered place at once, for a cut of the picture that moves somebody less than 8 blocks. */
    public void snap() {
        if (isPassenger() || !glide.on) return;
        moveTo(glide.x, glide.y, glide.z, entityData.get(YAW), 0);
        yBodyRot = yBodyRotO = yHeadRot = yHeadRotO = getYRot();
    }

    /** At once. More than 8 blocks is a hard cut for the watchers, less is a quick glide. */
    public Actor put(Vec3 at, float yaw) {
        if (isPassenger()) stopRiding();
        route = null;
        setPos(at);
        return turn(yaw);
    }

    /** At once. */
    public Actor turn(float yaw) {
        aim = Float.NaN;
        turnTicks = 0;
        return yaw(yaw);
    }

    /** Turns there like somebody who stands: about half a second for a half turn. A movement that runs goes its own way first. */
    public Actor face(float yaw) {
        turnTicks = 0;
        aim = yaw;
        return this;
    }

    /** Turns there in exactly so many ticks, eased in and out (smoothstep): a slow, deliberate turn. A route that runs takes over. */
    public Actor face(float yaw, int ticks) {
        if (ticks <= 1) return turn(yaw);
        aim = Float.NaN;
        turnFrom = getYRot();
        turnBy = Mth.wrapDegrees(yaw - turnFrom);
        turnT = 0;
        turnTicks = ticks;
        return this;
    }

    private Actor yaw(float yaw) {
        setYRot(yaw);
        entityData.set(YAW, yaw);
        return this;
    }

    /** The head follows this place (world coordinates), as far as a neck can. */
    public Actor lookAt(Vec3 at) {
        entityData.set(LOOK_AT, at.toVector3f());
        entityData.set(LOOKS, true);
        return this;
    }

    public Actor lookStraight() {
        entityData.set(LOOKS, false);
        return this;
    }

    /** In the right hand. A pistol gets its own poses, everything else those of a rifle. */
    public Actor hold(ItemStack stack) {
        setItemSlot(EquipmentSlot.MAINHAND, stack.copy());
        entityData.set(GRIP, pistol(stack) ? DRAWN : 0);
        return this;
    }

    /**
     * The pistol sits at the right thigh, the hands are empty. The actor draws it by itself as soon as it stands on its own feet:
     * 12 ticks of idle, kneel_aim or stand_aim, not in a vehicle and not on the way.
     */
    public Actor holster(ItemStack stack) {
        hold(ItemStack.EMPTY);
        entityData.set(HOLSTER, stack.copy());
        stood = 0;
        return this;
    }

    /** A pistol in the hand goes to the thigh, anything else stays. */
    Actor stow() { return entityData.get(GRIP) == DRAWN ? holster(getMainHandItem()) : this; }

    private static boolean pistol(ItemStack s) {
        IGun gun = IGun.getIGunOrNull(s);
        return gun != null && TimelessAPI.getCommonGunIndex(gun.getGunId(s)).map(i -> i.getType().equals("pistol")).orElse(false);
    }

    private void draw() {
        if (holster().isEmpty()) return;
        if (entityData.get(GRIP) == DRAWN) { // a tick later: the item in the hand reaches the clients after the other data
            entityData.set(HOLSTER, ItemStack.EMPTY);
            return;
        }
        boolean stands = !isPassenger() && route == null && List.of("idle", "kneel_aim", "stand_aim").contains(base.now());
        stood = stands ? stood + 1 : 0;
        entityData.set(GRIP, stood >= STANDS ? REACH : 0);
        if (stood < OUT) return;
        setItemSlot(EquipmentSlot.MAINHAND, holster());
        entityData.set(GRIP, DRAWN);
    }

    /** Armor (vest and helmet of the shop are in the normal armor slots) and the item in the hand. */
    public Actor dress(LivingEntity from) {
        for (EquipmentSlot slot : List.of(EquipmentSlot.HEAD, EquipmentSlot.CHEST, EquipmentSlot.LEGS, EquipmentSlot.FEET, EquipmentSlot.MAINHAND))
            setItemSlot(slot, from.getItemBySlot(slot).copy());
        return hold(getMainHandItem());
    }

    /** Sits down on seat 1..12 (13 driver, 14 beside the driver) and moves with the vehicle, roll and dive included. */
    public Actor ride(Vehicle vehicle, int seat) {
        if (isPassenger()) stopRiding();
        route = null;
        then = "";
        entityData.set(SEAT, seat);
        startRiding(vehicle, true);
        vehicle.positionRider(this);
        play("sit_bench");
        return play("sit_sway_" + (1 + Math.floorMod(seat * 7, 4)));
    }

    /**
     * Walks keep the feet on the ground (default true): each tick the route's place drops or climbs to the top of the highest block under
     * it, snow layers by their visible height, within 2 blocks up and 1 down (a vehicle floor or a ramp further above the ground is left
     * alone). false: the route as given, for walks on vehicles. Set it before moveTo / moveAlong.
     */
    public Actor grounded(boolean on) {
        grounded = on;
        return this;
    }

    private boolean grounded = true, onFeet;

    /** Top of the highest block at x z between y + 2 and y - 1 (barriers and things without collision do not count, snow layers do), or y. */
    private double ground(Vec3 at) {
        net.minecraft.core.BlockPos.MutableBlockPos p = new net.minecraft.core.BlockPos.MutableBlockPos(Mth.floor(at.x), Mth.floor(at.y + 2), Mth.floor(at.z));
        for (int i = 0; i < 4; i++, p.move(0, -1, 0)) {
            net.minecraft.world.level.block.state.BlockState b = level().getBlockState(p);
            if (b.isAir() || b.is(net.minecraft.world.level.block.Blocks.BARRIER)) continue;
            var shape = b.getBlock() instanceof net.minecraft.world.level.block.SnowLayerBlock ? b.getShape(level(), p) : b.getCollisionShape(level(), p);
            if (shape.isEmpty()) continue;
            double top = p.getY() + shape.max(net.minecraft.core.Direction.Axis.Y);
            if (top <= at.y + 2 && top >= at.y - 1) return top;
        }
        return at.y;
    }

    private Actor go(Route r) {
        if (isPassenger()) {
            stopRiding();
            calm();
        }
        route = r;
        routeTick = 0;
        then = "";
        pace();
        return this;
    }

    /** The feet move as fast as the ground. */
    private void pace() {
        if (route == null) {
            entityData.set(PACE, 1F);
            return;
        }
        float speed = (float) (route.length() / route.ticks() * 20);
        entityData.set(PACE, Mth.clamp(speed / GAITS.getOrDefault(base.now(), WALK), 0.5F, 1.8F));
    }

    void profile(GameProfile p) {
        ResolvableProfile.CODEC.encodeStart(NbtOps.INSTANCE, new ResolvableProfile(p)).ifSuccess(t -> {
            if (t instanceof CompoundTag c) entityData.set(PROFILE, c);
        });
    }

    public boolean moving() { return route != null; }

    // ---------------------------------------------------------------- tick

    @Override
    public void tick() {
        super.tick();
        if (level().isClientSide) {
            boolean cut = !isPassenger() && glide.tick(entityData.get(YAW));
            if (!cut) fly();
            look();
            if (cut) yBodyRotO = yHeadRotO = getYRot();
        } else {
            if (base.tick()) pace();
            overlay.tick();
            step();
            draw();
        }
        yBodyRot = yHeadRot = getYRot();
    }

    /**
     * Client: the glide is about three ticks behind and lands softly, so the knees would bend in the air and the feet slide. A jump is flown here instead.
     * The picture is half a tick behind this place and the animation begins after its blend of 2 ticks: 1.5 ticks later than the order.
     */
    private void fly() {
        if (hopTick < 0) return;
        if (hop == null) hop = Route.jump(new Vec3(glide.on ? glide.x : getX(), glide.on ? glide.y : getY(), glide.on ? glide.z : getZ()), new Vec3(entityData.get(LAND)));
        double t = ++hopTick - 1.5;
        if (t < 4) return; // still at the edge: the glide brings the last step there
        setPos(hop.at().apply(Math.min(1, t / hop.ticks())));
        if (t < hop.ticks()) return;
        hop = null;
        hopTick = -1;
    }

    private void step() {
        if (turnTicks > 0) {
            turnT = Math.min(turnTicks, turnT + tempo);
            float u = turnT / turnTicks;
            yaw(turnFrom + turnBy * u * u * (3 - 2 * u));
            if (turnT >= turnTicks) turnTicks = 0;
        }
        if (!Float.isNaN(aim)) {
            turnTicks = 0;
            float left = Mth.wrapDegrees(aim - getYRot()), turn = Mth.clamp(left * 0.4F, -20, 20) * tempo;
            if (Math.abs(left) > 0.5F) yaw(getYRot() + turn);
            else {
                yaw(aim);
                aim = Float.NaN;
            }
        }
        if (route == null) return;
        routeTick += tempo;
        double u = Math.min(1, routeTick / (double) route.ticks());
        Vec3 at = route.at().apply(u);
        setPos(onFeet && !isPassenger() ? new Vec3(at.x, ground(at), at.z) : at);
        float to = route.heading().apply(u);
        if (!Float.isNaN(to)) aim = to;
        if (u >= 1) {
            route = null;
            String next = then;
            then = "";
            if (!next.isEmpty()) play(next);
        }
    }

    @Override
    public void aiStep() {} // no pushing, no falling, no swimming; gliding between packets is in Glide

    @Override
    protected float tickHeadTurn(float yRot, float step) { return step; }

    @Override
    public void lerpTo(double x, double y, double z, float yRot, float xRot, int steps) { glide.to(x, y, z); }

    /** A packet with a turn alone asks for these: without them the glide would end too early. */
    @Override
    public double lerpTargetX() { return glide.on ? glide.x : getX(); }

    @Override
    public double lerpTargetY() { return glide.on ? glide.y : getY(); }

    @Override
    public double lerpTargetZ() { return glide.on ? glide.z : getZ(); }

    @Override
    public void lerpHeadTo(float yaw, int steps) {}

    private void look() {
        lookYawO = lookYaw;
        lookPitchO = lookPitch;
        float yaw = 0, pitch = 0;
        String now = entityData.get(BASE);
        boolean body = now.equals("dead") || now.startsWith("fall_dead");   // bodies lie still: no head turning
        if (body) {
            lookYaw = lookYawO = lookPitch = lookPitchO = 0;
            return;
        }
        Vector3f at = entityData.get(LOOKS) ? entityData.get(LOOK_AT) : mirror() ? viewer() : null;
        if (at != null) {
            double x = at.x - getX(), y = at.y - getEyeY(), z = at.z - getZ();
            yaw = Mth.wrapDegrees((float) (Mth.atan2(z, x) * Mth.RAD_TO_DEG) - 90 - getYRot());
            if (Math.abs(yaw) > 150) yaw = 0; // straight behind: it would flip from side to side
            yaw = Mth.clamp(yaw, -75, 75);
            pitch = Mth.clamp((float) (-Mth.atan2(y, Math.hypot(x, z)) * Mth.RAD_TO_DEG), -45, 50);
        }
        lookYaw += Mth.clamp((yaw - lookYaw) * 0.3F, -14, 14);
        lookPitch += Mth.clamp((pitch - lookPitch) * 0.3F, -10, 10);
    }

    // ---------------------------------------------------------------- for the client

    ItemStack holster() { return entityData.get(HOLSTER); }

    /** Order of the body with the arms for what is in the hand. */
    private String pose() {
        ItemStack hand = getMainHandItem();
        byte grip = entityData.get(GRIP);
        return Anim.arms(entityData.get(BASE), hand.isEmpty() || Kit.isPane(hand), grip == REACH, grip == DRAWN);
    }

    int seat() { return entityData.get(SEAT); }

    /** No player behind it: every client shows its own (Mirror). */
    boolean mirror() { return entityData.get(PROFILE).isEmpty(); }

    /** Eyes of the player of this client when near, else null. */
    private Vector3f viewer() {
        for (Player p : level().players()) if (p.isLocalPlayer() && !p.isSpectator() && distanceToSqr(p) < 8 * 8) return p.getEyePosition().toVector3f();
        return null;
    }

    /** Player this double belongs to, null until the data is here. */
    public GameProfile profile() {
        if (profile == null && !entityData.get(PROFILE).isEmpty())
            profile = ResolvableProfile.CODEC.parse(NbtOps.INSTANCE, entityData.get(PROFILE)).result().map(ResolvableProfile::gameProfile).orElse(null);
        return profile;
    }

    @Override
    public void onSyncedDataUpdated(EntityDataAccessor<?> key) {
        super.onSyncedDataUpdated(key);
        if (PROFILE.equals(key)) profile = null;
        if (BASE.equals(key) && level().isClientSide) {
            hop = null;
            hopTick = Anim.fresh(entityData.get(BASE), "jump_down", level().getGameTime()) ? 0 : -1;
        }
    }

    @Override
    public void registerControllers(AnimatableManager.ControllerRegistrar c) {
        // steps fit the ground; the other loops run a little faster or slower per actor, so a group does not breathe in step
        c.add(Anim.controller(this, "actor", "base", 5, this::pose, now -> GAITS.containsKey(now) ? entityData.get(PACE)
                : Anim.LOOPS.contains(now) ? 0.92 + Math.floorMod(getId() * 37, 17) / 100.0 : 1));
        c.add(Anim.controller(this, "actor", "overlay", 8, () -> entityData.get(OVERLAY), now -> 1));
    }

    @Override
    public AnimatableInstanceCache getAnimatableInstanceCache() { return cache; }

    @Override
    public boolean shouldRenderAtSqrDistance(double d) { return d < 192 * 192; }

    /** A camera that flies into the head does not see it from inside. */
    @Override
    public boolean shouldRender(double x, double y, double z) { return getEyePosition().distanceToSqr(x, y, z) > 0.5 && super.shouldRender(x, y, z); }

    // ---------------------------------------------------------------- not part of the world

    @Override
    public boolean hurt(DamageSource source, float amount) { return false; }

    @Override
    public boolean isInvulnerableTo(DamageSource source) { return true; }

    @Override
    public void kill() { discard(); }

    @Override
    public boolean isPickable() { return false; }

    @Override
    public boolean isPushable() { return false; }

    @Override
    public boolean canBeSeenAsEnemy() { return false; }

    @Override
    public boolean isAffectedByPotions() { return false; }

    @Override
    public boolean canBeAffected(MobEffectInstance effect) { return false; }

    @Override
    public boolean attackable() { return false; }

    @Override
    public boolean ignoreExplosion(Explosion e) { return true; }

    @Override
    public boolean isIgnoringBlockTriggers() { return true; }

    @Override
    public boolean canUsePortal(boolean passengers) { return false; }

    @Override
    public PushReaction getPistonPushReaction() { return PushReaction.IGNORE; }

    /** The vanilla way would put it beside the vehicle. */
    @Override
    public void stopRiding() {
        boolean rode = isPassenger();
        Vec3 at = position();
        super.stopRiding();
        if (!rode || isRemoved()) return;
        if (level().isClientSide) glide.to(at.x, at.y, at.z);
        else setPos(at);
    }

    // ---------------------------------------------------------------- equipment

    @Override
    public Iterable<ItemStack> getArmorSlots() { return armor; }

    @Override
    public ItemStack getItemBySlot(EquipmentSlot slot) {
        return switch (slot.getType()) {
            case HAND -> hands.get(slot.getIndex());
            case HUMANOID_ARMOR -> armor.get(slot.getIndex());
            default -> ItemStack.EMPTY;
        };
    }

    @Override
    public void setItemSlot(EquipmentSlot slot, ItemStack stack) {
        switch (slot.getType()) {
            case HAND -> hands.set(slot.getIndex(), stack);
            case HUMANOID_ARMOR -> armor.set(slot.getIndex(), stack);
            default -> {}
        }
    }

    @Override
    public HumanoidArm getMainArm() { return HumanoidArm.RIGHT; }

    /** Client: goes a third of the rest of the way every tick, like the vanilla steps, but with an exact yaw, and a far jump is a cut. */
    static final class Glide {
        private final Entity e;
        double x, y, z;
        boolean on;

        Glide(Entity e) { this.e = e; }

        void to(double x, double y, double z) {
            this.x = x;
            this.y = y;
            this.z = z;
            on = true;
        }

        /** true: it was a cut. */
        boolean tick(float yaw) {
            if (on && e.distanceToSqr(x, y, z) > 64 || e.tickCount < 2) {
                if (on) e.moveTo(x, y, z, yaw, 0); // sets the old place too: no smear over the picture
                else e.moveTo(e.getX(), e.getY(), e.getZ(), yaw, 0);
                return true;
            }
            if (on) e.setPos(Mth.lerp(1 / 3.0, e.getX(), x), Mth.lerp(1 / 3.0, e.getY(), y), Mth.lerp(1 / 3.0, e.getZ(), z));
            e.setYRot(e.getYRot() + Mth.wrapDegrees(yaw - e.getYRot()) / 3);
            return false;
        }
    }
}
