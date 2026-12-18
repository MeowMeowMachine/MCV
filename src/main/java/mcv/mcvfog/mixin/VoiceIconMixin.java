package mcv.mcvfog.mixin;

import com.llamalad7.mixinextras.sugar.Local;
import mcv.mcvfog.McvFogClient;
import net.minecraft.world.entity.Entity;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** Voice chat draws its speaker icon even where the name is hidden: none over players of the other team. */
@Pseudo
@Mixin(targets = "de.maxhenkel.voicechat.voice.client.RenderEvents", remap = false)
abstract class VoiceIconMixin {
    @Inject(method = "onRenderName", at = @At("HEAD"), cancellable = true, require = 0, remap = false)
    private void mcvfog$teamOnly(CallbackInfo ci, @Local(argsOnly = true) Entity entity) {
        if (McvFogClient.isEnemy(entity)) ci.cancel();
    }
}
