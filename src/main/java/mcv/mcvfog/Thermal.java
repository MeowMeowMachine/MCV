package mcv.mcvfog;

import com.mojang.blaze3d.systems.RenderSystem;
import com.tacz.guns.api.client.gameplay.IClientPlayerGunOperator;
import com.tacz.guns.client.renderer.scope.ScopeThermalRenderer;
import net.minecraft.client.Minecraft;
import net.minecraft.client.particle.BreakingItemParticle;
import net.minecraft.client.particle.PlayerCloudParticle;
import net.minecraft.client.particle.Particle;
import net.neoforged.api.distmarker.Dist;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.ModList;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.neoforge.client.event.ViewportEvent;


/**
 * Thermal scope of TaCZ (client). The scope has no picture of its own: it copies the normal frame and turns its brightness into heat,
 * the bodies on top as a mask that the depth of the frame can hide. So the storm went into the scope as it is: the fog made the whole
 * picture one grey, Sodium drew no chunk and no body behind the end of the fog, and the sheets of rain covered the bodies.
 * While the player aims through a thermal scope the whole frame has no weather: the fog starts far away, rain and snow are not drawn.
 * Around the lens is mostly the scope itself.
 */
@EventBusSubscriber(modid = McvFog.MODID, value = Dist.CLIENT)
public final class Thermal {
    /** How far a thermal scope sees in fog, in blocks. The fog fades in over the last part. Bodies also stop at the entity view distance. */
    public static final float RANGE = 128, CLEAR = 0.6F, AIMED = 0.9F;

    private static boolean on;

    /** Once per frame, after TaCZ began its frame. */
    @SubscribeEvent
    public static void onFrame(ViewportEvent.ComputeFogColor e) { on = aiming(); }

    /** End of FogRenderer.setupFog, after FogTools and weather2 (ThermalFogMixin). */
    public static void fog() {
        if (!on) return;
        RenderSystem.setShaderFogStart(Math.max(RenderSystem.getShaderFogStart(), RANGE * CLEAR));
        RenderSystem.setShaderFogEnd(Math.max(RenderSystem.getShaderFogEnd(), RANGE));
    }

    /** Rain, snow, hail and the cloud puffs of the gusts are not drawn (ParticleMixin), nor anything of weather2's own particle engine (WeatherParticleMixin). */
    public static boolean hidden(Particle p) {
        return on && (McvFogClient.weatherParticle(p) || p instanceof BreakingItemParticle || p instanceof PlayerCloudParticle);
    }

    public static boolean on() { return on; }

    private static final boolean TACZ = ModList.get().isLoaded("tacz");

    /** TaCZ: a thermal scope on the gun in the main hand, first person, the scope at least AIMED up to the eye. A short tap keeps the weather. */
    private static boolean aiming() {
        if (!TACZ || !ScopeThermalRenderer.enabled()) return false;
        Minecraft mc = Minecraft.getInstance();
        return IClientPlayerGunOperator.fromLocalPlayer(mc.player).getClientAimingProgress(mc.getTimer().getGameTimeDeltaPartialTick(true)) >= AIMED;
    }

    private Thermal() {}
}
