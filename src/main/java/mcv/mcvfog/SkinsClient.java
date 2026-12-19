package mcv.mcvfog;

import net.neoforged.api.distmarker.Dist;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.neoforge.client.event.ClientPlayerNetworkEvent;
import net.neoforged.neoforge.network.PacketDistributor;

import java.util.Map;

/** Client cache of the own skins (filled by the mcvfog:skins payload) and the equip request. */
@EventBusSubscriber(modid = McvFog.MODID, value = Dist.CLIENT)
public final class SkinsClient {
    private static Map<String, Integer> owned = Map.of();
    private static Map<String, String> equipped = Map.of();

    static void set(Map<String, Integer> o, Map<String, String> e) {
        owned = Map.copyOf(o);
        equipped = Map.copyOf(e);
    }

    /** Skin id -> count. */
    public static Map<String, Integer> owned() { return owned; }

    /** Gun id -> skin id. */
    public static Map<String, String> equipped() { return equipped; }

    public static void equip(String skinId) { PacketDistributor.sendToServer(new Skins.Equip(skinId, "")); }

    public static void unequip(String gun) { PacketDistributor.sendToServer(new Skins.Equip("", gun)); }

    @SubscribeEvent
    public static void onLogout(ClientPlayerNetworkEvent.LoggingOut e) { set(Map.of(), Map.of()); }

    private SkinsClient() {}
}
