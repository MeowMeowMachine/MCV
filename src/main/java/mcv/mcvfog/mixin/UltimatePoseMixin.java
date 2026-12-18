package mcv.mcvfog.mixin;

import com.mojang.blaze3d.vertex.PoseStack;
import mcv.mcvfog.UltimatePose;
import net.minecraft.client.model.EntityModel;
import net.minecraft.client.renderer.MultiBufferSource;
import net.minecraft.client.renderer.entity.LivingEntityRenderer;
import net.minecraft.world.entity.LivingEntity;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** Arms of a player who casts an ultimate. After setupAnim, so it wins over the gun poses of TaCZ. Only looks: a game where it does not fit still starts. */
@Mixin(value = LivingEntityRenderer.class, priority = 2000)
abstract class UltimatePoseMixin {
    @Shadow protected EntityModel<?> model;

    @Inject(method = "render(Lnet/minecraft/world/entity/LivingEntity;FFLcom/mojang/blaze3d/vertex/PoseStack;Lnet/minecraft/client/renderer/MultiBufferSource;I)V", require = 0,
            at = @At(value = "INVOKE", target = "Lnet/minecraft/client/model/EntityModel;setupAnim(Lnet/minecraft/world/entity/Entity;FFFFF)V", shift = At.Shift.AFTER))
    private void mcvfog$cast(LivingEntity entity, float yaw, float part, PoseStack pose, MultiBufferSource buffer, int light, CallbackInfo ci) { UltimatePose.pose(entity, model); }
}
