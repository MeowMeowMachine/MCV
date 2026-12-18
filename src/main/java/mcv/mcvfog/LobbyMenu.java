package mcv.mcvfog;

import com.google.gson.JsonObject;
import net.minecraft.ChatFormatting;
import net.minecraft.core.component.DataComponents;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.MutableComponent;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.util.Unit;
import net.minecraft.world.SimpleContainer;
import net.minecraft.world.SimpleMenuProvider;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.inventory.ChestMenu;
import net.minecraft.world.inventory.ClickType;
import net.minecraft.world.inventory.MenuType;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.component.ResolvableProfile;

import java.util.List;
import java.util.function.Consumer;
import java.util.function.Function;

import static mcv.mcvfog.Lobby.*;

/** The page of the host (compass, /lobby), the vote page of everybody (paper in slot 1) and the floating texts above the pads. The symbols in the rooms do the same as the vote page. */
final class LobbyMenu extends ChestMenu {
    private final ServerPlayer player;
    private final boolean host;
    private static final int SIZE = 54;
    private final Runnable[] actions = new Runnable[SIZE];

    /** Compass and /lobby: the page of the host, for the others the vote page. */
    static void open(ServerPlayer p) {
        if (p.hasPermissions(2)) {
            p.openMenu(new SimpleMenuProvider((id, inv, q) -> new LobbyMenu(id, inv, p, true), Component.literal("Host")));
            SettingsMenu.paper(p, 1);
        } else openVote(p);
    }

    /** Paper in the hotbar of everybody: ready, votes, team, watching. */
    static void openVote(ServerPlayer p) {
        p.openMenu(new SimpleMenuProvider((id, inv, q) -> new LobbyMenu(id, inv, p, false), Component.literal("Vote and ready")));
        SettingsMenu.paper(p, 1);
    }

    private static void watchMatch(ServerPlayer p) {
        watch(p);
        if (!p.getTags().contains("mcv.watching")) p.displayClientMessage(text("Nobody to watch right now", ChatFormatting.RED), true);
    }

    private LobbyMenu(int id, Inventory inv, ServerPlayer player, boolean host) {
        super(MenuType.GENERIC_9x6, id, inv, new SimpleContainer(SIZE), 6);
        this.player = player;
        this.host = host;
        render();
    }

    @Override public boolean stillValid(Player p) { return player.getTags().contains("mcv.in_lobby") && (!host || player.hasPermissions(2)); }

    @Override public ItemStack quickMoveStack(Player p, int index) { return ItemStack.EMPTY; }

    @Override public void clicked(int slot, int button, ClickType type, Player p) {
        if ((type == ClickType.PICKUP || type == ClickType.QUICK_MOVE) && slot >= 0 && slot < SIZE && stillValid(p) && actions[slot] != null) {
            actions[slot].run();
            if (player.containerMenu != this) return;
            render();
        }
        sendAllDataToRemote(); // the client predicted a vanilla click, put everything back
    }

    private void put(int slot, ItemStack s, boolean chosen, int count, Runnable action) {
        s.set(DataComponents.ENCHANTMENT_GLINT_OVERRIDE, chosen);
        s.set(DataComponents.HIDE_ADDITIONAL_TOOLTIP, Unit.INSTANCE);
        if (count > 1) { // a number on the icon
            s.remove(DataComponents.MAX_DAMAGE);
            s.remove(DataComponents.DAMAGE);
            s.set(DataComponents.MAX_STACK_SIZE, 99);
            s.setCount(Math.min(99, count));
        }
        getContainer().setItem(slot, s);
        actions[slot] = action;
    }

    /** Again twice a second and after every click. */
    void render() {
        MinecraftServer server = player.server;
        for (int i = 0; i < SIZE; i++) {
            ItemStack pane = new ItemStack(Items.GRAY_STAINED_GLASS_PANE);
            pane.set(DataComponents.HIDE_TOOLTIP, Unit.INSTANCE);
            getContainer().setItem(i, pane);
            actions[i] = null;
        }
        boolean match = Loot.matchRunning();
        if (!host) {
            votes(server, match);
            return;
        }
        force(0, "Mode", Maps.modes(server), "mcv.mode", "ForceMode", m -> maps(server, m).isEmpty() ? "No map for this mode" : null);
        force(9, "Map", Maps.all(server), "mcv.map_vote", "ForceMap", m -> Maps.origin(server, str(m, "key")) == null ? "Not placed in this world" : null);

        int max = Lobby.host("MaxPlayers");
        put(18, icon("minecraft:red_dye", "Fewer players", ChatFormatting.RED, "2 less"), false, 0, () -> max(max == 0 ? 10 : Math.max(2, max - 2)));
        put(19, icon("minecraft:armor_stand", "Max players: " + (max == 0 ? "as the mode says" : max), ChatFormatting.YELLOW,
                max == 0 ? "Click + or - to change it" : "Click: back to the mode's own number", "The others watch. 1 v 1 always has 2."), max > 0, max, () -> max(0));
        put(20, icon("minecraft:lime_dye", "More players", ChatFormatting.GREEN, "2 more, up to 20"), false, 0, () -> max(max == 0 ? 10 : Math.min(20, max + 2)));
        toggle(22, "LockVotes", "Votes", "locked", "open", "Locked: nobody votes. What you did not choose is drawn.", Lobby::lockVotes);
        toggle(23, "LockTeams", "Teams", "locked", "open", "Locked: only you change teams, uneven teams are allowed.", on -> Loot.setScore("mcv.config", "LockTeams", on ? 1 : 0));
        toggle(24, "HoldLobby", "Lobby clock", "stopped", "runs", "Stopped: also votes and ready wait for you.", on -> Loot.setScore("mcv.config", "HoldLobby", on ? 1 : 0));
        int perks = perkMode();
        if (Perk.enabled) put(25, icon("minecraft:experience_bottle", "Perks: " + (perks == 0 ? "off" : perks == 1 ? "on" : "vote"), perks == 0 ? ChatFormatting.RED : perks == 1 ? ChatFormatting.GREEN : ChatFormatting.YELLOW,
                "Click: off, on, vote", "Vote: the players choose in the foyer"), perks == 2, 0, () -> {
            Loot.setScore("mcv.config", "Perks", (perks + 1) % 3);
            texts(server);
        });
        put(26, icon("minecraft:comparator", "All settings", ChatFormatting.AQUA, "Rules, weather, maps and more"), false, 0, () -> {
            player.closeContainer();
            SettingsMenu.open(player);
        });

        int slot = 27;
        for (ServerPlayer p : all(server)) {
            if (slot > 44) break; // ponytail: 18 heads, pages if a lobby ever gets bigger
            int t = vote(p, "mcv.team");
            ItemStack head = icon("minecraft:player_head", p.getScoreboardName() + ": " + (t == 1 ? "CT" : t == 2 ? "T" : t == WATCH ? "watches" : "random team"),
                    t == 1 ? ChatFormatting.AQUA : t == 2 ? ChatFormatting.GOLD : t == WATCH ? ChatFormatting.GRAY : ChatFormatting.WHITE, "Click: CT, T, watch, random", vote(p, "mcv.ready") == 1 ? "Ready" : "Not ready");
            head.set(DataComponents.PROFILE, new ResolvableProfile(p.getGameProfile()));
            put(slot++, head, false, 0, () -> Lobby.team(p, (t + 1) % 4));
        }

        put(47, icon("minecraft:ender_pearl", "All teams random", ChatFormatting.WHITE, "Who watches keeps watching"), false, 0,
                () -> playing(server).stream().filter(p -> vote(p, "mcv.team") != 0).forEach(p -> Lobby.team(p, 0)));
        if (match) put(49, icon("minecraft:ender_eye", "Watch the match", ChatFormatting.AQUA, "Come back with /lobby.", "Your choices here count for the next match.", "Stop this one in: All settings"), false, 0, () -> watchMatch(player));
        else {
            put(49, icon("minecraft:emerald_block", "START NOW", ChatFormatting.GREEN, "No votes, no waiting.", "Open choices are drawn."), true, 0, () -> startNow(player));
            put(51, icon("minecraft:redstone_torch", "Next step now", ChatFormatting.RED, "Does not wait for the others."), false, 0, () -> skip(server));
        }
    }

    private void votes(MinecraftServer server, boolean match) {
        int state = state(), n = playing(server).size(), team = Lobby.vote(player, "mcv.team");
        boolean op = player.hasPermissions(2), ready = Lobby.vote(player, "mcv.ready") == 1;
        put(4, icon("minecraft:clock", match ? "A match is running" : state == MODE ? "Vote for a mode" : state == MAP ? "Vote for a map" : state == TEAM ? "Choose a team, then get ready"
                : state == LOAD ? "The match starts" : "Start the vote", ChatFormatting.GOLD, state == MODE || state == MAP ? left() / 20 + " seconds left" : "The vote starts when everybody clicked start", "or when the host starts it."), false, 0, null);

        row(9, "Mode", Maps.modes(server), "mcv.mode", state == MODE && !match, m -> modeLock(server, m));
        row(18, "Map", Maps.all(server), "mcv.map_vote", state == MAP && !match, m -> mapLock(server, m));
        if (state == MAP && !match) put(26, icon("minecraft:ender_pearl", "Random map", ChatFormatting.YELLOW, count(server, "mcv.map_vote", RANDOM) + " votes"),
                Lobby.vote(player, "mcv.map_vote") == RANDOM, (int) count(server, "mcv.map_vote", RANDOM), () -> choose(player, "mcv.map_vote", RANDOM));

        String[] names = {"Random team", "CT", "T", "Only watch"}, icons = {"minecraft:ender_pearl", "minecraft:light_blue_wool", "minecraft:orange_wool", "minecraft:spyglass"};
        for (int i = 0; i < 4; i++) {
            int id = i;
            put(28 + i, icon(icons[i], names[i], i == 1 ? ChatFormatting.AQUA : i == 2 ? ChatFormatting.GOLD : ChatFormatting.WHITE, count(server, "mcv.team", i) + " players"),
                    team == i, (int) count(server, "mcv.team", i), () -> choose(player, "mcv.team", id));
        }
        if (perkMode() == 2 && !match) for (int i = 1; i <= 2; i++) {
            int id = i;
            put(32 + i, icon(i == 1 ? "minecraft:experience_bottle" : "minecraft:glass_bottle", "Perks: " + (i == 1 ? "YES" : "NO"), i == 1 ? ChatFormatting.GREEN : ChatFormatting.RED,
                    count(server, "mcv.perk_vote", i) + " votes"), Lobby.vote(player, "mcv.perk_vote") == i, (int) count(server, "mcv.perk_vote", i), () -> choose(player, "mcv.perk_vote", id));
        }

        if (Ultimate.on()) {
            put(36, icon("minecraft:paper", "Ultimate", ChatFormatting.WHITE, "For Bomb Defuse. One point per kill.", "Fixed during the match."), false, 0, null);
            for (int i = 1; i <= Ultimate.KEYS.length; i++) {
                int id = i;
                put(36 + i, icon(Ultimate.ICONS[i - 1], Ultimate.NAMES[i - 1] + ": " + Ultimate.cost(i) + " kills", ChatFormatting.YELLOW, Ultimate.LORE[i - 1]),
                        Ultimate.choice(player) == i, 0, () -> Ultimate.choose(player, id));
            }
        }
        if (match) put(49, icon("minecraft:ender_eye", "Watch the match", ChatFormatting.AQUA, "Come back with /lobby."), false, 0, () -> watchMatch(player));
        else if (state == WAIT || state == TEAM) put(49, icon(ready ? "minecraft:lime_concrete" : "minecraft:red_concrete", state == WAIT ? ready ? "You want to START THE VOTE" : "Start the vote?" : ready ? "You are READY" : "Ready?", ready ? ChatFormatting.GREEN : ChatFormatting.RED,
                count(server, "mcv.ready", 1) + " / " + n + (state == WAIT ? " want to start" : " ready"), state == WAIT ? "All in: the vote for mode and map starts" : "All ready: the match starts"), ready, 0, () -> {
            if (Lobby.vote(player, "mcv.team") == WATCH) player.displayClientMessage(text("You only watch. Choose a team first.", ChatFormatting.RED), true);
            else ready(player, !ready);
        });
        if (op) put(45, icon("minecraft:compass", "Host page", ChatFormatting.GOLD, "Choose mode and map, start at once"), false, 0, () -> open(player));
        if (op && !match && state != LOAD) put(53, icon("minecraft:redstone_torch", state == WAIT ? "Start the vote now" : "Next step now", ChatFormatting.RED, "Host: does not wait for the others."), false, 0, () -> skip(server));
    }

    /** One row of the vote page: name in front, then one icon per choice with its votes. */
    private void row(int slot, String name, List<JsonObject> list, String what, boolean open, Function<JsonObject, String> lock) {
        put(slot, icon("minecraft:paper", name, ChatFormatting.WHITE, open ? "Click one to vote" : "No vote right now"), open, 0, null);
        for (int i = 0; i < Math.min(7, list.size()); i++) {
            JsonObject o = list.get(i);
            int id = num(o, "id"), votes = (int) count(player.server, what, id);
            String no = open ? lock.apply(o) : null;
            put(slot + 1 + i, icon(no != null ? "minecraft:barrier" : str(o, "icon"), str(o, "name"), !open || no != null ? ChatFormatting.GRAY : ChatFormatting.YELLOW,
                    no != null ? no : votes + (votes == 1 ? " vote" : " votes")), open && Lobby.vote(player, what) == id, votes, () -> choose(player, what, id));
        }
    }

    private static void max(int n) { Loot.setScore("mcv.config", "MaxPlayers", n); }

    private void toggle(int slot, String key, String name, String on, String off, String lore, Consumer<Boolean> set) {
        boolean is = Lobby.host(key) == 1;
        put(slot, icon(is ? "minecraft:red_concrete" : "minecraft:lime_concrete", name + ": " + (is ? on : off), is ? ChatFormatting.RED : ChatFormatting.GREEN, lore), is, 0, () -> set.accept(!is));
    }

    /** One row: let them vote, or one fixed choice. */
    private void force(int slot, String name, List<JsonObject> list, String what, String key, Function<JsonObject, String> lock) {
        int now = Lobby.host(key);
        put(slot, icon("minecraft:paper", name + ": vote", ChatFormatting.WHITE, "Click: the players vote"), now == 0, 0, () -> Lobby.force(player.server, what, 0));
        for (int i = 0; i < Math.min(8, list.size()); i++) {
            JsonObject o = list.get(i);
            String no = lock.apply(o);
            put(slot + 1 + i, icon(no != null ? "minecraft:barrier" : str(o, "icon"), str(o, "name"), now == num(o, "id") ? ChatFormatting.GREEN : ChatFormatting.YELLOW, no != null ? no : "Click: play this one"),
                    now == num(o, "id"), 0, no != null ? null : () -> Lobby.force(player.server, what, num(o, "id")));
        }
    }

    private static ItemStack icon(String item, String name, ChatFormatting color, String... lore) {
        ItemStack s = Shop.iconStack(item);
        Kit.describe(s, name, color, lore);
        return s;
    }

    // ---------------------------------------------------------------- floating texts

    /** Text displays with the tag mcv.lobby_text; what they show is in a second tag, e.g. mcv.text.mode.1. */
    static void texts(MinecraftServer server) {
        for (Entity e : server.overworld().getEntities(EntityType.TEXT_DISPLAY, d -> d.getTags().contains("mcv.lobby_text"))) {
            Component text = null;
            for (String tag : e.getTags()) if (tag.startsWith("mcv.text.")) text = board(server, tag.substring(9));
            if (text == null) continue;
            String json = Component.Serializer.toJson(text, server.registryAccess());
            if (json.equals(e.getPersistentData().getString("mcv_text"))) continue; // only changes are sent
            CompoundTag data = e.saveWithoutId(new CompoundTag());
            data.putString("text", json);
            e.load(data);
            e.getPersistentData().putString("mcv_text", json);
        }
    }

    private static Component board(MinecraftServer server, String what) {
        String[] t = what.split("\\.");
        int id = t.length > 1 ? Integer.parseInt(t[1]) : 0, state = state();
        switch (t[0]) {
            case "top" -> { return Stats.podium(server, id); }
            case "best" -> { return Stats.board(server, id); }
            case "mode" -> {
                JsonObject m = byId(Maps.modes(server), id);
                return m == null ? soon() : sign(str(m, "name"), state == MODE ? modeLock(server, m) : null, state == MODE, server, "mcv.mode", id, state > MODE && m == mode(server));
            }
            case "map" -> {
                JsonObject m = byId(Maps.all(server), id);
                if (m == null && id != RANDOM) return soon();
                return sign(m == null ? "Random map" : str(m, "name"), m != null && state == MAP ? mapLock(server, m) : null, state == MAP,
                        server, "mcv.map_vote", id, m != null && state > MAP && m == map(server));
            }
            case "team" -> {
                ChatFormatting color = id == 1 ? ChatFormatting.AQUA : id == 2 ? ChatFormatting.GOLD : ChatFormatting.GRAY;
                return text(id == 1 ? "CT" : id == 2 ? "T" : "WATCH", color, ChatFormatting.BOLD).append(players(voters(server, "mcv.team", id, " player")));
            }
            case "perk" -> {
                return sign(id == 1 ? "Perks: YES" : "Perks: NO", perkMode() == 2 ? null : "Perks: " + (perkMode() == 1 ? "on" : "off") + " (host)", true, server, "mcv.perk_vote", id, false);
            }
            case "ready" -> {
                return text(state == WAIT && !Loot.matchRunning() ? "START VOTE" : "READY", ChatFormatting.GREEN, ChatFormatting.BOLD).append(players(count(server, "mcv.ready", 1) + " / " + playing(server).size()));
            }
            default -> {
                int n = playing(server).size();
                return text("MCV", ChatFormatting.GOLD, ChatFormatting.BOLD).append(players(Loot.matchRunning() ? "A match is running\nRight click the compass to watch" : switch (state) {
                    case MODE -> "Vote for a mode\nMode hall: click the symbol";
                    case MAP -> "Vote for a map\nMap room: click the symbol";
                    case TEAM -> "Choose a team\nand get ready";
                    case LOAD -> "The match starts";
                    default -> n < least() ? "Waiting for players\n" + n + " / " + least() : "Start the vote: click the green check mark\n" + count(server, "mcv.ready", 1) + " / " + n + " want to start";
                }));
            }
        }
    }

    private static Component players(String s) { return Component.literal("\n" + s).withStyle(st -> st.withColor(ChatFormatting.WHITE).withBold(false)); }

    private static Component soon() { return text("Coming soon", ChatFormatting.GRAY); }

    private static Component sign(String name, String lock, boolean open, MinecraftServer server, String what, int id, boolean chosen) {
        MutableComponent out = text(name, chosen ? ChatFormatting.GREEN : lock != null ? ChatFormatting.GRAY : ChatFormatting.YELLOW, ChatFormatting.BOLD);
        return chosen ? out.append(players("chosen")) : lock != null ? out.append(players(lock)) : open ? out.append(players(voters(server, what, id, " vote"))) : out;
    }

    /** "2 votes" and the names below, at most 5. */
    private static String voters(MinecraftServer server, String what, int id, String unit) {
        List<String> names = all(server).stream().filter(p -> vote(p, what) == id).map(ServerPlayer::getScoreboardName).toList();
        int n = names.size();
        return n + unit + (n == 1 ? "" : "s") + (n == 0 ? "" : "\n" + String.join(", ", names.subList(0, Math.min(5, n))) + (n > 5 ? " +" + (n - 5) : ""));
    }
}
