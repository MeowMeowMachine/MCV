package mcv.mcvfog.mixin;

import mcv.mcvfog.KillcamClient;
import net.minecraft.client.renderer.culling.Frustum;
import net.minecraft.client.renderer.entity.EntityRenderDispatcher;
import net.minecraft.world.entity.Entity;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/** During a killcam the players and bodies of now are not drawn, shadow and name included. */
@Mixin(EntityRenderDispatcher.class)
abstract class KillcamHideMixin {
    @Inject(method = "shouldRender", at = @At("HEAD"), cancellable = true)
    private void mcvfog$hide(Entity entity, Frustum frustum, double x, double y, double z, CallbackInfoReturnable<Boolean> ci) {
        if (KillcamClient.hides(entity)) ci.setReturnValue(false);
    }
}
