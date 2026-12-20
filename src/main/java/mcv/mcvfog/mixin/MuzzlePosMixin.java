package mcv.mcvfog.mixin;

import mcv.mcvfog.MuzzleFlash;
import net.minecraft.world.entity.LivingEntity;
import org.joml.Matrix4f;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** TaCZ hands over the world pose of the muzzle of every third-person gun it draws (GunItemRendererWrapper.captureThirdPersonMuzzle). */
@Pseudo
@Mixin(targets = "com.tacz.guns.client.particle.ThirdPersonMuzzleParticleManager", remap = false)
abstract class MuzzlePosMixin {
    @Inject(method = "onMuzzleRendered", at = @At("HEAD"), require = 0, remap = false)
    private static void mcvfog$muzzle(LivingEntity entity, Matrix4f muzzleWorld, CallbackInfo ci) {
        MuzzleFlash.seen(entity, muzzleWorld.m30(), muzzleWorld.m31(), muzzleWorld.m32());
    }
}
