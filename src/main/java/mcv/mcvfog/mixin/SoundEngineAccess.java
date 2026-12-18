package mcv.mcvfog.mixin;

import net.minecraft.client.resources.sounds.SoundInstance;
import net.minecraft.client.sounds.ChannelAccess;
import net.minecraft.client.sounds.SoundEngine;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

import java.util.Map;

/** The playing sounds, for /mcv weather test wind (WindTest). */
@Mixin(SoundEngine.class)
public interface SoundEngineAccess {
    @Accessor("instanceToChannel") Map<SoundInstance, ChannelAccess.ChannelHandle> mcvfog$playing();
}
