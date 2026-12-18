package mcv.mcvfog.mixin;

import com.llamalad7.mixinextras.injector.ModifyReturnValue;
import mcv.mcvfog.McvFogClient;
import net.minecraft.client.sounds.SoundEngine;
import net.minecraft.sounds.SoundSource;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;

/** Weather quieter (inside a building much more), the rest of the game a bit louder. */
@Mixin(SoundEngine.class)
abstract class SoundVolumeMixin {
    @ModifyReturnValue(method = "calculateVolume(FLnet/minecraft/sounds/SoundSource;)F", at = @At("RETURN"))
    private float mcvfog$mix(float result, float volume, SoundSource source) { return McvFogClient.volume(result, source); }
}
