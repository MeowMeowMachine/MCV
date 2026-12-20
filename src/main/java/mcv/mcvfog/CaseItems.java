package mcv.mcvfog;

import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.core.registries.Registries;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.neoforge.registries.RegisterEvent;

import java.util.List;

/**
 * The 3D weapon cases as items: mcvfog:case_<id> (closed), _base and _lid (the two halves the case screen opens). They do nothing; they are only
 * models for CaseScreen. Models and texture: tools/mcbuild/gunskins/case_model.py. Own subscriber, McvFog needs no line.
 */
@EventBusSubscriber(modid = McvFog.MODID, bus = EventBusSubscriber.Bus.MOD)
public final class CaseItems {
    static final List<String> IDS = List.of("street", "frontline", "apex", "ironworks", "monarch");
    static final List<String> PARTS = List.of("", "_base", "_lid");

    @SubscribeEvent
    public static void register(RegisterEvent e) {
        e.register(Registries.ITEM, to -> {
            for (String id : IDS) for (String part : PARTS) to.register(McvFog.id("case_" + id + part), new Item(new Item.Properties().stacksTo(1)));
        });
    }

    /** part: "", "_base" or "_lid". A case id without a model (a new case): a plain ender chest. */
    static ItemStack stack(String caseId, String part) {
        Item it = BuiltInRegistries.ITEM.get(ResourceLocation.fromNamespaceAndPath(McvFog.MODID, "case_" + caseId + part));
        return new ItemStack(it == Items.AIR ? Items.ENDER_CHEST : it);
    }

    private CaseItems() {}
}
