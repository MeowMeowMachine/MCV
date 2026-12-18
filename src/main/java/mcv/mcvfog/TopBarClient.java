package mcv.mcvfog;

import net.minecraft.ChatFormatting;
import net.minecraft.Util;
import net.minecraft.client.DeltaTracker;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.LayeredDraw;
import net.minecraft.client.gui.components.PlayerFaceRenderer;
import net.minecraft.client.resources.DefaultPlayerSkin;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.MutableComponent;
import net.minecraft.util.FastColor;
import net.neoforged.api.distmarker.Dist;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.neoforge.client.event.ClientPlayerNetworkEvent;
import net.neoforged.neoforge.client.event.RegisterGuiLayersEvent;
import net.neoforged.neoforge.client.gui.VanillaGuiLayers;

import java.util.List;

/** Draws TopBar.Bar. Everything in real pixels of the screen, not GUI pixels: only then a face is sharp at every size. Own team on the left. */
@EventBusSubscriber(modid = McvFog.MODID, value = Dist.CLIENT)
public final class TopBarClient {
    private static final int RED = 0xFF5555, YELLOW = 0xFFFF55, WHITE = 0xFFFFFF, GRAY = 0xAAAAAA, GREEN = 0x55FF55, CT = 0x55FFFF, T = 0xFFAA00, LIGHT_RED = 0xFF8A80;

    // Sizes to tune, in GUI pixels.
    /** Free space around every square. Yellow with a ready ultimate. */
    private static final int ROOM = 1;
    /** CLOCK: half of its width. LINE: height of the text below. */
    private static final int FACE = 27, TOP = 3, CLOCK = 28, SCORE = 26, ARMOR = 2, PLATE = 16, LINE = 11;

    private static TopBar.Bar bar = TopBar.Bar.OFF;
    private static long since;

    static void set(TopBar.Bar b) {
        bar = b;
        since = Util.getMillis();
    }

    @SubscribeEvent
    public static void onLogout(ClientPlayerNetworkEvent.LoggingOut e) { bar = TopBar.Bar.OFF; }

    @EventBusSubscriber(modid = McvFog.MODID, value = Dist.CLIENT, bus = EventBusSubscriber.Bus.MOD)
    public static final class Layer {
        /** Below the player list. Bossbar (planting, defusing) and player list move down while the bar is there. */
        @SubscribeEvent
        public static void register(RegisterGuiLayersEvent e) {
            e.wrapLayer(VanillaGuiLayers.BOSS_OVERLAY, TopBarClient::lower);
            e.wrapLayer(VanillaGuiLayers.TAB_LIST, TopBarClient::lower);
            e.registerAbove(VanillaGuiLayers.BOSS_OVERLAY, McvFog.id("top_bar"), TopBarClient::draw);
        }
    }

    private static LayeredDraw.Layer lower(LayeredDraw.Layer old) {
        return (g, delta) -> {
            g.pose().pushPose();
            if (shown()) g.pose().translate(0, layout().bottom() + (bar.carrier() < 0 ? 0 : Math.ceilDiv(layout().tab(), layout().unit())), 0);
            old.render(g, delta);
            g.pose().popPose();
        };
    }

    /** Not under an enemy Sabotage (UltimateClient). */
    private static boolean shown() { return bar.state() > 0 && !UltimateClient.jammed(); }

    /** Where the bar ends, GUI pixels. 0: not there. */
    static int under() { return !shown() ? 0 : layout().bottom() + (bar.carrier() < 0 ? 0 : Math.ceilDiv(layout().tab(), layout().unit())); }

    // ---------------------------------------------------------------- sizes

    /** Screen pixels, only bottom in GUI pixels. unit: one GUI pixel. face: a multiple of 8, so every pixel of the skin has the same size. */
    record Layout(int unit, int face, int frame, int bottom) {
        int square() { return face + 2 * frame; }

        /** Inner edge of square i: distance from the middle of the screen. */
        int at(int i) { return (CLOCK + SCORE + ROOM) * unit + i * (square() + ROOM * unit); }

        int height() { return Math.max(PLATE * unit, square() + (ROOM + ARMOR) * unit); }

        /** The frame of the bomb carrier goes down by this much, with the C4 in it. */
        int tab() { return face * 5 / 6 + unit; }

        static Layout of(int width, int unit, int squares) {
            int frame = (unit + 1) / 2, face = Math.max(8, FACE * unit / 8 * 8);
            while (face > 8 && new Layout(unit, face, frame, 0).at(squares) > width / 2) face -= 8;
            return new Layout(unit, face, frame, TOP + Math.ceilDiv(new Layout(unit, face, frame, 0).height(), unit) + 2 + LINE);
        }
    }

    private static Layout layout() {
        var window = Minecraft.getInstance().getWindow();
        return Layout.of(window.getWidth(), Math.max(1, (int) window.getGuiScale()), Math.max(bar.cts().size(), bar.ts().size()));
    }

    // ---------------------------------------------------------------- drawing

    private static void draw(GuiGraphics g, DeltaTracker delta) {
        Minecraft mc = Minecraft.getInstance();
        if (!shown() || mc.options.hideGui) return;
        Layout l = layout();
        int u = l.unit(), mid = mc.getWindow().getWidth() / 2, y = TOP * u, middle = y + l.height() / 2;
        int t = time(bar, bar.has(TopBar.PAUSED) ? 0 : (int) Math.min(20, (Util.getMillis() - since) / 50));
        boolean mirror = bar.side() == 2;
        float scale = 1F / u;
        g.pose().pushPose();
        g.pose().scale(scale, scale, 1);

        g.fill(mid - (CLOCK + SCORE) * u, y, mid + (CLOCK + SCORE) * u, y + l.height(), 0x90000000);
        clock(g, t, mid, middle, u);
        score(g, mirror, mid - (CLOCK + SCORE / 2) * u, middle, u);
        score(g, !mirror, mid + (CLOCK + SCORE / 2) * u, middle, u);
        side(g, l, mirror, true, mid, y);
        side(g, l, !mirror, false, mid, y);

        Component line = line(t);
        int width = mc.font.width(line);
        if (width > 0) {
            int half = (width / 2 + 4) * u, top = y + l.height() + 2 * u;
            if (bar.carrier() >= 0 && half > l.at(0) - u) top += l.tab(); // a long line would cover the C4
            g.fill(mid - half, top, mid + half, top + LINE * u, 0x90000000);
            text(g, line, mid, top + LINE * u / 2, u);
        }
        g.pose().popPose();
    }

    private static void score(GuiGraphics g, boolean t, int x, int y, int u) {
        int n = t ? bar.t() : bar.ct();
        text(g, bold("" + n, t ? T : CT), x, y, n > 99 ? u : u * 3 / 2);
    }

    private static void side(GuiGraphics g, Layout l, boolean t, boolean left, int mid, int y) {
        List<TopBar.Slot> slots = t ? bar.ts() : bar.cts();
        for (int i = 0; i < slots.size(); i++)
            square(g, l, slots.get(i), t ? T : CT, t && i == bar.carrier(), left ? mid - l.at(i) - l.square() : mid + l.at(i), y);
    }

    private static void square(GuiGraphics g, Layout l, TopBar.Slot s, int color, boolean bomb, int x, int y) {
        int q = l.square(), f = l.frame(), u = l.unit(), face = l.face(), in = x + f, at = y + f;
        if (!s.here() && !s.alive()) {
            g.fill(x, y, x + q, y + q, 0x50000000);
            g.renderOutline(x, y, q, q, 0x60000000 | GRAY);
            return;
        }
        var net = Minecraft.getInstance().getConnection();
        var info = net == null ? null : net.getPlayerInfo(s.id());
        if (s.alive() || Ultimate.headMode(UltimateClient.head(s.id())) == Ultimate.HEAD_ACTIVE) UltimateClient.drawHeadMark(g, x, y, q, u, s.id()); // ultimate ready, casting, active
        g.fill(x, y, x + q, y + q, (s.alive() ? 0xFF000000 : 0x70000000) | color); // the frame: the face covers the rest
        g.fill(in, at, in + face, at + face, 0xFF202020);
        PlayerFaceRenderer.draw(g, info == null ? DefaultPlayerSkin.get(s.id()) : info.getSkin(), in, at, face);
        if (!s.alive()) {
            g.fill(in, at, in + face, at + face, 0x90383838); // takes most of the color and light
            int size = face / 2, from = (face - size) / 2, dot = Math.max(2, face / 10);
            g.drawManaged(() -> { // one draw call for the whole cross
                for (int i = 0; i <= size - dot; i++) {
                    g.fill(in + from + i, at + from + i, in + from + i + dot, at + from + i + dot, 0xFF000000 | RED);
                    g.fill(in + from + size - dot - i, at + from + i, in + from + size - i, at + from + i + dot, 0xFF000000 | RED);
                }
            });
            return;
        }
        if (!s.here()) { // away, his body stands there (Afk)
            g.fill(in, at, in + face, at + face, 0x80202020);
            var font = Minecraft.getInstance().font;
            float size = Math.max(1, face / 12F);
            g.pose().pushPose();
            g.pose().translate(in + face / 2F, at + face / 2F, 0);
            g.pose().scale(size, size, 1);
            g.drawString(font, "Z", -font.width("Z") / 2, -4, 0xFF000000 | YELLOW);
            g.pose().popPose();
        }
        int below = y + q + ROOM * u;
        UltimateClient.drawHeadCharge(g, x, y + q, q, ROOM * u, s.id()); // ultimate charge of a teammate, in the gap above the armor
        g.fill(x, below, x + q, below + ARMOR * u, 0x90000000);
        g.fill(x, below, x + q * Math.min(s.armor(), TopBar.FULL) / TopBar.FULL, below + ARMOR * u, 0xFFFFFFFF);
        if (bomb) {
            int end = below + ARMOR * u, size = face - 2 * u, bottom = end + l.tab();
            g.fill(x, end, x + q, bottom - u, 0xB0805000);
            // one frame around head, armor and C4; it fills the free space to the neighbours
            g.fill(x - u, y - u, x + q + u, y + f, 0xFF000000 | color);
            g.fill(x - u, bottom - u, x + q + u, bottom, 0xFF000000 | color);
            g.fill(x - u, y, x + f, bottom, 0xFF000000 | color);
            g.fill(x + q - f, y, x + q + u, bottom, 0xFF000000 | color);
            g.pose().pushPose(); // the model is drawn in the lower part of its 16 x 16: its middle is at 0.56
            g.pose().translate(x + (q - size) / 2F, (end + bottom - u) / 2F - size * 0.56F, 0);
            g.pose().scale(size / 16F, size / 16F, size / 16F / u); // evenly, else the light is wrong
            g.renderItem(McvFog.C4.toStack(), 0, 0);
            g.pose().popPose();
        }
    }

    /** Centered on x and y. Whole numbers only: else the letters are uneven. */
    private static void text(GuiGraphics g, Component c, int x, int y, int scale) {
        var font = Minecraft.getInstance().font;
        g.pose().pushPose();
        g.pose().translate(x - font.width(c) * scale / 2, y - 7 * scale / 2, 0);
        g.pose().scale(scale, scale, 1);
        g.drawString(font, c, 0, 0, WHITE);
        g.pose().popPose();
    }

    // ---------------------------------------------------------------- texts and colors of the old bossbar

    /** Runs on between two packets, for the blinking, but never into the next second: that one comes from the server. */
    static int time(TopBar.Bar b, int gone) {
        int second = TopBar.seconds(b.timer()) * 20;
        return b.has(TopBar.UP) ? Math.min(b.timer() + gone, second) : Math.max(b.timer() - gone, second - 19);
    }

    /** 1:05, rounded up: 0:00 is only shown when the time is really over. */
    static String clock(int ticks) {
        int s = Math.max(0, TopBar.seconds(ticks));
        return s / 60 + ":" + (s % 60 < 10 ? "0" : "") + s % 60;
    }

    /** Time is up but the round runs on: else the datapack had ended it. */
    private static boolean over(int t) { return bar.state() == 2 && !bar.has(TopBar.UP) && t <= 0; }

    private static boolean blink() { return Util.getMillis() / 250 % 2 == 0; }

    private static void clock(GuiGraphics g, int t, int x, int y, int u) {
        if (bar.state() == 3) return; // user: nobody sees when the bomb explodes, the beeps tell it
        int color = switch (bar.state()) {
            case 1 -> t <= 100 ? RED : t <= 200 ? YELLOW : WHITE;
            case 2 -> bar.has(TopBar.UP) || (over(t) ? blink() : t <= 200 && t % 20 >= 10) ? WHITE : t <= 400 ? RED : t <= 900 ? YELLOW : WHITE;
            case 3 -> WHITE;
            default -> GRAY;
        };
        text(g, bold(clock(t), color), x, y, u * 3 / 2);
    }

    private static Component line(int t) {
        MutableComponent out = Component.empty();
        if (bar.has(TopBar.PAUSED)) add(out, bold("PAUSED", YELLOW));
        if (bar.state() < 3 && bar.has(TopBar.OVERTIME)) add(out, gradient("OVERTIME"));
        if (bar.state() < 3 && bar.has(TopBar.MATCH_POINT)) add(out, bold("MATCH POINT", LIGHT_RED));
        switch (bar.state()) {
            case 1 -> {
                add(out, bold("Buy phase", GREEN));
                if (!bar.has(TopBar.RESPAWN)) add(out, text("Round " + bar.info(), GRAY));
            }
            case 2 -> {
                if (UltimateClient.lock() > 0) add(out, bold("SITE " + (UltimateClient.lock() == 2 ? "B" : "A") + " LOCKED", LIGHT_RED));
                if (over(t)) add(out, bold(bar.has(TopBar.PLANTING) ? "PLANTING" : "SUDDEN DEATH", blink() ? WHITE : RED));
            }
            case 3 -> add(out, bold("BOMB PLANTED " + (bar.info() == 2 ? "B" : "A"), bar.has(TopBar.FLASH) ? WHITE : RED));
            case 4 -> add(out, bar.info() == 0 ? bold("ROUND DRAW", WHITE) : bar.info() == 1 ? bold("CT WIN THE ROUND", CT) : bold("T WIN THE ROUND", T));
            case 5 -> {
                add(out, bar.ct() == bar.t() ? bold("DRAW", WHITE) : bar.ct() > bar.t() ? bold("CT WIN THE MATCH", CT) : bold("T WIN THE MATCH", T));
                add(out, text("Lobby in " + clock(t), GRAY));
            }
            default -> {}
        }
        return out;
    }

    private static void add(MutableComponent line, Component part) { line.append(line.getSiblings().isEmpty() ? "" : "   ").append(part); }

    private static MutableComponent text(String s, int color) { return Component.literal(s).withColor(color); }

    private static MutableComponent bold(String s, int color) { return text(s, color).withStyle(ChatFormatting.BOLD); }

    /** Light and dark purple moving slowly through the letters. */
    private static MutableComponent gradient(String s) {
        MutableComponent out = Component.empty();
        for (int i = 0; i < s.length(); i++) {
            float f = (float) (0.5 + 0.5 * Math.sin(i * 0.45 - Util.getMillis() / 200 * 0.12));
            out.append(bold(s.substring(i, i + 1), FastColor.ARGB32.lerp(f, 0xFFB45CFF, 0xFFF0C8FF) & 0xFFFFFF));
        }
        return out;
    }

    private TopBarClient() {}
}
