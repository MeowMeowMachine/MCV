package mcv.mcvfog.mixin;

import com.llamalad7.mixinextras.injector.ModifyExpressionValue;
import mcv.mcvfog.Room;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.injection.At;

/** Goes with SodiumReachMixin: Sodium searches the chunks again when the end of the fog moves. */
@Pseudo
@Mixin(targets = "net.caffeinemc.mods.sodium.client.render.SodiumWorldRenderer", remap = false)
abstract class SodiumSearchMixin {
    @ModifyExpressionValue(method = "setupTerrain", at = @At(value = "INVOKE", target = "Lcom/mojang/blaze3d/systems/RenderSystem;getShaderFogEnd()F"), require = 0, remap = false)
    private float mcvfog$room(float end) { return end + Room.deeper(); }
}
