package mcv.mcvfog;

import com.mojang.blaze3d.systems.RenderSystem;
import com.tacz.guns.api.TimelessAPI;
import net.minecraft.Util;
import net.minecraft.client.DeltaTracker;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.resources.ResourceLocation;
import net.neoforged.api.distmarker.Dist;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.ModList;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.neoforge.client.event.RegisterGuiLayersEvent;

import java.util.ArrayList;
import java.util.List;

/** Kill feed in the top right corner, below the effect icons. Newest line at the bottom, own kills and deaths with a frame. */
@EventBusSubscriber(modid = McvFog.MODID, value = Dist.CLIENT, bus = EventBusSubscriber.Bus.MOD)
public final class KillFeed {
    private static final int SHOWN = 7000, FADE = 600, LINES = 6, TOP = 56, HEIGHT = 17;

    private record Line(McvFog.Kill kill, long at) {}

    private static final List<Line> FEED = new ArrayList<>();

    static void add(McvFog.Kill kill) {
        if (UltimateClient.jammed()) return; // Sabotage: these kills stay unknown
        FEED.add(new Line(kill, Util.getMillis()));
        if (FEED.size() > LINES) FEED.removeFirst();
    }

    static void clear() { FEED.clear(); }

    @SubscribeEvent
    public static void register(RegisterGuiLayersEvent e) { e.registerAboveAll(McvFog.id("kill_feed"), KillFeed::draw); }

    private static void draw(GuiGraphics g, DeltaTracker delta) {
        long now = Util.getMillis();
        FEED.removeIf(l -> now - l.at() > SHOWN);
        if (FEED.isEmpty() || Minecraft.getInstance().options.hideGui || UltimateClient.jammed()) return;
        int y = TOP;
        for (Line l : FEED) {
            line(g, l.kill(), y, Math.clamp((SHOWN - (now - l.at())) / (float) FADE, 0.05F, 1F));
            y += HEIGHT + 2;
        }
    }

    private static void line(GuiGraphics g, McvFog.Kill k, int y, float alpha) {
        var font = Minecraft.getInstance().font;
        ResourceLocation gun = k.weapon().isEmpty() || !ModList.get().isLoaded("tacz") ? null : Guns.hud(k.weapon());
        int icon = gun != null ? 39 : k.weapon().isEmpty() ? font.width("\u2620") : 16;
        int killer = font.width(k.killer()), victim = font.width(k.victim()), head = k.head() ? font.width("\u2316") + 3 : 0;
        int width = 5 + (killer > 0 ? killer + 5 : 0) + icon + head + 5 + victim + 5;
        int x = g.guiWidth() - width - 4, a = (int) (alpha * 255) << 24, text = a | 0xFFFFFF;
        g.fill(x, y, x + width, y + HEIGHT, (int) (alpha * 0x90) << 24);
        if (k.own()) g.renderOutline(x, y, width, HEIGHT, a | 0xFF5555);
        x += 5;
        if (killer > 0) {
            g.drawString(font, k.killer(), x, y + 5, text);
            x += killer + 5;
        }
        if (gun != null) {
            RenderSystem.enableBlend();
            g.setColor(1, 1, 1, alpha);
            g.blit(gun, x, y + 2, 39, 13, 39, 0, -39, 13, 39, 13); // mirrored: points at the victim
            g.setColor(1, 1, 1, 1);
        } else if (k.weapon().isEmpty()) g.drawString(font, "\u2620", x, y + 5, text);
        else if (alpha > 0.5F) g.renderItem(k.weapon(), x, y); // items cannot fade
        x += icon;
        if (k.head()) g.drawString(font, "\u2316", x + 3, y + 5, a | 0xFF5555);
        g.drawString(font, k.victim(), x + head + 5, y + 5, text);
    }

    /** Own class: only loaded when TaCZ is installed. */
    private static final class Guns {
        static ResourceLocation hud(net.minecraft.world.item.ItemStack gun) {
            return TimelessAPI.getGunDisplay(gun).map(d -> d.getHUDTexture()).orElse(null);
        }
    }

    private KillFeed() {}
}
