package mcv.mcvfog.mixin;

import it.unimi.dsi.fastutil.longs.Long2ObjectLinkedOpenHashMap;
import net.minecraft.server.level.ChunkHolder;
import net.minecraft.server.level.ChunkMap;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * Vanilla bug: a chunk that is needed again while its unload waits (teleport away and back, like lobby and match) keeps the
 * old unload task. While neighbours load, that task puts itself back into the queue for ever. It eats all spare time of every tick,
 * so chunks stop loading, and "Saving worlds" never ends. A chunk that is no longer up for unloading needs no unload task:
 * the game makes a new one when it drops the chunk again.
 */
@Mixin(ChunkMap.class)
public abstract class ChunkUnloadMixin {
    @Shadow @Final private Long2ObjectLinkedOpenHashMap<ChunkHolder> pendingUnloads;

    @Inject(method = "scheduleUnload", at = @At("HEAD"), cancellable = true)
    private void mcvfog$dropOldUnload(long pos, ChunkHolder holder, CallbackInfo ci) {
        if (pendingUnloads.get(pos) != holder) ci.cancel();
    }
}
