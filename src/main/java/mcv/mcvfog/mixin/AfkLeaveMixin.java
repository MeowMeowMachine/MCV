package mcv.mcvfog.mixin;

import mcv.mcvfog.Afk;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.network.ServerGamePacketListenerImpl;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** Lost connection in a round: the body stays (Afk). */
@Mixin(ServerGamePacketListenerImpl.class)
abstract class AfkLeaveMixin {
    @Shadow public ServerPlayer player;

    @Inject(method = "removePlayerFromWorld", at = @At(value = "INVOKE", target = "Lnet/minecraft/server/level/ServerPlayer;disconnect()V"), cancellable = true)
    private void mcvfog$stay(CallbackInfo ci) { if (Afk.leave(player)) ci.cancel(); }
}
