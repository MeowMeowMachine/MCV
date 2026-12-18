package mcv.mcvfog.mixin;

import net.minecraft.network.Connection;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

import java.util.Queue;
import java.util.function.Consumer;

/** Packets for a connection that is not open (Afk). */
@Mixin(Connection.class)
public interface ConnectionAccess {
    @Accessor("pendingActions") Queue<Consumer<Connection>> mcvfog$pending();
}
