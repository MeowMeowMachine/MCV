package mcv.mcvfog.mixin;

import com.tacz.guns.config.client.KeyConfig;
import net.minecraft.Util;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * User: nobody spams the crawl of TaCZ. Going down takes HOLD ticks of holding the key (only with "hold to crawl", a toggle has one
 * call), and after getting up the next crawl waits AGAIN ms. TaCZ decides the pose on the client and tells the server.
 */
@Pseudo
@Mixin(targets = "com.tacz.guns.client.gameplay.LocalPlayerCrawl", remap = false)
abstract class CrawlMixin {
    @Unique private static final int HOLD = 8;
    @Unique private static final long AGAIN = 1500;

    @Shadow(remap = false) private boolean isCrawling;
    @Unique private boolean mcvfog$was;
    @Unique private int mcvfog$held;
    @Unique private long mcvfog$free;

    @Inject(method = "crawl", at = @At("HEAD"), cancellable = true, require = 0, remap = false)
    private void mcvfog$slow(boolean want, CallbackInfo ci) {
        long now = Util.getMillis();
        if (mcvfog$was && !isCrawling) mcvfog$free = now + AGAIN; // got up, also when TaCZ ended it itself (jump, water)
        if (isCrawling && !want) mcvfog$free = now + AGAIN;
        mcvfog$was = isCrawling && want;
        if (!want) mcvfog$held = 0;
        if (!want || isCrawling) return;
        if (now < mcvfog$free || KeyConfig.HOLD_TO_CRAWL.get() && ++mcvfog$held < HOLD) ci.cancel();
    }
}
