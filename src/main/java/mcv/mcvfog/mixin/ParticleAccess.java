package mcv.mcvfog.mixin;

import net.minecraft.client.particle.Particle;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

/** Position of the last tick, for particles that are moved before they are seen (Room). */
@Mixin(Particle.class)
public interface ParticleAccess {
    @Accessor("xo") void mcvfog$xo(double x);
    @Accessor("yo") void mcvfog$yo(double y);
    @Accessor("zo") void mcvfog$zo(double z);
}
