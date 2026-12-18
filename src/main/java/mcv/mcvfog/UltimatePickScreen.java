package mcv.mcvfog;

import net.minecraft.ChatFormatting;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.Component;
import net.minecraft.util.FormattedCharSequence;
import net.neoforged.api.distmarker.Dist;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.neoforge.client.event.ClientPlayerNetworkEvent;
import net.neoforged.neoforge.client.event.ClientTickEvent;
import net.neoforged.neoforge.network.PacketDistributor;
import org.lwjgl.glfw.GLFW;

import java.util.Arrays;
import java.util.List;

/** Client: the pick phase (UltimatePick). Five tiles with who holds each, the countdown of the server. Esc does nothing: it stays open for the 10 seconds. */
@EventBusSubscriber(modid = McvFog.MODID, value = Dist.CLIENT)
public final class UltimatePickScreen extends Screen {
    private static final int GAP = 6, TILE_H = 128;
    private static UltimatePick.Board board = UltimatePick.Board.SHUT;

    private UltimatePickScreen() { super(Component.literal("Pick your ultimate")); }

    static void board(UltimatePick.Board b) {
        board = b;
        Minecraft mc = Minecraft.getInstance();
        if (b.seconds() <= 0) {
            if (mc.screen instanceof UltimatePickScreen) mc.setScreen(null);
        } else if (mc.screen == null) mc.setScreen(new UltimatePickScreen());
    }

    /** Closed by another screen (chat, a menu): back as soon as nothing else is open. */
    @SubscribeEvent
    public static void onTick(ClientTickEvent.Post e) {
        Minecraft mc = Minecraft.getInstance();
        if (board.seconds() > 0 && mc.screen == null && mc.player != null) mc.setScreen(new UltimatePickScreen());
    }

    @SubscribeEvent
    public static void onLogout(ClientPlayerNetworkEvent.LoggingOut e) { board = UltimatePick.Board.SHUT; }

    @Override public boolean isPauseScreen() { return false; }

    @Override public boolean shouldCloseOnEsc() { return false; }

    @Override public void renderBackground(GuiGraphics g, int mx, int my, float part) { g.fill(0, 0, width, height, 0xA0000000); }

    private int tileW() { return Math.min(84, (width - 20 - 4 * GAP) / 5); }

    private int left() { return (width - 5 * tileW() - 4 * GAP) / 2; }

    private int top() { return Math.max(44, (height - TILE_H) / 2); }

    /** Ultimate under the mouse, 0 none. */
    private int at(double mx, double my) {
        int w = tileW(), x = (int) Math.floor(mx) - left();
        if (my < top() || my >= top() + TILE_H || x < 0 || x % (w + GAP) >= w) return 0;
        int id = x / (w + GAP) + 1;
        return id <= Ultimate.KEYS.length ? id : 0;
    }

    private static void pick(int id) {
        if (id >= 1 && id <= Ultimate.KEYS.length && board.seconds() > 0 && id != board.own()) PacketDistributor.sendToServer(new Ultimate.Cast(Ultimate.PICK, id, 0));
    }

    @Override public boolean mouseClicked(double mx, double my, int button) {
        if (button == 0 && at(mx, my) > 0) {
            pick(at(mx, my));
            return true;
        }
        return super.mouseClicked(mx, my, button);
    }

    @Override public boolean keyPressed(int key, int scan, int modifiers) {
        if (key >= GLFW.GLFW_KEY_1 && key <= GLFW.GLFW_KEY_5) {
            pick(key - GLFW.GLFW_KEY_1 + 1);
            return true;
        }
        return super.keyPressed(key, scan, modifiers);
    }

    private boolean full(int id) {
        return board.holders().size() >= id && board.holders().get(id - 1).size() >= board.cap() && board.own() != id;
    }

    @Override public void render(GuiGraphics g, int mx, int my, float part) {
        super.render(g, mx, my, part);
        UltimatePick.Board b = board;
        if (b.seconds() <= 0 || b.holders().size() < Ultimate.KEYS.length) return;
        int w = tileW(), x0 = left(), y0 = top(), mid = width / 2, hover = at(mx, my);
        g.drawCenteredString(font, Component.literal("PICK YOUR ULTIMATE").withStyle(ChatFormatting.BOLD), mid, y0 - 40, 0xFFFFFF);
        String secs = String.valueOf(b.seconds());
        g.pose().pushPose();
        g.pose().translate(mid - font.width(secs) * 1.5F, y0 - 28, 0);
        g.pose().scale(3, 3, 1);
        g.drawString(font, secs, 0, 0, b.seconds() <= 3 ? 0xFF5555 : 0xFFFF55);
        g.pose().popPose();

        for (int id = 1; id <= Ultimate.KEYS.length; id++) {
            int x = x0 + (id - 1) * (w + GAP), color = Ultimate.COLORS[id - 1], argb = 0xFF000000 | color;
            boolean own = b.own() == id, full = full(id);
            g.fill(x, y0, x + w, y0 + TILE_H, own ? 0xC0000000 | (color & 0xFFFFFF) >> 2 : hover == id && !full ? 0xC0303030 : 0xC0141414);
            if (own || hover == id && !full) g.renderOutline(x, y0, w, TILE_H, own ? argb : 0xFF808080);
            if (own) g.renderOutline(x + 1, y0 + 1, w - 2, TILE_H - 2, argb);
            g.drawString(font, String.valueOf(id), x + 4, y0 + 4, 0x808080);
            g.pose().pushPose();
            g.pose().translate(x + w / 2F - 16, y0 + 8, 0);
            g.pose().scale(2, 2, 1);
            g.renderItem(UltimateItems.icon(id), 0, 0);
            g.pose().popPose();
            int y = y0 + 44;
            for (FormattedCharSequence line : font.split(Component.literal(Ultimate.NAMES[id - 1]).withStyle(ChatFormatting.BOLD), w - 6)) {
                g.drawCenteredString(font, line, x + w / 2, y, argb);
                y += 10;
            }
            if (b.costs().size() >= id) g.drawCenteredString(font, b.costs().get(id - 1) + " points", x + w / 2, y, 0xA0A0A0);
            y += 10;
            if (Ultimate.shown(id, b.t()) != id) { // attackers: what it really does now
                for (FormattedCharSequence line : font.split(Component.literal("= " + Ultimate.NAMES[Ultimate.shown(id, true) - 1] + " while attacking"), w - 6)) {
                    g.drawCenteredString(font, line, x + w / 2, y, 0xFF000000 | Ultimate.COLORS[Ultimate.shown(id, true) - 1]);
                    y += 10;
                }
            }
            y = Math.max(y + 2, y0 + TILE_H - 4 - 10 * b.cap());
            List<String> holders = b.holders().get(id - 1);
            for (int i = 0; i < Math.max(b.cap(), holders.size()); i++) {
                String name = i < holders.size() ? font.plainSubstrByWidth(holders.get(i), w - 6) : "-";
                g.drawCenteredString(font, name, x + w / 2, y, i >= holders.size() ? 0x505050 : own && name.equals(Minecraft.getInstance().getUser().getName()) ? 0xFFFFFF : 0xC0C0C0);
                y += 10;
            }
            if (full) {
                g.fill(x, y0 + TILE_H / 2 - 8, x + w, y0 + TILE_H / 2 + 8, 0xD0000000);
                g.drawCenteredString(font, Component.literal("FULL").withStyle(ChatFormatting.BOLD), x + w / 2, y0 + TILE_H / 2 - 4, 0xFF5555);
            }
        }
        g.drawCenteredString(font, "No pick: random", mid, y0 + TILE_H + 8, 0x909090);
        if (hover > 0) g.renderComponentTooltip(font, Arrays.stream(Ultimate.LORE[hover - 1]).map(s -> (Component) Component.literal(s)).toList(), mx, my);
    }
}
