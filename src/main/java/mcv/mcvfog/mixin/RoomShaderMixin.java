package mcv.mcvfog.mixin;

import com.llamalad7.mixinextras.injector.ModifyReturnValue;
import com.mojang.blaze3d.preprocessor.GlslPreprocessor;
import mcv.mcvfog.Room;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;

import java.util.List;

/**
 * Fog of entities and particles: the include fog.glsl gets the two-layer fog curve and the room (Room). Sodium's terrain:
 * SodiumShaderMixin. Patched here instead of a resource pack file, which Sodium flags as incompatible.
 */
@Mixin(GlslPreprocessor.class)
abstract class RoomShaderMixin {
    @ModifyReturnValue(method = "process", at = @At("RETURN"))
    private List<String> mcvfog$room(List<String> parts) {
        parts.replaceAll(s -> Room.shader(curve(s), "fog_distance", "vec3 pos, int shape", "pos, shape"));
        return parts;
    }

    private static String curve(String s) {
        String near = "smoothstep(fogStart, fogEnd, vertexDistance)", fade = "smoothstep(fogEnd, fogStart, vertexDistance)";
        if (!s.contains("vec4 linear_fog(") || !s.contains(near)) return s;
        return s.replace("vec4 linear_fog(", Room.FOG_CURVE + "\nvec4 linear_fog(")
                .replace(near, "mcvfog_curve(vertexDistance, fogStart, fogEnd)")
                .replace(fade, "(1.0 - mcvfog_curve(vertexDistance, fogStart, fogEnd))");
    }
}
