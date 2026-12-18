package mcv.mcvfog.mixin;

import com.llamalad7.mixinextras.injector.ModifyReturnValue;
import mcv.mcvfog.CinematicClient;
import mcv.mcvfog.IntroClient;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.injection.At;

/** The intro is drawn further than the render distance of the player. Not the setting itself: that would build the whole world anew. */
@Pseudo
@Mixin(targets = "net.caffeinemc.mods.sodium.client.render.chunk.RenderSectionManager", remap = false)
abstract class IntroReachMixin {
    @ModifyReturnValue(method = "getRenderDistance", at = @At("RETURN"), require = 0, remap = false)
    private float mcvfog$film(float blocks) { return CinematicClient.reach(IntroClient.reach(blocks)); }
}
