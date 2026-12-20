package mcv.mcvfog;

import net.minecraft.ChatFormatting;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.resources.sounds.SimpleSoundInstance;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.MutableComponent;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.util.Mth;
import net.minecraft.util.RandomSource;

import java.util.ArrayList;
import java.util.List;
import net.neoforged.api.distmarker.Dist;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.neoforge.client.event.ClientTickEvent;
import net.neoforged.neoforge.client.event.RenderGuiEvent;

/**
 * Text track of the map 2 intro, top left like the Duomo intro (IntroClient.titles): place and map briefly, the objective per side, from the
 * radio call a countdown that flies into the top-bar timer at the handover (see number()).
 * And the line of the map 2 intro: "MISSION STATUS: ACTIVE" decodes letter by letter (PassFilm.Status), stays, then fades.
 * Everything else of the film is drawn by IntroClient (camera, sound, slow motion, handover).
 */
@EventBusSubscriber(modid = McvFog.MODID, value = Dist.CLIENT)
public final class PassIntroClient {
    private static final String TEXT = "MISSION STATUS: ACTIVE";
    private static final String NOISE = "#%&*+=?0123456789ABCDEFGHKMNPRSTVXZ";
    private static final int STAY = 70, FADE = 20;
    private static int decode, age = -1;

    // ---------------------------------------------------------------- text track

    /** Ticks of the film. Line: from, to (fade out after), CT text, T text (null: that side sees nothing), sub: centred low like a subtitle. */
    private record Line(int from, int to, String ct, String t, boolean sub) {}
    private static final int RPG = PassIntro.RPG, RADIO = PassIntro.RADIO, END = PassIntro.END, SPEED = 2, GONE = 10, MOVE = 20;
    /** The countdown line: its label, the number behind it moves to the top-bar timer in the last MOVE ticks. */
    private static final int COUNT = RADIO + 25;
    /** Lines are wrapped at this many font pixels: with the scale width / 430 that is 45 % of the screen at every GUI scale and aspect. */
    static final int WRAP = 193;
    static final Line[] LINES = {
            new Line(30, 110, "LOCATION: ALPINE PASS", "LOCATION: ALPINE PASS", false),
            new Line(45, 110, "MAP: PASS", "MAP: PASS", false),
            new Line(120, RPG, "OBJECTIVE: CROSS THE MOUNTAINS. LAUNCH THE MISSILE.", "OBJECTIVE: BLOCK THE ESCAPE ROUTE.", false),
            new Line(RPG, END, "OBJECTIVE: PROTECT THE CARRIER AT ALL COSTS.", null, false),
            new Line(RPG, RADIO, null, "OBJECTIVE: DESTROY THE MISSILE CARRIER.", false),
            new Line(RADIO, RADIO + 70, "RADIO: \"SUPPORT ARRIVING. EXTRACTION EN ROUTE.\"", null, true),
            new Line(RADIO, END, null, "IMMOBILIZE THE MISSILE TRUCK.", false),
            new Line(RADIO + 10, PassIntro.IMPACT, "SUPPORT ARRIVING", null, false),
            new Line(RADIO + 10, END, null, "KILL ANYONE IN YOUR WAY.", false),
            new Line(COUNT, END, "EXTRACTION EN ROUTE", "REINFORCEMENTS ARRIVE IN:", false)};
    private static final ResourceLocation ALT = ResourceLocation.withDefaultNamespace("alt");
    private static final RandomSource DICE = RandomSource.create();
    private static int base = -1, ticks, main, off = -1;    // main: ticks the main timer shows at the handover; off: ticks of the fade after the server said stop
    private static boolean side;
    private static long since;                              // ms of the last packet: the countdown runs in real time

    /** clock -1: the track fades out. */
    static void track(int clock, int mainTicks, boolean t) {
        if (clock < 0) {
            if (base >= 0 && off < 0) off = 0;
            return;
        }
        base = clock;
        ticks = 0;
        off = -1;
        main = mainTicks;
        side = t;
        since = System.currentTimeMillis();
    }

    private static int clock() { return base + ticks; }

    /** Film seconds left + the main timer at the handover (buy time), in real time; lands on that timer, rounded up like TopBarClient.clock. */
    private static String countdown() {
        double s = (END - base + main) / 20.0 - (System.currentTimeMillis() - since) / 1000.0;
        int left = (int) Math.ceil(Math.max(s, main / 20.0));
        return left / 60 + ":" + (left % 60 < 10 ? "0" : "") + left % 60;
    }

    /** Words to rows of at most WRAP font pixels. */
    static List<String> wrap(String text, java.util.function.ToIntFunction<String> width) {
        List<String> rows = new ArrayList<>();
        String row = "";
        for (String word : text.split(" ")) {
            String next = row.isEmpty() ? word : row + " " + word;
            if (!row.isEmpty() && width.applyAsInt(next) > WRAP) {
                rows.add(row);
                row = word;
            } else row = next;
        }
        rows.add(row);
        return rows;
    }

    private static String text(Line l) { return side ? l.t : l.ct; }

    private static void trackTick() {
        if (base < 0) return;
        int c = clock();
        ticks++;
        if (off >= 0 && ++off > GONE || clock() > END + GONE) {
            base = -1;
            return;
        }
        if (c % 2 != 0) return; // the tick of the letters, like the Duomo intro
        for (Line l : LINES) {
            String text = text(l);
            if (text != null && c >= l.from && c < l.to && (c - l.from) * SPEED < text.length()) {
                if (Minecraft.getInstance().getSoundManager().getSoundEvent(McvFog.id("intro_tick")) != null)
                    Minecraft.getInstance().getSoundManager().play(SimpleSoundInstance.forUI(McvFog.sound("intro_tick"), 1F, 0.35F));
                return;
            }
        }
    }

    /** The first n letters, behind them up to 5 in the letters of the enchanting table (as IntroClient.text). */
    private static MutableComponent decode(String all, int n) {
        n = Mth.clamp(n, 0, all.length());
        StringBuilder rest = new StringBuilder();
        for (int i = n; i < Math.min(all.length(), n + 5); i++) rest.append((char) ('a' + DICE.nextInt(26)));
        return Component.literal(all.substring(0, n)).append(Component.literal(rest.toString()).withStyle(st -> st.withFont(ALT).withColor(ChatFormatting.GRAY)));
    }

    private static float ease(float u) { return u * u * (3 - 2 * u); }

    private static void drawTrack(GuiGraphics g, float part) {
        if (base < 0) return;
        Minecraft mc = Minecraft.getInstance();
        var font = mc.font;
        int w = g.guiWidth(), h = g.guiHeight();
        float c = clock() + part, size = w / 430F, fadeAll = off >= 0 ? 1 - (off + part) / GONE : 1, step = size * 11;
        float y = h * 0.12F;
        for (Line l : LINES) {
            String text = text(l);
            if (text == null || c < l.from) continue;
            float alpha = l.to == RPG && c >= RPG || l.to == RADIO && c >= RADIO ? 0 : Math.min(fadeAll, 1 - (c - l.to) / GONE); // a replaced objective goes at once
            if (l.from == COUNT) alpha = Math.min(alpha, 1 - Mth.clamp((c - (END - MOVE)) / (MOVE * 0.6F), 0, 1)); // the label goes while the number flies
            boolean count = l.from == COUNT;
            if (alpha <= 0 && !count) continue; // a line that is gone gives its rows to the next
            int n = (int) ((c - l.from) * SPEED);
            List<String> rows = wrap(text, font::width);
            float x = w * 0.05F, sy = h * 0.78F;
            for (String row : rows) {
                MutableComponent line = decode(row, n);
                n -= row.length() + 1;
                if (l.sub) { write(g, line, (w - font.width(line) * size) / 2, sy, size, alpha, 0xFFFFFF); sy += step; }
                else write(g, line, x, y, size, alpha, 0xFFFFFF);
                if (!l.sub) y += step;
            }
            if (count && n >= 0) number(g, c, x + font.width(rows.getLast() + "  ") * size, y - step, size, fadeAll);
            if (l.sub) continue;
            y += step * 0.4F;
        }
    }

    /** The countdown number; in the last MOVE ticks it flies to the timer of the top bar and lands on its place, size and value. */
    private static void number(GuiGraphics g, float c, float x, float y, float size, float alpha) {
        Component num = Component.literal(countdown()).withStyle(ChatFormatting.BOLD);
        float u = ease(Mth.clamp((c - (END - MOVE)) / MOVE, 0, 1));
        if (u <= 0) {
            write(g, num, x, y, size, alpha, 0xFFFF55);
            return;
        }
        float[] at = timer(num);
        int color = u < 1 ? 0xFFFF55 : 0xFFFFFF;
        write(g, num, Mth.lerp(u, x, at[0]), Mth.lerp(u, y, at[1]), Mth.lerp(u, size, at[2]), u < 1 ? 1 : alpha, color);
    }

    /**
     * Left, top (GUI pixels) and scale of the round timer of the top bar for this text: a copy of TopBarClient.Layout.of and TopBarClient.text
     * (FACE 27, TOP 3, CLOCK 28, SCORE 26, ROOM 1, ARMOR 2, PLATE 16; the clock is bold at u * 3 / 2 screen pixels per font pixel). Keep both alike.
     */
    static float[] timer(Component num) {
        Minecraft mc = Minecraft.getInstance();
        var window = mc.getWindow();
        int u = Math.max(1, (int) window.getGuiScale()), width = window.getWidth(), squares = Math.max(1, Math.max(team(mc, "mcv.ct"), team(mc, "mcv.t")));
        int frame = (u + 1) / 2, face = Math.max(8, 27 * u / 8 * 8);
        while (face > 8 && (28 + 26 + 1) * u + squares * (face + 2 * frame + u) > width / 2) face -= 8;
        int height = Math.max(16 * u, face + 2 * frame + (1 + 2) * u), middle = 3 * u + height / 2, scale = u * 3 / 2;
        int left = width / 2 - mc.font.width(num) * scale / 2, top = middle - 7 * scale / 2;
        return new float[]{left / (float) u, top / (float) u, scale / (float) u};
    }

    private static int team(Minecraft mc, String name) {
        var t = mc.level == null ? null : mc.level.getScoreboard().getPlayerTeam(name);
        return t == null ? 0 : t.getPlayers().size();
    }

    private static void write(GuiGraphics g, Component text, float x, float y, float scale, float alpha, int color) {
        int a = (int) (255 * Mth.clamp(alpha, 0, 1));
        if (a < 5) return;
        g.pose().pushPose();
        g.pose().translate(x, y, 0);
        g.pose().scale(scale, scale, 1);
        g.drawString(Minecraft.getInstance().font, text, 0, 0, a << 24 | color, true);
        g.pose().popPose();
    }

    // ---------------------------------------------------------------- status line

    static void status(int ticks) {
        decode = Math.max(1, ticks);
        age = ticks <= 0 ? -1 : 0;
    }

    @SubscribeEvent
    public static void onTick(ClientTickEvent.Post e) {
        trackTick();
        if (age < 0) return;
        if (++age > decode + STAY + FADE) age = -1;
    }

    @SubscribeEvent
    public static void onGui(RenderGuiEvent.Post e) {
        drawTrack(e.getGuiGraphics(), e.getPartialTick().getGameTimeDeltaPartialTick(false));
        if (age < 0) return;
        Minecraft mc = Minecraft.getInstance();
        GuiGraphics g = e.getGuiGraphics();
        float t = age + e.getPartialTick().getGameTimeDeltaPartialTick(false);
        int shown = Mth.clamp((int) (TEXT.length() * t / decode), 0, TEXT.length());
        StringBuilder s = new StringBuilder(TEXT.substring(0, shown));
        for (int i = shown; i < TEXT.length(); i++) s.append(TEXT.charAt(i) == ' ' ? ' ' : NOISE.charAt((i * 7 + age * 3) % NOISE.length()));
        float alpha = age > decode + STAY ? 1 - (age - decode - STAY) / (float) FADE : Mth.clamp(t / 6, 0, 1);
        int a = Mth.clamp((int) (alpha * 255), 4, 255) << 24;
        int w = g.guiWidth(), h = g.guiHeight();
        var pose = g.pose();
        pose.pushPose();
        pose.translate(w / 2F, h * 0.22F, 0);
        pose.scale(1.6F, 1.6F, 1);
        int done = shown == TEXT.length() ? 0xFFD24A : 0xE8E8E8;
        g.drawCenteredString(mc.font, s.toString(), 0, 0, a | done);
        pose.popPose();
    }

    private PassIntroClient() {}
}
