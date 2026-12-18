package mcv.mcvfog;

import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerPlayer;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.neoforge.event.tick.PlayerTickEvent;

/** Unloading a gun (TaCZ) puts loose rounds into the inventory. Guns here need none, so they are removed once a second, not in creative. */
@EventBusSubscriber(modid = McvFog.MODID)
final class AmmoClean {
    private static final ResourceLocation AMMO = ResourceLocation.parse("tacz:ammo");

    @SubscribeEvent
    public static void onTick(PlayerTickEvent.Post e) {
        if (!(e.getEntity() instanceof ServerPlayer p) || p.tickCount % 20 != 0 || p.isCreative()) return;
        p.getInventory().clearOrCountMatchingItems(s -> BuiltInRegistries.ITEM.getKey(s.getItem()).equals(AMMO), -1, p.inventoryMenu.getCraftSlots());
    }
}
