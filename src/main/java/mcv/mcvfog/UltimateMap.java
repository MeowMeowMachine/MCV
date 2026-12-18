package mcv.mcvfog;

import com.mojang.blaze3d.platform.NativeImage;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.client.renderer.texture.DynamicTexture;
import net.minecraft.network.chat.Component;
import net.minecraft.util.Mth;
import net.minecraft.world.level.material.MapColor;
import net.neoforged.neoforge.network.PacketDistributor;
import org.lwjgl.glfw.GLFW;

import java.util.List;

/** The playable area from above: pick the target of an Artillery Strike, or the site of a Lockdown. The server checks everything again (Ultimate.cast). */
final class UltimateMap extends Screen {
    private static final int RED = 0xFFFF5555, YELLOW = 0xFFFFFF55, GREEN = 0xFF55FF55, WHITE = 0xFFFFFFFF, GRAY = 0xFFAAAAAA;

    private static Ultimate.Picture picture;
    private static List<Ultimate.Mate> mates = List.of();

    /** Where the area lies on the screen: whole map visible, north up. */
    record View(int x0, int z0, int x1, int z1, int left, int top, int width, int height) {
        static View of(int x0, int z0, int x1, int z1, int screenWidth, int screenHeight) {
            int w = Math.max(1, x1 - x0), h = Math.max(1, z1 - z0);
            double scale = Math.min((screenWidth - 20) / (double) w, (screenHeight - 64) / (double) h);
            int width = Math.max(1, (int) (w * scale)), height = Math.max(1, (int) (h * scale));
            return new View(x0, z0, x1, z1, (screenWidth - width) / 2, 24 + (screenHeight - 64 - height) / 2, width, height);
        }

        double scale() { return width / (double) (x1 - x0); }

        double sx(double x) { return left + (x - x0) * width / (x1 - x0); }

        double sy(double z) { return top + (z - z0) * height / (z1 - z0); }

        boolean has(double sx, double sy) { return sx >= left && sx < left + width && sy >= top && sy < top + height; }

        int x(double sx) { return Mth.clamp(x0 + (int) ((sx - left) * (x1 - x0) / width), x0, x1 - 1); }

        int z(double sy) { return Mth.clamp(z0 + (int) ((sy - top) * (z1 - z0) / height), z0, z1 - 1); }
    }

    static void open(Ultimate.Plan p) {
        Minecraft mc = Minecraft.getInstance();
        if (p.kind() != 0) {
            mates = List.of();
            mc.setScreen(new UltimateMap(p));
        } else if (mc.screen instanceof UltimateMap) mc.setScreen(null);
    }

    static void picture(Ultimate.Picture p) {
        if (p.w() < 1 || p.h() < 1 || p.colors().length != p.w() * p.h()) return;
        NativeImage image = new NativeImage(p.w(), p.h(), true);
        for (int i = 0; i < p.colors().length; i++) image.setPixelRGBA(i % p.w(), i / p.w(), MapColor.getColorFromPackedId(p.colors()[i]));
        Minecraft.getInstance().getTextureManager().register(McvFog.id("ultimate_map"), new DynamicTexture(image)); // closes the old one
        picture = p;
    }

    static void mates(List<Ultimate.Mate> all) { mates = all; }

    static void forget() {
        picture = null;
        mates = List.of();
    }

    private final Ultimate.Plan plan;
    private final boolean strike;
    private View view;
    private Button confirm;
    private boolean picked, sent;
    private int x, z; // target, or x = site

    private UltimateMap(Ultimate.Plan plan) {
        super(Component.literal(plan.kind() == Ultimate.ARTILLERY ? "ARTILLERY STRIKE: click the target" : "LOCKDOWN: click site A or B"));
        this.plan = plan;
        strike = plan.kind() == Ultimate.ARTILLERY;
    }

    @Override protected void init() {
        view = View.of(plan.x0(), plan.z0(), plan.x1(), plan.z1(), width, height);
        confirm = addRenderableWidget(Button.builder(Component.empty(), b -> send()).bounds(width / 2 - 124, height - 24, 160, 20).build());
        addRenderableWidget(Button.builder(Component.literal("Cancel"), b -> onClose()).bounds(width / 2 + 44, height - 24, 80, 20).build());
        label();
    }

    private void label() {
        confirm.active = picked;
        confirm.setMessage(Component.literal(!picked ? strike ? "Choose a target" : "Choose a site" : strike ? "FIRE" : "LOCK SITE " + (x == 2 ? "B" : "A")));
    }

    private void send() {
        if (!picked || sent) return;
        sent = true;
        PacketDistributor.sendToServer(new Ultimate.Cast(strike ? Ultimate.STRIKE : Ultimate.LOCK, x, z));
        onClose();
    }

    @Override public void removed() {
        if (!sent && minecraft.getConnection() != null) PacketDistributor.sendToServer(new Ultimate.Cast(Ultimate.CLOSE, 0, 0));
    }

    @Override public boolean isPauseScreen() { return false; }

    @Override public boolean keyPressed(int key, int scan, int modifiers) {
        if (UltimateClient.KEY.matches(key, scan)) {
            if (UltimateClient.press()) onClose();
            return true;
        }
        if (key == GLFW.GLFW_KEY_ENTER && picked) {
            send();
            return true;
        }
        return super.keyPressed(key, scan, modifiers);
    }

    @Override public boolean mouseClicked(double mx, double my, int button) {
        if (super.mouseClicked(mx, my, button)) return true;
        if (button != 0 || !view.has(mx, my)) return false;
        if (strike) {
            x = view.x(mx);
            z = view.z(my);
            picked = true;
        } else { // the nearer site
            if (nearer(mx, my) == 0) return false;
            x = nearer(mx, my);
            picked = true;
        }
        label();
        return true;
    }

    /** Site 1 A or 2 B nearer to this point of the screen, 0: the map has none. */
    private int nearer(double mx, double my) {
        double a = distance(0, mx, my), b = distance(1, mx, my);
        return a == Double.MAX_VALUE && b == Double.MAX_VALUE ? 0 : b < a ? 2 : 1;
    }

    private boolean site(int i) { return plan.sites().length >= i * 3 + 3 && plan.sites()[i * 3 + 2] > 0; }

    private double distance(int i, double mx, double my) {
        return !site(i) ? Double.MAX_VALUE : Math.hypot(view.sx(plan.sites()[i * 3] + 0.5) - mx, view.sy(plan.sites()[i * 3 + 1] + 0.5) - my);
    }

    /** The world stays visible: no blur. */
    @Override public void renderBackground(GuiGraphics g, int mx, int my, float part) { g.fill(0, 0, width, height, 0xA0000000); }

    @Override public void render(GuiGraphics g, int mx, int my, float part) {
        super.render(g, mx, my, part);
        g.drawCenteredString(font, title, width / 2, 8, 0xFF000000 | Ultimate.COLORS[plan.kind() - 1]);
        View v = view;
        g.fill(v.left - 1, v.top - 1, v.left + v.width + 1, v.top + v.height + 1, GRAY); // border of the area
        g.fill(v.left, v.top, v.left + v.width, v.top + v.height, 0xFF202020);
        if (picture != null && picture.x0() == v.x0 && picture.z0() == v.z0 && picture.w() == v.x1 - v.x0 && picture.h() == v.z1 - v.z0)
            g.blit(McvFog.id("ultimate_map"), v.left, v.top, v.width, v.height, 0, 0, picture.w(), picture.h(), picture.w(), picture.h());
        g.enableScissor(v.left, v.top, v.left + v.width, v.top + v.height);
        int hover = strike || !v.has(mx, my) ? 0 : nearer(mx, my), lock = Ultimate.COLORS[Ultimate.LOCKDOWN - 1];
        for (int i = 0; i < 2; i++) if (site(i)) {
            int cx = plan.sites()[i * 3], cz = plan.sites()[i * 3 + 1], r = plan.sites()[i * 3 + 2];
            boolean chosen = !strike && picked && x == i + 1, lit = chosen || hover == i + 1;
            int l = (int) v.sx(cx - r), t = (int) v.sy(cz - r), w = Math.max(6, (int) v.sx(cx + r + 1) - l), h = Math.max(6, (int) v.sy(cz + r + 1) - t);
            g.fill(l, t, l + w, t + h, strike ? 0x50FFAA00 : (chosen ? 0xA0000000 : lit ? 0x70000000 : 0x40000000) | lock);
            g.renderOutline(l, t, w, h, strike ? 0xFFFFAA00 : 0xFF000000 | (lit ? WHITE : lock));
            if (chosen) g.renderOutline(l - 1, t - 1, w + 2, h + 2, 0xFF000000 | lock);
            float big = strike ? 1 : 2;
            g.pose().pushPose();
            g.pose().translate(l + w / 2F, t + h / 2F, 0);
            g.pose().scale(big, big, 1);
            g.drawCenteredString(font, i == 0 ? "A" : "B", 1, -4, WHITE);
            g.pose().popPose();
        }
        LocalPlayer me = minecraft.player;
        for (Ultimate.Mate m : mates) {
            int px = (int) v.sx(m.x()), py = (int) v.sy(m.z());
            dot(g, px, py, 2, 0xFF55FFFF);
            if (Math.abs(mx - px) < 5 && Math.abs(my - py) < 5) g.drawCenteredString(font, m.name(), px, py - 12, WHITE);
        }
        if (me != null) {
            double yaw = Math.toRadians(me.getYRot()), px = v.sx(me.getX()), py = v.sy(me.getZ());
            for (int i = 3; i <= 8; i++) dot(g, (int) (px - Math.sin(yaw) * i), (int) (py + Math.cos(yaw) * i), 0, GREEN); // looks this way
            dot(g, (int) px, (int) py, 2, GREEN);
        }
        String text = strike ? "" : picked ? "Nobody can plant at " + (x == 2 ? "B" : "A") + " this round" : hover > 0 ? "Click: lock site " + (hover == 2 ? "B" : "A") : "";
        if (strike && me != null && (picked || v.has(mx, my))) {
            double tx = (picked ? x : v.x(mx)) + 0.5, tz = (picked ? z : v.z(my)) + 0.5, far = Math.hypot(tx - me.getX(), tz - me.getZ()), off = Ultimate.scatter(far);
            double sx = v.sx(tx), sy = v.sy(tz);
            ring(g, sx, sy, Ultimate.RADIUS * v.scale(), 0xFF000000 | Ultimate.COLORS[Ultimate.ARTILLERY - 1]);
            if (off > 0) ring(g, sx, sy, (Ultimate.RADIUS + off) * v.scale(), YELLOW);
            dot(g, (int) sx, (int) sy, 1, 0xFF000000 | Ultimate.COLORS[Ultimate.ARTILLERY - 1]);
            text = Math.round(far) + " blocks away, " + (off == 0 ? "exact" : "up to " + Math.round(off) + " blocks off (yellow: may be hit)");
        }
        g.disableScissor();
        g.drawCenteredString(font, text, width / 2, height - 36, WHITE);
    }

    private static void dot(GuiGraphics g, int x, int y, int r, int color) {
        if (r > 0) g.fill(x - r - 1, y - r - 1, x + r + 2, y + r + 2, 0xFF000000);
        g.fill(x - r, y - r, x + r + 1, y + r + 1, color);
    }

    private static void ring(GuiGraphics g, double x, double y, double r, int color) {
        int n = Math.max(16, (int) (r * 5));
        g.drawManaged(() -> {
            for (int i = 0; i < n; i++) {
                int px = (int) Math.round(x + r * Math.cos(i * Math.PI * 2 / n)), py = (int) Math.round(y + r * Math.sin(i * Math.PI * 2 / n));
                g.fill(px, py, px + 1, py + 1, color);
            }
        });
    }
}
