package mcv.mcvfog.mixin;

import net.minecraft.nbt.CompoundTag;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.ModifyVariable;

/**
 * weather2 sends its live storm data and changes it while the network thread still writes the packet:
 * ConcurrentModificationException, the player is thrown out ("Failed to encode packet custom_payload"). Send a copy.
 */
@Pseudo
@Mixin(targets = "weather2.PacketNBTFromServer", remap = false)
abstract class WeatherPacketMixin {
    @ModifyVariable(method = "<init>(Lnet/minecraft/nbt/CompoundTag;)V", at = @At("HEAD"), argsOnly = true, require = 0, remap = false)
    private static CompoundTag mcvfog$copy(CompoundTag nbt) { return nbt == null ? null : nbt.copy(); }
}
