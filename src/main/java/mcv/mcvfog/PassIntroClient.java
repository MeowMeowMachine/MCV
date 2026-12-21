package mcv.mcvfog;

import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.resources.ResourceLocation;

import net.neoforged.api.distmarker.Dist;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.neoforge.client.event.ClientTickEvent;
import net.neoforged.neoforge.client.event.RenderGuiEvent;

/**
 * Client half of the map 2 intro, no text over the picture (the user's rule: no subtitles, no objective or radio lines): the film clock (PassFilm.Track),
 * the full-screen card "MISSION STATUS / ACTIVE" at the end (StatusCard, started by PassFilm.Status), the spyglass picture over the scouts'
 * binocular shots and a rifle scope over the sniper's scope shot, music 2 silent through the sniper beat and ducked under the jet, and the slow
 * motion of the sniper beat (the client ticks at PassIntro.SLOW of its rate while the server clock is in PassIntro.SLOW_FROM..SLOW_TO).
 * Everything else of the film is drawn by IntroClient (camera, sound, flight home, handover).
 */
@EventBusSubscriber(modid = McvFog.MODID, value = Dist.CLIENT)
public final class PassIntroClient {
    private static final int STAY = 30, FADE = 20; // the card fades while the flight home runs: the transition into the own body
    private static int decode, age = -1;

    // ---------------------------------------------------------------- film clock

    private static final int END = PassIntro.END, GONE = 10;
    private static int base = -1, ticks, off = -1;          // off: ticks after the server said stop

    /** True while the pass intro plays here (IntroClient keeps the Duomo status card out of it). */
    static boolean running() { return base >= 0; }

    /** clock -1: the film is over. main and t are kept in the packet for older senders; nothing is drawn from them. */
    static void track(int clock, int mainTicks, boolean t) {
        slow(clock >= PassIntro.SLOW_FROM && clock < PassIntro.SLOW_TO);
        if (clock < 0) {
            if (base >= 0 && off < 0) off = 0;
            return;
        }
        base = clock;
        ticks = 0;
        off = -1;
    }

    private static int clock() { return base + ticks; }

    private static void trackTick() {
        if (base < 0) return;
        ticks++;
        if (off >= 0 && ++off > GONE || clock() > END + GONE) base = -1;
    }

    // ---------------------------------------------------------------- sniper beat: slow motion, silent music; jet duck; binoculars and scope

    private static float normal;                            // tick rate before the slow motion; 0: not slowed

    /** The world at SLOW of its speed (animations, particles, smoke, the client's half of the camera) or back. */
    private static void slow(boolean on) {
        Minecraft mc = Minecraft.getInstance();
        if (mc.level == null) {
            normal = 0;
            return;
        }
        var rate = mc.level.tickRateManager();
        if (on && normal == 0) {
            normal = rate.tickrate();
            rate.setTickRate(normal * PassIntro.SLOW);
        } else if (!on && normal > 0) {
            rate.setTickRate(normal);
            normal = 0;
        }
    }

    /** The jet is heard over the music: music 2 down to DUCK from OVERHEAD - DUCK_IN to OVERHEAD + DUCK_OUT, with RAMP ticks of fade each way. */
    private static final int DUCK_IN = 70, DUCK_OUT = 25, RAMP = 15;
    private static final float DUCK = 0.4F;

    /** How loud music 2 is now: 0 in the sniper beat (MUTE..MUTE_TO), DUCK under the jet, else 1 (untouched). */
    private static float music(int c) {
        if (c >= PassIntro.MUTE && c < PassIntro.MUTE_TO) return 0;
        int from = PassIntro.OVERHEAD - DUCK_IN, to = PassIntro.OVERHEAD + DUCK_OUT;
        if (c < from - RAMP || c > to + RAMP) return 1;
        float in = Math.min(1, (from - c) / (float) RAMP), out = Math.min(1, (c - to) / (float) RAMP);
        return DUCK + (1 - DUCK) * Math.max(0, Math.max(in, out));
    }

    /**
     * Music 2 silent or ducked: its channel set after the sound engine has set the volume of this tick; the next tick sets it again.
     * The film's sounds play in SoundSource.MASTER (IntroClient.Tune), so the engine's volume is the sound's volume times the master slider.
     */
    private static void mute() {
        if (base < 0) return;
        float f = music(clock());
        if (f >= 1) return;
        var engine = ((mcv.mcvfog.mixin.SoundManagerAccess) Minecraft.getInstance().getSoundManager()).mcvfog$engine();
        var music = McvFog.id("pass_music2");
        float master = Minecraft.getInstance().options.getSoundSourceVolume(net.minecraft.sounds.SoundSource.MASTER);
        ((mcv.mcvfog.mixin.SoundEngineAccess) engine).mcvfog$playing().forEach((s, ch) -> {
            if (music.equals(s.getLocation())) {
                float v = f <= 0 ? 0 : Math.min(1, s.getVolume() * master) * f;
                ch.execute(a -> a.setVolume(v));
            }
        });
    }

    /** Film ticks of the scouts' binocular shots, and of the sniper's scope shot (the same glass with a cross). */
    private static final int[][] BINOCULARS = {{PassIntro.F03, PassIntro.F04}, {PassIntro.BINO, PassIntro.LOOKUP}, {PassIntro.SCOPE, PassIntro.F07}};
    private static final ResourceLocation SCOPE = ResourceLocation.withDefaultNamespace("textures/misc/spyglass_scope.png");

    /** The vanilla spyglass picture (as Gui.renderSpyglassOverlay at full size): the scope, black round it; the sniper's scope also has its cross. */
    private static void binoculars(GuiGraphics g) {
        int c = clock();
        boolean in = false;
        for (int[] b : BINOCULARS) in |= c >= b[0] && c < b[1];
        if (base < 0 || !in || !IntroClient.on()) return;
        int w = g.guiWidth(), h = g.guiHeight(), size = Math.min(w, h), x = (w - size) / 2, y = (h - size) / 2;
        com.mojang.blaze3d.systems.RenderSystem.enableBlend();
        g.blit(SCOPE, x, y, -90, 0.0F, 0.0F, size, size, size, size);
        com.mojang.blaze3d.systems.RenderSystem.disableBlend();
        g.fill(0, y + size, w, h, 0xFF000000);
        g.fill(0, 0, w, y, 0xFF000000);
        g.fill(0, y, x, y + size, 0xFF000000);
        g.fill(x + size, y, w, y + size, 0xFF000000);
        if (c < PassIntro.SCOPE || c >= PassIntro.F07) return;
        int cx = w / 2, cy = h / 2, r = size * 2 / 5, gap = size / 40;        // thin cross, thick posts from the rim, open in the middle
        g.fill(cx - r, cy, cx - gap, cy + 1, 0xE0000000);
        g.fill(cx + gap, cy, cx + r, cy + 1, 0xE0000000);
        g.fill(cx, cy - r, cx + 1, cy - gap, 0xE0000000);
        g.fill(cx, cy + gap, cx + 1, cy + r, 0xE0000000);
        g.fill(cx - r, cy - 1, cx - r / 2, cy + 2, 0xF0000000);
        g.fill(cx + r / 2, cy - 1, cx + r, cy + 2, 0xF0000000);
        g.fill(cx - 1, cy + r / 2, cx + 2, cy + r, 0xF0000000);
    }

    @SubscribeEvent
    public static void onLogout(net.neoforged.neoforge.client.event.ClientPlayerNetworkEvent.LoggingOut e) {
        slow(false);
        normal = 0;
        base = -1;
    }

    // ---------------------------------------------------------------- status line

    static void status(int ticks) {
        decode = Math.max(1, ticks);
        age = ticks <= 0 ? -1 : 0;
    }

    @SubscribeEvent
    public static void onTick(ClientTickEvent.Post e) {
        if (Minecraft.getInstance().isPaused()) return; // pause menu: the film clock stops too
        trackTick();
        mute();
        if (normal > 0 && (base < 0 || !IntroClient.on() && clock() > PassIntro.SLOW_TO)) slow(false); // the film stopped in the slow motion
        if (age < 0) return;
        if (++age > decode + STAY + FADE) age = -1;
    }

    @SubscribeEvent
    public static void onGui(RenderGuiEvent.Post e) {
        if (Minecraft.getInstance().isPaused()) return; // the pause menu shows nothing of the film over it
        binoculars(e.getGuiGraphics());
        if (age >= 0) StatusCard.draw(e.getGuiGraphics(), age + e.getPartialTick().getGameTimeDeltaPartialTick(false), decode, STAY, FADE);
    }

    private PassIntroClient() {}
}
