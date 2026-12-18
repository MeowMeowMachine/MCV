package mcv.mcvfog.mixin;

import mcv.mcvfog.Kit;
import net.minecraft.server.level.ServerPlayer;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/** Q during a match: Kit decides before the item leaves the slot (ItemTossEvent comes too late, cancelling it deletes the item). */
@Mixin(ServerPlayer.class)
abstract class DropMixin {
    @Inject(method = "drop(Z)Z", at = @At("HEAD"), cancellable = true)
    private void mcvfog$drop(boolean all, CallbackInfoReturnable<Boolean> cir) {
        if (Kit.refuseDrop((ServerPlayer) (Object) this)) cir.setReturnValue(false);
    }
}
