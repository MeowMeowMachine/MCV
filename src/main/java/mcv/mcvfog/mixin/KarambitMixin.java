package mcv.mcvfog.mixin;

import me.xjqsh.lrtactical.api.melee.MeleeAction;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.ItemStack;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

import java.util.List;

/** LR Tactical hurts with a plain player attack: tell Karambit which click it is, for the time of the attack. */
@Pseudo
@Mixin(targets = "me.xjqsh.lrtactical.item.MeleeItem", remap = false)
abstract class KarambitMixin {
    @Inject(method = "attack(Lnet/minecraft/world/entity/player/Player;Lnet/minecraft/world/item/ItemStack;Lme/xjqsh/lrtactical/api/melee/MeleeAction;Ljava/util/List;I)V",
            at = @At("HEAD"), remap = false)
    private void mcvfog$start(Player p, ItemStack held, MeleeAction action, List<Entity> targets, int count, CallbackInfo ci) {
        mcv.mcvfog.Karambit.swing(p, held, action == MeleeAction.RIGHT, true);
    }

    @Inject(method = "attack(Lnet/minecraft/world/entity/player/Player;Lnet/minecraft/world/item/ItemStack;Lme/xjqsh/lrtactical/api/melee/MeleeAction;Ljava/util/List;I)V",
            at = @At("RETURN"), remap = false)
    private void mcvfog$end(Player p, ItemStack held, MeleeAction action, List<Entity> targets, int count, CallbackInfo ci) {
        mcv.mcvfog.Karambit.swing(p, held, false, false);
    }
}
