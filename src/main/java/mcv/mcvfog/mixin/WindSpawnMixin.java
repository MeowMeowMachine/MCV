package mcv.mcvfog.mixin;

import com.llamalad7.mixinextras.injector.ModifyReturnValue;
import mcv.mcvfog.Wind;
import net.minecraft.client.particle.Particle;
import net.minecraft.client.renderer.LevelRenderer;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;

/** Particles of the level, not those that guns and cinematics make themselves: the light ones are pushed by the wind (Wind). */
@Mixin(LevelRenderer.class)
abstract class WindSpawnMixin {
    @ModifyReturnValue(method = "addParticleInternal(Lnet/minecraft/core/particles/ParticleOptions;ZZDDDDDD)Lnet/minecraft/client/particle/Particle;", at = @At("RETURN"))
    private Particle mcvfog$wind(Particle particle) {
        if (particle != null) Wind.spawned(particle);
        return particle;
    }
}
