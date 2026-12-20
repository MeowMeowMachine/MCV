package mcv.mcvfog;

import net.minecraft.ChatFormatting;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.network.chat.Component;
import net.minecraft.util.Mth;

/**
 * Full-screen "MISSION STATUS / ACTIVE" card of the intros: the picture goes dark red, the first line decodes, ACTIVE slams in big,
 * holds, then everything fades as the transition into the hand-over. Client only; any film calls draw() from its GUI event.
 */
public final class StatusCard {
    private static final String NOISE = "#%&*+=?0123456789ABCDEFGHKMNPRSTVXZ";

    /**
     * t: ticks since the card started (with partial tick). decode: ticks until ACTIVE lands; stay: ticks it holds; fade: ticks of the fade out.
     */
    public static void draw(GuiGraphics g, float t, int decode, int stay, int fade) {
        if (t < 0 || t > decode + stay + fade) return;
        Minecraft mc = Minecraft.getInstance();
        int w = g.guiWidth(), h = g.guiHeight();
        float out = t > decode + stay ? 1 - (t - decode - stay) / fade : 1;
        float in = Mth.clamp(t / 6, 0, 1);
        float dark = Math.min(in, out);
        // dark red wash over the picture: the film shows through a little, like a briefing card
        int top = (int) (0.86F * 255 * dark) << 24 | 0x2A0204, bottom = (int) (0.94F * 255 * dark) << 24 | 0x0A0001;
        g.fillGradient(0, 0, w, h, top, bottom);

        String first = "MISSION STATUS";
        float firstEnd = decode * 0.55F;
        int shown = Mth.clamp((int) (first.length() * t / Math.max(1, firstEnd)), 0, first.length());
        StringBuilder s = new StringBuilder(first.substring(0, shown));
        for (int i = shown; i < first.length(); i++) s.append(first.charAt(i) == ' ' ? ' ' : NOISE.charAt((i * 7 + (int) t * 3) % NOISE.length()));
        float size1 = h * 0.085F / 9, size2 = h * 0.2F / 9;
        int a = Mth.clamp((int) (255 * dark), 4, 255) << 24;
        line(g, mc, Component.literal(s.toString()).withStyle(ChatFormatting.BOLD), w / 2F, h * 0.36F, size1, a | 0xFFFFFF);

        float since = t - firstEnd;
        if (since >= 0) {
            float punch = 1 + 0.45F * (1 - Mth.clamp(since / 5, 0, 1)); // lands big, settles
            int a2 = Mth.clamp((int) (255 * Math.min(Mth.clamp(since / 3, 0, 1), out)), 4, 255) << 24;
            line(g, mc, Component.literal("ACTIVE").withStyle(ChatFormatting.BOLD), w / 2F, h * 0.36F + size1 * 11, size2 * punch, a2 | 0xFFFFFF);
        }
    }

    /** Centred text, top at y. */
    private static void line(GuiGraphics g, Minecraft mc, Component text, float x, float y, float scale, int argb) {
        var pose = g.pose();
        pose.pushPose();
        pose.translate(x, y, 400);
        pose.scale(scale, scale, 1);
        g.drawString(mc.font, text, -mc.font.width(text) / 2, 0, argb, true);
        pose.popPose();
    }

    private StatusCard() {}
}
