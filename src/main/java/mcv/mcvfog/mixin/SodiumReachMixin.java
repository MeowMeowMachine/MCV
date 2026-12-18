package mcv.mcvfog.mixin;

import com.llamalad7.mixinextras.injector.ModifyExpressionValue;
import mcv.mcvfog.Room;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.injection.At;

/** Sodium leaves out chunks behind the end of the fog. Seen from inside a building the fog ends further away (Room). */
@Pseudo
@Mixin(targets = "net.caffeinemc.mods.sodium.client.render.chunk.RenderSectionManager", remap = false)
abstract class SodiumReachMixin {
    @ModifyExpressionValue(method = "getEffectiveRenderDistance", at = @At(value = "INVOKE", target = "Lcom/mojang/blaze3d/systems/RenderSystem;getShaderFogEnd()F"), require = 0, remap = false)
    private float mcvfog$room(float end) { return end + Room.deeper(); }
}
