package mcv.mcvfog.mixin;

import mcv.mcvfog.Breath;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.ModifyVariable;

/** TaCZ builds the camera kick of each shot from this factor: less while holding breath, more while out of breath. */
@Pseudo
@Mixin(targets = "com.tacz.guns.resource.pojo.data.gun.GunRecoil", remap = false)
abstract class GunRecoilMixin {
    @ModifyVariable(method = {"genPitchSplineFunction", "genYawSplineFunction"}, at = @At("HEAD"), argsOnly = true, require = 0, remap = false)
    private float mcvfog$breath(float factor) {
        return factor * Breath.recoil();
    }
}
