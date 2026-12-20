package mcv.mcvfog;

import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.util.Mth;
import net.neoforged.api.distmarker.Dist;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.neoforge.client.event.ClientTickEvent;
import net.neoforged.neoforge.client.event.RenderGuiEvent;

/**
 * The one line of text of the map 2 intro: "MISSION STATUS: ACTIVE" decodes letter by letter (PassFilm.Status), stays, then fades.
 * Everything else of the film is drawn by IntroClient (camera, sound, slow motion, handover).
 */
@EventBusSubscriber(modid = McvFog.MODID, value = Dist.CLIENT)
public final class PassIntroClient {
    private static final String TEXT = "MISSION STATUS: ACTIVE";
    private static final String NOISE = "#%&*+=?0123456789ABCDEFGHKMNPRSTVXZ";
    private static final int STAY = 70, FADE = 20;
    private static int decode, age = -1;

    static void status(int ticks) {
        decode = Math.max(1, ticks);
        age = ticks <= 0 ? -1 : 0;
    }

    @SubscribeEvent
    public static void onTick(ClientTickEvent.Post e) {
        if (age < 0) return;
        if (++age > decode + STAY + FADE) age = -1;
    }

    @SubscribeEvent
    public static void onGui(RenderGuiEvent.Post e) {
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
