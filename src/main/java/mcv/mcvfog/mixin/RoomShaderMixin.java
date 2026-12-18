package mcv.mcvfog.mixin;

import com.llamalad7.mixinextras.injector.ModifyReturnValue;
import com.mojang.blaze3d.preprocessor.GlslPreprocessor;
import mcv.mcvfog.Room;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;

import java.util.List;

/** Fog of entities and particles: the include fog.glsl gets the room (Room). Sodium's terrain: SodiumShaderMixin. */
@Mixin(GlslPreprocessor.class)
abstract class RoomShaderMixin {
    @ModifyReturnValue(method = "process", at = @At("RETURN"))
    private List<String> mcvfog$room(List<String> parts) {
        parts.replaceAll(s -> Room.shader(s, "fog_distance", "vec3 pos, int shape", "pos, shape"));
        return parts;
    }
}
