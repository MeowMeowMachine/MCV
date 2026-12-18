package mcv.mcvfog.mixin;

import com.mojang.authlib.GameProfile;
import mcv.mcvfog.Afk;
import net.minecraft.network.protocol.configuration.ServerboundFinishConfigurationPacket;
import net.minecraft.server.network.ServerConfigurationPacketListenerImpl;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** The player is loaded next, on the server thread: his body (Afk) is saved and removed in the same moment. */
@Mixin(ServerConfigurationPacketListenerImpl.class)
abstract class AfkJoinMixin {
    @Shadow @Final private GameProfile gameProfile;

    @Inject(method = "handleConfigurationFinished", at = @At(value = "INVOKE", target = "Lnet/minecraft/server/MinecraftServer;getPlayerList()Lnet/minecraft/server/players/PlayerList;"))
    private void mcvfog$back(ServerboundFinishConfigurationPacket packet, CallbackInfo ci) { Afk.drop(gameProfile.getId()); }
}
