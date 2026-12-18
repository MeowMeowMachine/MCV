package mcv.mcvfog;

import com.mojang.brigadier.builder.LiteralArgumentBuilder;
import com.mojang.brigadier.exceptions.CommandSyntaxException;
import net.minecraft.ChatFormatting;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.commands.Commands;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.nbt.StringTag;
import net.minecraft.nbt.Tag;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.player.Player;

import java.util.ArrayList;
import java.util.List;
import java.util.function.BiPredicate;

/**
 * Saved loadouts of a player: only ids, prices and rules always come from the shop. The page itself is in Shop.Menu.
 * They are in the player data of the world (tag mcv_loadouts, kept on death), so they survive a relog and a restart.
 * Each team has its own list: mcv_loadouts {CT: {"0": ...}, T: {...}}.
 */
final class Loadouts {
    static final int SLOTS = 9;
    private static final String KEY = "mcv_loadouts";

    /** guns: {id, atts {"SCOPE": attachment id, ...}}. gear: catalog ids of armor, utility and the defuse kit, two of the same = twice in the list. */
    record Loadout(List<CompoundTag> guns, List<String> gear) {
        boolean empty() { return guns.isEmpty() && gear.isEmpty(); }

        /** Takes out what only the other team can buy. other: (id, side) = not sold to this side. Returns the ids. */
        List<String> clean(String side, BiPredicate<String, String> other) {
            List<String> out = new ArrayList<>();
            guns.removeIf(g -> other.test(g.getString("id"), side) && out.add(g.getString("id")));
            gear.removeIf(id -> other.test(id, side) && out.add(id));
            return out;
        }
    }

    private static CompoundTag root(ServerPlayer p) { return p.getPersistentData().getCompound(Player.PERSISTED_NBT_TAG).getCompound(KEY); }

    private static CompoundTag all(ServerPlayer p, String side) { return root(p).getCompound(side); }

    /** A copy, null = this slot is free. */
    static Loadout get(ServerPlayer p, String side, int slot) { return read(all(p, side), slot); }

    private static Loadout read(CompoundTag all, int slot) {
        if (!all.contains("" + slot)) return null;
        CompoundTag t = all.getCompound("" + slot).copy();
        List<CompoundTag> guns = new ArrayList<>();
        for (Tag g : t.getList("guns", Tag.TAG_COMPOUND)) guns.add((CompoundTag) g);
        List<String> gear = new ArrayList<>();
        for (Tag g : t.getList("gear", Tag.TAG_STRING)) gear.add(g.getAsString());
        return new Loadout(guns, gear);
    }

    /** null or an empty loadout frees the slot. */
    static void set(ServerPlayer p, String side, int slot, Loadout l) {
        CompoundTag root = root(p), all = root.getCompound(side);
        write(all, slot, l);
        root.put(side, all);
        store(p, root);
    }

    private static void write(CompoundTag all, int slot, Loadout l) {
        if (l == null || l.empty()) all.remove("" + slot);
        else {
            ListTag guns = new ListTag(), gear = new ListTag();
            for (CompoundTag g : l.guns()) guns.add(g.copy());
            for (String id : l.gear()) gear.add(StringTag.valueOf(id));
            CompoundTag t = new CompoundTag();
            t.put("guns", guns);
            t.put("gear", gear);
            all.put("" + slot, t);
        }
    }

    private static void store(ServerPlayer p, CompoundTag loadouts) {
        CompoundTag data = p.getPersistentData(), keep = data.getCompound(Player.PERSISTED_NBT_TAG);
        keep.put(KEY, loadouts);
        data.put(Player.PERSISTED_NBT_TAG, keep);
    }

    /** Loadouts from before the split by team. */
    static void migrate(ServerPlayer p, BiPredicate<String, String> other) {
        CompoundTag root = root(p);
        if (split(root, other)) store(p, root);
    }

    /** {"0": ...} becomes {CT: {"0": ...}, T: ...}: the guns decide the team. Only guns of both teams: a copy for each. Guns of both sides mixed: each team gets its part. */
    static boolean split(CompoundTag root, BiPredicate<String, String> other) {
        boolean old = false;
        for (int i = 0; i < SLOTS; i++) {
            if (!root.contains("" + i)) continue;
            old = true;
            for (String side : List.of("CT", "T")) {
                Loadout l = read(root, i);
                int guns = l.guns().size();
                l.clean(side, other);
                String enemy = side.equals("CT") ? "T" : "CT";
                if (l.guns().size() < guns && l.guns().stream().noneMatch(g -> other.test(g.getString("id"), enemy))) continue;
                CompoundTag all = root.getCompound(side);
                write(all, i, l);
                root.put(side, all);
            }
            root.remove("" + i);
        }
        return old;
    }

    static int count(ServerPlayer p, String side) { return all(p, side).size(); }

    /** -1 = all in use. */
    static int firstFree(ServerPlayer p, String side) {
        for (int i = 0; i < SLOTS; i++) if (!all(p, side).contains("" + i)) return i;
        return -1;
    }

    // ---------------------------------------------------------------- /mcv loadout test|off

    static LiteralArgumentBuilder<CommandSourceStack> command() {
        return Commands.literal("loadout").requires(s -> s.hasPermission(2))
                .then(Commands.literal("test").executes(ctx -> test(ctx.getSource(), true)))
                .then(Commands.literal("off").executes(ctx -> test(ctx.getSource(), false)));
    }

    /** Shop test outside a match ($16,000, free in the range), opened on the loadouts page. Not the datapack function: that one is a toggle. */
    private static int test(CommandSourceStack source, boolean on) throws CommandSyntaxException {
        ServerPlayer p = source.getPlayerOrException();
        String no = Loot.matchRunning() ? "Only outside of a match" : p.isSpectator() || !p.isAlive() ? "Not as a spectator"
                : !on && Range.here(p) ? "You are in the shooting range: walk out to end it" : null;
        if (no != null) {
            source.sendFailure(Component.literal(no));
            return 0;
        }
        if (on) {
            p.addTag("mcv.shoptest");
            p.addTag("mcv.shopping"); // like test/shop: star in slot 8, right click gives back
            Loot.setScore("mcv.cash", p.getScoreboardName(), 16000);
            Kit.shopTest(p, true);
            Shop.openLoadouts(p);
        } else {
            p.closeContainer();
            p.removeTag("mcv.shoptest");
            p.removeTag("mcv.shopping");
            Kit.shopTest(p, false);
        }
        source.sendSuccess(() -> Component.literal(on ? "Loadout test: buy things, save them, buy them again. End it with /mcv loadout off" : "Loadout test off, your own things are back")
                .withStyle(ChatFormatting.GREEN), false);
        return 1;
    }

    private Loadouts() {}
}
