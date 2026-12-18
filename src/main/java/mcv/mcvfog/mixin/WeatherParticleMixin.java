package mcv.mcvfog.mixin;

import mcv.mcvfog.McvFogClient;
import mcv.mcvfog.Thermal;
import net.minecraft.client.particle.Particle;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** Same as ParticleMixin for the own particle engine of weather2: its sheets of rain and snow, clouds, dust. Not drawn in a thermal scope. */
@Pseudo
@Mixin(targets = "extendedrenderer.ParticleManagerExtended", remap = false)
abstract class WeatherParticleMixin {
    @Inject(method = "add(Lnet/minecraft/client/particle/Particle;)V", at = @At("HEAD"), cancellable = true, require = 0, remap = false)
    private void mcvfog$inside(Particle particle, CallbackInfo ci) {
        if (McvFogClient.dropParticle(particle)) ci.cancel();
    }

    @Inject(method = "render(Lcom/mojang/blaze3d/vertex/PoseStack;Lnet/minecraft/client/renderer/MultiBufferSource$BufferSource;Lnet/minecraft/client/renderer/LightTexture;Lnet/minecraft/client/Camera;FLnet/minecraft/client/renderer/culling/Frustum;)V",
            at = @At("HEAD"), cancellable = true, require = 0, remap = false)
    private void mcvfog$thermal(CallbackInfo ci) {
        if (Thermal.on()) ci.cancel();
    }
}
