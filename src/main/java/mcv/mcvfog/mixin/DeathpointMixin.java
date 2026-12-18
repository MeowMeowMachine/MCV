package mcv.mcvfog.mixin;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** Xaero's Minimap: no waypoint where the player died. */
@Pseudo
@Mixin(targets = "xaero.hud.minimap.waypoint.DeathpointHandler", remap = false)
abstract class DeathpointMixin {
    @Inject(method = "createDeathpoint(Lnet/minecraft/world/entity/player/Player;)V", at = @At("HEAD"), cancellable = true, require = 0, remap = false)
    private void mcvfog$none(CallbackInfo ci) { ci.cancel(); }
}
