package mcv.mcvfog;

import com.mojang.blaze3d.vertex.VertexConsumer;
import net.minecraft.ChatFormatting;
import net.minecraft.Util;
import net.minecraft.client.DeltaTracker;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.renderer.RenderType;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.network.chat.Component;
import net.minecraft.util.FastColor;
import net.minecraft.util.Mth;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.neoforged.api.distmarker.Dist;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.neoforge.client.event.ClientPlayerNetworkEvent;
import net.neoforged.neoforge.client.event.RegisterGuiLayersEvent;
import net.neoforged.neoforge.client.gui.VanillaGuiLayers;
import org.joml.Matrix4f;

/**
 * Client: the own ultimate, bottom right above the ammo of TaCZ (layer "ultimate_hud"): a ring with one segment per point in the colour
 * of the ultimate, its item in the middle, the key under it, name and points to the left. Also the light that runs around a head of the top bar.
 */
@EventBusSubscriber(modid = McvFog.MODID, value = Dist.CLIENT)
public final class UltimateHud {
    /** GUI pixels. The ring: middle RIGHT from the right and UP from the lower edge, radius OUT, hole IN. The key cap ends LOW above the lower edge. */
    static final int RIGHT = 24, UP = 72, OUT = 15, IN = 11, LOW = 48, TEXT_GAP = 4;
    private static final String[] ITEMS = {"field_radio", "defibrillator", "jammer", "lockdown_key", "scanner"};
    private static final ItemStack[] ICONS = new ItemStack[ITEMS.length];

    private static Ultimate.State state = Ultimate.State.OFF;
    private static long readySince;

    /** Called with every ult_state. */
    static void set(Ultimate.State s) {
        boolean was = ready(state), now = ready(s);
        if (now && !was) readySince = Util.getMillis();
        state = s;
    }

    private static boolean ready(Ultimate.State s) { return s.on() && (s.uses() > 0 || s.points() >= s.cost()); }

    /** The space it takes on a screen of w x h GUI pixels with a text this wide: x0, y0, x1, y1. Nothing of it is drawn outside. */
    static int[] box(int w, int h, int textWidth) { return new int[] {w - RIGHT - OUT - 4 - TEXT_GAP - textWidth - 5, h - UP - OUT - 6, w - RIGHT + OUT + 6, h - LOW}; }

    // ---------------------------------------------------------------- shapes, written straight into the GUI buffer: one draw call for all of them

    private static void rect(VertexConsumer b, Matrix4f m, float x0, float y0, float x1, float y1, int argb) {
        b.addVertex(m, x0, y0, 0).setColor(argb);
        b.addVertex(m, x0, y1, 0).setColor(argb);
        b.addVertex(m, x1, y1, 0).setColor(argb);
        b.addVertex(m, x1, y0, 0).setColor(argb);
    }

    /** Part of a ring from angle a0 to a1 (0 = up, clockwise), in pieces of at most 7 degrees. shine: a white spot at this angle, NaN none. */
    private static void arc(VertexConsumer b, Matrix4f m, float cx, float cy, float r0, float r1, float a0, float a1, int argb, float shine) {
        int parts = Math.max(1, Mth.ceil((a1 - a0) / 0.12F));
        float from = a0, sx = Mth.sin(a0), cy0 = -Mth.cos(a0);
        for (int i = 1; i <= parts; i++) {
            float to = a0 + (a1 - a0) * i / parts, tx = Mth.sin(to), ty = -Mth.cos(to);
            int color = argb;
            if (shine == shine) {
                float lit = beam((from + to) / 2 - shine, Mth.TWO_PI, 0.9F);
                if (lit > 0) color = FastColor.ARGB32.lerp(lit * 0.85F, argb, 0xFFFFFFFF);
            }
            // both ways round: one of them faces the screen
            b.addVertex(m, cx + sx * r0, cy + cy0 * r0, 0).setColor(color);
            b.addVertex(m, cx + sx * r1, cy + cy0 * r1, 0).setColor(color);
            b.addVertex(m, cx + tx * r1, cy + ty * r1, 0).setColor(color);
            b.addVertex(m, cx + tx * r0, cy + ty * r0, 0).setColor(color);
            b.addVertex(m, cx + tx * r0, cy + ty * r0, 0).setColor(color);
            b.addVertex(m, cx + tx * r1, cy + ty * r1, 0).setColor(color);
            b.addVertex(m, cx + sx * r1, cy + cy0 * r1, 0).setColor(color);
            b.addVertex(m, cx + sx * r0, cy + cy0 * r0, 0).setColor(color);
            from = to;
            sx = tx;
            cy0 = ty;
        }
    }

    /** Brightness of a light at angle 0 seen at angle d, with lights every `every` radians: 1 in it, 0 from `wide` radians away, soft in between. */
    static float beam(float d, float every, float wide) {
        d -= every * Math.round(d / every);
        float f = 1 - Math.abs(d) / wide;
        return f <= 0 ? 0 : f * f * (3 - 2 * f);
    }

    // ---------------------------------------------------------------- the light around a head

    /**
     * Two streaks of light that travel around the square frame of a head, on opposite sides: the parts of the frame that lie in two
     * opposite sectors of a turning circle are lit, soft at their ends, with a weaker line outside as glow.
     * x y: upper left corner of the frame, size: its outer side, in the pixels g draws in. rgb: Ultimate.COLORS; with Ultimate.ACTIVE (green)
     * the whole frame glows and the streaks run twice as fast. seconds: real time, so the speed does not depend on the frame rate.
     */
    static void headBeam(GuiGraphics g, int x, int y, int size, int rgb, float seconds) {
        if (size <= 0) return;
        boolean active = rgb == Ultimate.ACTIVE;
        int th = Math.max(1, size / 40), step = Math.max(1, size / 28);
        float turn = seconds * (active ? 5.2F : 2.6F), mid = size / 2F, base = active ? 0.5F : 0;
        VertexConsumer b = g.bufferSource().getBuffer(RenderType.gui());
        Matrix4f m = g.pose().last().pose();
        for (int p = 0; p < size; p += step) {
            int len = Math.min(step, size - p);
            float at = p + len / 2F - mid;
            for (int side = 0; side < 4; side++) { // up, right, down, left: (dx, dy) from the middle of the head
                float dx = side == 0 ? at : side == 1 ? mid : side == 2 ? -at : -mid, dy = side == 0 ? -mid : side == 1 ? at : side == 2 ? mid : -at;
                float lit = Math.max(base, beam((float) Mth.atan2(dy, dx) - turn, Mth.PI, 0.62F));
                if (lit < 0.03F) continue;
                int core = FastColor.ARGB32.lerp(Math.max(0, lit - 0.6F) * 1.6F, 0xFF000000 | rgb, 0xFFFFFFFF) & 0xFFFFFF | (int) (lit * 255) << 24;
                int glow = rgb & 0xFFFFFF | (int) (lit * 110) << 24;
                float cx = x + mid + dx, cy = y + mid + dy, h = len / 2F;
                switch (side) {
                    case 0 -> { rect(b, m, cx - h, y, cx + h, y + th, core); rect(b, m, cx - h, y - th, cx + h, y, glow); }
                    case 1 -> { rect(b, m, x + size - th, cy - h, x + size, cy + h, core); rect(b, m, x + size, cy - h, x + size + th, cy + h, glow); }
                    case 2 -> { rect(b, m, cx - h, y + size - th, cx + h, y + size, core); rect(b, m, cx - h, y + size, cx + h, y + size + th, glow); }
                    default -> { rect(b, m, x, cy - h, x + th, cy + h, core); rect(b, m, x - th, cy - h, x, cy + h, glow); }
                }
            }
        }
        g.flush();
    }

    // ---------------------------------------------------------------- the meter

    private static ItemStack icon(int id) {
        if (ICONS[id - 1] == null) {
            Item item = BuiltInRegistries.ITEM.get(McvFog.id(ITEMS[id - 1])); // air when the item is not there
            ICONS[id - 1] = new ItemStack(item != Items.AIR ? item : switch (id) {
                case 1 -> Items.FIRE_CHARGE;
                case 2 -> Items.TOTEM_OF_UNDYING;
                case 3 -> Items.REDSTONE_TORCH;
                case 4 -> Items.TRIAL_KEY;
                default -> Items.SPYGLASS;
            });
        }
        return ICONS[id - 1];
    }

    private static void draw(GuiGraphics g, DeltaTracker delta) {
        Minecraft mc = Minecraft.getInstance();
        if (!state.on() || mc.options.hideGui || mc.player == null) return;
        int id = Math.clamp(state.id(), 1, ITEMS.length), cost = Math.max(1, state.cost()), points = Math.clamp(state.points(), 0, cost), look = UltimateFx.jamLook();
        long now = Util.getMillis();
        if (look == 2 || (look == 1 || look == 3) && (UltimateFx.hash((int) (now / 60)) & 1) == 0) return; // Sabotage: flickers, then it is off like the rest
        boolean armed = state.uses() > 0, ready = armed || points >= cost, casting = Ultimate.casting(mc.player);
        int rgb = casting ? Ultimate.ACTIVE : Ultimate.COLORS[id - 1], full = 0xFF000000 | rgb;
        float seconds = now % 3600000 / 1000F, cx = g.guiWidth() - RIGHT, cy = g.guiHeight() - UP;
        float pop = ready ? Math.max(0, 1 - (now - readySince) / 450F) : 0; // just got ready: the ring jumps out once

        Component name = Component.literal(Ultimate.NAMES[id - 1]);
        Component line = casting ? Component.literal("CASTING").withStyle(ChatFormatting.BOLD) : armed ? Component.literal("HOLD  " + state.uses() + " LEFT").withStyle(ChatFormatting.BOLD)
                : ready ? Component.literal("READY").withStyle(ChatFormatting.BOLD) : Component.literal(points + " / " + cost);
        int width = Math.max(mc.font.width(name), mc.font.width(line)), right = (int) cx - OUT - 4, left = right - TEXT_GAP - width - 4, top = (int) cy - 12;

        VertexConsumer b = g.bufferSource().getBuffer(RenderType.gui());
        Matrix4f m = g.pose().last().pose();
        boolean room = left - 1 >= g.guiWidth() / 2 + 95; // a small window or a long name: only the ring, never over the hotbar
        if (room) {
            rect(b, m, left, top, right + 6, top + 24, 0x90000000); // the plate of the text runs in under the ring
            rect(b, m, left - 1, top, left, top + 24, full);
        }
        arc(b, m, cx, cy, 0, OUT + 2, 0, Mth.TWO_PI, 0xC0101418, Float.NaN);
        float gap = cost > 1 ? Math.min(0.14F, Mth.PI / cost / 2) : 0, part = Mth.TWO_PI / cost, out = OUT + pop * 3;
        for (int i = 0; i < cost; i++) {
            boolean lit = i < points;
            arc(b, m, cx, cy, IN, out, i * part + gap / 2, (i + 1) * part - gap / 2, lit ? full : 0xFF30343A, ready ? seconds * 2.4F : Float.NaN);
        }
        if (ready) { // a soft ring outside that breathes
            float breath = 0.35F + 0.3F * Mth.sin(seconds * 4.2F) + pop * 0.3F;
            arc(b, m, cx, cy, out + 1, out + 2.5F, 0, Mth.TWO_PI, (int) (Math.clamp(breath, 0F, 1F) * 255) << 24 | rgb, Float.NaN);
        }
        g.flush();

        g.renderItem(icon(id), (int) cx - 8, (int) cy - 8);
        if (!ready) { // not charged: the item stays dark
            g.pose().pushPose();
            g.pose().translate(0, 0, 200);
            arc(g.bufferSource().getBuffer(RenderType.gui()), g.pose().last().pose(), cx, cy, 0, IN, 0, Mth.TWO_PI, 0x8C101418, Float.NaN);
            g.flush();
            g.pose().popPose();
        }

        if (room) g.drawString(mc.font, name, right - TEXT_GAP - mc.font.width(name), top + 3, full, true);
        int tone = ready && !casting ? FastColor.ARGB32.lerp(0.5F + 0.5F * Mth.sin(seconds * 4.2F), full, 0xFFFFFFFF) : casting ? full : 0xFFE0E0E0;
        if (room) g.drawString(mc.font, line, right - TEXT_GAP - mc.font.width(line), top + 14, tone, true);

        Component key = UltimateClient.KEY.getTranslatedKeyMessage(); // the key cap, half over the lower edge of the ring
        int kw = Math.max(9, mc.font.width(key) + 4), kx = (int) cx - kw / 2, ky = g.guiHeight() - LOW - 10;
        g.pose().pushPose();
        g.pose().translate(0, 0, 210);
        g.fill(kx - 1, ky - 1, kx + kw + 1, ky + 10, ready ? 0xFF101418 : 0xFF50545A);
        g.fill(kx, ky, kx + kw, ky + 9, ready ? full : 0xFF16191E);
        g.drawString(mc.font, key, kx + (kw - mc.font.width(key)) / 2 + 1, ky + 1, ready ? 0xFF101418 : 0xFFE0E0E0, false);
        g.pose().popPose();
    }

    @SubscribeEvent
    public static void onLogout(ClientPlayerNetworkEvent.LoggingOut e) { state = Ultimate.State.OFF; }

    @EventBusSubscriber(modid = McvFog.MODID, value = Dist.CLIENT, bus = EventBusSubscriber.Bus.MOD)
    public static final class Setup {
        @SubscribeEvent
        public static void layers(RegisterGuiLayersEvent e) { e.registerAbove(VanillaGuiLayers.HOTBAR, McvFog.id("ultimate_hud"), UltimateHud::draw); }
    }

    private UltimateHud() {}
}
