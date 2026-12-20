package mcv.mcvfog;

import mcv.mcvfog.actor.Actor;
import mcv.mcvfog.actor.Vehicle;
import net.minecraft.ChatFormatting;
import net.minecraft.Util;
import net.minecraft.client.CameraType;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.screens.ReceivingLevelScreen;
import net.minecraft.client.gui.screens.inventory.AbstractContainerScreen;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.resources.sounds.AbstractTickableSoundInstance;
import net.minecraft.client.resources.sounds.SoundInstance;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.MutableComponent;
import net.minecraft.network.protocol.game.ServerboundMovePlayerPacket;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.sounds.SoundSource;
import net.minecraft.util.Mth;
import net.minecraft.util.RandomSource;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.Marker;
import net.minecraft.world.phys.Vec3;
import net.neoforged.api.distmarker.Dist;
import net.neoforged.bus.api.EventPriority;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.neoforge.client.event.ClientPlayerNetworkEvent;
import net.neoforged.neoforge.client.event.ClientTickEvent;
import net.neoforged.neoforge.client.event.InputEvent;
import net.neoforged.neoforge.client.event.RenderFrameEvent;
import net.neoforged.neoforge.client.event.RenderGuiEvent;
import net.neoforged.neoforge.client.event.RenderGuiLayerEvent;
import net.neoforged.neoforge.client.event.RenderHandEvent;
import net.neoforged.neoforge.client.event.RenderPlayerEvent;
import net.neoforged.neoforge.client.event.ScreenEvent;
import net.neoforged.neoforge.client.event.ViewportEvent;
import net.neoforged.neoforge.client.gui.VanillaGuiLayers;
import org.joml.Vector3f;

import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

import static java.util.Map.entry;

/**
 * Picture and sound of the intro (Intro): a flight over the town under title and decoding text, then the shots of the server, at last the flight into the own body.
 * The camera is a marker like in CinematicClient, which also blocks mouse, keys, clicks and hand while on() is true.
 * The flight home is slow motion, not a stop: the doubles run the last steps to their places, then real players take over and can play while the camera still comes down.
 * Slow is only the clock of this client (its tick rate) and, on the server, the way of the doubles: both follow Intro.pace.
 */
@EventBusSubscriber(modid = McvFog.MODID, value = Dist.CLIENT)
public final class IntroClient {
    // Values to tune
    private static final int SPEED = 2;                             // letters decoded per tick
    private static final int FADE = 100;                            // ticks the music needs to go away in the buy phase
    private static final double CLOSE = 8, GONE = 100;              // blocks to the camera: full loudness, silent; evenly less between them
    private static final float WALLS = 0.5F;                        // loudness of the truck while the camera is inside
    private static final float TRUCK_WIND = 0.35F, ROOM_WIND = 0.1F; // loudness of the wind inside the truck and in the hideout
    private static final float WAIL = 0.8F, FAR = 0.15F;            // siren: loudness inside the truck, and the least of it wherever the camera is
    private static final int LEAVE = 20;                            // ticks the sounds of the world need to go away when the film is over
    private static final float WIDE = 350;                          // blocks until the fog ends, at least: the haze of clear weather (mcv:weather/fog/base)
    private static final int SILENCE = 600;                         // ticks without a word of the server: give the camera back

    private static final Set<ResourceLocation> LAYERS = Set.of(VanillaGuiLayers.CHAT, VanillaGuiLayers.TAB_LIST, VanillaGuiLayers.SUBTITLE_OVERLAY, McvFog.id("skip"));
    private static final ResourceLocation ALT = ResourceLocation.withDefaultNamespace("alt"); // enchanting table, has only letters
    private static final String STATUS = "MISSION STATUS: ", ACTIVE = "ACTIVE";
    private static final RandomSource DICE = RandomSource.create();

    private static boolean on;
    private static boolean free;                                    // flight home: the player has control, only the camera is still on the way
    private static long began;                                      // ms, start of the flight home: it does not slow down itself
    private static float rate, homeYaw;                             // tick rate before the slow motion (0: normal speed), yaw of the body at its start
    private static int clock, silent, dark;                         // dark: ticks left of the fade from black after a skip
    private static List<String> lines = List.of();
    private static ClientLevel level;
    private static Marker eye;
    private static Entity back;
    private static CameraType view;                                 // third person before the film
    private static Intro.Shot shot;                                 // null: black, the chunks are loading
    private static int age;
    private static Vec3 start;                                      // where this shot begins
    private static Vec3 aim, aimO;                                  // place of the followed vehicle, a little behind it
    private static float yaw, pitch, fov, startFov;
    private static final List<Tune> TUNES = new ArrayList<>();

    /** The player cannot do anything. */
    static boolean on() { return on && !free; }

    /** For LocalPlayerMixin: keys move the body although the camera is not in it. */
    public static boolean free() { return on && free; }

    /** For IntroReachMixin: blocks that are drawn. From the end of the film on the server sends no more than always. */
    public static float reach(float blocks) { return on() ? Math.max(blocks, Intro.REACH * 16) : blocks; }

    /** For IntroFogMixin: where the fog ends. In the flight home the storm comes back. */
    public static float fog(float end) {
        if (!on || end >= WIDE) return end;
        return home() ? Mth.lerp(ease(progress(0)), WIDE, end) : WIDE;
    }

    // ---------------------------------------------------------------- orders of the server

    static void film(Intro.Film f) {
        Minecraft mc = Minecraft.getInstance();
        silent = 0;
        if (f.clock() == Intro.OVER) {
            if (on && home()) { // the rest of the flight belongs to the player
                free = true;
                for (var p : level.players()) p.yBodyRot = p.yBodyRotO = p.getYRot(); // like the double before: a standing body turns late
                silence();
                return;
            }
            boolean cut = on;
            stop();
            if (cut) dark = 10;
            return;
        }
        if (mc.player == null || mc.level == null) return;
        if (on && (free || level != mc.level)) stop();
        clock = f.clock();
        lines = List.of("LOCATION: MILAN, ITALY", "COORDINATES: 45.4641 N, 9.1919 E",
                "DATE: " + LocalDate.now().format(DateTimeFormatter.ofPattern("d MMMM yyyy", Locale.ENGLISH)).toUpperCase(Locale.ROOT),
                "SUSPECTS: " + f.t(), "OPERATORS: " + f.ct());
        mc.level.getChunkSource().updateViewRadius(Intro.ROOMY); // only room in the memory, the render distance stays
        if (on) return;
        CinematicClient.stop(); // a bomb test: its camera must not be the one to go back to
        on = true;
        level = mc.level;
        shot = null;
        if (mc.screen instanceof AbstractContainerScreen) mc.player.closeContainer();
        if (mc.screen instanceof ReceivingLevelScreen) mc.setScreen(null);
        back = mc.getCameraEntity() == null ? mc.player : mc.getCameraEntity();
        eye = CinematicClient.lens(level, back.getEyeHeight());
        eye.setPos(back.position());
        eye.setOldPosAndRot();
    }

    static void shot(Intro.Shot s) {
        silent = 0;
        if (!on) return;
        Vec3 from = new Vec3(s.from());
        // the flight home begins where the camera is, when that is the same view
        boolean on = shot != null && (s.flags() & Intro.HOME) != 0 && eye.getEyePosition().distanceToSqr(from) < 25;
        start = on ? eye.getEyePosition() : from;
        startFov = on ? fov : s.fov();
        shot = s;
        age = 0;
        if (home()) {
            began = Util.getMillis();
            homeYaw = Minecraft.getInstance().player.getYRot();
            if (rate == 0) rate = level.tickRateManager().tickrate();
        }
        aim = aimO = target();
        McvFogClient.inside((s.flags() & Intro.ROOM) != 0);
    }

    static void play(Intro.Play p) {
        silent = 0;
        if (!on) return;
        sound(p);
    }

    /** The first shot, title and text lie over it. */
    private static boolean flight() { return shot != null && (shot.flags() & Intro.TEXTS) != 0; }

    private static boolean home() { return shot != null && (shot.flags() & Intro.HOME) != 0; }

    private static void silence() {
        for (Tune t : TUNES) t.end();
        TUNES.clear();
    }

    private static void stop() {
        silence();
        if (!on) return;
        if (rate > 0) level.tickRateManager().setTickRate(rate);
        rate = 0;
        on = false;
        Minecraft mc = Minecraft.getInstance();
        if (mc.player != null && mc.getCameraEntity() == eye) mc.setCameraEntity(back.isRemoved() || back.level() != mc.level ? mc.player : back);
        if (view != null) mc.options.setCameraType(view);
        if (!free) McvFogClient.inside(false); // the server sends the truth after it, or has already done so
        free = false;
        view = null;
        eye = null;
        back = null;
        level = null;
        shot = null;
        aim = aimO = null;
    }

    // ---------------------------------------------------------------- camera

    private static Vec3 target() {
        Entity e = shot.at() < 0 ? null : level.getEntity(shot.at());
        return e == null ? null : e.position().add(0, 1.4, 0);
    }

    @SubscribeEvent
    public static void onFrame(RenderFrameEvent.Pre e) {
        if (!on) return;
        Minecraft mc = Minecraft.getInstance();
        if (mc.level != level || mc.player == null) {
            stop();
            return;
        }
        if (mc.getCameraEntity() != eye) { // teleport, respawn and Spectate set it too: that is where it goes back to
            if (mc.getCameraEntity() != null) back = mc.getCameraEntity();
            mc.setCameraEntity(eye);
        }
        if (!mc.options.getCameraType().isFirstPerson()) {
            view = mc.options.getCameraType();
            mc.options.setCameraType(CameraType.FIRST_PERSON);
        }
        if (home()) slow(mc);
        mc.options.hideGui = false; // F1 would also hide the black and the skip text
    }

    /** The world gets faster from frame to frame, then the camera is in the body. */
    private static void slow(Minecraft mc) {
        // the others come from far away in this moment: they stand at their places, they do not glide there
        for (var p : level.players()) if (p != mc.player && p.distanceToSqr(p.lerpTargetX(), p.lerpTargetY(), p.lerpTargetZ()) > 64) p.moveTo(p.lerpTargetX(), p.lerpTargetY(), p.lerpTargetZ());
        float u = progress(0);
        if (u >= 1 && free) stop();
        else level.tickRateManager().setTickRate(rate * Intro.pace(u));
    }

    /** 0 to 1. The flight home follows the real time, all others the ticks. */
    private static float progress(float part) { return Mth.clamp(home() ? (Util.getMillis() - began) / (shot.ticks() * 50F) : (age + part) / shot.ticks(), 0, 1); }

    private static float ease(float t) {
        t = Mth.clamp(t, 0, 1);
        return t * t * t * (t * (t * 6 - 15) + 10);
    }

    /** First, the shake is added later. The marker is moved here, every frame, before the game reads its position. */
    @SubscribeEvent(priority = EventPriority.HIGHEST)
    public static void onCamera(ViewportEvent.ComputeCameraAngles e) {
        if (!on || shot == null || e.getCamera().getEntity() != eye) return;
        Vec3[] v = view((float) e.getPartialTick());
        Vec3 at = v[0], d = v[1].subtract(at);
        if (d.lengthSqr() > 1.0E-4) {
            yaw = (float) (Mth.atan2(d.z, d.x) * Mth.RAD_TO_DEG) - 90;
            pitch = (float) (-Mth.atan2(d.y, d.horizontalDistance()) * Mth.RAD_TO_DEG);
        }
        eye.setPos(at.x, at.y - eye.getEyeHeight(), at.z);
        eye.setOldPosAndRot();
        e.setYaw(yaw);
        e.setPitch(pitch);
    }

    /** Where the camera of this shot is now, and what it looks at. */
    private static Vec3[] view(float part) {
        float u = progress(part);
        Vec3 at, look;
        if (home()) {
            // a curve that comes down into the head from behind and above, over the truck if the double stands at it
            Entity me = Minecraft.getInstance().player;
            Vec3 head = me.getEyePosition(part), front = me.getViewVector(part), over = head.subtract(Vec3.directionFromRotation(0, homeYaw).scale(3)).add(0, 4, 0);
            u = u * u * (3 - 2 * u); // softer than ease: no rush past people in slow motion
            at = start.lerp(over, u).lerp(over.lerp(head, u), u);
            look = new Vec3(shot.look()).lerp(head.add(front.scale(8 * u)), ease(u * 2));
        } else if (!shot.way().isEmpty()) {
            if (!flight()) u = ease(u);
            at = along(0, u);
            look = along(1, u);
        } else {
            at = start.lerp(new Vec3(shot.to()), u * (2 - u));
            look = aim != null ? aimO.lerp(aim, part) : new Vec3(shot.look());
            Entity v = shot.in() < 0 ? null : level.getEntity(shot.in());
            if (v != null) {
                at = inside(v, at, part);
                look = inside(v, look, part);
            } else if (shot.in() >= 0) at = look = eye.getEyePosition(); // it comes in a moment
        }
        return new Vec3[]{at, look};
    }

    /** Smooth curve through the points of the flight, 0: camera, 1: what it looks at. */
    private static Vec3 along(int which, float u) {
        var way = shot.way();
        int last = way.size() / 2 - 1, k = Math.min((int) (u * last), last - 1);
        float t = u * last - k;
        Vec3[] p = new Vec3[4];
        for (int i = 0; i < 4; i++) p[i] = new Vec3(way.get(Mth.clamp(k - 1 + i, 0, last) * 2 + which));
        return new Vec3(Mth.catmullrom(t, (float) p[0].x, (float) p[1].x, (float) p[2].x, (float) p[3].x), Mth.catmullrom(t, (float) p[0].y, (float) p[1].y, (float) p[2].y, (float) p[3].y),
                Mth.catmullrom(t, (float) p[0].z, (float) p[1].z, (float) p[2].z, (float) p[3].z));
    }

    /** (left, up, front) of a vehicle in the world. */
    private static Vec3 inside(Entity v, Vec3 p, float part) {
        float r = Mth.rotLerp(part, v.yRotO, v.getYRot()) * Mth.DEG_TO_RAD, sin = Mth.sin(r), cos = Mth.cos(r);
        return v.getPosition(part).add(p.x * cos - p.z * sin, p.y, p.x * sin + p.z * cos);
    }

    @SubscribeEvent(priority = EventPriority.LOWEST)
    public static void onFov(ViewportEvent.ComputeFov e) {
        if (!on || shot == null || !e.usedConfiguredFov()) return;
        fov = Mth.lerp(ease(progress((float) e.getPartialTick())), startFov, home() ? (float) e.getFOV() : shot.fovTo());
        e.setFOV(fov);
    }

    /** Only the doubles are in the picture, in the flight home the real ones. The own one not any more when the camera gets into the head. */
    @SubscribeEvent
    public static void onPlayer(RenderPlayerEvent.Pre e) {
        if (on && (!free || e.getEntity() == Minecraft.getInstance().player && e.getEntity().getEyePosition().distanceToSqr(eye.getEyePosition()) < 2.5)) e.setCanceled(true);
    }

    /** Flight home: no hand in front of a camera that is still in the air, and no click on what is in front of it. */
    @SubscribeEvent(priority = EventPriority.HIGHEST)
    public static void onHand(RenderHandEvent e) { if (free()) e.setCanceled(true); }

    @SubscribeEvent
    public static void onClick(InputEvent.InteractionKeyMappingTriggered e) {
        if (!free()) return;
        e.setCanceled(true);
        e.setSwingHand(false);
    }

    @SubscribeEvent
    public static void onLayer(RenderGuiLayerEvent.Pre e) { if (on && !LAYERS.contains(e.getName())) e.setCanceled(true); }

    // ---------------------------------------------------------------- tick

    @SubscribeEvent
    public static void onTick(ClientTickEvent.Post e) {
        Minecraft mc = Minecraft.getInstance();
        if (dark > 0) dark--;
        if (!on || mc.isPaused()) return;
        if (++silent > SILENCE || mc.player == null || mc.level != level) {
            stop();
            return;
        }
        // the game only reports the position of the body while the camera is in it (see CinematicClient)
        if (!free && mc.player.tickCount % 5 == 0 && mc.player.isAlive() && !mc.player.isSpectator())
            mc.player.connection.send(new ServerboundMovePlayerPacket.Pos(mc.player.getX(), mc.player.getY(), mc.player.getZ(), mc.player.onGround()));
        if (mc.player.tickCount % 50 == 0) mc.getMusicManager().stopPlaying(); // also keeps the next song of the game away
        TUNES.removeIf(Tune::isStopped);
        if (clock >= 0) {
            int before = decoded();
            clock++;
            if (flight() && clock % 2 == 0 && decoded() > before) sound(new Intro.Play("intro_tick", 0, false, Intro.NOBODY, new Vector3f(), 1));
        }
        if (shot == null) return;
        age++;
        if (age < 4 && (shot.flags() & Intro.FLASH) != 0) for (Entity a : level.entitiesForRendering()) if (a instanceof Actor d) d.snap(); // the cut moved them a few steps
        Vec3 to = target();
        if (to != null) {
            aimO = aim == null ? to : aim;
            aim = aimO.lerp(to, 0.45);
        }
        if (shot.rumble() > 0 && age % 5 == 1) {
            double near = to == null ? 1 : Mth.clamp(1 - to.distanceTo(eye.position()) / 18, 0, 1);
            if (near > 0.05) McvFogClient.shake((float) (shot.rumble() * near), 9, false);
        }
    }

    /** "Loading terrain" after a relog waits for the place of the body, the picture is somewhere else. */
    @SubscribeEvent
    public static void onScreen(ScreenEvent.Opening e) { if (on && e.getNewScreen() instanceof ReceivingLevelScreen) e.setCanceled(true); }

    @SubscribeEvent
    public static void onLogout(ClientPlayerNetworkEvent.LoggingOut e) { stop(); }

    // ---------------------------------------------------------------- text

    /** Letters of line i that can be read now. */
    private static int decoded(int i) { return Mth.clamp((clock - Intro.TEXT - i * Intro.LINE) * SPEED, 0, lines.get(i).length()); }

    private static int status() { return Mth.clamp((clock - Intro.STATUS) * SPEED, 0, STATUS.length() + ACTIVE.length()); }

    private static int decoded() {
        int n = status();
        for (int i = 0; i < lines.size(); i++) n += decoded(i);
        return n;
    }

    /** The first n letters, behind them up to 5 in the letters of the enchanting table. */
    private static MutableComponent text(String all, int n) {
        StringBuilder rest = new StringBuilder();
        for (int i = n; i < Math.min(all.length(), n + 5); i++) rest.append((char) ('a' + DICE.nextInt(26)));
        return Component.literal(all.substring(0, n)).append(Component.literal(rest.toString()).withStyle(s -> s.withFont(ALT).withColor(ChatFormatting.GRAY)));
    }

    /** x: left edge, or the middle when centered. alpha 0..1. */
    private static void write(GuiGraphics g, Component text, float x, float y, float scale, boolean centered, int color, float alpha) {
        int a = (int) (255 * Mth.clamp(alpha, 0, 1));
        if (a < 5) return; // the game draws such small values opaque
        var font = Minecraft.getInstance().font;
        g.pose().pushPose();
        g.pose().translate(centered ? x - font.width(text) * scale / 2 : x, y, 0);
        g.pose().scale(scale, scale, 1);
        g.drawString(font, text, 0, 0, a << 24 | color, true);
        g.pose().popPose();
    }

    /** Under the layers that are left, so the skip text stays on top. */
    @SubscribeEvent
    public static void onGui(RenderGuiEvent.Pre e) {
        GuiGraphics g = e.getGuiGraphics();
        int w = g.guiWidth(), h = g.guiHeight();
        float part = e.getPartialTick().getGameTimeDeltaPartialTick(false);
        if (!on) {
            if (dark > 0) g.fill(0, 0, w, h, (int) (255 * Mth.clamp((dark - part) / 10, 0, 1)) << 24);
            return;
        }
        if (shot == null) {
            g.fill(0, 0, w, h, 0xFF000000);
            return;
        }
        float t = age + part;
        if (flight()) { // darker, most at the top and bottom edge: the text must be readable over bright roofs
            g.fill(0, 0, w, h, 0x48000000);
            g.fillGradient(0, 0, w, h / 2, 0xA0000000, 0);
            g.fillGradient(0, h / 2, w, h, 0, 0xA0000000);
            if (t < 15) g.fill(0, 0, w, h, (int) (255 * (1 - t / 15)) << 24);
            titles(g, w, h, clock + part);
            return;
        }
        int bar = (int) (h * 0.09F * (home() ? 1 - ease(progress(part)) : 1));
        if (bar > 0) {
            g.fill(0, 0, w, bar, 0xFF000000);
            g.fill(0, h - bar, w, h, 0xFF000000);
        }
        if ((shot.flags() & Intro.FLASH) != 0 && t < 10) g.fill(0, 0, w, h, (int) (255 * (1 - t / 10)) << 24 | 0xFFFFFF);
    }

    private static void titles(GuiGraphics g, int w, int h, float t) {
        float alpha = Math.min((t - 4) / 5, (Intro.TEXT - 1 - t) / 6), big = w / 80F;
        write(g, Component.literal("MCV").withStyle(ChatFormatting.BOLD), w / 2F, h * 0.34F, big, true, 0xFFFFFF, alpha);
        write(g, Component.literal("BOMB DEFUSAL"), w / 2F, h * 0.34F + big * 11, w / 260F, true, 0xD0D0D0, alpha);
        float size = w / 430F;
        for (int i = 0; i < lines.size(); i++)
            if (clock >= Intro.TEXT + i * Intro.LINE) write(g, text(lines.get(i), decoded(i)), w * 0.05F, h * 0.09F + i * size * 14, size, false, 0xFFFFFF, 1);
        if (clock < Intro.STATUS) return;
        int n = status();
        MutableComponent line = text(STATUS, Math.min(n, STATUS.length()));
        if (n >= STATUS.length()) line.append(text(ACTIVE, n - STATUS.length()).withStyle(ChatFormatting.RED));
        write(g, line, w / 2F, h * 0.62F, w / 190F, true, 0xFFFFFF, 1);
    }

    // ---------------------------------------------------------------- sound

    /**
     * How loud each sound is, 0 to 1, close to the camera. The files are all equally loud, so this is only the mix: effects over music, engine over idle, people quietest.
     * In the world it gets less with the distance (CLOSE, GONE) and inside the truck (WALLS).
     */
    private static final Map<String, Float> GAINS = Map.ofEntries(
            entry("intro_title", 1F), entry("intro_go", 1F), entry("intro_status", 0.8F), entry("intro_music", 0.5F), entry("intro_music2", 0.5F), entry("intro_tick", 0.35F),
            entry("intro_engine_redline", 1F), entry("intro_tyres", 0.9F), entry("intro_engine_drive", 0.8F), entry("intro_brake", 0.8F), entry("intro_doors", 0.8F),
            entry("intro_siren", 0.6F), entry("intro_engine_idle", 0.5F), entry("intro_land", 0.5F), entry("intro_steps", 0.35F),
            entry("intro_thump", 0.9F), entry("intro_knife", 0.9F), entry("intro_doors_truck", 0.8F), entry("intro_whoosh", 0.7F), entry("intro_paper", 0.5F), entry("intro_bag", 0.5F),
            entry("intro_gear", 0.4F), entry("intro_wind", 0.35F), entry("intro_room", 0.3F), entry("intro_clock", 0.25F), entry("pass_music1", 0.5F), entry("pass_music2", 0.5F));

    /** No intro_engine_redline in sounds.json: drive. Others: null, silent. */
    private static String known(String name) {
        for (String n : name.equals("intro_engine_redline") ? List.of(name, "intro_engine_drive") : List.of(name))
            if (Minecraft.getInstance().getSoundManager().getSoundEvent(McvFog.id(n)) != null) return n;
        return null;
    }

    /** Where on the vehicle (or double) it is made. */
    private static Vec3 source(Entity e, String name) {
        if (!(e instanceof Vehicle v)) return e.position().add(0, name.equals("intro_steps") || name.equals("intro_land") ? 0 : 1, 0);
        return switch (name) {
            case "intro_doors", "intro_doors_truck" -> v.anchor("exit").add(0, 1, 0);
            case "intro_tyres", "intro_brake" -> inside(v, new Vec3(0, 0.3, -2), 1);
            case "intro_siren" -> inside(v, new Vec3(0, 3, 2), 1);
            default -> inside(v, new Vec3(0, 1, 2.5), 1);
        };
    }

    private static void sound(Intro.Play p) {
        String name = known(p.name());
        if (name == null) return;
        Tune t = new Tune(name, p);
        TUNES.add(t);
        Minecraft.getInstance().getSoundManager().play(t);
    }

    /**
     * A sound in the world is heard from the camera of the shot: the place against the picture (right, up, back) goes to OpenAL as a relative one, the loudness follows the distance.
     * Not a normal sound in the world: Sound Physics would muffle that by the walls between it and the hidden body, far away from the camera. Only mono files have a direction.
     * Only the master slider counts, also for the music: it belongs to the film. The music goes on into the buy phase and fades slowly there.
     */
    private static final class Tune extends AbstractTickableSoundInstance {
        private final Intro.Play play;
        private final boolean music;
        private final float gain;
        private int left, out;                                      // out: ticks of the fade at the end
        private float fade = 1, swell, near = 1;
        private boolean ending;

        Tune(String name, Intro.Play p) {
            super(McvFog.sound(name), SoundSource.MASTER, SoundInstance.createUnseededRandom());
            play = p;
            music = p.ticks() < 0;
            gain = GAINS.getOrDefault(p.name(), 1F) / 1.3F;         // McvFogClient.volume makes it 1.3 times as loud and stops at 1
            left = p.ticks();
            out = p.fade();
            looping = p.loop();
            relative = true;
            attenuation = Attenuation.NONE;
            swell = p.loop() && p.on() >= 0 && age > 1 ? 0.1F : 1;  // within a shot a loop comes slowly, with a cut at once
            place();
            volume = gain * near * swell;
        }

        void end() {
            ending = true;
            out = music ? FADE : LEAVE;
        }

        /** The vehicle is far away when its engine begins to count, and comes closer. */
        @Override
        public boolean canStartSilent() { return true; }

        @Override
        public void tick() {
            if (left > 0 && --left < out) ending = true;            // silent in the tick of the cut
            if (ending) fade -= 1F / out;
            swell = Math.min(1, swell + 0.1F);
            if (on) place();                                        // after the film: as it was
            if (fade <= 0) stop();
            else volume = gain * fade * near * swell;
        }

        private void place() {
            if (play.on() == Intro.NOBODY) {
                if (play.name().equals("intro_wind")) near = shot == null || (shot.flags() & Intro.ROOM) == 0 ? 1 : shot.in() >= 0 ? TRUCK_WIND : ROOM_WIND;
                return;
            }
            Entity e = play.on() < 0 ? null : level.getEntity(play.on());
            boolean siren = play.name().equals("intro_siren");
            if (e == null && play.on() != Intro.PLACE) { // a body that goes along with the shots (Intro.SEE) does not know the truck all the time
                near = siren ? FAR : 0;
                return;
            }
            Vec3[] v = shot == null ? new Vec3[]{eye.getEyePosition(), eye.getEyePosition()} : view(0);
            Vec3 to = (e == null ? new Vec3(play.at()) : source(e, play.name())).subtract(v[0]), front = v[1].subtract(v[0]).normalize(), right = front.cross(new Vec3(0, 1, 0)).normalize(), up = right.cross(front);
            near = shot != null && shot.in() >= 0 && shot.in() == play.on() ? siren ? WAIL : WALLS : (float) Mth.clampedMap(to.length(), CLOSE, GONE, 1, siren ? FAR : 0);
            to = to.normalize();
            x = to.dot(right);
            y = to.dot(up);
            z = -to.dot(front);
        }
    }

    private IntroClient() {}
}
