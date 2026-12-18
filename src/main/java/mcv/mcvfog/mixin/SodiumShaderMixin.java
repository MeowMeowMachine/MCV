package mcv.mcvfog.mixin;

import com.mojang.logging.LogUtils;
import net.minecraft.resources.ResourceLocation;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/**
 * Sodium draws the terrain with its own fog shader and reads it from its jar, so a resource pack cannot replace it.
 * The fog also leaves out the room around the camera (Room). Swaps the fog curve for the two-layer one (keep it equal to assets/minecraft/shaders/include/fog.glsl for entities).
 */
@Pseudo
@Mixin(targets = "net.caffeinemc.mods.sodium.client.gl.shader.ShaderLoader", remap = false)
abstract class SodiumShaderMixin {
    @Inject(method = "getShaderSource", at = @At("RETURN"), cancellable = true, require = 0, remap = false)
    private static void mcvfog$twoLayerFog(ResourceLocation name, CallbackInfoReturnable<String> cir) {
        if (!name.getPath().endsWith("include/fog.glsl")) return;
        String src = cir.getReturnValue();
        String old = "smoothstep(fogStart, fogEnd, fragDistance)";
        if (src == null || !src.contains(old)) {
            LogUtils.getLogger().warn("mcvfog: Sodium fog shader changed, terrain keeps the normal fog curve");
            return;
        }
        String curve = """
                float mcvfog_curve(float dist, float fogStart, float fogEnd) {
                    float t = clamp((dist - fogStart) / max(fogEnd - fogStart, 0.001), 0.0, 1.0);
                    float single = t * t * (3.0 - 2.0 * t);
                    float layered = (1.0 - exp(-3.0 * t)) / (1.0 - exp(-3.0));
                    float w = fogStart > 0.0 ? smoothstep(0.3, 0.7, fogStart / fogEnd) : 1.0;
                    return mix(layered, single, w);
                }
                """;
        src = curve + src.replace(old, "mcvfog_curve(fragDistance, fogStart, fogEnd)");
        if (!src.contains("float getFragDistance(")) LogUtils.getLogger().warn("mcvfog: Sodium fog distance changed, rooms are not clear of fog");
        cir.setReturnValue(mcv.mcvfog.Room.shader(src, "getFragDistance", "int shape, vec3 pos", "shape, pos"));
        LogUtils.getLogger().info("mcvfog: two-layer fog active in Sodium");
    }
}
