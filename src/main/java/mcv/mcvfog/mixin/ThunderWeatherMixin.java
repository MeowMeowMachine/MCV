package mcv.mcvfog.mixin;

import com.llamalad7.mixinextras.injector.WrapWithCondition;
import net.minecraft.sounds.SoundEvent;
import net.minecraft.sounds.SoundSource;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.level.Level;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.injection.At;

/** Same as ThunderMixin for the bolts of weather2 storms. */
@Pseudo
@Mixin(targets = "weather2.weathersystem.storm.LightningBoltWeatherNew", remap = false)
abstract class ThunderWeatherMixin {
    @WrapWithCondition(method = "tick", require = 0, at = @At(value = "INVOKE", target = "Lnet/minecraft/world/level/Level;playLocalSound(DDDLnet/minecraft/sounds/SoundEvent;Lnet/minecraft/sounds/SoundSource;FFZ)V"))
    private boolean mcvfog$later(Level level, double x, double y, double z, SoundEvent sound, SoundSource source, float volume, float pitch, boolean delay) {
        return mcv.mcvfog.Thunder.later((Entity) (Object) this, sound, pitch);
    }
}
