package mcv.mcvfog;

import net.minecraft.Util;
import net.minecraft.client.DeltaTracker;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.util.FastColor;
import net.minecraft.util.Mth;
import net.minecraft.world.effect.MobEffectInstance;
import net.neoforged.api.distmarker.Dist;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.neoforge.client.event.ClientPlayerNetworkEvent;
import net.neoforged.neoforge.client.event.RegisterGuiLayersEvent;
import net.neoforged.neoforge.client.gui.VanillaGuiLayers;

/** Client: the own Gold, top right, only while the server says so (lobby, /mcv gold test). A coin and the number, which counts up to a new value. */
@EventBusSubscriber(modid = McvFog.MODID, value = Dist.CLIENT)
public final class GoldHud {
    private static final int GOLD = 0xFFF2C230, RIM = 0xFF8A5A0E, LIGHT = 0xFFFFE89A, R = 6, COUNT_MS = 700;

    private static int amount, from;
    private static boolean show;
    private static long changed;

    static void set(int gold, boolean on) {
        if (gold != amount) {
            from = on && show ? shown() : gold; // just appeared: no count from 0
            changed = Util.getMillis();
        }
        amount = gold;
        show = on;
    }

    private static float progress() { return Math.clamp((Util.getMillis() - changed) / (float) COUNT_MS, 0F, 1F); }

    private static int shown() {
        float t = progress();
        return Math.round(Mth.lerp(1 - (1 - t) * (1 - t), from, amount));
    }

    /** A round coin of pixel rows around cx cy. */
    private static void coin(GuiGraphics g, int cx, int cy) {
        for (int dy = -R; dy <= R; dy++) {
            int half = (int) Math.round(Math.sqrt(R * R - dy * dy + 0.5));
            g.fill(cx - half, cy + dy, cx + half, cy + dy + 1, RIM);
            int in = (int) Math.round(Math.sqrt(Math.max(0, (R - 1) * (R - 1) - dy * dy) + 0.5));
            if (in > 0 && Math.abs(dy) < R) g.fill(cx - in, cy + dy, cx + in, cy + dy + 1, GOLD);
        }
        g.fill(cx - 1, cy - 3, cx + 1, cy + 4, RIM); // the stamp in the middle
        g.fill(cx - 3, cy - 4, cx - 1, cy - 2, LIGHT); // shine
    }

    private static void draw(GuiGraphics g, DeltaTracker delta) {
        Minecraft mc = Minecraft.getInstance();
        if (!show || mc.options.hideGui || mc.player == null) return;
        String text = String.format("%,d", shown());
        int tw = mc.font.width(text), right = g.guiWidth() - 4, left = right - 4 - 2 * R - 4 - tw - 5;
        int top = mc.player.getActiveEffects().stream().anyMatch(MobEffectInstance::showIcon) ? 30 : 4; // under the effect icons
        g.fill(left, top, right, top + 18, 0x90000000);
        g.fill(left - 1, top, left, top + 18, GOLD);
        coin(g, left + 4 + R, top + 9);
        float t = progress();
        int tone = t < 1 && amount > from ? FastColor.ARGB32.lerp(t, 0xFFFFFFFF, GOLD) : GOLD; // just earned: white, back to gold
        g.drawString(mc.font, text, right - 5 - tw, top + 5, tone, true);
    }

    @SubscribeEvent
    public static void onLogout(ClientPlayerNetworkEvent.LoggingOut e) {
        show = false;
        amount = from = 0;
    }

    @EventBusSubscriber(modid = McvFog.MODID, value = Dist.CLIENT, bus = EventBusSubscriber.Bus.MOD)
    public static final class Setup {
        @SubscribeEvent
        public static void layers(RegisterGuiLayersEvent e) { e.registerAbove(VanillaGuiLayers.HOTBAR, McvFog.id("gold_hud"), GoldHud::draw); }
    }

    private GoldHud() {}
}
