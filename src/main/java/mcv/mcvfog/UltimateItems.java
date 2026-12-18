package mcv.mcvfog;

import net.minecraft.core.registries.Registries;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.neoforge.registries.DeferredItem;
import net.neoforged.neoforge.registries.RegisterEvent;

import java.util.List;

/**
 * The things of the ultimates and the defuse kit as items: symbols for shop, HUD and menus, and what the hands hold during a cast
 * (UltimatePose). They do nothing. Models and textures: tools/ult_props.py.
 */
@EventBusSubscriber(modid = McvFog.MODID, bus = EventBusSubscriber.Bus.MOD)
public final class UltimateItems {
    public static final DeferredItem<Item> DEFUSE_KIT = item("defuse_kit"), DEFIBRILLATOR = item("defibrillator"), FIELD_RADIO = item("field_radio"),
            JAMMER = item("jammer"), LOCKDOWN_KEY = item("lockdown_key"), SCANNER = item("scanner");
    /** In the order of the ids of Ultimate: artillery, revive, sabotage, lockdown, ee1d. */
    private static final List<DeferredItem<Item>> OF = List.of(FIELD_RADIO, DEFIBRILLATOR, JAMMER, LOCKDOWN_KEY, SCANNER);

    private static DeferredItem<Item> item(String name) { return DeferredItem.createItem(McvFog.id(name)); }

    /** Symbol of an ultimate (1 to 5). Anything else: empty. */
    public static ItemStack icon(int ultimate) { return ultimate < 1 || ultimate > OF.size() ? ItemStack.EMPTY : new ItemStack(OF.get(ultimate - 1).get()); }

    @SubscribeEvent
    public static void register(RegisterEvent e) {
        e.register(Registries.ITEM, to -> {
            to.register(DEFUSE_KIT.getId(), new Item(new Item.Properties().stacksTo(1)));
            for (DeferredItem<Item> i : OF) to.register(i.getId(), new Item(new Item.Properties().stacksTo(1)));
        });
    }

    private UltimateItems() {}
}
