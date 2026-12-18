package mcv.mcvfog;

import com.mojang.authlib.GameProfile;
import mcv.mcvfog.Killcam.Frame;
import mcv.mcvfog.Killcam.Replay;
import mcv.mcvfog.Killcam.Shot;
import net.minecraft.client.CameraType;
import net.minecraft.client.DeltaTracker;
import net.minecraft.client.KeyMapping;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.screens.ReceivingLevelScreen;
import net.minecraft.client.gui.screens.inventory.AbstractContainerScreen;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.player.RemotePlayer;
import net.minecraft.client.resources.DefaultPlayerSkin;
import net.minecraft.client.resources.PlayerSkin;
import net.minecraft.core.BlockPos;
import net.minecraft.network.chat.Component;
import net.minecraft.network.protocol.game.ServerboundMovePlayerPacket;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.sounds.SoundSource;
import net.minecraft.util.Mth;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EquipmentSlot;
import net.minecraft.world.entity.Marker;
import net.minecraft.world.entity.Pose;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.entity.projectile.Projectile;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.ClipContext;
import net.minecraft.world.phys.Vec3;
import net.neoforged.api.distmarker.Dist;
import net.neoforged.bus.api.EventPriority;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.LogicalSide;
import net.neoforged.fml.ModList;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.neoforge.client.event.CalculatePlayerTurnEvent;
import net.neoforged.neoforge.client.event.ClientPlayerNetworkEvent;
import net.neoforged.neoforge.client.event.ClientTickEvent;
import net.neoforged.neoforge.client.event.InputEvent;
import net.neoforged.neoforge.client.event.MovementInputUpdateEvent;
import net.neoforged.neoforge.client.event.RegisterGuiLayersEvent;
import net.neoforged.neoforge.client.event.RenderFrameEvent;
import net.neoforged.neoforge.client.event.RenderGuiLayerEvent;
import net.neoforged.neoforge.client.event.RenderHandEvent;
import net.neoforged.neoforge.client.event.RenderNameTagEvent;
import net.neoforged.neoforge.client.event.RenderPlayerEvent;
import net.neoforged.neoforge.client.event.ScreenEvent;
import net.neoforged.neoforge.client.event.ViewportEvent;
import net.neoforged.neoforge.client.event.sound.PlaySoundEvent;
import net.neoforged.neoforge.client.gui.VanillaGuiLayers;
import net.neoforged.neoforge.common.NeoForge;
import net.neoforged.neoforge.common.util.TriState;
import net.neoforged.neoforge.network.PacketDistributor;

import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

/**
 * Plays a killcam (Killcam). The camera looks through a marker in no world, like the bomb cinematic. The players of the tape are doubles that exist only
 * here. Tick n of the replay puts them at frame n of the tape, the pictures in between lie between frame n - 1 and n, for the camera as for them.
 */
@EventBusSubscriber(modid = McvFog.MODID, value = Dist.CLIENT)
public final class KillcamClient {
    private static final int FADE = 4;                  // ticks out of and into black
    private static final double RANGE = 150;            // trail of a bullet, blocks
    private static final int LOUD = 64, QUIET = 16;     // how far a gun is heard, with silencer

    private static final Set<ResourceLocation> LAYERS = Set.of(VanillaGuiLayers.BOSS_OVERLAY, VanillaGuiLayers.CHAT, VanillaGuiLayers.TAB_LIST,
            VanillaGuiLayers.SUBTITLE_OVERLAY, McvFog.id("kill_feed"), McvFog.id("top_bar"), McvFog.id("killcam"));
    private static final Set<SoundSource> MUTED = Set.of(SoundSource.PLAYERS, SoundSource.HOSTILE, SoundSource.NEUTRAL, SoundSource.BLOCKS);

    private static Replay replay;                       // null: none runs
    private static Frame[] eyes;                        // of the killer, smooth
    private static Ghost[] doubles;
    private static ClientLevel level;
    private static int age;
    private static Marker lens;
    private static boolean wide;                        // the killer stood where no blocks are loaded: seen from the side of the victim
    private static Entity back;                         // the camera before, and what the game wants to look through since then
    private static CameraType view;
    private static boolean own;                         // this sound belongs to the replay

    static boolean on() { return replay != null; }

    static void play(Replay r) {
        stop();
        Minecraft mc = Minecraft.getInstance();
        if (r.tape() == null || mc.player == null || mc.level == null) return;
        replay = r;
        level = mc.level;
        age = 0;
        eyes = Killcam.smooth(r.tape().frames()[0]);
        doubles = new Ghost[r.actors().size()];
        if (mc.screen instanceof AbstractContainerScreen) mc.player.closeContainer();
        if (mc.screen instanceof ReceivingLevelScreen) mc.setScreen(null); // the respawn was a moment ago
        back = mc.getCameraEntity() == null ? mc.player : mc.getCameraEntity();
        lens = CinematicClient.lens(level, back.getEyeHeight());
        wide = false;
        for (Frame f : eyes) wide |= !level.isLoaded(BlockPos.containing(eye(f)));
        tick();
    }

    private static void leave() {
        stop();
        if (Minecraft.getInstance().getConnection() != null) PacketDistributor.sendToServer(Killcam.Done.INSTANCE);
    }

    static void stop() {
        if (replay == null) return;
        replay = null;
        for (Ghost d : doubles) if (d != null) d.discard();
        Minecraft mc = Minecraft.getInstance();
        if (mc.player != null && mc.getCameraEntity() == lens) mc.setCameraEntity(back.isRemoved() || back.level() != mc.level ? mc.player : back);
        if (view != null) mc.options.setCameraType(view);
        view = null;
        lens = null;
        back = null;
        level = null;
        doubles = null;
        eyes = null;
    }

    // ---------------------------------------------------------------- tape

    @SubscribeEvent(priority = EventPriority.HIGHEST)
    public static void onTick(ClientTickEvent.Pre e) {
        Minecraft mc = Minecraft.getInstance();
        if (replay == null || mc.isPaused()) return;
        var o = mc.options;
        boolean skip = false;
        while (o.keySwapOffhand.consumeClick()) skip = true;
        for (KeyMapping key : List.of(o.keyDrop, o.keyInventory, o.keyAttack, o.keyUse, o.keyPickItem)) while (key.consumeClick()) {}
        for (KeyMapping key : o.keyHotbarSlots) while (key.consumeClick()) {}
        if (skip || mc.level != level || mc.player == null || IntroClient.on() || ++age >= replay.tape().length() + replay.tail()) {
            leave();
            return;
        }
        tick();
        wide |= !level.isLoaded(BlockPos.containing(eye(eyes[Math.min(age, eyes.length - 1)]))); // the body moved on, its blocks with it
        if (wide && victim(1) == null) {
            leave();
            return;
        }
        // the game only reports the position of the body while the camera is in it (test command: the body is alive)
        if (mc.player.tickCount % 5 == 0 && mc.player.isAlive() && !mc.player.isSpectator())
            mc.player.connection.send(new ServerboundMovePlayerPacket.Pos(mc.player.getX(), mc.player.getY(), mc.player.getZ(), mc.player.onGround()));
    }

    /** Before the entities tick: they go to frame number age in their own tick. */
    private static void tick() {
        Frame[][] frames = replay.tape().frames();
        for (int i = 0; i < frames.length; i++) {
            if (age >= frames[i].length) continue; // after the kill everybody stands, the victim falls
            Frame f = frames[i][age];
            Ghost d = doubles[i];
            if (f == null) { // dead: the body falls and lies there for a second
                if (d == null || i == 0 || d.isDeadOrDying() && d.deathTime < 20) continue;
                d.discard();
                doubles[i] = null;
                continue;
            }
            if (d == null) d = doubles[i] = new Ghost(i, f);
            d.follow(f);
        }
        int last = -1;
        for (Shot s : replay.tape().shots()) {
            if (s.tick() != age || s.track() >= doubles.length || doubles[s.track()] == null) continue;
            boolean first = s.track() != last; // pellets: one bang, many trails
            last = s.track();
            Frame f = s.track() == 0 ? eyes[age] : frames[s.track()][age];
            boolean pellet = replay.tape().shots().stream().filter(o -> o.tick() == s.tick() && o.track() == s.track()).count() > 1;
            trail(s, f, pellet);
            if (first && ModList.get().isLoaded("tacz")) Guns.fire(doubles[s.track()], replay.items().get(f.item()), s.silent(), s.track() != 0);
        }
    }

    private static Vec3 eye(Frame f) { return new Vec3(f.x(), f.y() + f.eye(), f.z()); }

    /** The way of the bullet again: to the first wall or player. */
    private static void trail(Shot s, Frame f, boolean pellet) {
        Vec3 from = eye(f), dir = Vec3.directionFromRotation(s.pitch(), s.yaw()), to = from.add(dir.scale(RANGE));
        to = level.clip(new ClipContext(from, to, ClipContext.Block.COLLIDER, ClipContext.Fluid.NONE, lens)).getLocation();
        for (int i = 0; i < doubles.length; i++) {
            if (doubles[i] == null || i == s.track()) continue;
            Optional<Vec3> hit = doubles[i].getBoundingBox().inflate(0.1).clip(from, to);
            if (hit.isPresent()) to = hit.get();
        }
        if (from.distanceTo(to) > 2.5) McvFogClient.tracer(from.add(dir.scale(2)).toVector3f(), to.toVector3f(), s.silent(), pellet); // not in the face, as in Ballistics
    }

    /** A player of the tape. Own id and UUID: the real one is in the world too. */
    private static final class Ghost extends RemotePlayer {
        private static int ids = -7400; // none of the server
        private final PlayerSkin skin;

        Ghost(int track, Frame f) {
            super(level, new GameProfile(UUID.randomUUID(), replay.actors().get(track).name())); // the name: color of the team
            UUID real = replay.actors().get(track).id();
            var info = Minecraft.getInstance().getConnection() == null ? null : Minecraft.getInstance().getConnection().getPlayerInfo(real);
            skin = info == null ? DefaultPlayerSkin.get(real) : info.getSkin();
            setId(--ids);
            noCulling = true; // the mod EntityCulling stops the tick of what it thinks is hidden
            entityData.set(DATA_PLAYER_MODE_CUSTOMISATION, (byte) 127); // jacket, hat and sleeves of the skin
            List<ItemStack> armor = replay.actors().get(track).armor();
            for (int i = 0; i < armor.size(); i++) setItemSlot(Killcam.ARMOR[i], armor.get(i));
            moveTo(f.x(), f.y(), f.z(), f.yaw(), f.pitch());
            setYHeadRot(f.yaw());
            setYBodyRot(f.yaw());
            setOldPosAndRot();
            level.addEntity(this);
        }

        void follow(Frame f) {
            lerpTo(f.x(), f.y(), f.z(), f.yaw(), f.pitch(), 1);
            lerpHeadTo(f.yaw(), 1);
            setPose(Pose.values()[Math.min(f.pose(), Pose.values().length - 1)]);
            setSprinting(f.is(Killcam.SPRINT));
            if (f.is(Killcam.SWING)) swing(InteractionHand.MAIN_HAND);
            ItemStack held = f.item() < replay.items().size() ? replay.items().get(f.item()) : ItemStack.EMPTY;
            if (getMainHandItem() != held) setItemInHand(InteractionHand.MAIN_HAND, held);
            if (f.is(Killcam.DEAD)) setHealth(0);
            if (ModList.get().isLoaded("tacz")) Guns.aim(this, f.aim());
        }

        @Override public PlayerSkin getSkin() { return skin; }
        @Override public boolean isPushable() { return false; }
        @Override protected void pushEntities() {}
    }

    // ---------------------------------------------------------------- what is hidden and muted

    /** For KillcamHideMixin: the world of now without its players, bullets, grenades and fresh bodies. The killer stays: his arms and gun are the first-person view (onBody). */
    public static boolean hides(Entity e) {
        if (replay == null) return false;
        if (e instanceof Ghost d) return d == doubles[1] && replay.actors().get(1).id().equals(replay.actors().get(0).id());
        return e instanceof Player || e instanceof Projectile || Killcam.corpse(e) && !replay.bodies().contains(e.getId());
    }

    @SubscribeEvent
    public static void onName(RenderNameTagEvent e) { if (e.getEntity() instanceof Ghost) e.setCanRender(TriState.FALSE); }

    /** The fight goes on around the body: its shots and steps do not belong here. */
    @SubscribeEvent(priority = EventPriority.HIGHEST)
    public static void onSound(PlaySoundEvent e) {
        if (replay != null && !own && e.getSound() != null && MUTED.contains(e.getSound().getSource())) e.setSound(null);
    }

    // ---------------------------------------------------------------- camera

    @SubscribeEvent
    public static void onFrame(RenderFrameEvent.Pre e) {
        if (replay == null) return;
        Minecraft mc = Minecraft.getInstance();
        if (mc.level != level || mc.player == null) {
            stop();
            return;
        }
        // respawn and watching a teammate (Spectate) set the camera too: that is where it goes back to
        if (mc.getCameraEntity() != lens) {
            if (mc.getCameraEntity() != null) back = mc.getCameraEntity();
            mc.setCameraEntity(lens);
        }
        if (!mc.options.getCameraType().isFirstPerson()) {
            view = mc.options.getCameraType();
            mc.options.setCameraType(CameraType.FIRST_PERSON);
        }
    }

    private static Frame at(Frame[] f, float part) {
        int last = f.length - 1;
        return Killcam.between(f[Mth.clamp(age - 1, 0, last)], f[Math.min(age, last)], part);
    }

    /** Comes before the game reads the position of the camera entity, so the marker is moved here, every frame. First, shake and the like are added later. */
    @SubscribeEvent(priority = EventPriority.HIGHEST)
    public static void onCamera(ViewportEvent.ComputeCameraAngles e) {
        if (replay == null || e.getCamera().getEntity() != lens) return;
        Frame f = at(eyes, (float) e.getPartialTick());
        Vec3 at = eye(f);
        float yaw = f.yaw(), pitch = f.pitch();
        if (wide && victim((float) e.getPartialTick()) instanceof Vec3 v) { // over the shoulder of the victim
            Vec3 look = at.subtract(v).normalize();
            Vec3 behind = v.subtract(look.scale(3)).add(0, 0.8, 0);
            at = level.clip(new ClipContext(v, behind, ClipContext.Block.VISUAL, ClipContext.Fluid.NONE, lens)).getLocation().add(look.scale(0.2));
            yaw = (float) (Mth.atan2(look.z, look.x) * Mth.RAD_TO_DEG) - 90;
            pitch = (float) (-Mth.atan2(look.y, look.horizontalDistance()) * Mth.RAD_TO_DEG);
        }
        lens.setPos(at.x, at.y - lens.getEyeHeight(), at.z);
        lens.setOldPosAndRot();
        e.setYaw(yaw);
        e.setPitch(pitch);
    }

    /** Eye of the victim. null: not on the tape, or not loaded either. */
    private static Vec3 victim(float part) {
        if (doubles[1] == null) return null;
        Vec3 v = doubles[1].getPosition(part).add(0, 1.6, 0);
        return level.isLoaded(BlockPos.containing(v)) ? v : null;
    }

    /** Scope of the killer. TaCZ does it only for a living camera entity. */
    @SubscribeEvent
    public static void onFov(ViewportEvent.ComputeFov e) {
        if (replay == null || e.getCamera().getEntity() != lens || wide || !ModList.get().isLoaded("tacz")) return;
        Frame f = at(eyes, (float) e.getPartialTick());
        if (f.aim() > 0 && f.item() < replay.items().size()) e.setFOV(Guns.zoom(replay.items().get(f.item()), f.aim(), e.getFOV()));
    }

    /** The mouse does not turn the body: sensitivity * 0.6 + 0.2 = 0. */
    @SubscribeEvent(priority = EventPriority.LOWEST)
    public static void onTurn(CalculatePlayerTurnEvent e) { if (on()) e.setMouseSensitivity(-1 / 3.0); }

    @SubscribeEvent(priority = EventPriority.LOWEST)
    public static void onMove(MovementInputUpdateEvent e) {
        if (!on()) return;
        var in = e.getInput();
        in.forwardImpulse = in.leftImpulse = 0;
        in.up = in.down = in.left = in.right = in.jumping = in.shiftKeyDown = false;
    }

    @SubscribeEvent
    public static void onClick(InputEvent.InteractionKeyMappingTriggered e) {
        if (!on()) return;
        e.setCanceled(true);
        e.setSwingHand(false);
    }

    /**
     * The killer's own arms and gun: his double is drawn around the camera without head, hat and helmet, body turned with the view.
     * Not TaCZ's first-person gun: that reads the state of the local player (held item, aim, animations) and the game draws no hand for a spectator.
     */
    private static ItemStack helmet;

    @SubscribeEvent
    public static void onBody(RenderPlayerEvent.Pre e) {
        if (replay == null || wide || e.getEntity() != doubles[0]) return;
        Ghost g = doubles[0];
        float part = e.getPartialTick();
        g.yBodyRot = g.yBodyRotO = Mth.rotLerp(part, g.yHeadRotO, g.yHeadRot);
        e.getRenderer().getModel().head.visible = e.getRenderer().getModel().hat.visible = false;
        helmet = g.getItemBySlot(EquipmentSlot.HEAD);
        g.setItemSlot(EquipmentSlot.HEAD, ItemStack.EMPTY);
    }

    @SubscribeEvent
    public static void onBodyDone(RenderPlayerEvent.Post e) {
        if (helmet == null || replay == null || e.getEntity() != doubles[0]) return;
        e.getRenderer().getModel().head.visible = e.getRenderer().getModel().hat.visible = true;
        doubles[0].setItemSlot(EquipmentSlot.HEAD, helmet);
        helmet = null;
    }

    @SubscribeEvent(priority = EventPriority.HIGHEST)
    public static void onHand(RenderHandEvent e) { if (on()) e.setCanceled(true); }

    @SubscribeEvent
    public static void onScreen(ScreenEvent.Opening e) { if (on() && e.getNewScreen() instanceof ReceivingLevelScreen) e.setCanceled(true); }

    // ---------------------------------------------------------------- picture

    @SubscribeEvent
    public static void onLayer(RenderGuiLayerEvent.Pre e) { if (on() && !LAYERS.contains(e.getName())) e.setCanceled(true); }

    private static void draw(GuiGraphics g, DeltaTracker delta) {
        Minecraft mc = Minecraft.getInstance();
        if (replay == null) return;
        int w = g.guiWidth(), h = g.guiHeight();
        float t = age + delta.getGameTimeDeltaPartialTick(false), end = replay.tape().length() + replay.tail();
        float black = Math.max(1 - t / FADE, 1 - (end - t) / FADE);
        if (black > 0) g.fill(0, 0, w, h, (int) (255 * Math.min(1, black)) << 24);
        if (mc.options.hideGui) return;

        if (!wide) { // the crosshair of the killer
            g.fill(w / 2 - 4, h / 2, w / 2 + 5, h / 2 + 1, 0xC0FFFFFF);
            g.fill(w / 2, h / 2 - 4, w / 2 + 1, h / 2 + 5, 0xC0FFFFFF);
        }

        ItemStack weapon = replay.weapon();
        Component gun = weapon.isEmpty() ? Component.empty() : weapon.getHoverName();
        Component info = Component.literal(replay.dist() + " m   " + (replay.hp() < 0 ? "dead" : replay.hp() + "% health"));
        int name = mc.font.width(replay.name()), icon = weapon.isEmpty() ? 0 : 22, width = name + 10 + icon + mc.font.width(gun) + 10 + mc.font.width(info);
        int x = (w - width) / 2, y = h - 52;
        g.fill(x - 8, y - 18, x + width + 8, y + 14, 0x90000000);
        g.drawCenteredString(mc.font, "KILLCAM", w / 2, y - 13, 0xFF5555);
        g.drawString(mc.font, replay.name(), x, y, 0xFFFFFF);
        x += name + 10;
        if (icon > 0) g.renderItem(weapon, x, y - 4);
        g.drawString(mc.font, gun, x + icon, y, 0xFFFFFF);
        g.drawString(mc.font, info, x + icon + mc.font.width(gun) + 10, y, 0xC0C0C0);

        Component skip = Component.literal("Press ").append(mc.options.keySwapOffhand.getTranslatedKeyMessage()).append(" to skip"); // looks like SkipClient
        int sx = w - mc.font.width(skip) - 12, sy = h - 22;
        g.fill(sx - 5, sy - 4, w - 7, sy + 12, 0x90000000);
        g.drawString(mc.font, skip, sx, sy, 0xFFFFFF);
    }

    @SubscribeEvent
    public static void onLogout(ClientPlayerNetworkEvent.LoggingOut e) { stop(); }

    @EventBusSubscriber(modid = McvFog.MODID, value = Dist.CLIENT, bus = EventBusSubscriber.Bus.MOD)
    public static final class Layer {
        @SubscribeEvent
        public static void register(RegisterGuiLayersEvent e) { e.registerAboveAll(McvFog.id("killcam"), KillcamClient::draw); }
    }

    /** Own class: only loaded when TaCZ is installed. */
    private static final class Guns {
        /** Bang, and for everybody but the killer the muzzle flash and the recoil of the arms, the way TaCZ shows the shot of another player. */
        static void fire(Ghost by, ItemStack gun, boolean silent, boolean seen) {
            var type = com.tacz.guns.api.item.IGun.getIGunOrNull(gun);
            if (type == null) return;
            NeoForge.EVENT_BUS.post(new com.tacz.guns.api.event.common.GunFireEvent(by, gun, LogicalSide.CLIENT)); // flash and kick, the killer's too
            // TaCZ makes it quieter with the distance to the own body, which lies somewhere else: so from the camera here, and a range that the body does not matter for
            double far = Minecraft.getInstance().gameRenderer.getMainCamera().getPosition().distanceTo(by.getEyePosition()) / (silent ? QUIET : LOUD);
            if (seen && far >= 1) return;
            float volume = 0.8F * (float) (seen ? (1 - far) * (1 - far) : 1), pitch = 0.9F + level.random.nextFloat() * 0.125F;
            own = true;
            try {
                com.tacz.guns.client.sound.SoundPlayManager.playMessageSound(new com.tacz.guns.network.message.ServerMessageSound(by.getId(), type.getGunId(gun), type.getGunDisplayId(gun),
                        silent ? com.tacz.guns.sound.SoundManager.SILENCE_3P_SOUND : com.tacz.guns.sound.SoundManager.SHOOT_3P_SOUND, volume, pitch, 1_000_000));
            } finally {
                own = false;
            }
        }

        static void aim(Ghost d, float aim) {
            var data = com.tacz.guns.entity.sync.core.SyncedEntityData.instance();
            data.set(d, com.tacz.guns.entity.sync.ModSyncedEntityData.AIMING_PROGRESS_KEY, aim);
            data.set(d, com.tacz.guns.entity.sync.ModSyncedEntityData.IS_AIMING_KEY, aim > 0.5F);
        }

        static double zoom(ItemStack gun, float aim, double fov) {
            var type = com.tacz.guns.api.item.IGun.getIGunOrNull(gun);
            return type == null ? fov : com.tacz.guns.util.math.MathUtil.magnificationToFov(1 + (type.getAimingZoom(gun) - 1) * aim, fov);
        }
    }

    private KillcamClient() {}
}
