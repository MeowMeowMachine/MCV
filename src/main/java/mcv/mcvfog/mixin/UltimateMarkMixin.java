package mcv.mcvfog.mixin;

import mcv.mcvfog.UltimateClient;
import net.minecraft.client.Minecraft;
import net.minecraft.world.entity.Entity;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/** Outline of who moved during EE1D, only for the other team. The glowing effect of the game would show it to everybody. */
@Mixin(Minecraft.class)
abstract class UltimateMarkMixin {
    @Inject(method = "shouldEntityAppearGlowing", at = @At("HEAD"), cancellable = true)
    private void mcvfog$marked(Entity entity, CallbackInfoReturnable<Boolean> ci) { if (UltimateClient.marked(entity.getUUID())) ci.setReturnValue(true); }
}
