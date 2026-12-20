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
import net.neoforged.api.distmarker.Dist;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.neoforge.client.event.ClientTickEvent;
import net.neoforged.neoforge.client.event.RenderGuiEvent;

/**
 * Text track of the map 2 intro, top left like the Duomo intro (IntroClient.titles): place, map, objective per side; from the ambush on the
 * objective changes and CT sees "SUPPORT INCOMING" with a countdown that ends on the round time when the round starts (see track()).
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
    private static final int RPG = PassIntro.RPG, RADIO = PassIntro.RADIO, OUT = PassIntro.STATUS, END = PassIntro.END, SPEED = 2, GONE = 10;
    private static final Line[] LINES = {
            new Line(40, OUT, "LOCATION: ALPINE PASS", "LOCATION: ALPINE PASS", false),
            new Line(55, OUT, "MAP: PASS", "MAP: PASS", false),
            new Line(70, RPG, "OBJECTIVE: CROSS THE MOUNTAINS. LAUNCH THE MISSILE.", "OBJECTIVE: BLOCK THE ESCAPE ROUTE.", false),
            new Line(RPG, OUT, "OBJECTIVE: PROTECT THE CARRIER AT ALL COSTS.", "OBJECTIVE: IMMOBILIZE THE MISSILE TRUCK BEFORE ENEMY REINFORCEMENTS ARRIVE.", false),
            new Line(RADIO, RADIO + 70, "RADIO: \"SUPPORT ARRIVING. EXTRACTION EN ROUTE.\"", null, true),
            new Line(RADIO + 10, PassIntro.IMPACT, "SUPPORT ARRIVING", null, false),
            new Line(RADIO + 25, END, "EXTRACTION EN ROUTE", null, false)};
    private static final ResourceLocation ALT = ResourceLocation.withDefaultNamespace("alt");
    private static final RandomSource DICE = RandomSource.create();
    private static int base = -1, ticks, round, off = -1;   // off: ticks of the fade after the server said stop
    private static boolean side;
    private static long since;                              // ms of the last packet: the countdown runs in real time

    /** clock -1: the track fades out. */
    static void track(int clock, int roundTicks, boolean t) {
        if (clock < 0) {
            if (base >= 0 && off < 0) off = 0;
            return;
        }
        base = clock;
        ticks = 0;
        off = -1;
        round = roundTicks;
        side = t;
        since = System.currentTimeMillis();
    }

    private static int clock() { return base + ticks; }

    /** Film seconds left + round time, in real time; exactly the round time when the film hands over. */
    private static String countdown() {
        double s = (END - base + round) / 20.0 - (System.currentTimeMillis() - since) / 1000.0;
        int left = (int) Math.ceil(Math.max(s, round / 20.0));
        return left / 60 + ":" + String.format("%02d", left % 60);
    }

    private static int letters(Line l, int c) { return Math.max(0, (c - l.from) * SPEED); }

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
            String text = side ? l.t : l.ct;
            if (text != null && c >= l.from && letters(l, c) < text.length()) {
                var e = Minecraft.getInstance().getSoundManager().getSoundEvent(McvFog.id("intro_tick"));
                if (e != null) Minecraft.getInstance().getSoundManager().play(SimpleSoundInstance.forUI(McvFog.sound("intro_tick"), 1F, 0.35F));
                return;
            }
        }
    }

    /** The first n letters, behind them up to 5 in the letters of the enchanting table (as IntroClient.text). */
    private static MutableComponent decode(String all, int n) {
        n = Math.min(n, all.length());
        StringBuilder rest = new StringBuilder();
        for (int i = n; i < Math.min(all.length(), n + 5); i++) rest.append((char) ('a' + DICE.nextInt(26)));
        return Component.literal(all.substring(0, n)).append(Component.literal(rest.toString()).withStyle(st -> st.withFont(ALT).withColor(ChatFormatting.GRAY)));
    }

    private static void drawTrack(GuiGraphics g, float part) {
        if (base < 0) return;
        int w = g.guiWidth(), h = g.guiHeight();
        float c = clock() + part, size = w / 430F, fadeAll = off >= 0 ? 1 - (off + part) / GONE : 1;
        int row = 0;
        for (Line l : LINES) {
            String text = side ? l.t : l.ct;
            if (text == null || c < l.from) continue;
            float alpha = l.to == RPG && c >= RPG ? 0 : Math.min(fadeAll, 1 - (c - l.to) / GONE); // the old objective goes at once, the new one decodes in its row
            if (alpha <= 0) continue; // a line that is gone gives its row to the next
            MutableComponent line = decode(text, letters(l, (int) c));
            if (l.to == END && letters(l, (int) c) >= text.length()) line.append(Component.literal("  " + countdown()).withStyle(ChatFormatting.YELLOW));
            if (l.sub) write(g, line, (w - Minecraft.getInstance().font.width(line) * size) / 2, h * 0.78F, size, alpha);
            else write(g, line, w * 0.05F, h * 0.12F + row++ * size * 14, size, alpha);
        }
    }

    private static void write(GuiGraphics g, Component text, float x, float y, float scale, float alpha) {
        int a = (int) (255 * Mth.clamp(alpha, 0, 1));
        if (a < 5) return;
        g.pose().pushPose();
        g.pose().translate(x, y, 0);
        g.pose().scale(scale, scale, 1);
        g.drawString(Minecraft.getInstance().font, text, 0, 0, a << 24 | 0xFFFFFF, true);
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
