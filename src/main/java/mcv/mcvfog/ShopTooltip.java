package mcv.mcvfog;

import net.minecraft.core.component.DataComponents;
import net.neoforged.api.distmarker.Dist;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.neoforge.client.event.RenderTooltipEvent;

/**
 * TaCZ draws its own list of effects under every attachment and does not ask HIDE_ADDITIONAL_TOOLTIP. The icons of the shop set that
 * component (Shop.icon) and have the same list with numbers, so the one of TaCZ goes there. Compared by name: works without TaCZ too.
 */
@EventBusSubscriber(modid = McvFog.MODID, value = Dist.CLIENT)
final class ShopTooltip {
    private static final String TACZ = "com.tacz.guns.inventory.tooltip.AttachmentItemTooltip";

    @SubscribeEvent
    static void onGather(RenderTooltipEvent.GatherComponents e) {
        if (e.getItemStack().has(DataComponents.HIDE_ADDITIONAL_TOOLTIP))
            e.getTooltipElements().removeIf(x -> x.right().filter(c -> c.getClass().getName().equals(TACZ)).isPresent());
    }

    private ShopTooltip() {}
}
