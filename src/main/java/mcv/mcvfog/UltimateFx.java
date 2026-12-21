package mcv.mcvfog;

import com.mojang.blaze3d.systems.RenderSystem;
import net.minecraft.Util;
import net.minecraft.client.DeltaTracker;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.resources.sounds.SimpleSoundInstance;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.sounds.SoundSource;
import net.minecraft.util.Mth;
import net.neoforged.api.distmarker.Dist;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.neoforge.client.event.ClientPlayerNetworkEvent;
import net.neoforged.neoforge.client.event.ClientTickEvent;
import net.neoforged.neoforge.client.event.RegisterGuiLayersEvent;

import java.util.ArrayList;
import java.util.List;

/**
 * Client: the show of the ultimates. Fed by Ultimate.Fx. The things in the world are made by UltimateFxWorld; here are the moments
 * (what, when, for which role), their sounds and everything drawn over the screen (layer "ultimate_fx").
 */
@EventBusSubscriber(modid = McvFog.MODID, value = Dist.CLIENT)
public final class UltimateFx {
    // not McvFog.id: UltimateFxCheck loads this class without the game
    private static final ResourceLocation NOISE = ResourceLocation.fromNamespaceAndPath(McvFog.MODID, "textures/gui/ult_noise.png"),
            VIGNETTE = ResourceLocation.fromNamespaceAndPath(McvFog.MODID, "textures/gui/ult_vignette.png");
    private static final int PURPLE = 0xCC79A7, SILVER = 0xDDDDDD;
    /** Sabotage on the screen of a victim, milliseconds: it breaks up, is dead, and comes back. */
    private static final int GLITCH = 1200, BOOT = 700;
    /** The scan ring of EE1D runs this far. */
    private static final float REACH = 110;

    // ---------------------------------------------------------------- things that happen a little later

    private record Later(long at, int scan, Runnable what) {}

    private static final List<Later> LATER = new ArrayList<>();
    private static long ticks;
    /** Raised when a scan ends: its pulses that are still waiting stay away. */
    private static int scanNumber;

    /** Client ticks that were not paused: the clock of the particle engine. */
    static long now() { return ticks; }

    private static void later(int in, Runnable what) { LATER.add(new Later(ticks + in, -1, what)); }

    @SubscribeEvent
    public static void onTick(ClientTickEvent.Post e) {
        Minecraft mc = Minecraft.getInstance();
        if (mc.isPaused()) return;
        ticks++;
        if (mc.level == null) {
            LATER.clear();
            return;
        }
        if (ticks % 20 == 0) UltimateFxWorld.heal();
        for (int i = 0; i < LATER.size(); i++) { // by index: a moment may add another one
            Later l = LATER.get(i);
            if (l.at > ticks) continue;
            LATER.remove(i--);
            if (l.scan < 0 || l.scan == scanNumber) l.what.run();
        }
    }

    /** Not from a place: the same in both ears. One recording per moment, never two at once to fake a third. */
    private static void ui(String cue) { Minecraft.getInstance().getSoundManager().play(SimpleSoundInstance.forUI(McvFog.sound(cue), 1, 1)); }

    // ---------------------------------------------------------------- the moments

    static void play(Ultimate.Fx fx) {
        Minecraft mc = Minecraft.getInstance();
        if (mc.level == null || mc.player == null) return;
        long now = Util.getMillis();
        boolean start = fx.phase() == Ultimate.FX_START, hit = fx.phase() == Ultimate.FX_HIT, victim = fx.role() == Ultimate.FX_VICTIM, enemy = victim || fx.role() == Ultimate.FX_ENEMY, me = mc.player.getId() == fx.a();
        switch (fx.kind()) {
            case Ultimate.ARTILLERY -> {
                if (start) {
                    UltimateFxWorld.flare(fx.x(), fx.y(), fx.z(), fx.a(), fx.b() + 140);
                    later(4, () -> mc.level.playLocalSound(fx.x(), fx.y(), fx.z(), McvFog.sound("ult_flare"), SoundSource.MASTER, 4, 1, false)); // after the guns of the server's cue
                    if (!enemy) later(14, () -> ui("ult_radio")); // the battery answers; the enemy only has the flare and its smoke
                } else if (hit) {
                    UltimateFxWorld.impact(fx.x(), fx.y(), fx.z(), fx.a());
                    float near = near(Math.sqrt(mc.gameRenderer.getMainCamera().getPosition().distanceToSqr(fx.x(), fx.y(), fx.z())), fx.a());
                    if (near > 0) flash(0xFFF6E0, 0.9F * near, 500 + (int) (900 * near));
                    if (near > 0.45F && fx.b() == 0 && now - deafSince > 6000) { // b 1: a film's blast, no ring // not again for every shell of the barrage
                        deafSince = now;
                        later(4, () -> ui("ult_ring"));
                    }
                } else UltimateFxWorld.endFlare(fx.x(), fx.z());
            }
            case Ultimate.REVIVE -> {
                if (!start && !hit) UltimateFxWorld.endCharge(fx.a()); // interrupted: the arcs of this caster stop. A full cast ends by itself.
                if (start) UltimateFxWorld.charge(fx.a(), fx.b());
                else if (hit) {
                    UltimateFxWorld.shock(fx.x(), fx.y(), fx.z());
                    if (me || victim) { // back from the dead: white, then the heart sets in
                        flash(0xFFFFFF, 0.95F, 1700);
                        for (int i = 0; i < 3; i++) {
                            beats[i] = now + 500 + i * 800;
                            later(10 + i * 16, () -> ui("ult_heartbeat"));
                        }
                    }
                }
            }
            case Ultimate.SABOTAGE -> {
                if (start && fx.b() == 1) {
                    jamStart = now;
                    jamEnd = now + fx.a() * 50L;
                    bootStart = 0;
                    later(GLITCH / 50, () -> ui("ult_static")); // the server's cue is the power going down; the hiss comes when the HUD is dead
                } else if (start && !enemy) sting("ENEMY SYSTEMS DOWN", PURPLE);
                else if (!start && fx.b() == 1 && jamStart != 0 && bootStart == 0) boot(now);
            }
            case Ultimate.LOCKDOWN -> {
                lockNumber[fx.b() & 3]++; // an older start that still waits for its chunks is off
                if (start) lock(fx, 0, lockNumber[fx.b() & 3]);
                else UltimateFxWorld.unlock(fx.b());
            }
            case Ultimate.EE1D -> {
                if (start) {
                    int number = ++scanNumber;
                    ui("ult_scan_tone"); // thin and rising while the warning runs
                    UltimateFxWorld.scan(fx.x(), fx.y(), fx.z(), REACH, Math.max(10, fx.a()), SILVER); // the first ring arrives when the warning ends
                    for (int t = fx.a(); t < fx.a() + fx.b(); t += 20) // then one pulse a second while nobody may move
                        LATER.add(new Later(ticks + t, number, () -> {
                            UltimateFxWorld.scan(fx.x(), fx.y(), fx.z(), REACH, 24, SILVER);
                            ui("ult_scan_pulse");
                        }));
                    if (enemy) { // only they must stand still: the line runs over their screen
                        scanStart = now;
                        scanWarn = fx.a() * 50;
                        scanStill = fx.b() * 50;
                    }
                } else if (hit) {
                    UltimateFxWorld.caught(fx.x(), fx.y(), fx.z());
                    if (me) caughtSince = now;
                } else {
                    scanNumber++;
                    scanStart = 0;
                }
            }
            default -> {}
        }
    }

    private static final int[] lockNumber = new int[4];

    /** The site may not be loaded yet (somebody who just joined): try once a second, for two minutes. */
    private static void lock(Ultimate.Fx fx, int tries, int number) {
        if (number != lockNumber[fx.b() & 3] || UltimateFxWorld.lock(fx.x(), fx.y(), fx.z(), Math.abs(fx.a()), fx.b(), fx.a() < 0 || tries > 0) || tries > 120) return;
        later(20, () -> lock(fx, tries + 1, number));
    }

    /** How hard a blast hits the eyes: 1 inside the blast, 0 from 2.5 blast radii on, falling with the square. */
    static float near(double distance, int blast) {
        double f = 1 - (distance - blast) / (blast * 1.5);
        return f <= 0 ? 0 : f >= 1 ? 1 : (float) (f * f);
    }

    // ---------------------------------------------------------------- over the screen

    private static long flashStart, flashEnd, deafSince = -100000, caughtSince = -100000, jamStart, jamEnd, bootStart, scanStart, stingSince = -100000;
    private static final long[] beats = new long[3];
    private static int flashColor, scanWarn, scanStill, stingColor;
    private static float flashPeak;
    private static String sting = "";
    private static boolean smooth;

    private static void flash(int rgb, float peak, int millis) {
        long now = Util.getMillis();
        if (now < flashEnd && peak < flashPeak * (1 - (now - flashStart) / (float) (flashEnd - flashStart))) return; // a brighter one is still running
        flashColor = rgb;
        flashPeak = peak;
        flashStart = now;
        flashEnd = now + millis;
    }

    private static void sting(String text, int rgb) {
        sting = text;
        stingColor = rgb;
        stingSince = Util.getMillis();
    }

    private static void boot(long now) {
        bootStart = now;
        ui("ult_boot");
    }

    /**
     * For the HUD code of others: 0 normal, 1 the HUD of this player breaks up (Sabotage just hit), 2 it is dead, 3 it boots again.
     * While it is 2 the top of the screen is black anyway; own HUD parts elsewhere should hide or scramble.
     */
    static int jamLook() {
        if (jamStart == 0) return 0;
        long now = Util.getMillis();
        if (bootStart != 0) return now - bootStart < BOOT ? 3 : 0;
        return now - jamStart < GLITCH ? 1 : 2;
    }

    /** Small numbers that jump: the same for the same n, no object made. */
    static int hash(int n) {
        n ^= n >>> 16;
        n *= 0x7feb352d;
        n ^= n >>> 15;
        n *= 0x846ca68b;
        n ^= n >>> 16;
        return n & 0x7fffffff;
    }

    private static int alpha(float a, int rgb) { return Math.clamp((int) (a * 255), 0, 255) << 24 | rgb & 0xFFFFFF; }

    private static void vignette(GuiGraphics g, int w, int h, int rgb, float a) {
        if (a <= 0.01F) return;
        if (!smooth) { // else its 128 pixels show as steps
            Minecraft.getInstance().getTextureManager().getTexture(VIGNETTE).setFilter(true, false);
            smooth = true;
        }
        RenderSystem.enableBlend();
        g.setColor((rgb >> 16 & 255) / 255F, (rgb >> 8 & 255) / 255F, (rgb & 255) / 255F, Math.min(1, a));
        g.blit(VIGNETTE, 0, 0, w, h, 0, 0, 128, 72, 128, 72);
        g.setColor(1, 1, 1, 1);
    }

    /** Static like on a tube screen, new 16 times a second. */
    private static void noise(GuiGraphics g, int x0, int y0, int x1, int y1, float a, long now) {
        if (a <= 0.01F || x1 <= x0 || y1 <= y0) return;
        int k = (int) (now / 60);
        RenderSystem.enableBlend();
        g.setColor(1, 1, 1, Math.min(1, a));
        g.blit(NOISE, x0, y0, x1 - x0, y1 - y0, hash(k) & 63, hash(k + 77) & 63, (x1 - x0) / 2, (y1 - y0) / 2, 64, 64);
        g.setColor(1, 1, 1, 1);
    }

    /** Lines torn out of the picture: a red and a cyan strip next to each other, as if the colours came apart. */
    private static void tears(GuiGraphics g, int w, int y0, int y1, int count, long now) {
        int k = (int) (now / 70);
        for (int i = 0; i < count; i++) {
            int n = hash(k * 31 + i), y = y0 + n % Math.max(1, y1 - y0), high = 1 + (n >> 8) % 3, from = (n >> 11) % w, wide = w / 6 + (n >> 4) % (w / 2), shift = 2 + (n >> 16) % 5;
            g.fill(from - shift, y, from + wide - shift, y + high, 0x70FF2040);
            g.fill(from + shift, y + 1, from + wide + shift, y + 1 + high, 0x7020E0FF);
        }
    }

    /** Text with its red and cyan shadows pulled apart. */
    private static void split(GuiGraphics g, Font font, String text, int x, int y, int color, int off) {
        if (off > 0) {
            g.drawString(font, text, x - off, y, 0xB0FF2040, false);
            g.drawString(font, text, x + off, y, 0xB020E0FF, false);
        }
        g.drawString(font, text, x, y, color, false);
    }

    private static void draw(GuiGraphics g, DeltaTracker delta) {
        Minecraft mc = Minecraft.getInstance();
        if (mc.player == null) return;
        long now = Util.getMillis();
        int w = g.guiWidth(), h = g.guiHeight();

        float danger = UltimateFxWorld.danger(mc.player.position()); // standing where the shells will land
        if (danger > 0) vignette(g, w, h, 0xFF2A1A, danger * (0.4F + 0.25F * Mth.sin(now / 130F)));
        if (now - deafSince < 3500) vignette(g, w, h, 0x000000, 0.75F * (1 - (now - deafSince) / 3500F)); // too close: the world goes dull while the ears ring
        if (now - caughtSince < 1200) vignette(g, w, h, 0xFF2020, 0.9F * (1 - (now - caughtSince) / 1200F));
        for (long beat : beats) if (now >= beat && now - beat < 500) vignette(g, w, h, 0x5A0A0A, 0.7F * (1 - (now - beat) / 500F));
        if (now < flashEnd) {
            float t = (now - flashStart) / (float) (flashEnd - flashStart);
            g.fill(0, 0, w, h, alpha(flashPeak * (1 - t) * (1 - t), flashColor));
        }
        if (scanStart != 0) scanline(g, w, h, now);
        if (jamStart != 0) jam(g, mc, w, h, now);
        if (now - stingSince < 2600 && !mc.options.hideGui) sting(g, mc, w, h, (int) (now - stingSince));
    }

    /** EE1D on the screen of those who must not move: a light line runs down, once during the warning, then once a second. */
    private static void scanline(GuiGraphics g, int w, int h, long now) {
        long age = now - scanStart;
        if (age > scanWarn + scanStill) {
            scanStart = 0;
            return;
        }
        float t = age < scanWarn ? age / (float) Math.max(1, scanWarn) : (age - scanWarn) % 1000 / 550F;
        if (t > 1) return;
        boolean hot = age >= scanWarn;
        int y = (int) (t * (h + 30)) - 30, rgb = hot ? 0xFF6A6A : SILVER;
        g.fillGradient(0, y, w, y + 28, alpha(0, rgb), alpha(hot ? 0.22F : 0.14F, rgb));
        g.fill(0, y + 28, w, y + 29, alpha(0.85F, rgb));
        g.fill(0, y + 29, w, y + 30, alpha(0.3F, rgb));
    }

    /** Sabotage on the screen of a victim. The area of the top bar is the "HUD": it tears, goes black with NO SIGNAL, and flickers back on. */
    private static void jam(GuiGraphics g, Minecraft mc, int w, int h, long now) {
        // the end got lost: come back anyway, but not while the server still jams (a pause keeps the jam)
        if (bootStart == 0 && now > jamEnd + 1500 && !UltimateClient.jammed()) boot(now);
        int look = jamLook();
        if (look == 0) {
            jamStart = 0;
            return;
        }
        if (mc.options.hideGui) return;
        int under = TopBarClient.under(), bottom = under == 0 ? 26 : under + 2, half = Math.min(w / 2 - 2, under == 0 ? 70 : 205), mid = w / 2, cw = w / 5, ch = h / 5;
        float i = look == 1 ? (now - jamStart) / (float) GLITCH : look == 2 ? 0.25F : 1 - (now - bootStart) / (float) BOOT;
        float corner = 0.15F + 0.5F * i;
        noise(g, 0, 0, cw, ch, corner, now);
        noise(g, w - cw, 0, w, ch, corner, now + 20);
        noise(g, 0, h - ch, cw, h, corner, now + 40);
        noise(g, w - cw, h - ch, w, h, corner, now + 60);
        if (look == 1) { // more and more torn lines, the HUD jumps to black for single frames
            tears(g, w, 0, h, 1 + (int) (i * 7), now);
            tears(g, w, 0, bottom, 2 + (int) (i * 4), now + 35);
            noise(g, mid - half, 0, mid + half, bottom, i * 0.8F, now);
            if (hash((int) (now / 50)) % 100 < i * 70) g.fill(mid - half, 0, mid + half, bottom, 0xE0050507);
            return;
        }
        if (look == 3) { // flickers, then a white line snaps open like a tube switching on
            float t = 1 - i;
            if (t < 0.6F && (hash((int) (now / 45)) & 3) != 0) g.fill(mid - half, 0, mid + half, bottom, 0xF0050507);
            if (t > 0.45F) {
                float open = (t - 0.45F) / 0.55F;
                int wide = (int) (half * Math.min(1, open * 3)), high = Math.max(1, (int) (bottom / 2F * Math.max(0, open * 1.6F - 0.6F)));
                g.fill(mid - wide, bottom / 2 - high, mid + wide, bottom / 2 + high, alpha((1 - open) * 0.9F, 0xE8F4FF));
            }
            return;
        }
        if ((hash((int) (now / 500)) & 7) == 0) tears(g, w, 0, h, 1, now); // dead, but something still twitches now and then
        g.fill(mid - half, 0, mid + half, bottom, 0xF4050507);
        noise(g, mid - half, 0, mid + half, bottom, 0.16F, now);
        for (int y = 1; y < bottom; y += 3) g.fill(mid - half, y, mid + half, y + 1, 0x38000000);
        g.fill(mid - half, bottom - 1, mid + half, bottom, alpha(0.7F, PURPLE));
        if (now / 600 % 2 == 0 || (hash((int) (now / 90)) & 15) == 0) {
            int jump = (hash((int) (now / 90)) & 15) == 0 ? 3 : 1;
            split(g, mc.font, "NO SIGNAL", mid - mc.font.width("NO SIGNAL") / 2, bottom / 2 - 4, 0xFFD8D8E0, jump);
        }
    }

    /** One line in the middle of the upper half, in the colour of the ultimate: it jumps in, a line draws under it, it fades. */
    private static void sting(GuiGraphics g, Minecraft mc, int w, int h, int age) {
        float in = Math.min(1, age / 250F), out = age > 2000 ? 1 - (age - 2000) / 600F : 1;
        int width = mc.font.width(sting), x = w / 2 - width / 2, y = h * 42 / 100;
        int jump = age < 350 ? 1 + hash(age / 40) % 4 : 0, shake = age < 250 ? hash(age / 30 + 9) % 7 - 3 : 0;
        g.fill(x - 8, y - 4, x + width + 8, y + 13, alpha(0.55F * in * out, 0x000000));
        if (out > 0.1F) split(g, mc.font, sting, x + shake, y, alpha(out, 0xFFFFFF), jump);
        int line = (int) ((width + 16) * Math.min(1, age / 450F));
        g.fill(w / 2 - line / 2, y + 12, w / 2 + line / 2, y + 13, alpha(out, stingColor));
    }

    @SubscribeEvent
    public static void onLogout(ClientPlayerNetworkEvent.LoggingOut e) {
        LATER.clear();
        scanNumber++;
        flashEnd = jamStart = bootStart = scanStart = 0;
        deafSince = caughtSince = stingSince = -100000;
        java.util.Arrays.fill(beats, 0);
        UltimateFxWorld.forget();
    }

    @EventBusSubscriber(modid = McvFog.MODID, value = Dist.CLIENT, bus = EventBusSubscriber.Bus.MOD)
    public static final class Setup {
        @SubscribeEvent
        public static void layers(RegisterGuiLayersEvent e) { e.registerAboveAll(McvFog.id("ultimate_fx"), UltimateFx::draw); }
    }

    private UltimateFx() {}
}
