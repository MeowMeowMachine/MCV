package mcv.mcvfog;

import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.Component;
import net.minecraft.sounds.SoundEvents;
import net.neoforged.neoforge.network.PacketDistributor;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.TreeSet;

/**
 * Skins overview (key J, shop button, also in a match): every owned skin, equipped ones with a check mark top right, the default look of each gun last.
 * Click = inspect (big turning model, Equip / Unequip). "Cases" bottom right opens the case screen. gun filter (from the shop): only that gun.
 */
public final class SkinScreen extends Screen {
    private static final int GAP = 4, TOP = 34;
    private static final List<String> CATS = List.of("pistol", "smg", "rifle", "sniper", "shotgun", "mg", "knife"); // shotgun and mg are the Heavy ones

    private final List<Cases.SkinInfo> defs;
    private final String gun; // "" = all guns
    private int scroll;
    private Cases.SkinInfo inspect;
    private Button act;
    private final boolean fromShop;

    SkinScreen(Cases.Open o) {
        super(Component.literal("Skins"));
        defs = o.skins();
        fromShop = o.pre().startsWith("shop:");
        gun = fromShop ? o.pre().substring(5) : o.pre();
    }

    private int tile() { return Math.max(64, Math.min(104, (width - 40) / 9 - GAP)); }

    @Override public boolean isPauseScreen() { return false; }

    private boolean bg;
    @Override public void renderBackground(GuiGraphics g, int mx, int my, float part) { if (!bg) { g.fill(0, 0, width, height, 0xFF0c0c12); bg = true; } }

    /** Owned skins by rarity, then the default look of each gun. */
    private List<Cases.SkinInfo> items() {
        Map<String, Integer> owned = SkinsClient.owned();
        List<Cases.SkinInfo> out = new ArrayList<>(defs.stream().filter(s -> owned.getOrDefault(s.id(), 0) > 0 && (gun.isEmpty() || s.gun().equals(gun))).toList());
        out.sort(Comparator.comparingInt((Cases.SkinInfo s) -> CasesClient.rank(s.rarity())).thenComparingInt(s -> cat(s.cat())).thenComparing(Cases.SkinInfo::name)); // rarity, category, name
        TreeSet<String> guns = new TreeSet<>(Comparator.comparing(Cases::gunName));
        defs.stream().map(Cases.SkinInfo::gun).filter(x -> gun.isEmpty() || x.equals(gun)).forEach(guns::add);
        List<Cases.SkinInfo> van = new ArrayList<>();
        guns.forEach(x -> van.add(CasesClient.vanilla(x, defs.stream().filter(d -> d.gun().equals(x)).map(Cases.SkinInfo::cat).findFirst().orElse(""))));
        van.sort(Comparator.comparingInt((Cases.SkinInfo s) -> cat(s.cat())).thenComparing(s -> Cases.gunName(s.gun())));
        out.addAll(van);
        return out;
    }

    static int cat(String c) { int i = CATS.indexOf(c); return i < 0 ? CATS.size() : i; }

    private static boolean on(Cases.SkinInfo s) {
        String e = SkinsClient.equipped().get(s.gun());
        return s.id().startsWith("vanilla:") ? e == null : s.id().equals(e);
    }

    @Override protected void init() {
        act = null;
        if (inspect != null) {
            CasesClient.viewReset();
            act = Button.builder(Component.literal("Equip"), x -> {
                if (inspect.id().startsWith("vanilla:") || on(inspect)) SkinsClient.unequip(inspect.gun());
                else SkinsClient.equip(inspect.id());
                CasesClient.play(SoundEvents.UI_BUTTON_CLICK.value(), 1f);
            }).bounds(width / 2 - 105, height - 50, 100, 22).build();
            addRenderableWidget(act);
            addRenderableWidget(Button.builder(Component.literal("Back"), x -> onClose()).bounds(width / 2 + 5, height - 50, 100, 22).build());
        } else {
            if (fromShop) addRenderableWidget(Button.builder(Component.literal("Back"), x -> onClose()).bounds(6, height - 24, 80, 18).build());
            addRenderableWidget(Button.builder(Component.literal("Cases"), x -> PacketDistributor.sendToServer(new Cases.Req(0))).bounds(width - 86, height - 24, 80, 18).build());
        }
    }

    @Override public void tick() {
        if (act == null || inspect == null) return;
        boolean on = on(inspect), plain = inspect.id().startsWith("vanilla:");
        act.setMessage(Component.literal(on ? (plain ? "Equipped" : "Unequip") : "Equip"));
        act.active = !(on && plain);
    }

    @Override public void onClose() {
        if (inspect != null) { inspect = null; rebuildWidgets(); return; }
        if (fromShop) { PacketDistributor.sendToServer(new Cases.Req(2)); return; } // back to the shop page
        super.onClose();
    }

    private int cols() { return Math.max(1, (width - 40) / (tile() + GAP)); }

    private int left() { return (width - cols() * (tile() + GAP) + GAP) / 2; }

    /** One pass over the grid: g != null paints; returns the item under mx,my (null none) and sets total[0] = content height. */
    private Cases.SkinInfo layout(GuiGraphics g, int mx, int my, int[] total) {
        List<Cases.SkinInfo> list = items();
        Map<String, Integer> owned = SkinsClient.owned();
        int cols = cols(), left = left();
        Cases.SkinInfo hit = null;
        for (int i = 0; i < list.size(); i++) {
            Cases.SkinInfo s = list.get(i);
            int x = left + (i % cols) * (tile() + GAP), y = TOP - scroll + (i / cols) * (tile() + GAP);
            if (mx >= x && mx < x + tile() && my >= y && my < y + tile() && my > TOP - 4 && my < height - 28) hit = s;
            if (g == null) continue;
            boolean vanilla = s.id().startsWith("vanilla:");
            int col = 0xFF000000 | Cases.rgb(s.rarity());
            g.fill(x, y, x + tile(), y + tile(), 0xFF1c1c26);
            g.fillGradient(x, y + tile() - 28, x + tile(), y + tile() - 4, 0x00000000, (col & 0xFFFFFF) | 0x50000000);
            g.fill(x, y + tile() - 4, x + tile(), y + tile(), col);
            CasesClient.icon(g, CasesClient.stack(s), x + tile() / 2, y + tile() * 7 / 16, tile() * 0.8f);
            g.drawCenteredString(font, font.plainSubstrByWidth(vanilla ? Cases.gunName(s.gun()) : s.name(), tile() - 14), x + tile() / 2 - 5, y + 3, col);
            if (vanilla) g.drawCenteredString(font, "Default", x + tile() / 2, y + tile() - 15, 0xAAAAAA);
            int n = owned.getOrDefault(s.id(), 0);
            if (n > 1) g.drawString(font, "x" + n, x + 3, y + tile() - 15, 0xFFFFFF);
            if (on(s)) { // check mark, top right
                g.fill(x + tile() - 12, y + 2, x + tile() - 2, y + 12, 0xFF1f6a2a);
                g.drawString(font, "✔", x + tile() - 11, y + 3, 0x55FF55);
            }
        }
        total[0] = TOP + ((list.size() + cols - 1) / cols) * (tile() + GAP);
        return hit;
    }

    @Override public void render(GuiGraphics g, int mx, int my, float part) {
        bg = false;
        renderBackground(g, mx, my, part);
        if (inspect != null) {
            CasesClient.drawInspect(g, font, width, height, inspect);
            super.render(g, mx, my, part);
            bg = false;
            return;
        }
        int[] total = new int[1];
        g.enableScissor(0, TOP - 4, width, height - 28);
        layout(g, mx, my, total);
        g.disableScissor();
        g.fill(0, 0, width, TOP - 4, 0xFF101018);
        g.drawCenteredString(font, gun.isEmpty() ? "Skins" : Cases.gunName(gun) + " skins", width / 2, 11, 0xFFFFFF);
        super.render(g, mx, my, part);
        bg = false;
    }

    @Override public boolean mouseDragged(double mx, double my, int button, double dx, double dy) {
        if (inspect != null && button == 0) { CasesClient.viewDrag(dx, dy); return true; }
        return super.mouseDragged(mx, my, button, dx, dy);
    }

    @Override public boolean mouseClicked(double mx, double my, int button) {
        if (inspect == null && super.mouseClicked(mx, my, button)) return true;
        if (inspect != null) { if (super.mouseClicked(mx, my, button)) return true; CasesClient.viewDoubleClick(); return true; }
        Cases.SkinInfo s = layout(null, (int) mx, (int) my, new int[1]);
        if (s == null) return false;
        inspect = s;
        CasesClient.play(SoundEvents.UI_BUTTON_CLICK.value(), 1f);
        rebuildWidgets();
        return true;
    }

    @Override public boolean mouseScrolled(double mx, double my, double dx, double dy) {
        if (inspect != null) { CasesClient.viewZoom(dy); return true; }
        int[] total = new int[1];
        layout(null, -1, -1, total);
        scroll = Math.max(0, Math.min(Math.max(0, total[0] - (height - 28)), scroll - (int) (dy * 24)));
        return true;
    }

    @Override public boolean keyPressed(int key, int scan, int mods) {
        if (inspect != null && key == org.lwjgl.glfw.GLFW.GLFW_KEY_R) { CasesClient.viewReset(); return true; }
        if (CasesClient.KEY.matches(key, scan)) { super.onClose(); return true; } // J again closes
        return super.keyPressed(key, scan, mods);
    }
}
