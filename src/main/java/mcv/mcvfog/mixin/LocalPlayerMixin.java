package mcv.mcvfog.mixin;

import mcv.mcvfog.IntroClient;
import net.minecraft.client.player.LocalPlayer;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/** The game only moves the body, and tells the server about it, while the camera is in it. At the end of the intro the player plays while the camera still flies home. */
@Mixin(LocalPlayer.class)
abstract class LocalPlayerMixin {
    @Inject(method = "isControlledCamera", at = @At("HEAD"), cancellable = true)
    private void mcvfog$flightHome(CallbackInfoReturnable<Boolean> ci) { if (IntroClient.free()) ci.setReturnValue(true); }
}
