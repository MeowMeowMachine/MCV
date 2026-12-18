package mcv.mcvfog.mixin;

import com.llamalad7.mixinextras.injector.ModifyExpressionValue;
import mcv.mcvfog.Kit;
import net.minecraft.client.gui.Gui;
import net.minecraft.world.item.ItemStack;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;

/** The invisible item that locks the off hand: no extra slot next to the hotbar. */
@Mixin(Gui.class)
abstract class OffhandSlotMixin {
    @ModifyExpressionValue(method = "renderItemHotbar", at = @At(value = "INVOKE", target = "Lnet/minecraft/world/entity/player/Player;getOffhandItem()Lnet/minecraft/world/item/ItemStack;"))
    private ItemStack mcvfog$hide(ItemStack stack) { return Kit.isPane(stack) ? ItemStack.EMPTY : stack; }
}
