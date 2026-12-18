package mcv.mcvfog.mixin;

import com.llamalad7.mixinextras.injector.ModifyReturnValue;
import mcv.mcvfog.Thunder;
import net.minecraft.client.resources.sounds.SoundInstance;
import net.minecraft.client.sounds.SoundEngine;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;

/** The thunder keeps its loudness when the game works out the loudness of the playing sounds again (Thunder.volume). */
@Mixin(SoundEngine.class)
abstract class ThunderVolumeMixin {
    @ModifyReturnValue(method = "calculateVolume(Lnet/minecraft/client/resources/sounds/SoundInstance;)F", at = @At("RETURN"))
    private float mcvfog$thunder(float v, SoundInstance sound) { return Thunder.volume(sound, v); }
}
