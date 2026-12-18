package mcv.mcvfog.mixin;

import com.llamalad7.mixinextras.injector.WrapWithCondition;
import com.mojang.blaze3d.vertex.VertexConsumer;
import mcv.mcvfog.McvFogClient;
import mcv.mcvfog.Thermal;
import net.minecraft.client.Camera;
import net.minecraft.client.particle.Particle;
import net.minecraft.client.particle.ParticleEngine;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** No rain, snow or hail under a roof (Particle Rain, vanilla splashes), and none at all in the view of a thermal scope (Thermal). */
@Mixin(ParticleEngine.class)
abstract class ParticleMixin {
    @Inject(method = "add(Lnet/minecraft/client/particle/Particle;)V", at = @At("HEAD"), cancellable = true)
    private void mcvfog$inside(Particle particle, CallbackInfo ci) {
        if (McvFogClient.dropParticle(particle)) ci.cancel();
    }

    @WrapWithCondition(method = "render(Lnet/minecraft/client/renderer/LightTexture;Lnet/minecraft/client/Camera;FLnet/minecraft/client/renderer/culling/Frustum;Ljava/util/function/Predicate;)V",
            at = @At(value = "INVOKE", target = "Lnet/minecraft/client/particle/Particle;render(Lcom/mojang/blaze3d/vertex/VertexConsumer;Lnet/minecraft/client/Camera;F)V"))
    private boolean mcvfog$thermal(Particle particle, VertexConsumer buffer, Camera camera, float partialTick) { return !Thermal.hidden(particle); }
}
