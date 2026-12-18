package mcv.mcvfog.mixin;

import com.llamalad7.mixinextras.injector.WrapWithCondition;
import mcv.mcvfog.Thunder;
import net.minecraft.sounds.SoundEvent;
import net.minecraft.sounds.SoundSource;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.LightningBolt;
import net.minecraft.world.level.Level;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;

/** The bolt plays thunder and impact at the flash; Thunder plays them later, by the distance to this player. */
@Mixin(LightningBolt.class)
abstract class ThunderMixin {
    @WrapWithCondition(method = "tick", at = @At(value = "INVOKE", target = "Lnet/minecraft/world/level/Level;playLocalSound(DDDLnet/minecraft/sounds/SoundEvent;Lnet/minecraft/sounds/SoundSource;FFZ)V"))
    private boolean mcvfog$later(Level level, double x, double y, double z, SoundEvent sound, SoundSource source, float volume, float pitch, boolean delay) {
        return Thunder.later((Entity) (Object) this, sound, pitch);
    }
}
