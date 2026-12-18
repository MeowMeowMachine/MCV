package mcv.mcvfog;

import net.neoforged.api.distmarker.Dist;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.neoforge.client.event.RenderFrameEvent;
import net.neoforged.neoforge.network.event.RegisterPayloadHandlersEvent;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

/** Pictures of the top bar with other players who do not exist: -Dmcvfog.topbar=true (ClientShots.topbar). */
@EventBusSubscriber(modid = McvFog.MODID, value = Dist.CLIENT)
public final class TopBarShots {
    static TopBar.Bar bar; // replaces the one of the server, which knows only one player

    @SubscribeEvent
    static void onFrame(RenderFrameEvent.Pre e) { if (bar != null) TopBarClient.set(bar); }

    /** armor per player, -1 = dead. Place me (from 0) of the own team is the own player. */
    static TopBar.Bar bar(int state, int side, int timer, int ct, int t, int round, int carrier, int me, int[] cts, int[] ts) {
        UUID own = net.minecraft.client.Minecraft.getInstance().player.getUUID();
        return new TopBar.Bar(state, side, 0, timer, ct, t, round, side == 2 ? carrier : -1, slots(cts, side == 1 ? me : -1, own, 1), slots(ts, side == 2 ? me : -1, own, 8));
    }

    private static List<TopBar.Slot> slots(int[] armor, int me, UUID own, int skin) {
        List<TopBar.Slot> out = new ArrayList<>();
        for (int i = 0; i < armor.length; i++) out.add(new TopBar.Slot(i == me ? own : new UUID(0, skin + i), true, armor[i] >= 0, Math.max(0, armor[i])));
        return out;
    }

    @EventBusSubscriber(modid = McvFog.MODID, value = Dist.CLIENT, bus = EventBusSubscriber.Bus.MOD)
    public static final class Net {
        @SubscribeEvent
        static void register(RegisterPayloadHandlersEvent e) {
            if (!Boolean.getBoolean("mcvfog.topbar")) return;
            try { TopBar.register(e.registrar("5")); } catch (RuntimeException already) { /* McvFog does it by now */ }
        }
    }

    private TopBarShots() {}
}
