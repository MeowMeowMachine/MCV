package mcv.mcvfog.mixin;

import mcv.mcvfog.McvFogClient;
import net.minecraft.core.BlockPos;
import net.minecraft.world.level.biome.Biome;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/**
 * Client-only rain/snow override (/mcvfog precip). Biome#getTemperature(BlockPos) is the single source behind
 * warmEnoughToRain -> coldEnoughToSnow -> getPrecipitationAt, which vanilla weather rendering, particlerain
 * (VersionUtil.getPrecipitationAt) and weather2 (CoroUtilCompatibility -> getTemperature) all use.
 * Only active when an override is set, and only on the render thread, so the integrated server (snow layers,
 * freezing) keeps the real temperature.
 */
@Mixin(Biome.class)
abstract class BiomeMixin {
    @Inject(method = "getTemperature(Lnet/minecraft/core/BlockPos;)F", at = @At("HEAD"), cancellable = true)
    private void mcvfog$precipOverride(BlockPos pos, CallbackInfoReturnable<Float> cir) {
        int mode = McvFogClient.precipMode;
        if (mode != 0 && Thread.currentThread() == McvFogClient.renderThread) cir.setReturnValue(mode == 1 ? 0.8F : -0.5F);
    }
}
