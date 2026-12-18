package mcv.mcvfog.mixin;

import com.llamalad7.mixinextras.injector.ModifyReturnValue;
import mcv.mcvfog.CinematicClient;
import mcv.mcvfog.IntroClient;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.injection.At;

/** The fog of a storm ends after 24 to 134 blocks: too near for the wide views of the intro. Its colour stays. */
@Pseudo
@Mixin(targets = "org.cotii.fogtools.core.FogEngine", remap = false)
abstract class IntroFogMixin {
    @ModifyReturnValue(method = "applyEnd", at = @At("RETURN"), require = 0, remap = false)
    private float mcvfog$film(float end) { return CinematicClient.fog(IntroClient.fog(end)); }
}
