package mcv.mcvfog.mixin;

import mcv.mcvfog.Room;
import net.minecraft.client.renderer.ShaderInstance;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** Size of the room for the vanilla shaders (RoomShaderMixin). */
@Mixin(ShaderInstance.class)
abstract class RoomUniformMixin {
    @Shadow @Final private int programId;
    @Unique private final Room.Uniforms mcvfog$room = new Room.Uniforms();

    @Inject(method = "apply", at = @At("TAIL"))
    private void mcvfog$room(CallbackInfo ci) { mcvfog$room.set(() -> programId); }
}
