package mcv.mcvfog.mixin;

import com.mojang.blaze3d.vertex.PoseStack;
import mcv.mcvfog.Kit;
import mcv.mcvfog.UltimatePose;
import net.minecraft.client.renderer.ItemInHandRenderer;
import net.minecraft.client.renderer.MultiBufferSource;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.item.ItemDisplayContext;
import net.minecraft.world.item.ItemStack;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** The glass panes that mark empty slots are not drawn in the hand: they would hide half of the view (first and third person). During the cast of an ultimate the hands hold something else. */
@Mixin(ItemInHandRenderer.class)
public class PaneInHandMixin {
    @Inject(method = "renderItem", at = @At("HEAD"), cancellable = true)
    private void mcvfog$hidePane(LivingEntity entity, ItemStack stack, ItemDisplayContext context, boolean left, PoseStack pose,
                                 MultiBufferSource buffer, int light, CallbackInfo ci) {
        if (Kit.isPane(stack) || UltimatePose.casting(entity)) ci.cancel();
    }
}
