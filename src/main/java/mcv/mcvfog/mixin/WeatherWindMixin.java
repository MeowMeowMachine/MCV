package mcv.mcvfog.mixin;

import com.llamalad7.mixinextras.injector.ModifyExpressionValue;
import mcv.mcvfog.Wind;
import net.minecraft.sounds.SoundSource;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.ModifyArg;
import org.spongepowered.asm.mixin.injection.Redirect;

/** weather2 plays its wind in the leaves as "ambient": make it weather, so it gets quiet with the rest (SoundVolumeMixin). Its wind pushes only light particles (Wind). */
@Pseudo
@Mixin(targets = "weather2.client.SceneEnhancer", remap = false)
abstract class WeatherWindMixin {
    @ModifyExpressionValue(method = "trySoundPlaying", at = @At(value = "FIELD", target = "Lnet/minecraft/sounds/SoundSource;AMBIENT:Lnet/minecraft/sounds/SoundSource;"), require = 0, remap = false)
    private SoundSource mcvfog$weather(SoundSource ambient) { return SoundSource.WEATHER; }

    @ModifyArg(method = "tryWind", at = @At(value = "INVOKE", target = "Lweather2/weathersystem/wind/WindManager;applyWindForceNew(Ljava/lang/Object;FFZ)V"), index = 1, require = 0, remap = false)
    private static float mcvfog$push(Object particle, float strength, float most, boolean dynamic) { return Wind.push(particle, strength); }

    @Unique
    private static String mcvfog$printed;

    /**
     * weather2 2.8.7 calls CoroUtilColor.getColors for leaf particles, which coroutil 1.3.8 does not have: its thread printed the same
     * stack trace every 0.4 s (a third of the log). Every different error is printed once.
     */
    @Redirect(method = "run", at = @At(value = "INVOKE", target = "Ljava/lang/Throwable;printStackTrace()V"), require = 0, remap = false)
    private void mcvfog$once(Throwable error) {
        String what = String.valueOf(error);
        if (what.equals(mcvfog$printed)) return;
        mcvfog$printed = what;
        error.printStackTrace();
    }
}
