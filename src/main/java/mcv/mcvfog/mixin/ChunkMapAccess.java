package mcv.mcvfog.mixin;

import net.minecraft.server.level.ChunkMap;
import net.minecraft.server.level.ServerPlayer;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Invoker;

/** Asks again which chunks a player gets (ChunkSightMixin); the game does that only when the body enters another chunk. */
@Mixin(ChunkMap.class)
public interface ChunkMapAccess {
    @Invoker("updateChunkTracking") void mcvfog$update(ServerPlayer player);
}
