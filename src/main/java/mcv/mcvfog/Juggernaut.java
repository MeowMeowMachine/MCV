package mcv.mcvfog;

import net.minecraft.commands.CommandSourceStack;
import net.minecraft.commands.Commands;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.EquipmentSlot;
import net.minecraft.world.item.ItemStack;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.neoforge.event.RegisterCommandsEvent;

import com.mojang.brigadier.exceptions.CommandSyntaxException;

/** /mcv shop test mask|vest: puts on the Juggernaut Mask (dark edge, JuggernautClient) or vest (slower, Shop.kitSpeed), also outside a match. Again = off. */
@EventBusSubscriber(modid = McvFog.MODID)
public final class Juggernaut {
    /** The vest slows down although no match runs. Goes with the vest (Shop.unequip). */
    static final String TEST = "mcv.jugg_test";

    @SubscribeEvent
    public static void onCommands(RegisterCommandsEvent e) { // merged into the /mcv of McvFog
        e.getDispatcher().register(Commands.literal("mcv").then(Commands.literal("shop").requires(s -> s.hasPermission(2)).then(Commands.literal("test")
                .then(Commands.literal("mask").executes(ctx -> test(ctx.getSource(), EquipmentSlot.HEAD, "helmet_jugg")))
                .then(Commands.literal("vest").executes(ctx -> test(ctx.getSource(), EquipmentSlot.CHEST, "juggernaut"))))));
    }

    private static int test(CommandSourceStack src, EquipmentSlot slot, String id) throws CommandSyntaxException {
        ServerPlayer p = src.getPlayerOrException();
        ItemStack worn = p.getItemBySlot(slot);
        boolean off = Kit.data(worn).getString("mcv_gear").equals(id);
        if (!off && !worn.isEmpty() && !Kit.has(worn, "mcv_free")) {
            src.sendFailure(Component.literal("Take off your own armor first"));
            return 0;
        }
        if (off) {
            p.setItemSlot(slot, ItemStack.EMPTY);
            if (slot == EquipmentSlot.CHEST) Shop.unequip(p);
            if (Kit.managed(p)) Shop.standard(p);
        } else {
            Shop.wear(p, id);
            if (slot == EquipmentSlot.CHEST) p.addTag(TEST);
            Shop.kitSpeed(p);
        }
        src.sendSuccess(() -> Component.literal(off ? "Off" : "On. The same command again takes it off"), false);
        return 1;
    }

    private Juggernaut() {}
}
