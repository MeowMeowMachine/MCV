package mcv.mcvfog.mixin;

import com.llamalad7.mixinextras.injector.ModifyReturnValue;
import com.mojang.authlib.GameProfile;
import mcv.mcvfog.Afk;
import net.minecraft.server.network.ServerLoginPacketListenerImpl;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;

/** The login waits until the old player is gone. The body of somebody who is away (Afk) stays until AfkJoinMixin. */
@Mixin(ServerLoginPacketListenerImpl.class)
abstract class AfkLoginMixin {
    @ModifyReturnValue(method = "isPlayerAlreadyInWorld", at = @At("RETURN"))
    private boolean mcvfog$away(boolean there, GameProfile profile) { return there && !Afk.is(profile.getId()); }
}
