package mcv.mcvfog.mixin;

import mcv.mcvfog.Kit;
import net.neoforged.neoforge.network.handling.IPayloadContext;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Coerce;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** TaCZ moves items without a container click: refit screen, unloading, ammo box, switching guns with Tab and the wheel. None of that during a match or in the lobby. */
@Pseudo
@Mixin(targets = {
        "com.tacz.guns.network.message.ClientMessageRefitGun",
        "com.tacz.guns.network.message.ClientMessageUnloadAttachment",
        "com.tacz.guns.network.message.ClientMessageInstallVirtualAttachment",
        "com.tacz.guns.network.message.ClientMessageAmmoStorageClick",
        "com.tacz.guns.network.message.ClientMessageAmmoStorageInteract",
        "com.tacz.guns.network.message.ClientMessagePlayerUnloadGun",
        "com.tacz.guns.network.message.ClientMessageSetAttachmentVariant",
        "com.tacz.guns.network.message.ClientMessageSetSlotAdapter",
        "com.mafuyu404.taczaddon.combat.network.SwitchGunPacket",
        "com.mafuyu404.taczaddon.ammo.network.AmmoBoxCollectPacket",
        "com.mafuyu404.taczaddon.refit.network.RefitExternalAttachmentInstallPacket",
        "com.mafuyu404.taczaddon.refit.network.VirtualAttachmentRefitPacket"}, remap = false)
abstract class GunMessageMixin {
    @Inject(method = "handle", at = @At("HEAD"), cancellable = true, remap = false)
    private static void mcvfog$fixedGuns(@Coerce Object message, IPayloadContext ctx, CallbackInfo ci) {
        if (Kit.fixedGuns(ctx.player())) ci.cancel();
    }
}
