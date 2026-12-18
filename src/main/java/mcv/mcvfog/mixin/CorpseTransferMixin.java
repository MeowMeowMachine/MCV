package mcv.mcvfog.mixin;

import mcv.mcvfog.Kit;
import mcv.mcvfog.Loot;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * The "transfer items" button of the corpse window takes everything at once: in a match Kit.transfer decides what goes where.
 * Priority: before the Corpse x Curios mod, which puts things into the armor slots in the same method.
 */
@Pseudo
@Mixin(targets = {"de.maxhenkel.corpse.gui.CorpseInventoryContainer", "de.maxhenkel.corpse.gui.CorpseAdditionalContainer"}, remap = false, priority = 500)
abstract class CorpseTransferMixin {
    @Inject(method = "transferItems", at = @At("HEAD"), cancellable = true, require = 0, remap = false)
    private void mcvfog$transfer(CallbackInfo ci) {
        if (!Loot.matchRunning()) return;
        ci.cancel();
        Kit.transfer((net.minecraft.world.inventory.AbstractContainerMenu) (Object) this);
    }

    /** Page buttons: the mod builds new slots without the guards of Loot.onOpen. One page holds everything a player can lose. */
    @Inject(method = "setSlots", at = @At("HEAD"), cancellable = true, require = 0, remap = false)
    private void mcvfog$onePage(int start, CallbackInfo ci) {
        if (Loot.matchRunning() && !((net.minecraft.world.inventory.AbstractContainerMenu) (Object) this).slots.isEmpty()) ci.cancel();
    }
}
