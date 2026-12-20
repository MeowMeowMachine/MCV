package mcv.mcvfog.mixin;

import mcv.mcvfog.Cinematic;
import mcv.mcvfog.Intro;
import mcv.mcvfog.PassFilm;
import net.minecraft.network.protocol.game.ClientboundSetChunkCacheCenterPacket;
import net.minecraft.network.protocol.game.ClientboundSetChunkCacheRadiusPacket;
import net.minecraft.server.level.ChunkMap;
import net.minecraft.server.level.ChunkTrackingView;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.level.ChunkPos;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** The game sends chunks in a circle around the body. In the intro a player gets those the cameras see (Intro.Sight), wherever the body is. Chunks in both stay. */
@Mixin(ChunkMap.class)
public abstract class ChunkSightMixin {
    @Shadow @Final ServerLevel level;
    @Shadow private int serverViewDistance;
    @Shadow abstract int getPlayerViewDistance(ServerPlayer player);
    @Shadow private void markChunkPendingToSend(ServerPlayer player, ChunkPos pos) { throw new AssertionError(); }
    @Shadow private static void dropChunk(ServerPlayer player, ChunkPos pos) { throw new AssertionError(); }

    @Inject(method = "updateChunkTracking", at = @At("HEAD"), cancellable = true)
    private void mcvfog$sight(ServerPlayer player, CallbackInfo ci) {
        ChunkTrackingView old = player.getChunkTrackingView();
        Intro.Sight intro = Intro.sight(player, level), pass = intro != null ? null : PassFilm.sight(player, level), film = intro != null ? intro : pass != null ? pass : Cinematic.sight(player, level); // the bomb: from the plant on
        if (film == null && !(old instanceof Intro.Sight) || player.level() != level) return;
        ci.cancel();
        if (film == old) return;
        ChunkTrackingView now = film != null ? film : ChunkTrackingView.of(player.chunkPosition(), getPlayerViewDistance(player));
        ChunkPos center = film != null ? film.center() : player.chunkPosition();
        if (film != null && !(old instanceof Intro.Sight)) { if (intro != null) Intro.room(player); else if (pass != null) PassFilm.room(player); else Cinematic.room(player); } // first: the client throws away what it has no room for
        old.forEach(c -> { if (!now.contains(c)) dropChunk(player, c); });
        player.connection.send(new ClientboundSetChunkCacheCenterPacket(center.x, center.z));
        if (film == null) player.connection.send(new ClientboundSetChunkCacheRadiusPacket(serverViewDistance));
        now.forEach(c -> { if (!old.contains(c)) markChunkPendingToSend(player, c); });
        player.setChunkTrackingView(now);
    }
}
