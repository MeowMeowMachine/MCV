package mcv.mcvfog;

import com.mojang.blaze3d.platform.InputConstants;
import net.minecraft.ChatFormatting;
import net.minecraft.Util;
import net.minecraft.client.DeltaTracker;
import net.minecraft.client.KeyMapping;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.MutableComponent;
import net.neoforged.api.distmarker.Dist;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.neoforge.client.event.ClientPlayerNetworkEvent;
import net.neoforged.neoforge.client.event.ClientTickEvent;
import net.neoforged.neoforge.client.event.RegisterGuiLayersEvent;
import net.neoforged.neoforge.client.event.RegisterKeyMappingsEvent;
import net.neoforged.neoforge.client.event.RenderGuiLayerEvent;
import net.neoforged.neoforge.client.gui.VanillaGuiLayers;
import net.minecraft.resources.ResourceLocation;
import net.neoforged.neoforge.network.PacketDistributor;
import org.lwjgl.glfw.GLFW;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.UUID;

/** The key of the ultimate, its points next to the top bar, and the announcements. The yellow squares and the broken clock are drawn by TopBarClient. */
@EventBusSubscriber(modid = McvFog.MODID, value = Dist.CLIENT)
public final class UltimateClient {
    static final KeyMapping KEY = new KeyMapping("key.mcvfog.ultimate", InputConstants.Type.KEYSYM, GLFW.GLFW_KEY_X, "key.categories.mcvfog");
    private static final int YELLOW = 0xFFFF55, WHITE = 0xFFFFFF;

    private record Shown(Ultimate.Note note, long since) {
        double part() { return (Util.getMillis() - since) / (note.ticks() * 50.0); }
    }

    private static Ultimate.State state = Ultimate.State.OFF;
    private static Shown own;
    private static final List<Shown> NOTES = new ArrayList<>();

    static void set(Ultimate.State s) {
        state = s;
        UltimateHud.set(s);
    }

    static void note(Ultimate.Note n) {
        Shown s = new Shown(n, Util.getMillis());
        if (n.own()) own = s;
        else {
            NOTES.add(s);
            if (NOTES.size() > 3) NOTES.removeFirst();
        }
    }

    private static Ultimate.Freeze freeze;
    private static long freezeSince;

    static void freeze(Ultimate.Freeze f) {
        freeze = f.still() == 0 ? null : f;
        freezeSince = Util.getMillis();
    }

    /** Moved during EE1D: its outline goes through walls. */
    public static boolean marked(UUID player) { return state.marked().contains(player); }

    // ---------------------------------------------------------------- asked by TopBarClient

    /** Mark on the head of this player in the top bar: 0 none, else Ultimate.headKind and headMode of it. */
    static int head(UUID player) {
        for (Ultimate.Head h : state.heads()) if (h.id().equals(player)) return h.mark();
        return 0;
    }

    static boolean ready(UUID player) { return Ultimate.headMode(head(player)) == Ultimate.HEAD_READY; }

    /** Under an enemy Sabotage: no top bar, bossbars, titles, kill feed, minimap. */
    static boolean jammed() { return state.jam(); }

    /** Seconds left of the own team's Sabotage on the enemy, 0 none. */
    static int enemyDown() { return state.down(); }

    /** Locked site of this round: 1 A, 2 B, 0 none. */
    static int lock() { return state.lock(); }

    /** Colour of a head mark, 0 = none. Casting blinks. */
    static int markColor(int mark) {
        int mode = Ultimate.headMode(mark), kind = Ultimate.headKind(mark);
        if (mode == 0 || kind < 1 || kind > Ultimate.COLORS.length) return 0; // mode 0: still charging, only the line under the head
        return mode == Ultimate.HEAD_ACTIVE || mode == Ultimate.HEAD_CASTING ? Ultimate.ACTIVE : Ultimate.COLORS[kind - 1];
    }

    /** Frame around a head of the top bar: x y size in screen pixels, u one GUI pixel. Two light streaks run round it (UltimateHud). */
    static void drawHeadMark(GuiGraphics g, int x, int y, int size, int u, UUID player) {
        int color = markColor(head(player));
        if (color == 0) return;
        UltimateHud.headBeam(g, x - u, y - u, size + 2 * u, color, Util.getMillis() % 3600000 / 1000F);
    }

    /** Ultimate charge of a teammate: a line in the ultimate's colour in the gap under his head (x, y: its left end; w, h in screen pixels). */
    static void drawHeadCharge(GuiGraphics g, int x, int y, int w, int h, UUID player) {
        for (Ultimate.Head m : state.heads()) if (m.id().equals(player)) {
            int kind = Ultimate.headKind(m.mark());
            if (kind < 1 || kind > Ultimate.COLORS.length || h < 1) return;
            g.fill(x, y, x + w, y + h, 0x90000000);
            g.fill(x, y, x + w * m.part() / 100, y + h, 0xFF000000 | Ultimate.COLORS[kind - 1]);
            return;
        }
    }

    private static final Set<ResourceLocation> JAMMED_LAYERS = Set.of(VanillaGuiLayers.BOSS_OVERLAY, VanillaGuiLayers.TITLE,
            ResourceLocation.fromNamespaceAndPath("xaerohud", "hud"));

    /** Sabotage: plant and defuse bar, the bomb title and the Xaero minimap are gone. Top bar and kill feed ask jammed() themselves. */
    @SubscribeEvent
    public static void onLayer(RenderGuiLayerEvent.Pre e) {
        if (state.jam() && JAMMED_LAYERS.contains(e.getName())) e.setCanceled(true);
    }

    /** "X  Artillery Strike 4/7", yellow when ready. right, top: its corner. u: screen pixels per GUI pixel in the space it is drawn in. */
    static void pill(GuiGraphics g, int right, int top, int u) {
        if (!state.on()) return;
        boolean armed = state.uses() > 0, ready = armed || state.points() >= state.cost();
        MutableComponent text = Component.literal("[").append(KEY.getTranslatedKeyMessage()).append("] " + Ultimate.NAMES[state.id() - 1] + "  ")
                .append(armed ? "HOLD, " + state.uses() + " LEFT" : ready ? "READY" : state.points() + "/" + state.cost()).withStyle(ready ? ChatFormatting.BOLD : ChatFormatting.RESET);
        var font = Minecraft.getInstance().font;
        int w = font.width(text) + 8;
        g.pose().pushPose();
        g.pose().translate(right - w * u, top, 0);
        g.pose().scale(u, u, 1);
        g.fill(0, 0, w, 11, ready ? 0xE0FFD21E : 0x90000000);
        if (!ready) g.fill(0, 10, w * state.points() / state.cost(), 11, 0xFF000000 | YELLOW);
        g.drawString(font, text, 4, 2, ready ? 0x202020 : WHITE, !ready);
        g.pose().popPose();
    }

    // ---------------------------------------------------------------- key, layer

    /** Pressed and not let go yet: a held key repeats, the map would open and close all the time. */
    private static boolean held, sent;

    private static boolean down() {
        var key = KEY.getKey();
        long window = Minecraft.getInstance().getWindow().getWindow();
        return key.getValue() >= 0 && (key.getType() == InputConstants.Type.KEYSYM ? InputConstants.isKeyDown(window, key.getValue())
                : key.getType() == InputConstants.Type.MOUSE ? GLFW.glfwGetMouseButton(window, key.getValue()) == GLFW.GLFW_PRESS : KEY.isDown());
    }

    /** True once per press. */
    static boolean press() {
        boolean first = !held;
        held = true;
        return first;
    }

    @SubscribeEvent
    public static void onTick(ClientTickEvent.Post e) {
        boolean down = down();
        if (!down) held = false;
        boolean pressed = false;
        while (KEY.consumeClick()) pressed = true;
        if (pressed && press() && state.on() && Minecraft.getInstance().screen == null) {
            PacketDistributor.sendToServer(new Ultimate.Cast(Ultimate.PRESS, 0, 0));
            sent = true;
        }
        if (sent && !down) { // EE1D wants it held
            sent = false;
            if (Minecraft.getInstance().getConnection() != null) PacketDistributor.sendToServer(new Ultimate.Cast(Ultimate.RELEASE, 0, 0));
        }
    }

    private static void draw(GuiGraphics g, DeltaTracker delta) {
        Minecraft mc = Minecraft.getInstance();
        NOTES.removeIf(s -> s.part() >= 1);
        if (own != null && own.part() >= 1) own = null;
        if (mc.options.hideGui) return;
        int under = TopBarClient.under(), mid = g.guiWidth() / 2;
        int y = under + 24;
        for (Shown s : NOTES) {
            int w = mc.font.width(s.note.text()) * 2;
            g.fill(mid - w / 2 - 8, y, mid + w / 2 + 8, y + 22, 0xA0000000);
            g.pose().pushPose();
            g.pose().translate(mid - w / 2F, y + 4, 0);
            g.pose().scale(2, 2, 1);
            g.drawString(mc.font, s.note.text(), 0, 0, WHITE);
            g.pose().popPose();
            y += 24;
        }
        if (freeze != null) freeze(g, mc, mid);
        if (state.down() > 0) { // own team sabotaged the enemy
            Component line = Component.literal("ENEMY SYSTEMS DOWN  " + state.down()).withStyle(ChatFormatting.BOLD);
            g.drawCenteredString(mc.font, line, mid, y, 0xFF000000 | Ultimate.COLORS[Ultimate.SABOTAGE - 1]);
        }
        if (own == null) return;
        y = g.guiHeight() * 64 / 100;
        g.drawCenteredString(mc.font, own.note.bar() ? own.note.text().copy().append(String.format(java.util.Locale.ROOT, "  %.1f s", own.note.ticks() / 20.0 * (1 - own.part()))) : own.note.text(), mid, y, WHITE);
        if (own.note.bar()) {
            g.fill(mid - 41, y + 12, mid + 41, y + 18, 0xA0000000);
            var color = own.note.text().getStyle().getColor(); // the colour of the ultimate
            g.fill(mid - 40, y + 13, mid - 40 + (int) (80 * own.part()), y + 17, 0xFF000000 | (color == null ? 0x55FF55 : color.getValue()));
        }
    }

    /** Big in the upper half: warning yellow, then red with a red frame around the screen. */
    private static void freeze(GuiGraphics g, Minecraft mc, int mid) {
        double age = (Util.getMillis() - freezeSince) / 50.0;
        boolean now = age >= freeze.warning();
        double left = (now ? freeze.warning() + freeze.still() : freeze.warning()) - age;
        if (left <= 0) {
            freeze = null;
            return;
        }
        int color = freeze.safe() ? 0xAAAAAA : now ? 0xFF5555 : YELLOW;
        String text = freeze.safe() ? now ? "They must stand still" : "Alarm" : now ? "DON'T MOVE" : "DON'T MOVE IN";
        Component line = Component.literal(text + String.format(java.util.Locale.ROOT, "  %.1f", left / 20)).withStyle(ChatFormatting.BOLD);
        int scale = freeze.safe() ? 1 : 3, y = g.guiHeight() * 30 / 100;
        if (now && !freeze.safe()) for (int i = 0; i < 4; i++) g.renderOutline(i, i, g.guiWidth() - 2 * i, g.guiHeight() - 2 * i, 0xC0FF3030);
        g.pose().pushPose();
        g.pose().translate(mid - mc.font.width(line) * scale / 2F, y, 0);
        g.pose().scale(scale, scale, 1);
        g.drawString(mc.font, line, 0, 0, color);
        g.pose().popPose();
    }

    @SubscribeEvent
    public static void onLogout(ClientPlayerNetworkEvent.LoggingOut e) {
        state = Ultimate.State.OFF;
        own = null;
        freeze = null;
        sent = false;
        NOTES.clear();
        UltimatePose.forget();
        UltimateMap.forget();
    }

    @EventBusSubscriber(modid = McvFog.MODID, value = Dist.CLIENT, bus = EventBusSubscriber.Bus.MOD)
    public static final class Setup {
        @SubscribeEvent
        public static void keys(RegisterKeyMappingsEvent e) { e.register(KEY); }

        @SubscribeEvent
        public static void layers(RegisterGuiLayersEvent e) { e.registerAboveAll(McvFog.id("ultimate"), UltimateClient::draw); }
    }

    private UltimateClient() {}
}
