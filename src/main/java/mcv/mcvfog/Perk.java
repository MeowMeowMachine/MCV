package mcv.mcvfog;

import net.minecraft.core.Holder;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.ai.attributes.Attribute;
import net.minecraft.world.entity.ai.attributes.AttributeModifier;
import net.minecraft.world.entity.ai.attributes.Attributes;
import net.neoforged.neoforge.network.PacketDistributor;

/** Perks of one match half. Levels are player scores mcv.perk_<id>; prices and texts are in the shop catalog. */
final class Perk {
    static final String[] IDS = {"health", "speed", "gyro", "lungs", "blast", "slot", "mains"};

    /** User (2026-12-17): no perks for now. True brings back the shop tab, the vote and the settings; the pads in the foyer: PERKS in tools/mcbuild/lobby.py. */
    static boolean enabled = false;

    /** Switched off for the running match: Perks mcv.config, see match/config. */
    static boolean off() { return !enabled || Loot.matchRunning() && Loot.score("mcv.game", "#perks", 1) == 0; }

    static int level(ServerPlayer p, String id) {
        var board = p.server.getScoreboard();
        var obj = board.getObjective("mcv.perk_" + id);
        var info = obj == null ? null : board.getPlayerScoreInfo(p, obj);
        return info == null ? 0 : info.value();
    }

    static void set(ServerPlayer p, String id, int level) {
        var board = p.server.getScoreboard();
        var obj = board.getObjective("mcv.perk_" + id);
        if (obj == null) return;
        board.getOrCreatePlayerScore(p, obj).set(level);
        apply(p);
    }

    static void reset(ServerPlayer p) {
        for (String id : IDS) if (level(p, id) != 0) set(p, id, 0);
        apply(p);
    }

    /** Extra health of everybody in a match: 30 in all. The guns are scaled to it (tools/guns/overrides.py, HP). */
    static final int HEARTS = 10;

    /** Also after a respawn or relog: the modifiers are not saved. */
    static void apply(ServerPlayer p) {
        float before = p.getMaxHealth();
        modifier(p, Attributes.MAX_HEALTH, level(p, "health") + (Loot.matchRunning() && p.getTags().contains("mcv.player") ? HEARTS : 0), AttributeModifier.Operation.ADD_VALUE);
        modifier(p, Attributes.MOVEMENT_SPEED, level(p, "speed") * 0.02, AttributeModifier.Operation.ADD_MULTIPLIED_BASE);
        if (p.getMaxHealth() > before) p.heal(p.getMaxHealth() - before);
        if (p.getHealth() > p.getMaxHealth()) p.setHealth(p.getMaxHealth());
        PacketDistributor.sendToPlayer(p, new McvFog.Perks(level(p, "gyro"), level(p, "lungs")));
    }

    /** Part of explosion damage that is left. */
    static float blast(ServerPlayer p) { return 1 - 0.08F * level(p, "blast"); }

    private static void modifier(ServerPlayer p, Holder<Attribute> what, double amount, AttributeModifier.Operation op) {
        var a = p.getAttribute(what);
        if (a == null) return;
        a.removeModifier(McvFog.id("perk"));
        if (amount != 0) a.addTransientModifier(new AttributeModifier(McvFog.id("perk"), amount, op));
    }

    private Perk() {}
}
