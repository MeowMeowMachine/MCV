package mcv.mcvfog;

import com.mojang.brigadier.exceptions.CommandSyntaxException;
import net.minecraft.client.CameraType;
import net.minecraft.client.KeyMapping;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.screens.DeathScreen;
import net.minecraft.client.gui.screens.ReceivingLevelScreen;
import net.minecraft.client.gui.screens.inventory.AbstractContainerScreen;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.particle.Particle;
import net.minecraft.client.resources.sounds.SimpleSoundInstance;
import net.minecraft.core.BlockPos;
import net.minecraft.core.particles.BlockParticleOption;
import net.minecraft.core.particles.ParticleOptions;
import net.minecraft.core.particles.ParticleTypes;
import net.minecraft.nbt.TagParser;
import net.minecraft.network.protocol.game.ServerboundMovePlayerPacket;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.sounds.SoundEvent;
import net.minecraft.util.Mth;
import net.minecraft.world.entity.Display;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EntityDimensions;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.Marker;
import net.minecraft.world.entity.Pose;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.levelgen.Heightmap;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;
import net.neoforged.api.distmarker.Dist;
import net.neoforged.bus.api.EventPriority;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.neoforge.client.event.CalculatePlayerTurnEvent;
import net.neoforged.neoforge.client.event.ClientPlayerNetworkEvent;
import net.neoforged.neoforge.client.event.ClientTickEvent;
import net.neoforged.neoforge.client.event.InputEvent;
import net.neoforged.neoforge.client.event.RenderFrameEvent;
import net.neoforged.neoforge.client.event.RenderGuiEvent;
import net.neoforged.neoforge.client.event.RenderGuiLayerEvent;
import net.neoforged.neoforge.client.event.RenderHandEvent;
import net.neoforged.neoforge.client.event.ScreenEvent;
import net.neoforged.neoforge.client.event.ViewportEvent;
import net.neoforged.neoforge.client.gui.VanillaGuiLayers;

import java.util.List;
import java.util.Set;

/**
 * The camera ride to the bomb (Cinematic). The camera looks through a marker that is in no world, the way a spectator looks through
 * a mob: the own body stays visible, hand and hotbar are gone, and the sound is heard from there.
 */
@EventBusSubscriber(modid = McvFog.MODID, value = Dist.CLIENT)
public final class CinematicClient {
    // Values to tune. Times in ticks.
    private static final int IN = 25, FAR_IN = 36, OUT = 12;        // flight to the spot, to one far away (before the blast), and back
    private static final int REACH = 12 * 16, CLEAR = 350;          // blocks that are drawn and where the fog ends, at least
    private static final float WAVE = 1.5F;                         // speed of the shock wave, blocks per tick
    private static final int WAVE_TIME = 28, FLASH = 9;
    private static final int HOLD = 60;                             // longest wait for the blast of a slow server

    private static final Set<ResourceLocation> LAYERS = Set.of(VanillaGuiLayers.BOSS_OVERLAY, VanillaGuiLayers.TITLE, VanillaGuiLayers.CHAT,
            VanillaGuiLayers.TAB_LIST, VanillaGuiLayers.SUBTITLE_OVERLAY, McvFog.id("kill_feed"), McvFog.id("top_bar"), McvFog.id("skip"));

    private static Cinematic.Ride ride;                             // null: no ride
    private static ClientLevel level;
    private static Vec3 bomb, spot, from;
    private static float fromYaw, fromPitch;
    private static int age, arrival;                                // arrival: the wave reaches the camera, ticks after the blast
    private static int begin, held;                                 // age when the camera left the body, ticks waited for the blast of the server
    private static boolean blown, wide;                             // the server said "now"; the bomb is too far away, seen from a distance
    private static int in;                                          // ticks of this flight to the spot
    private static float clear;                                     // 0: the fog as always, 1: thin
    private static Display.ItemDisplay c4;                          // own picture of a bomb too far away for the server to send it
    private static Marker eye;                                      // null: no camera (yet), only shake and sound
    private static Entity back;
    private static CameraType view;                                 // third person before the ride
    private static boolean deathScreen;

    static void start(Cinematic.Ride r) {
        if (r.end() < 0) {
            var level = Minecraft.getInstance().level;
            if (level != null) level.getChunkSource().updateViewRadius(r.blast()); // only room in the memory, the render distance stays
            return;
        }
        if (ride != null && r.end() > 0 && r.blast() == 0 && r.bomb().equals(ride.bomb())) { // a slow server: the explosion is seen and heard in the same moment
            if (age < ride.blast()) age = ride.blast() - 1;
            blown = true;
            return;
        }
        boolean boom = ride != null && r.end() <= 0 && (r.blast() > 0 || blown && age < ride.blast());
        stop();
        Minecraft mc = Minecraft.getInstance();
        if (boom) { // skipped before the blast
            play("lrtactical:entity.grenade.m67.explode", 1);
            McvFogClient.shake(5, 24, false);
        }
        if (r.end() <= 0 || mc.player == null || mc.level == null) return;
        ride = r;
        level = mc.level;
        bomb = new Vec3(r.bomb());
        spot = new Vec3(r.spot());
        age = held = 0;
        blown = r.blast() <= 0;
        wide = false;
        // Who dies in the blast respawns after the ride. At once would mean the loading screen instead of explosion and shake.
        deathScreen = mc.player.shouldShowDeathScreen();
        mc.player.setShowDeathScreen(true);
        if (mc.screen instanceof AbstractContainerScreen) mc.player.closeContainer();
        back = mc.getCameraEntity() == null ? mc.player : mc.getCameraEntity();
        place();
    }

    /** The camera leaves the body. The chunks around the bomb come from the plant on (Cinematic.sight). Just joined: waits for them.
     * They do not come: a high place on the way to the bomb. */
    private static void place() {
        Minecraft mc = Minecraft.getInstance();
        if (ride.end() - age < IN + OUT) return;
        if (!level.isLoaded(BlockPos.containing(spot)) || !level.isLoaded(BlockPos.containing(bomb))) {
            Vec3 body = mc.player.position(), way = bomb.subtract(body).multiply(1, 0, 1);
            double far = way.length();
            if (!level.isLoaded(BlockPos.containing(body)) || age < 20) return;
            while (far > 0 && !level.isLoaded(BlockPos.containing(body.add(way.normalize().scale(far))))) far -= 8;
            Vec3 at = body.add(way.normalize().scale(Math.max(0, far - 24)));
            spot = new Vec3(at.x, Math.max(bomb.y + 45, level.getHeight(Heightmap.Types.MOTION_BLOCKING, Mth.floor(at.x), Mth.floor(at.z)) + 15), at.z);
            wide = true;
        }
        begin = age;
        var camera = mc.gameRenderer.getMainCamera();
        from = camera.getPosition();
        fromYaw = camera.getYRot();
        fromPitch = camera.getXRot();
        in = Mth.clamp((int) (from.distanceTo(spot) / 9), IN, FAR_IN);
        if (!wide && age < ride.blast() && level.getEntitiesOfClass(Display.ItemDisplay.class, AABB.ofSize(bomb, 2, 2, 2)).isEmpty()) c4();
        eye = lens(level, back.getEyeHeight());
    }

    private static void c4() {
        c4 = new Display.ItemDisplay(EntityType.ITEM_DISPLAY, level);
        try {
            c4.load(TagParser.parseTag("{" + Cinematic.C4 + "}"));
        } catch (CommandSyntaxException e) {
            throw new IllegalStateException(e);
        }
        c4.setId(-7301); // none of the server
        c4.setPos(bomb);
        level.addEntity(c4);
    }

    private static void c4Gone() {
        if (c4 != null) c4.discard();
        c4 = null;
    }

    /** For IntroReachMixin: blocks that are drawn. */
    public static float reach(float blocks) { return eye != null ? Math.max(blocks, REACH) : blocks; }

    /** For IntroFogMixin: the fog of a storm ends after 24 blocks, the camera is 20 away from the bomb. */
    public static float fog(float end) { return eye == null || end >= CLEAR ? end : Mth.lerp(clear, end, CLEAR); }

    /** Something to look through, in no world. height: the game slides to a new eye height, so keep the old one. */
    static Marker lens(ClientLevel level, float height) {
        Marker m = new Marker(EntityType.MARKER, level) {
            @Override public EntityDimensions getDimensions(Pose pose) { return EntityDimensions.fixed(0.1F, 0.1F).withEyeHeight(height); }
        };
        m.refreshDimensions();
        return m;
    }

    /** The camera is not in the body, here or in the intro: mouse, keys, clicks and hand are off. */
    private static boolean away() { return eye != null || IntroClient.on(); }

    static void stop() {
        if (ride == null) return;
        ride = null;
        Minecraft mc = Minecraft.getInstance();
        if (mc.player != null) {
            mc.player.setShowDeathScreen(deathScreen); // dead: the game respawns in the next tick
            if (eye != null && mc.getCameraEntity() == eye) mc.setCameraEntity(back.isRemoved() || back.level() != mc.level ? mc.player : back);
        }
        if (view != null) mc.options.setCameraType(view);
        view = null;
        c4Gone();
        clear = 0;
        eye = null;
        back = null;
        level = null;
    }

    // ---------------------------------------------------------------- camera

    @SubscribeEvent
    public static void onFrame(RenderFrameEvent.Pre e) {
        if (eye == null) return;
        Minecraft mc = Minecraft.getInstance();
        if (mc.level != level || mc.player == null) {
            stop();
            return;
        }
        // respawn and watching a teammate (Spectate) set the camera too: that is where it goes back to
        if (mc.getCameraEntity() != eye) {
            if (mc.getCameraEntity() != null) back = mc.getCameraEntity();
            mc.setCameraEntity(eye);
        }
        if (!mc.options.getCameraType().isFirstPerson()) {
            view = mc.options.getCameraType();
            mc.options.setCameraType(CameraType.FIRST_PERSON);
        }
    }

    /** Starts and stops softly. */
    private static float ease(float t) {
        t = Mth.clamp(t, 0, 1);
        return t * t * t * (t * (t * 6 - 15) + 10);
    }

    /** From a to b in an arc, above the houses between them. */
    private static Vec3 fly(Vec3 a, Vec3 b, float t) { return a.lerp(b, t).add(0, Math.min(60, a.distanceTo(b) * 0.2) * 4 * t * (1 - t), 0); }

    /** Comes before the game reads the position of the camera entity, so the marker is moved here, every frame. First, the shake is added later. */
    @SubscribeEvent(priority = EventPriority.HIGHEST)
    public static void onCamera(ViewportEvent.ComputeCameraAngles e) {
        if (eye == null || e.getCamera().getEntity() != eye) return;
        float part = (float) e.getPartialTick(), t = age + part, in = ease((t - begin) / CinematicClient.in), out = ease((t - ride.end() + OUT) / OUT);
        Vec3 hold = spot.lerp(bomb, 0.06 * Math.min(1, t / ride.end())); // slowly closer
        Vec3 look = bomb.add(0, (wide ? 12 : 1) + 2 * ease((t - ride.blast()) / 30), 0).subtract(hold);
        float yaw = (float) (Mth.atan2(look.z, look.x) * Mth.RAD_TO_DEG) - 90, pitch = (float) (-Mth.atan2(look.y, look.horizontalDistance()) * Mth.RAD_TO_DEG);
        Vec3 at = fly(from, hold, in);
        yaw = Mth.rotLerp(in, fromYaw, yaw);
        pitch = Mth.lerp(in, fromPitch, pitch);
        clear = in;
        // dead or far away: no flight back, a cut
        if (out > 0 && !(back instanceof LivingEntity l && l.isDeadOrDying()) && back.distanceToSqr(at) < 100 * 100) {
            clear *= 1 - out;
            at = fly(at, back.getEyePosition(part), out);
            yaw = Mth.rotLerp(out, yaw, back.getViewYRot(part));
            pitch = Mth.lerp(out, pitch, back.getViewXRot(part));
        }
        eye.setPos(at.x, at.y - eye.getEyeHeight(), at.z);
        eye.setOldPosAndRot();
        e.setYaw(yaw);
        e.setPitch(pitch);
    }

    /** The mouse does not turn the body: sensitivity * 0.6 + 0.2 = 0. Last, the zoom of a gun changes it too. */
    @SubscribeEvent(priority = EventPriority.LOWEST)
    public static void onTurn(CalculatePlayerTurnEvent e) { if (away()) e.setMouseSensitivity(-1 / 3.0); }

    /** Before the game looks at the keys: nobody throws a gun away or opens the inventory while looking at something else. */
    @SubscribeEvent
    public static void onKeys(ClientTickEvent.Pre e) {
        if (!away()) return;
        var o = Minecraft.getInstance().options;
        for (KeyMapping key : List.of(o.keyDrop, o.keyInventory, o.keyAttack, o.keyUse, o.keyPickItem)) while (key.consumeClick()) {}
        for (KeyMapping key : o.keyHotbarSlots) while (key.consumeClick()) {}
    }

    /** Held buttons: the game would hit and use what is in front of the camera. */
    @SubscribeEvent
    public static void onClick(InputEvent.InteractionKeyMappingTriggered e) {
        if (!away()) return;
        e.setCanceled(true);
        e.setSwingHand(false);
    }

    @SubscribeEvent(priority = EventPriority.HIGHEST)
    public static void onHand(RenderHandEvent e) { if (away()) e.setCanceled(true); }

    @SubscribeEvent
    public static void onLayer(RenderGuiLayerEvent.Pre e) { if (eye != null && !LAYERS.contains(e.getName())) e.setCanceled(true); }

    @SubscribeEvent
    public static void onScreen(ScreenEvent.Opening e) {
        if (ride == null) return;
        if (e.getNewScreen() instanceof DeathScreen && e.getCurrentScreen() != null) e.setNewScreen(null); // a dead player closes the chat
        else if (e.getNewScreen() instanceof DeathScreen || e.getNewScreen() instanceof ReceivingLevelScreen) e.setCanceled(true);
    }

    @SubscribeEvent
    public static void onGui(RenderGuiEvent.Pre e) {
        if (eye == null) return;
        float t = age - ride.blast() + e.getPartialTick().getGameTimeDeltaPartialTick(false);
        if (t >= 0 && t < FLASH) e.getGuiGraphics().fill(0, 0, e.getGuiGraphics().guiWidth(), e.getGuiGraphics().guiHeight(), (int) (200 * (1 - t / FLASH)) << 24 | 0xFFF4E0);
    }

    // ---------------------------------------------------------------- beeps, blast, shock wave

    @SubscribeEvent
    public static void onTick(ClientTickEvent.Post e) {
        Minecraft mc = Minecraft.getInstance();
        if (ride == null || mc.isPaused()) return;
        boolean hold = !blown && age == ride.blast() - 1 && held++ < HOLD;
        if (mc.level != level || mc.player == null || !hold && ++age >= ride.end()) {
            stop();
            return;
        }
        if (eye == null) place();
        // the game only reports the position of the body while the camera is in it: without this a jump at the start means "flying", a kick
        if (eye != null && mc.player.tickCount % 5 == 0 && mc.player.isAlive() && !mc.player.isSpectator())
            mc.player.connection.send(new ServerboundMovePlayerPacket.Pos(mc.player.getX(), mc.player.getY(), mc.player.getZ(), mc.player.onGround()));
        if (hold) return;
        int t = age - ride.blast();
        if (t < 0) {
            if (age % (t < -24 ? 4 : t < -10 ? 3 : 2) == 0) play("mcvfog:bomb_beep", 0.6F);
            if (age % 5 == 0) McvFogClient.shake(2.2F + t / 25F, 12, false); // trembling, 0.6 to 2.2
            return;
        }
        if (t == 0) {
            c4Gone();
            double far = mc.gameRenderer.getMainCamera().getPosition().distanceTo(bomb);
            arrival = (int) Mth.clamp(far / WAVE, 10, 45);
            play("lrtactical:entity.grenade.m67.explode", 1);
            McvFogClient.shake(wide ? 4 : 9, 18, false);
            if (!wide) debris();
        }
        if (t > 0 && t <= WAVE_TIME && !wide) wave(t * WAVE);
        if (t > 0 && t == arrival) {
            play("minecraft:item.trident.thunder", 1);
            McvFogClient.shake(6.5F, 34, false);
            McvFogClient.shake(1.8F, 70, false);
        }
    }

    /** Not from a place in the world: equally loud for everybody, wherever the body stands. */
    private static void play(String sound, float volume) {
        Minecraft.getInstance().getSoundManager().play(SimpleSoundInstance.forUI(SoundEvent.createVariableRangeEvent(ResourceLocation.parse(sound)), 1, volume));
    }

    private static Particle particle(ParticleOptions type, double x, double y, double z, double vx, double vy, double vz, float size, int life) {
        Particle p = Minecraft.getInstance().particleEngine.createParticle(type, x, y, z, 0, 0, 0);
        if (p == null) return null;
        p.setParticleSpeed(vx, vy, vz);
        p.scale(size);
        p.setLifetime(life);
        return p;
    }

    /** Ring of dust on the ground, up to 60 puffs per tick. Walls stop it. */
    private static void wave(float radius) {
        var rng = level.random;
        int n = (int) Math.min(60, 12 + radius * 2.5F);
        double turn = rng.nextDouble() * 6.28;
        for (int i = 0; i < n; i++) {
            double a = turn + i * 6.2832 / n, x = bomb.x + Math.cos(a) * radius, z = bomb.z + Math.sin(a) * radius, y = bomb.y + 0.3 + rng.nextDouble() * 0.5;
            BlockPos at = BlockPos.containing(x, y, z);
            if (!level.getBlockState(at).getCollisionShape(level, at).isEmpty()) continue;
            Particle p = particle(ParticleTypes.CLOUD, x, y, z, Math.cos(a) * 0.5, 0.04, Math.sin(a) * 0.5, 2.2F, 12 + rng.nextInt(10));
            float grey = 0.72F + rng.nextFloat() * 0.2F;
            if (p != null) p.setColor(grey, grey * 0.95F, grey * 0.86F);
        }
    }

    /** Pieces of the floor fly up and fall down. No block breaks. */
    private static void debris() {
        var rng = level.random;
        BlockState floor = level.getBlockState(BlockPos.containing(bomb.x, bomb.y - 0.2, bomb.z));
        var type = new BlockParticleOption(ParticleTypes.BLOCK, floor.isAir() ? Blocks.SANDSTONE.defaultBlockState() : floor);
        for (int i = 0; i < 90; i++) particle(type, bomb.x, bomb.y + 0.5, bomb.z,
                rng.nextGaussian() * 0.35, 0.4 + rng.nextDouble() * 0.8, rng.nextGaussian() * 0.35, 2.5F, 35 + rng.nextInt(30));
    }

    @SubscribeEvent
    public static void onLogout(ClientPlayerNetworkEvent.LoggingOut e) { stop(); }

    private CinematicClient() {}
}
