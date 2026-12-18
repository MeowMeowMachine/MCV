package mcv.mcvfog.mixin;

import mcv.mcvfog.Wind;
import net.minecraft.client.particle.Particle;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;

/** Mark of the particles that the wind may push (Wind). */
@Mixin(Particle.class)
abstract class WindParticleMixin implements Wind.Blown {
    @Unique private boolean mcvfog$blown;

    @Override public void mcvfog$blown(boolean now) { mcvfog$blown = now; }
    @Override public boolean mcvfog$blown() { return mcvfog$blown; }
}
