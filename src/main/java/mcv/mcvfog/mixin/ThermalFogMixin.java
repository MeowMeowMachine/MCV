package mcv.mcvfog.mixin;

import mcv.mcvfog.Thermal;
import net.minecraft.client.renderer.FogRenderer;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** Fog far away while aiming through a thermal scope (Thermal). Priority 2000: runs after FogTools, which also sets the fog at the end. */
@Mixin(value = FogRenderer.class, priority = 2000)
abstract class ThermalFogMixin {
    @Inject(method = "setupFog", at = @At("TAIL"))
    private static void mcvfog$thermal(CallbackInfo ci) { Thermal.fog(); }
}
