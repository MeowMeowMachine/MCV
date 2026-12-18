package mcv.mcvfog.mixin;

import mcv.mcvfog.Kit;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.inventory.AbstractContainerMenu;
import net.minecraft.world.inventory.ClickType;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** Fixed match inventory: every click in a container goes through Kit first. */
@Mixin(AbstractContainerMenu.class)
abstract class ClickMixin {
    @Inject(method = "clicked", at = @At("HEAD"), cancellable = true)
    private void mcvfog$fixedSlots(int slot, int button, ClickType type, Player player, CallbackInfo ci) {
        if (!(player instanceof ServerPlayer p) || !Kit.refuseClick((AbstractContainerMenu) (Object) this, slot, button, type, p)) return;
        ci.cancel();
        ((AbstractContainerMenu) (Object) this).sendAllDataToRemote(); // the client already moved the item on its side
    }
}
