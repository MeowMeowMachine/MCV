package mcv.mcvfog;

import net.minecraft.client.DeltaTracker;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.resources.sounds.SimpleSoundInstance;
import net.minecraft.network.chat.Component;
import net.minecraft.sounds.SoundEvents;
import net.neoforged.api.distmarker.Dist;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.neoforge.client.event.ClientPlayerNetworkEvent;
import net.neoforged.neoforge.client.event.ClientTickEvent;
import net.neoforged.neoforge.client.event.RegisterGuiLayersEvent;
import net.neoforged.neoforge.network.PacketDistributor;

/** The skip vote (Skip) on the screen, and its key: the one that swaps the hands, F. The off hand is locked in this game. */
@EventBusSubscriber(modid = McvFog.MODID, value = Dist.CLIENT)
public final class SkipClient {
    private static Skip.State state = Skip.State.OFF;

    static void set(Skip.State s) {
        state = s;
        if (s.click()) Minecraft.getInstance().getSoundManager().play(SimpleSoundInstance.forUI(SoundEvents.UI_BUTTON_CLICK, 1));
    }

    /** Before the game looks at the key: no swap while a vote runs. The server counts every player once. */
    @SubscribeEvent
    public static void onTick(ClientTickEvent.Pre e) {
        if (state.needed() == 0) return;
        boolean pressed = false;
        while (Minecraft.getInstance().options.keySwapOffhand.consumeClick()) pressed = true;
        if (pressed && !state.voted()) PacketDistributor.sendToServer(new Skip.Vote(state.id()));
    }

    /** White, green after the own press. */
    private static void draw(GuiGraphics g, DeltaTracker delta) {
        Minecraft mc = Minecraft.getInstance();
        if (state.needed() == 0 || mc.options.hideGui) return;
        Component text = Component.literal("Press ").append(mc.options.keySwapOffhand.getTranslatedKeyMessage())
                .append(" to skip (" + state.votes() + "/" + state.needed() + ")");
        int x = g.guiWidth() - mc.font.width(text) - 12, y = g.guiHeight() - 22;
        g.fill(x - 5, y - 4, g.guiWidth() - 7, y + 12, 0x90000000);
        g.drawString(mc.font, text, x, y, state.voted() ? 0x55FF55 : 0xFFFFFF);
    }

    @SubscribeEvent
    public static void onLogout(ClientPlayerNetworkEvent.LoggingOut e) { state = Skip.State.OFF; }

    @EventBusSubscriber(modid = McvFog.MODID, value = Dist.CLIENT, bus = EventBusSubscriber.Bus.MOD)
    public static final class Layer {
        @SubscribeEvent
        public static void register(RegisterGuiLayersEvent e) { e.registerAboveAll(McvFog.id("skip"), SkipClient::draw); }
    }

    private SkipClient() {}
}
