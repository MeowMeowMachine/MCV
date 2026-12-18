package mcv.mcvfog;

import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.ai.attributes.AttributeModifier;
import net.minecraft.world.entity.ai.attributes.Attributes;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.neoforge.event.entity.living.LivingEvent;
import net.neoforged.neoforge.event.tick.PlayerTickEvent;

import java.util.Map;
import java.util.WeakHashMap;

/**
 * Cooldown between two jumps, against jumping while running. JumpCooldown mcv.config in ticks, 0 = off.
 * Only players of a running match; JumpEverywhere mcv.config 1 = also in the lobby and without a match.
 * The jump strength is 0 for that time. The client knows the attribute, so it does not jump at all and nothing rubber-bands.
 */
@EventBusSubscriber(modid = McvFog.MODID)
final class Jump {
    private static final ResourceLocation WAIT = ResourceLocation.parse("mcv:jump");
    private static final Map<ServerPlayer, Integer> JUMPED = new WeakHashMap<>();

    static int cooldown() { return Loot.score("mcv.config", "JumpCooldown", 30); }

    static boolean everywhere() { return Loot.score("mcv.config", "JumpEverywhere") == 1; }

    private static boolean counts(ServerPlayer p) {
        return cooldown() > 0 && !p.isCreative() && !p.isSpectator() && Loot.score("mcv.config", "Edit") != 1
                && (everywhere() || Loot.matchRunning() && p.getTags().contains("mcv.player"));
    }

    @SubscribeEvent
    public static void onJump(LivingEvent.LivingJumpEvent e) {
        if (!(e.getEntity() instanceof ServerPlayer p) || !counts(p)) return;
        JUMPED.put(p, p.server.getTickCount());
        var jump = p.getAttribute(Attributes.JUMP_STRENGTH);
        if (jump != null && !jump.hasModifier(WAIT)) jump.addTransientModifier(new AttributeModifier(WAIT, -1, AttributeModifier.Operation.ADD_MULTIPLIED_TOTAL));
    }

    @SubscribeEvent
    public static void onTick(PlayerTickEvent.Post e) {
        if (!(e.getEntity() instanceof ServerPlayer p)) return;
        Integer at = JUMPED.get(p);
        if (at == null || counts(p) && p.server.getTickCount() - at < cooldown()) return;
        JUMPED.remove(p);
        var jump = p.getAttribute(Attributes.JUMP_STRENGTH);
        if (jump != null) jump.removeModifier(WAIT);
    }

    private Jump() {}
}
