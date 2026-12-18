package mcv.mcvfog.mixin;

import net.minecraft.client.sounds.SoundEngine;
import net.minecraft.client.sounds.SoundManager;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

/** The playing sounds, for /mcv weather test wind (WindTest). */
@Mixin(SoundManager.class)
public interface SoundManagerAccess {
    @Accessor("soundEngine") SoundEngine mcvfog$engine();
}
