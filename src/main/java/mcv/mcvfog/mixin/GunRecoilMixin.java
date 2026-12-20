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
    // times the recoil level the server sent for this player (RecoilLevel), vertical and horizontal apart
    @ModifyVariable(method = "genPitchSplineFunction", at = @At("HEAD"), argsOnly = true, require = 0, remap = false)
    private float mcvfog$pitch(float factor) {
        return factor * Breath.recoil() * mcv.mcvfog.RecoilLevel.pitch();
    }

    @ModifyVariable(method = "genYawSplineFunction", at = @At("HEAD"), argsOnly = true, require = 0, remap = false)
    private float mcvfog$yaw(float factor) {
        return factor * Breath.recoil() * mcv.mcvfog.RecoilLevel.yaw();
    }
}
