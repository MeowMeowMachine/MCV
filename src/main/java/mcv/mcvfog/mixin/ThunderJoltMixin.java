package mcv.mcvfog.mixin;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** TempestFX jolts the camera at the flash. Thunder shakes it later, together with the thunder. */
@Pseudo
@Mixin(targets = "dev.tempestfx.effect.CameraImpulseSystem", remap = false)
abstract class ThunderJoltMixin {
    @Inject(method = "onStrike", at = @At("HEAD"), cancellable = true, require = 0, remap = false)
    private void mcvfog$later(CallbackInfo ci) { ci.cancel(); }
}
