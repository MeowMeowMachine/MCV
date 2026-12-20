package mcv.mcvfog;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.mojang.logging.LogUtils;
import com.tacz.guns.api.item.IGun;
import com.tacz.guns.resource.CommonAssetsManager;
import com.tacz.guns.resource.index.CommonGunIndex;
import com.tacz.guns.resource.manager.GunDataManager;
import com.tacz.guns.resource.modifier.AttachmentPropertyManager;
import com.tacz.guns.resource.network.CommonNetworkCache;
import com.tacz.guns.resource.pojo.data.gun.GunData;
import net.minecraft.client.Minecraft;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.resources.ResourceLocation;
import net.neoforged.api.distmarker.Dist;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.neoforge.client.event.ClientPlayerNetworkEvent;
import org.slf4j.Logger;

/**
 * Client side of /mcv tune: one tuned gun file. Changes only that gun's data and index; no ClientIndexManager.reload
 * (TaCZ's pack sync does that: all models and animations again, and the held gun is drawn again). Models, displays and
 * the animation state of the held gun stay as they are; ClientGunIndex reads the gun data live.
 */
@EventBusSubscriber(modid = McvFog.MODID, value = Dist.CLIENT)
final class TuneClient {
    private static final Logger LOG = LogUtils.getLogger();

    static void gun(String gun, String json) {
        // the host shares the server's CommonAssetsManager, already tuned; a remote client has its own copy in CommonNetworkCache
        if (CommonAssetsManager.getInstance() == null) {
            ResourceLocation id = ResourceLocation.parse(gun);
            CommonGunIndex old = CommonNetworkCache.INSTANCE.gunIndex.get(id);
            if (old == null) return;
            ResourceLocation data = old.getPojo().getData();
            GunData was = CommonNetworkCache.INSTANCE.gunData.get(data);
            try {
                JsonObject f = JsonParser.parseString(json).getAsJsonObject();
                GunData parsed = CommonAssetsManager.GSON.fromJson(f, GunData.class);
                GunDataManager.initExclusiveAttachmentModifiers(parsed, f);
                CommonNetworkCache.INSTANCE.gunData.put(data, parsed);
                CommonNetworkCache.INSTANCE.gunIndex.put(id, CommonGunIndex.getInstance(old.getPojo()));
            } catch (RuntimeException ex) { // the server checked it; keep the old data rather than a broken gun
                if (was != null) CommonNetworkCache.INSTANCE.gunData.put(data, was);
                LOG.warn("mcvfog: tuned {} not taken: {}", gun, ex.toString());
                return;
            }
        }
        LocalPlayer p = Minecraft.getInstance().player;
        if (p != null && IGun.mainHandHoldGun(p)) AttachmentPropertyManager.postChangeEvent(p, p.getMainHandItem()); // cached rpm, spread
    }

    /** Another server must not get this server's recoil level. */
    @SubscribeEvent
    static void onLogout(ClientPlayerNetworkEvent.LoggingOut e) { RecoilLevel.set(1, 1); }

    private TuneClient() {}
}
