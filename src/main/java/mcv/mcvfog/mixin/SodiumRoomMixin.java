package mcv.mcvfog.mixin;

import mcv.mcvfog.Room;
import org.lwjgl.opengl.GL11;
import org.lwjgl.opengl.GL20;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** Size of the room for Sodium's terrain shader (SodiumShaderMixin). One object per program, the program is bound here. */
@Pseudo
@Mixin(targets = "net.caffeinemc.mods.sodium.client.render.chunk.shader.ChunkShaderFogComponent$Smooth", remap = false)
abstract class SodiumRoomMixin {
    @Unique private final Room.Uniforms mcvfog$room = new Room.Uniforms();

    @Inject(method = "setup", at = @At("TAIL"), require = 0, remap = false)
    private void mcvfog$room(CallbackInfo ci) { mcvfog$room.set(() -> GL11.glGetInteger(GL20.GL_CURRENT_PROGRAM)); }
}
