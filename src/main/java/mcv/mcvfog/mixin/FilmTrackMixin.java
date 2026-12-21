package mcv.mcvfog.mixin;

import com.llamalad7.mixinextras.injector.ModifyExpressionValue;
import com.llamalad7.mixinextras.sugar.Local;
import mcv.mcvfog.PassFilm;
import net.minecraft.server.level.ServerPlayer;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;

/**
 * In the pass films the server sends actors and vehicles out to 26 chunks from the hidden body, not only the player's view distance
 * (with 9 the jet, the far rear RPG and the scouts popped in 144 blocks from the body). The entity's own tracking range still caps it.
 */
@Mixin(targets = "net.minecraft.server.level.ChunkMap$TrackedEntity")
abstract class FilmTrackMixin {
    @ModifyExpressionValue(method = "updatePlayer", at = @At(value = "INVOKE",
            target = "Lnet/minecraft/server/level/ChunkMap;getPlayerViewDistance(Lnet/minecraft/server/level/ServerPlayer;)I"))
    private int mcvfog$filmReach(int chunks, @Local(argsOnly = true) ServerPlayer player) {
        return chunks < 26 && PassFilm.sight(player, player.serverLevel()) != null ? 26 : chunks;
    }
}
