package mcv.mcvfog.mixin;

import net.minecraft.core.particles.ParticleOptions;
import net.minecraft.core.particles.ParticleTypes;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.network.protocol.game.ClientboundExplodePacket;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.sounds.SoundEvents;
import net.minecraft.world.level.Explosion;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

import java.util.List;

/**
 * LR Tactical grenades explode only on the server and send one particle. A real explosion packet instead lets
 * Explosive Enhancement draw its effect. No damage, no blocks, no sound: the grenade does those itself.
 */
@Pseudo
@Mixin(targets = "me.xjqsh.lrtactical.util.ParticleUtil", remap = false)
abstract class GrenadeMixin {
    @Inject(method = "sendParticle(Lnet/minecraft/server/level/ServerLevel;Lnet/minecraft/core/particles/ParticleOptions;DDDIDDDDZ)V",
            at = @At("HEAD"), cancellable = true, remap = false)
    private static void mcvfog$explosion(ServerLevel level, ParticleOptions particle, double x, double y, double z, int count,
                                         double dx, double dy, double dz, double speed, boolean far, CallbackInfo ci) {
        if (particle.getType() != ParticleTypes.EXPLOSION_EMITTER) return;
        ci.cancel();
        level.getServer().getPlayerList().broadcast(null, x, y, z, 160, level.dimension(), new ClientboundExplodePacket(x, y, z, 4, List.of(), null,
                Explosion.BlockInteraction.DESTROY, ParticleTypes.EXPLOSION, ParticleTypes.EXPLOSION_EMITTER, BuiltInRegistries.SOUND_EVENT.wrapAsHolder(SoundEvents.EMPTY)));
    }
}
