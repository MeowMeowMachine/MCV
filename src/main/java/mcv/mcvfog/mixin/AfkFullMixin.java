package mcv.mcvfog.mixin;

import com.llamalad7.mixinextras.injector.ModifyExpressionValue;
import com.llamalad7.mixinextras.sugar.Local;
import com.mojang.authlib.GameProfile;
import mcv.mcvfog.Afk;
import net.minecraft.server.players.PlayerList;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;

/** Server full: the place is taken by his own body (Afk). */
@Mixin(PlayerList.class)
abstract class AfkFullMixin {
    @ModifyExpressionValue(method = "canPlayerLogin", at = @At(value = "INVOKE", target = "Lnet/minecraft/server/players/PlayerList;canBypassPlayerLimit(Lcom/mojang/authlib/GameProfile;)Z"))
    private boolean mcvfog$own(boolean may, @Local(argsOnly = true) GameProfile profile) { return may || Afk.is(profile.getId()); }
}
