package mcv.mcvfog;

import net.minecraft.Util;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.resources.sounds.SimpleSoundInstance;
import net.minecraft.network.chat.Component;
import net.minecraft.sounds.SoundEvents;
import net.neoforged.neoforge.network.PacketDistributor;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * Case screen: pick a case (contents with rarity colours), Open, a strip of cards that runs fast and eases out onto the winner the server chose,
 * then the result with a turning 3D item. The client picks nothing: the strip and the winning index come from the server (Cases.Roll).
 */
public final class CaseScreen extends Screen {
    private enum State { PICK, OPEN, ROLL, RESULT }

    private static final int ROLL_MS = 9000, HOLD_MS = 700, OPEN_MS = 650;

    private final List<Cases.CaseInfo> cases;
    private final Map<String, Cases.SkinInfo> skins = new HashMap<>();
    private final List<Cases.SkinInfo> all;
    private int gold, sel;
    private State state = State.PICK;
    private boolean busy, equipped, resultPlayed;
    private List<Cases.SkinInfo> strip = List.of();
    private Cases.SkinInfo won;
    private long start, openStart;
    private float endX;
    private String caseId = "";
    private int lastCard = -1;
    private List<Double> pity;
    private List<Integer> mats;
    private boolean craft, dupe;
    private String msg = "";
    private Cases.SkinInfo pickSkin; // craft: the selected skin
    private int cscroll;
    private static final String[] NAMES = {"Blue", "Purple", "Pink", "Red", "★ Gold"};

    /** Strip cards grow with the screen. */
    private int cardSize() { return Math.max(72, Math.min(150, (int) (height * 0.26f))); }

    private int stripW() { return cardSize() + 4; }

    private int stripH() { return (int) (cardSize() * 1.28f); }

    CaseScreen(Cases.Open o) {
        super(Component.literal("Cases"));
        cases = o.cases();
        all = o.skins();
        gold = o.gold();
        pity = o.stat().pity();
        mats = o.stat().mats();
        for (int i = 0; i < cases.size(); i++) if (cases.get(i).id().equals(o.pre())) sel = i;
        for (Cases.SkinInfo s : o.skins()) skins.put(s.id(), s);
    }

    void onState(Cases.State s) {
        pity = s.stat().pity();
        mats = s.stat().mats();
        msg = s.msg();
        rebuildWidgets();
    }

    void onRoll(Cases.Roll r) {
        gold = r.gold();
        pity = r.stat().pity();
        mats = r.stat().mats();
        dupe = r.dupe();
        if (r.strip().isEmpty()) { // refused
            busy = false;
            rebuildWidgets();
            return;
        }
        strip = new ArrayList<>();
        for (String id : r.strip()) strip.add(skins.get(id));
        busy = false;
        won = strip.get(r.win());
        caseId = r.caseId();
        float jitter = (minecraft.level.random.nextFloat() - 0.5f) * (cardSize() - 14);
        endX = r.win() * stripW() + stripW() / 2f + jitter;
        openStart = Util.getMillis();
        state = State.OPEN; // the lid goes up first, then the strip runs (drawOpen)
        CasesClient.play(SoundEvents.CHEST_OPEN, 1.1f);
        rebuildWidgets();
    }

    @Override protected void init() {
        int cx = width / 2;
        if (state == State.PICK) {
            int tabs = cases.size() + 1, bw = Math.max(56, Math.min(96, (width - 20) / tabs - 6)), total = tabs * (bw + 6) - 6; // 5 cases + Craft fit a small GUI
            for (int i = 0; i < cases.size(); i++) {
                int idx = i;
                Cases.CaseInfo c = cases.get(i);
                Button b = Button.builder(Component.literal(c.name()), x -> { sel = idx; craft = false; rebuildWidgets(); }).bounds(cx - total / 2 + i * (bw + 6), 22, bw, 20).build();
                b.active = !busy && (craft || i != sel);
                addRenderableWidget(b);
            }
            Button ct = Button.builder(Component.literal("Craft"), x -> { craft = true; msg = ""; rebuildWidgets(); }).bounds(cx - total / 2 + cases.size() * (bw + 6), 22, bw, 20).build();
            ct.active = !busy && !craft;
            addRenderableWidget(ct);
            if (craft) {
                int idx = pickSkin == null ? 0 : CasesClient.rank(pickSkin.rarity()), need = pickSkin == null ? 0 : Cases.cost(idx, craftOf(pickSkin));
                Button cb = Button.builder(Component.literal(pickSkin == null ? "Pick a skin" : "Craft  -  " + need + " " + NAMES[idx].replace("★ ", "") + " material"), x -> {
                    PacketDistributor.sendToServer(new Cases.Craft(pickSkin.id()));
                    msg = "";
                }).bounds(cx - 90, height - 50, 180, 24).build();
                cb.active = pickSkin != null && SkinsClient.owned().getOrDefault(pickSkin.id(), 0) == 0 && mats.get(idx) >= need;
                addRenderableWidget(cb);
                addRenderableWidget(Button.builder(Component.literal("Close"), x -> onClose()).bounds(cx - 40, height - 22, 80, 16).build());
                return;
            }
            Button open = Button.builder(Component.literal("Open  -  " + (cases.isEmpty() ? 0 : cases.get(sel).price()) + " gold"), x -> {
                busy = true;
                PacketDistributor.sendToServer(new Cases.Buy(cases.get(sel).id()));
                rebuildWidgets();
            }).bounds(cx - 70, height - 50, 140, 24).build();
            open.active = !busy && !cases.isEmpty() && gold >= cases.get(sel).price();
            addRenderableWidget(open);
            addRenderableWidget(Button.builder(Component.literal("Close"), x -> onClose()).bounds(cx - 40, height - 22, 80, 16).build());
        } else if (state == State.OPEN || state == State.ROLL) {
            addRenderableWidget(Button.builder(Component.literal("Skip"), x -> { // straight to the result; the server says the chat line now
                PacketDistributor.sendToServer(new Cases.Skip());
                state = State.RESULT;
                resultPlayed = false;
                CasesClient.viewReset();
                rebuildWidgets();
            }).bounds(cx - 40, height - 30, 80, 20).build());
        } else if (state == State.RESULT) {
            Button eq = Button.builder(Component.literal(equipped ? "Equipped" : "Equip"), x -> {
                SkinsClient.equip(won.id());
                equipped = true;
                rebuildWidgets();
            }).bounds(cx - 105, height - 50, 100, 22).build();
            eq.active = !equipped;
            addRenderableWidget(eq);
            addRenderableWidget(Button.builder(Component.literal("Close"), x -> onClose()).bounds(cx + 5, height - 50, 100, 22).build());
            Cases.CaseInfo c = cases.stream().filter(x -> x.id().equals(caseId)).findFirst().orElse(null);
            int price = c == null ? 0 : c.price();
            Button again = Button.builder(Component.literal("Open again  -  " + price + " gold"), x -> { // buys and rolls the same case at once
                busy = true;
                equipped = false;
                PacketDistributor.sendToServer(new Cases.Buy(caseId));
                rebuildWidgets();
            }).bounds(cx - 70, height - 24, 140, 18).build();
            again.active = !busy && c != null && gold >= price;
            addRenderableWidget(again);
        }
    }

    @Override public boolean isPauseScreen() { return false; }

    @Override public boolean shouldCloseOnEsc() { return state == State.PICK || state == State.RESULT; }

    private boolean bg;
    @Override public void renderBackground(GuiGraphics g, int mx, int my, float part) { if (!bg) { g.fill(0, 0, width, height, 0xFF0c0c12); bg = true; } }

    @Override public void render(GuiGraphics g, int mx, int my, float part) {
        bg = false;
        renderBackground(g, mx, my, part);
        g.drawString(font, "Gold: " + gold, width - font.width("Gold: " + gold) - 10, 8, 0xFFD040);
        switch (state) {
            case PICK -> drawPick(g);
            case OPEN -> drawOpen(g);
            case ROLL -> drawRoll(g);
            case RESULT -> drawResult(g);
        }
        super.render(g, mx, my, part);
        bg = false;
    }

    // ---------------------------------------------------------------- pick

    /** secret: the gold slot, a star card without a name. */
    private void card(GuiGraphics g, int x, int y, int w, int h, Cases.SkinInfo s, boolean secret) {
        int col = 0xFF000000 | Cases.rgb(secret ? "gold" : s.rarity());
        g.fill(x, y, x + w, y + h, 0xFF1c1c26);
        g.fillGradient(x, y + h - 28, x + w, y + h - 4, 0x00000000, (col & 0xFFFFFF) | 0x50000000);
        g.fill(x, y + h - 4, x + w, y + h, col);
        if (secret) {
            var pose = g.pose();
            pose.pushPose();
            pose.translate(x + w / 2f, y + h / 2f - 8, 0);
            pose.scale(3, 3, 1);
            g.drawCenteredString(font, "★", 0, -4, col);
            pose.popPose();
            g.drawCenteredString(font, "Rare Special", x + w / 2, y + h - 24, col);
            g.drawCenteredString(font, "Item", x + w / 2, y + h - 14, col);
        } else {
            CasesClient.icon(g, CasesClient.stack(s), x + w / 2, y + (h - 12) / 2, Math.min(w, h - 12));
        }
    }

    /** Smaller cards, the 3D case above the Open button, nothing under the buttons: tabs y 22-42, grid from 62, case, Open at height - 50. */
    private void drawPick(GuiGraphics g) {
        if (craft) { drawCraft(g); return; }
        if (cases.isEmpty()) { g.drawCenteredString(font, "No cases", width / 2, height / 2, 0xFFFFFF); return; }
        Cases.CaseInfo c = cases.get(sel);
        List<Cases.SkinInfo> items = new ArrayList<>(all.stream().filter(s -> s.in(c.id()) && !s.hidden()).toList());
        items.sort(Comparator.comparingInt((Cases.SkinInfo s) -> CasesClient.rank(s.rarity())).thenComparingInt(s -> SkinScreen.cat(s.cat())).thenComparing(Cases.SkinInfo::name));
        int count = items.size() + 1, caseH = Math.max(60, Math.min(190, (int) (height * 0.3f)));
        int gridTop = 72, gridBottom = height - 56 - caseH - 4;
        int cols = Math.max(1, Math.min(count > 18 ? 10 : 8, (width - 20) / (count > 18 ? 40 : 48))), rows = (count + cols - 1) / cols; // the wave-2 cases hold 28
        int cw = Math.max(26, Math.min(76, Math.min((width - 20) / cols - 4, (gridBottom - gridTop) / rows - 4)));
        int left = (width - Math.min(cols, count) * (cw + 4) + 4) / 2;
        g.drawCenteredString(font, c.name() + " contains", width / 2, 46, 0xFFFFFF);
        drawOdds(g, c);
        for (int i = 0; i < count; i++) {
            int x = left + (i % cols) * (cw + 4), y = gridTop + (i / cols) * (cw + 4);
            if (i < items.size()) {
                Cases.SkinInfo s = items.get(i);
                card(g, x, y, cw, cw, s, false);
                if (cw >= 48) g.drawCenteredString(font, font.plainSubstrByWidth(s.name(), cw - 2), x + cw / 2, y + 3, 0xFF000000 | Cases.rgb(s.rarity()));
            } else {
                card(g, x, y, cw, cw, null, true);
            }
        }
        CasesClient.renderCase(g, c.id(), width / 2, height - 52 - caseH / 2, caseH, (System.currentTimeMillis() % 12000L) / 12000f * 360f, 0);
        drawPity(g, c, height - 56 - 4 * 15);
        int my = height - 56 - 6 * 11;
        g.drawString(font, "Materials", width - 100, my, 0xFFFFFF);
        for (int i = 0; i < NAMES.length; i++) g.drawString(font, NAMES[i] + " " + mats.get(i), width - 100, my + 11 * (i + 1), 0xFF000000 | Cases.rgb(CasesClient.RARITIES.get(i)));
    }

    /** Pity of the selected case: progress bar 0-150% (the white mark is 100%) and the boosted chance now. */
    private void drawPity(GuiGraphics g, Cases.CaseInfo c, int y0) {
        for (int i = 1; i < NAMES.length && i < c.odds().size(); i++) {
            double base = c.odds().get(i) / 100.0, x = pity.get(i);
            int col = 0xFF000000 | Cases.rgb(CasesClient.RARITIES.get(i)), y = y0 + (i - 1) * 15;
            String t = NAMES[i] + " " + Math.round(x * 100) + "% -> " + String.format("%.1f", Cases.chance(base, x) * 100) + "%";
            g.drawString(font, t, 12, y, col);
            g.fill(12, y + 10, 112, y + 13, 0x80000000);
            g.fill(12, y + 10, 12 + (int) (100 * Math.min(1.0, x / 1.5)), y + 13, col);
            g.fill(12 + 66, y + 9, 12 + 67, y + 14, 0xFFFFFFFF);
        }
        g.drawString(font, "Pity", 12, y0 - 11, 0xFFFFFF);
    }

    // ---------------------------------------------------------------- craft

    private List<Cases.SkinInfo> craftItems() {
        List<Cases.SkinInfo> l = new ArrayList<>(all);
        l.sort(Comparator.comparingInt((Cases.SkinInfo s) -> CasesClient.rank(s.rarity())).thenComparingInt(s -> SkinScreen.cat(s.cat())).thenComparing(Cases.SkinInfo::name));
        return l;
    }

    private int ct() { return Math.max(46, Math.min(84, (width - 20) / 12 - 4)); }

    private static final int CG = 4;

    /** Paints the craft grid (g != null) and returns the skin under mx,my. */
    private Cases.SkinInfo craftGrid(GuiGraphics g, int mx, int my) {
        List<Cases.SkinInfo> l = craftItems();
        int cols = Math.max(1, (width - 20) / (ct() + CG)), left = (width - cols * (ct() + CG) + CG) / 2, top = 72, bottom = height - 56;
        Cases.SkinInfo hit = null;
        if (g != null) g.enableScissor(0, top, width, bottom);
        for (int i = 0; i < l.size(); i++) {
            Cases.SkinInfo s = l.get(i);
            int x = left + (i % cols) * (ct() + CG), y = top - cscroll + (i / cols) * (ct() + CG);
            if (mx >= x && mx < x + ct() && my >= y && my < y + ct() && my >= top && my < bottom) hit = s;
            if (g == null || y + ct() < top || y > bottom) continue;
            int col = 0xFF000000 | Cases.rgb(s.rarity());
            boolean own = SkinsClient.owned().getOrDefault(s.id(), 0) > 0;
            g.fill(x, y, x + ct(), y + ct(), 0xFF1c1c26);
            g.fill(x, y + ct() - 3, x + ct(), y + ct(), col);
            CasesClient.icon(g, CasesClient.stack(s), x + ct() / 2, y + ct() / 2 - 3, ct() - 8);
            if (own) {
                g.fill(x, y, x + ct(), y + ct(), 0xA0000000);
                g.drawCenteredString(font, "Owned", x + ct() / 2, y + ct() / 2 - 4, 0x55FF55);
            }
            if (pickSkin != null && pickSkin.id().equals(s.id())) g.renderOutline(x - 1, y - 1, ct() + 2, ct() + 2, 0xFFFFFFFF);
        }
        if (g != null) g.disableScissor();
        return hit;
    }

    /** Craft factor of the case the skin comes from ("all" and unknown: 1). */
    private double craftOf(Cases.SkinInfo s) {
        return cases.stream().filter(c -> c.id().equals(s.caseId())).mapToDouble(Cases.CaseInfo::craft).findFirst().orElse(1.0);
    }

    private void drawCraft(GuiGraphics g) {
        String dear = cases.stream().filter(c -> c.craft() > 1.0).map(c -> c.name() + " x" + (c.craft() % 1 == 0 ? String.valueOf((int) c.craft()) : String.valueOf(c.craft()))).reduce((x, y) -> x + ", " + y).orElse("");
        g.drawCenteredString(font, "Craft any skin with material of its rarity" + (dear.isEmpty() ? "" : "  (" + dear + ")"), width / 2, 46, 0xFFFFFF);
        int total = 0;
        List<String> parts = new ArrayList<>();
        for (int i = 0; i < NAMES.length; i++) {
            String p = NAMES[i] + " " + mats.get(i) + "/" + Cases.COST[i];
            parts.add(p);
            total += font.width(p) + 10;
        }
        int x = (width - total + 10) / 2;
        for (int i = 0; i < parts.size(); i++) {
            g.drawString(font, parts.get(i), x, 58, 0xFF000000 | Cases.rgb(CasesClient.RARITIES.get(i)));
            x += font.width(parts.get(i)) + 10;
        }
        craftGrid(g, -1, -1);
        if (pickSkin != null) g.drawCenteredString(font, pickSkin.name() + " (" + Cases.gunName(pickSkin.gun()) + ")", width / 2, height - 64, 0xFF000000 | Cases.rgb(pickSkin.rarity()));
        if (!msg.isEmpty()) g.drawCenteredString(font, msg, width / 2, height - 76, 0xFFFF55);
    }

    @Override public boolean mouseDragged(double mx, double my, int button, double dx, double dy) {
        if (state == State.RESULT && button == 0) { CasesClient.viewDrag(dx, dy); return true; }
        return super.mouseDragged(mx, my, button, dx, dy);
    }

    @Override public boolean keyPressed(int key, int scan, int mods) {
        if (key == org.lwjgl.glfw.GLFW.GLFW_KEY_ESCAPE && craft && state == State.PICK) { craft = false; msg = ""; rebuildWidgets(); return true; } // craft -> cases
        if (state == State.RESULT && key == org.lwjgl.glfw.GLFW.GLFW_KEY_R) { CasesClient.viewReset(); return true; }
        return super.keyPressed(key, scan, mods);
    }

    @Override public boolean mouseScrolled(double mx, double my, double dx, double dy) {
        if (state == State.RESULT) { CasesClient.viewZoom(dy); return true; }
        if (state != State.PICK || !craft) return false;
        int rows = (craftItems().size() + Math.max(1, (width - 20) / (ct() + CG)) - 1) / Math.max(1, (width - 20) / (ct() + CG));
        cscroll = Math.max(0, Math.min(Math.max(0, rows * (ct() + CG) - (height - 56 - 72)), cscroll - (int) (dy * 20)));
        return true;
    }

    /** Odds of the case per rarity, each in its colour. */
    private void drawOdds(GuiGraphics g, Cases.CaseInfo c) {
        String[] names = {"Blue", "Purple", "Pink", "Red", "★ Gold"};
        List<String> parts = new ArrayList<>();
        int total = 0, gap = 10;
        for (int i = 0; i < names.length && i < c.odds().size(); i++) {
            String p = names[i] + " " + new java.math.BigDecimal(c.odds().get(i)).setScale(2, java.math.RoundingMode.HALF_UP).stripTrailingZeros().toPlainString() + "%";
            parts.add(p);
            total += font.width(p) + gap;
        }
        int x = (width - (total - gap)) / 2;
        for (int i = 0; i < parts.size(); i++) {
            g.drawString(font, parts.get(i), x, 58, 0xFF000000 | Cases.rgb(CasesClient.RARITIES.get(i)));
            x += font.width(parts.get(i)) + gap;
        }
    }

    /** The lid swings up (ease-out) and the case turns to the viewer, then the strip starts. */
    private void drawOpen(GuiGraphics g) {
        float t = Math.min(1f, (Util.getMillis() - openStart) / (float) OPEN_MS), e = 1f - (1f - t) * (1f - t);
        g.drawCenteredString(font, cases.stream().filter(c -> c.id().equals(caseId)).map(Cases.CaseInfo::name).findFirst().orElse(""), width / 2, 46, 0xFFFFFF);
        CasesClient.renderCase(g, caseId, width / 2, height / 2, Math.min(height * 0.6f, 240f), 20f * (1f - e), 112f * e);
        if (Util.getMillis() - openStart >= OPEN_MS + 150) {
            start = Util.getMillis();
            lastCard = -1;
            state = State.ROLL;
            rebuildWidgets();
        }
    }

    // ---------------------------------------------------------------- roll

    /** Cubic ease-out: fast at first, a slow crawl onto the card at the end. */
    private float scroll() {
        float t = Math.min(1f, (Util.getMillis() - start) / (float) ROLL_MS), inv = 1f - t;
        return endX * (1f - inv * inv * inv);
    }

    private void drawRoll(GuiGraphics g) {
        long now = Util.getMillis();
        float s = scroll(), t = Math.min(1f, (now - start) / (float) ROLL_MS);
        int cx = width / 2, y = height / 2 - stripH() / 2;
        int cardIdx = (int) Math.floor(s / stripW());
        if (cardIdx != lastCard) {
            lastCard = cardIdx;
            CasesClient.play(SoundEvents.UI_BUTTON_CLICK.value(), Math.min(2f, 0.8f + 1.2f * t));
        }
        String caseName = cases.stream().filter(c -> c.id().equals(caseId)).map(Cases.CaseInfo::name).findFirst().orElse("");
        g.drawCenteredString(font, caseName, cx, y - 24, 0xFFFFFF);
        g.fill(0, y - 4, width, y + stripH() + 4, 0xFF0c0c12);
        g.enableScissor(0, y - 4, width, y + stripH() + 4);
        int first = Math.max(0, (int) ((s - cx) / stripW()) - 1), last = Math.min(strip.size() - 1, (int) ((s + cx) / stripW()) + 1);
        for (int i = first; i <= last; i++) {
            Cases.SkinInfo sk = strip.get(i);
            if (sk == null) continue;
            int x = Math.round(cx - s + i * stripW() + (stripW() - cardSize()) / 2f);
            card(g, x, y, cardSize(), stripH(), sk, sk.hidden());
        }
        g.disableScissor();
        g.fill(cx - 1, y - 12, cx + 1, y + stripH() + 12, 0xFFFFD040); // marker
        g.fill(cx - 5, y - 12, cx + 5, y - 10, 0xFFFFD040);
        g.fill(cx - 5, y + stripH() + 10, cx + 5, y + stripH() + 12, 0xFFFFD040);
        if (now - start >= ROLL_MS + HOLD_MS) {
            state = State.RESULT;
            resultPlayed = false;
            CasesClient.viewReset();
            rebuildWidgets();
        }
    }

    // ---------------------------------------------------------------- result

    private void drawResult(GuiGraphics g) {
        boolean special = won.hidden();
        if (!resultPlayed) {
            resultPlayed = true;
            minecraft.getSoundManager().play(SimpleSoundInstance.forUI(special ? SoundEvents.UI_TOAST_CHALLENGE_COMPLETE : SoundEvents.PLAYER_LEVELUP, 1f));
        }
        CasesClient.drawInspect(g, font, width, height, won);
        if (dupe) g.drawCenteredString(font, "Duplicate: +1 " + NAMES[CasesClient.rank(won.rarity())].replace("★ ", "") + " material", width / 2, 30, 0xFFFF55);
    }

    @Override public boolean mouseClicked(double mx, double my, int button) {
        if (super.mouseClicked(mx, my, button)) return true;
        if (state == State.RESULT) { CasesClient.viewDoubleClick(); return true; }
        if (state == State.PICK && craft) {
            Cases.SkinInfo h = craftGrid(null, (int) mx, (int) my);
            if (h != null) { pickSkin = h; msg = ""; rebuildWidgets(); return true; }
        }
        return false;
    }
}
