package mcv.mcvfog;

import com.tacz.guns.api.item.IAmmo;
import net.minecraft.server.level.ServerPlayer;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.neoforge.event.tick.PlayerTickEvent;

/** Unloading a gun (TaCZ) puts loose rounds into the inventory. Guns here need none, so they are removed once a second (any TaCZ ammo item, also of gun packs). Not in creative, except in the lobby. */
@EventBusSubscriber(modid = McvFog.MODID)
final class AmmoClean {
    @SubscribeEvent
    public static void onTick(PlayerTickEvent.Post e) {
        if (!(e.getEntity() instanceof ServerPlayer p) || p.tickCount % 20 != 0 || p.isCreative() && !p.getTags().contains("mcv.in_lobby")) return;
        p.getInventory().clearOrCountMatchingItems(s -> s.getItem() instanceof IAmmo, -1, p.inventoryMenu.getCraftSlots());
    }
}
