package mcv.mcvfog;

import com.google.gson.JsonObject;
import net.minecraft.ChatFormatting;
import net.minecraft.core.component.DataComponents;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.TagParser;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.sounds.SoundEvent;
import net.minecraft.sounds.SoundEvents;
import net.minecraft.sounds.SoundSource;
import net.minecraft.util.Unit;
import net.minecraft.world.SimpleContainer;
import net.minecraft.world.SimpleMenuProvider;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.inventory.ChestMenu;
import net.minecraft.world.inventory.ClickType;
import net.minecraft.world.inventory.MenuType;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.component.ResolvableProfile;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;

/**
 * All settings of the host and the admin panel: /mcvsettings. Start page with topics, the topics stay in the top row.
 * Numbers are kept in storage mcv:settings cfg (functions: internal/settings), actions of a match are in internal/admin.
 * Every change: sound, text above the hotbar and a chat line for the host, a short chat line for the others.
 */
final class SettingsMenu extends ChestMenu {
    private static final int SIZE = 54, HOME_BUTTON = 8, BACK = 45, STATUS = 49, RESET = 53;

    enum Page {
        HOME("Start page", "minecraft:nether_star", Items.LIGHT_BLUE_STAINED_GLASS_PANE, "All topics"),
        QUICK("Quick Access", "minecraft:clock", Items.YELLOW_STAINED_GLASS_PANE, "What a host needs most:", "start, pause, buy phase, weather"),
        SHOP("Shop Settings", "minecraft:emerald", Items.LIME_STAINED_GLASS_PANE, "Money, kill rewards, banned items"),
        ROUND("Round Settings", "minecraft:iron_sword", Items.ORANGE_STAINED_GLASS_PANE, "Buy phase, round time, rounds to win, spectator mode"),
        BOMB("Bomb Settings", "mcvfog:c4", Items.RED_STAINED_GLASS_PANE, "Explosion, planting, defusing"),
        DEATHMATCH("Deathmatch and Gun Game", "minecraft:golden_sword", Items.MAGENTA_STAINED_GLASS_PANE, "Kills to win, time, size of the map"),
        DISPLAY("Weather and Display", "minecraft:snowball", Items.CYAN_STAINED_GLASS_PANE, "Weather, tracers, money, sounds, lobby"),
        ADMIN("Admin Panel", "minecraft:command_block", Items.PURPLE_STAINED_GLASS_PANE, "Start, pause, stop, clock, score, rounds, bomb"),
        PLAYERS("Players", "minecraft:player_head", Items.BLUE_STAINED_GLASS_PANE, "Money, heal, kill, revive, team, teleport, ultimate");

        final String title, icon;
        final Item pane;
        final String[] lore;

        Page(String title, String icon, Item pane, String... lore) {
            this.title = title;
            this.icon = icon;
            this.pane = pane;
            this.lore = lore;
        }
    }

    /** unit: "s" and "min" are kept in ticks, "$", "%", "". modes: where it counts. when: from when on in a running match. */
    private record Num(String key, String name, String icon, String tip, String unit, int step, int min, int max, String modes, String when) {
        String show(int v) {
            return switch (unit) {
                case "s" -> (v % 20 == 0 ? "" + v / 20 : String.format(Locale.ROOT, "%.1f", v / 20.0)) + " s";
                case "min" -> (v % 1200 == 0 ? "" + v / 1200 : String.format(Locale.ROOT, "%.1f", v / 1200.0)) + " min";
                case "$" -> dollars(v);
                default -> v + unit;
            };
        }
    }

    private static final String NEXT_ROUND = "from the next round on", NEXT_MATCH = "from the next match on", NOW = "at once";
    private static final Num
            BUY = new Num("buy", "Buy phase", "minecraft:gold_ingot", "Time to buy. You can walk around your spawn, nobody can shoot.", "s", 100, 100, 3600, "defuse lts duel tdm", NEXT_ROUND),
            TIME = new Num("round", "Round time", "minecraft:clock", "Bomb mode. After that the defenders (CT) win.", "s", 200, 400, 12000, "defuse", NEXT_ROUND),
            WINS = new Num("win_rounds", "Rounds to win", "minecraft:golden_helmet", "All modes with rounds. Sides swap one round before that number.", "", 1, 2, 30, "defuse lts duel", NOW),
            POST = new Num("post", "Pause after a round", "minecraft:red_bed", "Time to see the result.", "s", 20, 20, 400, "defuse lts duel", "from the next round end on"),
            BOMB_TIME = new Num("bomb_time", "Explodes after", "mcvfog:c4", "Time from planting until the explosion.", "s", 100, 100, 2400, "defuse", "from the next bomb on"),
            PLANT_TIME = new Num("plant_time", "Planting", "minecraft:tripwire_hook", "Hold right click this long.", "s", 20, 20, 300, "defuse", NOW),
            DEFUSE_TIME = new Num("defuse_time", "Defusing", "minecraft:string", "Without a kit.", "s", 20, 20, 600, "defuse", NOW),
            DEFUSE_KIT = new Num("defuse_kit", "Defusing with kit", "mcvfog:defuse_kit", "With a defuse kit.", "s", 20, 20, 600, "defuse", NOW),
            TDM_GOAL = new Num("tdm_goal", "TDM kills to win", "minecraft:iron_sword", "Team Deathmatch.", "", 5, 5, 300, "tdm", NOW),
            TDM_TIME = new Num("tdm_time", "TDM time", "minecraft:clock", "Team Deathmatch. Then the team with more kills wins.", "min", 1200, 1200, 72000, "tdm", NEXT_MATCH),
            GUN_GOAL = new Num("gun_goal", "Gun Game kills to win", "minecraft:golden_sword", "One new gun per kill.", "", 1, 1, 50, "gungame", NOW),
            START_CASH = new Num("start_cash", "Start money", "minecraft:gold_nugget", "Round 1 and after the side swap.", "$", 200, 0, 50000, "defuse lts duel tdm", "from the next half or match on"),
            MAX_CASH = new Num("max_cash", "Maximum money", "minecraft:gold_block", "Nobody can own more.", "$", 1000, 1000, 100000, "defuse lts duel tdm", NOW),
            WIN = new Num("win", "Round win bonus", "minecraft:emerald", "For every player of the winning team.", "$", 250, 0, 20000, "defuse lts duel", NOW),
            KILL_PCT = new Num("kill_pct", "Kill rewards", "minecraft:target", "100% = the normal reward of the gun.", "%", 10, 0, 500, "defuse lts duel tdm", NOW);

    private static final String[] PERKS = {"Off", "On", "Vote"};
    private static final String[] SPECTATE = {"Competitive", "Ghost"};
    private static final String[] WEATHER = {"Random", "Clear", "Rain", "Snowstorm", "Thunderstorm", "Hail storm"};
    private static final String[] WEATHER_ICON = {"ender_pearl", "sunflower", "water_bucket", "snowball", "lightning_rod", "packed_ice"};

    private interface Click { void run(boolean right, boolean shift); }

    /** A change the other players do not know yet. */
    private record News(String from, String to, int due) {}

    private final ServerPlayer player;
    private final Click[] actions = new Click[SIZE];
    private final Map<String, News> news = new LinkedHashMap<>();
    private Page page;
    /** Player whose page is open. */
    private UUID who;
    /** Button that waits for its second click. */
    private String armed = "";
    private int armedUntil;
    private String last = "Nothing changed yet";
    private boolean lastBad;
    /** Values of the running mode without the host's changes; outside a match those of the bomb mode. */
    private CompoundTag defaults = new CompoundTag();
    private String mode = "";
    private boolean match;

    static void open(ServerPlayer p) { open(p, Page.HOME); }

    static void open(ServerPlayer p, Page page) {
        if (!p.hasPermissions(2)) {
            p.displayClientMessage(Component.literal("Only the host can change settings").withStyle(ChatFormatting.RED), true);
            return;
        }
        p.openMenu(new SimpleMenuProvider((id, inv, q) -> new SettingsMenu(id, inv, p, page), Component.literal("MCV Settings")));
        paper(p, 1);
    }

    /** A page is opened or turned. */
    static void paper(ServerPlayer p, float volume) { p.playNotifySound(SoundEvents.BOOK_PAGE_TURN, SoundSource.MASTER, volume, 1); }

    private SettingsMenu(int id, Inventory inv, ServerPlayer player, Page page) {
        super(MenuType.GENERIC_9x6, id, inv, new SimpleContainer(SIZE), 6);
        this.player = player;
        this.page = page;
        render();
    }

    @Override public boolean stillValid(Player p) { return player.hasPermissions(2); }

    @Override public ItemStack quickMoveStack(Player p, int index) { return ItemStack.EMPTY; }

    @Override public void clicked(int slot, int button, ClickType type, Player p) {
        if ((type == ClickType.PICKUP || type == ClickType.QUICK_MOVE) && slot >= 0 && slot < SIZE && stillValid(p) && actions[slot] != null) {
            actions[slot].run(button == 1, type == ClickType.QUICK_MOVE);
            if (player.containerMenu != this) return;
            render();
        }
        sendAllDataToRemote(); // the client predicted a vanilla click, put everything back
    }

    /** Every tick. */
    @Override public void broadcastChanges() {
        tellOthers(false);
        if (now() % 10 == 0) render();
        super.broadcastChanges();
    }

    @Override public void removed(Player p) {
        tellOthers(true);
        super.removed(p);
    }

    // ---------------------------------------------------------------- feedback

    private int now() { return player.server.getTickCount(); }

    private static void sound(ServerPlayer p, SoundEvent s) { p.playNotifySound(s, SoundSource.MASTER, 0.7F, 1); }

    /** Sound, text above the hotbar and chat line for the host, chat line for all others (null = they know it from somewhere else). */
    static void announce(ServerPlayer host, String line, String others) {
        sound(host, SoundEvents.UI_STONECUTTER_TAKE_RESULT);
        host.displayClientMessage(Component.literal(line).withStyle(ChatFormatting.GREEN), true);
        host.sendSystemMessage(Component.literal("[MCV] ").withStyle(ChatFormatting.GOLD).append(Component.literal(line).withStyle(ChatFormatting.GREEN)));
        if (others != null) others(host, others);
    }

    private static void others(ServerPlayer host, String line) {
        for (ServerPlayer p : host.server.getPlayerList().getPlayers()) if (p != host)
            p.sendSystemMessage(Component.literal("[MCV] ").withStyle(ChatFormatting.GOLD).append(Component.literal(line).withStyle(ChatFormatting.GRAY)));
    }

    private void did(String line, String others) {
        last = line;
        lastBad = false;
        announce(player, line, others);
    }

    /** The others hear it when the value stayed the same for 2 s or the menu closes. */
    private void changed(String name, String from, String to, String when) {
        did(name + ": " + from + " -> " + to + (when.isEmpty() ? "" : " (" + when + ")"), null);
        News old = news.remove(name);
        String first = old == null ? from : old.from;
        if (!first.equals(to)) news.put(name, new News(first, to, now() + 40));
    }

    private void tellOthers(boolean all) {
        news.entrySet().removeIf(e -> {
            if (!all && now() < e.getValue().due) return false;
            others(player, "Host changed " + e.getKey() + " to " + e.getValue().to);
            return true;
        });
    }

    private void deny(String why) {
        last = why;
        lastBad = true;
        sound(player, SoundEvents.DISPENSER_FAIL);
        player.displayClientMessage(Component.literal(why).withStyle(ChatFormatting.RED), true);
    }

    // ---------------------------------------------------------------- values

    /** Only from clicks: inside of another command this would wait until that one is done. */
    private void run(String command) {
        boolean off = Perk.off();
        player.server.getCommands().performPrefixedCommand(player.createCommandSourceStack().withPermission(2).withSuppressedOutput(), command);
        if (!off && Perk.off()) for (ServerPlayer p : player.server.getPlayerList().getPlayers()) Shop.returnPerks(p); // match/config switched them off
    }

    private CompoundTag storage(String name) { return player.server.getCommandStorage().get(ResourceLocation.fromNamespaceAndPath("mcv", name)); }

    private CompoundTag cfg() { return storage("settings").getCompound("cfg"); }

    private static int game(String key) { return Loot.score("mcv.game", key); }

    /** Read from the function of the mode: the storage of a running match has the host's values mixed in. */
    private void readMode() {
        match = Loot.matchRunning();
        String is = match ? storage("game").getString("mode") : "defuse";
        if (is.equals(mode)) return;
        mode = is;
        defaults = new CompoundTag();
        String start = "data modify storage mcv:game cfg set value ";
        try (var in = player.server.getResourceManager().openAsReader(ResourceLocation.fromNamespaceAndPath("mcv", "function/mode/" + mode + "/config.mcfunction"))) {
            for (String line : in.lines().toList()) if (line.startsWith(start)) defaults = TagParser.parseTag(line.substring(start.length()));
        } catch (Exception e) {
            com.mojang.logging.LogUtils.getLogger().error("mcvfog: no default settings of mode {}", mode, e);
        }
        defaults.putInt("tdm_goal", 50); // not in the bomb mode, see match/config
        defaults.putInt("tdm_time", 12000);
        defaults.putInt("gun_goal", 15);
    }

    private int value(Num n) { return (cfg().contains(n.key) ? cfg() : defaults).getInt(n.key); }

    private String when(Num n) {
        return !match ? NEXT_MATCH : !n.modes.contains(mode) ? "the running mode does not use it" : n == BUY && game("#respawn") == 1 ? NEXT_MATCH : n.when;
    }

    private void set(Num n, int to) {
        int from = value(n);
        run("function mcv:internal/settings/set {key:\"" + n.key + "\",value:" + to + "}");
        changed(n.name, n.show(from), n.show(to), when(n));
    }

    private void unset(Num n) {
        if (!cfg().contains(n.key)) {
            deny(n.name + " already has its normal value");
            return;
        }
        int from = value(n);
        run("function mcv:internal/settings/unset {key:\"" + n.key + "\"}");
        changed(n.name, n.show(from), n.show(value(n)), when(n));
    }

    // ---------------------------------------------------------------- drawing

    private static String dollars(int v) { return "$" + String.format(Locale.ROOT, "%,d", v); }

    private static ItemStack icon(String item, String name, ChatFormatting color, String... lore) {
        ItemStack s = Shop.iconStack(item);
        Kit.describe(s, name, color, lore);
        return s;
    }

    private void put(int slot, ItemStack s, boolean glow, Click action) {
        s.set(DataComponents.ENCHANTMENT_GLINT_OVERRIDE, glow);
        s.set(DataComponents.HIDE_ADDITIONAL_TOOLTIP, Unit.INSTANCE);
        getContainer().setItem(slot, s);
        actions[slot] = action;
    }

    /** Grey and only an answer when lock says why it does nothing now. */
    private void button(int slot, String lock, String item, String name, ChatFormatting color, Runnable action, String... lore) {
        if (lock != null) put(slot, icon("gray_dye", name, ChatFormatting.DARK_GRAY, "§c" + lock), false, (r, s) -> deny(lock));
        else put(slot, icon(item, name, color, lore), false, (r, s) -> action.run());
    }

    /** Needs a second click within 5 s. */
    private void confirm(int slot, String lock, String item, String name, Runnable action, String... lore) {
        boolean sure = armed.equals(name) && now() < armedUntil;
        if (lock != null || !sure) button(slot, lock, item, name, ChatFormatting.RED, () -> {
            armed = name;
            armedUntil = now() + 100;
            last = name + "? Click again";
            lastBad = true;
            click();
            player.displayClientMessage(Component.literal(last).withStyle(ChatFormatting.YELLOW), true);
        }, lore);
        else put(slot, icon("red_concrete", "Click again: " + name, ChatFormatting.RED, "Or wait 5 seconds"), true, (r, s) -> {
            armed = "";
            action.run();
        });
    }

    private void click() { sound(player, SoundEvents.UI_BUTTON_CLICK.value()); }

    private void go(Page to) {
        page = to;
        who = null;
        armed = "";
        paper(player, 0.5F);
    }

    private void fill(int from, int to, Item pane) {
        for (int i = from; i <= to; i++) {
            ItemStack s = new ItemStack(pane);
            s.set(DataComponents.HIDE_TOOLTIP, Unit.INSTANCE);
            getContainer().setItem(i, s);
            actions[i] = null;
        }
    }

    /** Again twice a second and after every click. */
    private void render() {
        readMode();
        fill(0, SIZE - 1, Items.GRAY_STAINED_GLASS_PANE);
        fill(page == Page.HOME ? 0 : 9, page == Page.HOME ? 8 : 17, page.pane);
        fill(45, 53, page.pane);
        if (page == Page.HOME) {
            for (Page to : Page.values()) if (to != Page.HOME) topic(19 + (to.ordinal() - 1) / 4 * 9 + (to.ordinal() - 1) % 4 * 2, to);
            boolean lobby = player.getTags().contains("mcv.in_lobby"), edit = Loot.score("mcv.config", "Edit") == 1;
            Runnable flip = () -> {
                run("function mcv:edit/" + (edit ? "off" : "on")); // tells everybody
                did("Edit mode: " + onOff(edit) + " -> " + onOff(!edit) + " (at once)", null);
            };
            if (match) confirm(40, null, "golden_axe", "Edit mode: start", flip, "Stops the running match");
            else button(40, null, edit ? "lime_concrete" : "golden_axe", "Edit mode: " + onOff(edit), edit ? ChatFormatting.GREEN : ChatFormatting.GOLD, flip,
                    edit ? "Click: the lobby comes back, inventories are cleared" : "Only build: no lobby, no waiting for players, no HUD", edit ? "Everybody goes to the foyer" : "You get creative mode");
            button(BACK, null, "barrier", lobby ? "Back to the lobby menu" : "Close", ChatFormatting.RED, () -> {
                if (lobby) LobbyMenu.open(player); else player.closeContainer();
            });
        } else {
            for (Page to : Page.values()) topic(to == Page.HOME ? HOME_BUTTON : to.ordinal() - 1, to);
            boolean one = who != null;
            button(BACK, null, "arrow", "Back", ChatFormatting.RED, () -> go(one ? Page.PLAYERS : Page.HOME), one ? "All players" : "Start page");
        }
        switch (page) {
            case HOME -> {}
            case QUICK -> {
                modes(18);
                presetPick(23, true);
                presetPick(35, false);
                presetGlobal(36, "pitch", "Recoil up", "piston");
                presetGlobal(43, "yaw", "Recoil sideways", "oak_trapdoor");
                presetGlobal(44, "damage", "Damage", "iron_sword");
                lobbyNext(24);
                pause(25);
                stop(26);
                number(27, BUY);
                skipBuy(30);
                customClock(31);
                perks(32);
                weather(37);
            }
            case SHOP -> {
                number(19, START_CASH);
                number(23, MAX_CASH);
                number(28, WIN);
                number(32, KILL_PCT);
                perks(37);
                int bans = storage("settings").getCompound("banned").size();
                button(41, null, "chest", "Banned items: " + bans, ChatFormatting.YELLOW, () -> Shop.open(player, true), "Opens the shop:", "click an item to ban or allow it");
                button(42, bans == 0 ? "Nothing is banned" : null, "milk_bucket", "Allow all items", ChatFormatting.GREEN, () -> {
                    run("function mcv:internal/settings/unban_all");
                    did("Banned items: " + bans + " -> 0 (at once)", "Host allowed all items in the shop");
                }, "Every item can be bought again");
            }
            case ROUND -> {
                number(19, BUY);
                number(23, TIME);
                number(28, WINS);
                number(32, POST);
                perks(37);
                spectate(41);
                jump(43);
                jumpScope(44);
                toggle(22, "FriendlyFire", "Friendly fire", "iron_sword");
            }
            case BOMB -> {
                number(19, BOMB_TIME);
                number(23, PLANT_TIME);
                number(28, DEFUSE_TIME);
                number(32, DEFUSE_KIT);
                ultimates(37);
            }
            case DEATHMATCH -> {
                number(19, TDM_GOAL);
                number(23, TDM_TIME);
                number(28, GUN_GOAL);
                area(33, "tdm", "Team Deathmatch");
                area(34, "gungame", "Gun Game");
                boolean limit = Loot.score("mcv.config", "TimeLimit", 1) == 1;
                put(35, icon(limit ? "clock" : "compass", limit ? "Clock: counts down" : "Clock: counts up", limit ? ChatFormatting.YELLOW : ChatFormatting.GREEN,
                        limit ? "The match ends when the time is over." : "No time limit, only the kills end the match.", "Team Deathmatch and Gun Game", "§eClick to switch"), !limit, (r, s) -> {
                    Loot.setScore("mcv.config", "TimeLimit", limit ? 0 : 1);
                    changed("Clock", limit ? "counts down" : "counts up", limit ? "counts up" : "counts down", NOW);
                });
            }
            case DISPLAY -> {
                weather(19);
                toggle(28, "Tracers", "Bullet tracers", "spectral_arrow");
                toggle(29, "MoneyHud", "Money above the hotbar", "emerald");
                toggle(30, "Ambience", "Sounds of the map", "note_block");
                toggle(31, "LoadMessage", "Load message", "paper");
                toggle(32, "Killcam", "Killcam", "ender_eye");
                boolean lobby = Lobby.on();
                button(33, null, lobby ? "lime_concrete" : "red_concrete", "Lobby with votes: " + onOff(lobby), lobby ? ChatFormatting.GREEN : ChatFormatting.RED, () -> {
                    run("function mcv:internal/settings/lobby {to:\"" + (lobby ? "disable" : "enable") + "\"}"); // tells everybody
                    did("Lobby with votes: " + onOff(lobby) + " -> " + onOff(!lobby) + " (at once)", null);
                }, lobby ? "Click to switch off, for building" : "Click: players go to the lobby when they join");
            }
            case ADMIN -> admin();
            case PLAYERS -> players();
        }
        if (page.ordinal() >= Page.QUICK.ordinal() && page.ordinal() <= Page.DISPLAY.ordinal()) {
            int own = cfg().size();
            confirm(RESET, own == 0 ? "All numbers are normal" : null, "tnt", "Reset all numbers", () -> {
                run("function mcv:internal/settings/reset");
                news.clear();
                did("All numbers back to normal: " + own + " (" + (match ? NOW : NEXT_MATCH) + ")", "Host reset all numbers to normal");
            }, own + " changed by the host, on all pages", "Switches, weather and bans stay");
        }
        put(STATUS, icon(lastBad ? "red_dye" : "book", last, lastBad ? ChatFormatting.RED : ChatFormatting.GREEN,
                !match ? "No match is running" : (Admin.paused() ? "Match, PAUSED: " : "Match: ") + storage("game").getString("mode_name")), false, null);
    }

    private void topic(int slot, Page to) {
        put(slot, icon(to.icon, to.title, to == page ? ChatFormatting.GREEN : ChatFormatting.GOLD, to.lore), to == page, (r, s) -> go(to));
    }

    /** Three slots: less, value, more. */
    private void number(int at, Num n) {
        int is = value(n);
        boolean own = cfg().contains(n.key);
        step(at, n, is, -1);
        put(at + 1, icon(n.icon, n.name + ": " + n.show(is), own ? ChatFormatting.GREEN : ChatFormatting.YELLOW, n.tip, "", (own ? "§a§l" : "§e§l") + n.show(is),
                own ? "Changed by the host, normal: " + n.show(defaults.getInt(n.key)) : "Normal value",
                match && !n.modes.contains(mode) ? "§cNot used in the running mode" : "A change counts " + when(n), "",
                "§eClick: type your own value", own ? "§eRight click: back to normal" : "§eOr use - and +, shift click = 5 steps"), own, (right, s) -> {
            if (right) unset(n);
            else {
                boolean time = n.unit.equals("s") || n.unit.equals("min");
                int max = (int) Math.min(Integer.MAX_VALUE, n.max * 10L);
                ask(n.name + ", now " + n.show(is) + ", from " + n.show(n.min) + " to " + n.show(max), time ? n.unit.equals("min") ? "20, 7:30 or 90s" : "90, 1:30 or 2m" : "a number", (menu, text) -> {
                    long v = time ? Ask.ticks(text, n.unit.equals("min") ? 1200 : 20) : Ask.number(text);
                    if (v < n.min || v > max) menu.deny(n.name + ": from " + n.show(n.min) + " to " + n.show(max)); else menu.set(n, (int) v);
                });
            }
        });
        step(at + 2, n, is, 1);
    }

    private void step(int slot, Num n, int is, int dir) {
        int to = Math.clamp(is + (long) dir * n.step, n.min, n.max), far = Math.clamp(is + 5L * dir * n.step, n.min, n.max);
        String name = n.name + (dir < 0 ? " -" : " +");
        if (dir < 0 ? to >= is : to <= is) button(slot, (dir < 0 ? "Lowest value: " : "Highest value: ") + n.show(is), "gray_dye", name, ChatFormatting.GRAY, () -> {});
        else put(slot, icon(dir < 0 ? "red_dye" : "lime_dye", name, dir < 0 ? ChatFormatting.RED : ChatFormatting.GREEN,
                "Click: " + n.show(to), "Shift click: " + n.show(far)), false, (r, shift) -> set(n, shift ? far : to));
    }

    /** The menu closes, the next chat line of the host is the answer (Ask), then the same page opens again. */
    private void ask(String what, String example, java.util.function.BiConsumer<SettingsMenu, String> then) {
        Page page = this.page;
        player.closeContainer();
        Ask.start(player, what, example, text -> {
            open(player, page);
            if (player.containerMenu instanceof SettingsMenu menu) {
                try {
                    then.accept(menu, text);
                } catch (NumberFormatException e) {
                    menu.deny("Not a number: " + text);
                }
                menu.render();
            }
        });
    }

    /** Time left in this phase of the running match, typed. */
    private void customClock(int slot) {
        button(slot, noMatch(), "name_tag", "Clock: custom time", ChatFormatting.AQUA, () ->
                ask("Time left on the clock, now " + Math.max(0, game("#timer")) / 20 + " s", "90, 1:30 or 2m", (menu, text) -> {
            long s = Ask.ticks(text, 20) / 20;
            if (!Loot.matchRunning()) menu.deny("No match is running");
            else if (s < 1 || s > 36000) menu.deny("Clock: from 1 s to 10 hours");
            else {
                int from = Math.max(0, game("#timer")) / 20;
                menu.run("function mcv:internal/admin/timer {s:" + s + "}");
                menu.changed("Clock", from + " s", s + " s", NOW);
            }
        }), "Type the time that is left in this phase", "At once, only this time");
    }

    /** Three slots: off, on, vote. */
    private void perks(int at) {
        if (!Perk.enabled) return;
        int is = Loot.score("mcv.config", "Perks", 2);
        for (int i = 0; i < 3; i++) {
            int to = i;
            put(at + i, icon(i == 0 ? "red_dye" : i == 1 ? "beacon" : "paper", "Perks: " + PERKS[i], is == i ? ChatFormatting.GREEN : ChatFormatting.GRAY,
                    i == 0 ? "Nobody can buy perks." : i == 1 ? "Perks can be bought in the shop." : "The players vote in the lobby.",
                    i == 0 ? "In a match: bought perks are paid back" : "Single perks: ban them in Shop Settings", "", is == i ? "§aChosen" : "§eClick to choose"), is == i, (r, s) -> {
                if (is == to) deny("Perks are already: " + PERKS[to]);
                else perks(is, to);
            });
        }
    }

    private void perks(int from, int to) {
        boolean off = Perk.off();
        Loot.setScore("mcv.config", "Perks", to);
        if (match) run("function mcv:match/config");
        changed("Perks", PERKS[from], PERKS[to], !match ? to == 2 ? "from the next vote on" : NEXT_MATCH
                : !off && Perk.off() ? "at once, bought perks are paid back" : Perk.off() ? "perks are off in this match" : "perks are on in this match");
    }

    /** Size of the playing area of a mode: click next, right click the one before. */
    private void area(int slot, String mode, String name) {
        JsonObject map = Maps.all(player.server).stream().filter(m -> !Maps.areas(m).isEmpty()).findFirst().orElse(null); // ponytail: one map has areas, choose the map first when there are more
        if (map == null) return;
        List<JsonObject> areas = Maps.areas(map);
        int is = Maps.areaOf(map, mode), n = areas.size();
        String[] lore = new String[n + 2];
        for (int i = 0; i < n; i++) lore[i] = (i + 1 == is ? "§a> " : "§7") + areas.get(i).get("name").getAsString() + " (" + areas.get(i).getAsJsonArray("area").get(2).getAsInt() + " blocks)";
        lore[n] = "Counts " + NEXT_MATCH;
        lore[n + 1] = "§eClick: next, right click: back";
        String now = areas.get(is - 1).get("name").getAsString();
        put(slot, icon(areas.get(is - 1).get("icon").getAsString(), name + " area: " + now, ChatFormatting.YELLOW, lore), false, (right, s) -> {
            int to = Math.floorMod(is - 1 + (right ? -1 : 1), n) + 1;
            Loot.setScore("mcv.config", "Area_" + mode, to);
            changed(name + " area", now, areas.get(to - 1).get("name").getAsString(), NEXT_MATCH);
        });
    }

    /** Jump cooldown: click 0.5 s more, right click less, 0 to 5 s. */
    private void jump(int slot) {
        int is = Jump.cooldown();
        put(slot, icon("rabbit_foot", "Jump cooldown: " + seconds(is), is > 0 ? ChatFormatting.GREEN : ChatFormatting.GRAY,
                "Time between two jumps.", "§eClick: longer, right click: shorter"), is > 0, (right, s) -> {
            int to = Math.clamp(is + (right ? -10 : 10), 0, 100);
            if (to == is) {
                deny("Jump cooldown is already: " + seconds(is));
                return;
            }
            Loot.setScore("mcv.config", "JumpCooldown", to);
            changed("Jump cooldown", seconds(is), seconds(to), NOW);
        });
    }

    /** Six slots: on / off, then the cost of each ultimate in kills. Ultimate.java */
    private void ultimates(int at) {
        boolean on = Ultimate.on();
        put(at, icon(on ? "lime_concrete" : "red_concrete", "Ultimates: " + onOff(on), on ? ChatFormatting.GREEN : ChatFormatting.RED, "One point per kill, chosen in the lobby.", "§eClick to switch"), on, (r, s) -> {
            Ultimate.on(!on);
            changed("Ultimates", onOff(on), onOff(!on), NOW);
        });
        for (int i = 1; i <= Ultimate.KEYS.length; i++) {
            int id = i, is = Ultimate.cost(i);
            String name = Ultimate.NAMES[i - 1];
            put(at + i, icon(Ultimate.ICONS[i - 1], name + ": " + is + " kills", on ? ChatFormatting.YELLOW : ChatFormatting.GRAY, "§eClick: 1 more, right click: 1 less"), false, (right, s) -> {
                int to = Math.clamp(is + (right ? -1 : 1), 1, 20);
                if (to == is) {
                    deny(name + " already costs " + is);
                    return;
                }
                Ultimate.cost(id, to);
                changed(name, is + " kills", to + " kills", NOW);
            });
        }
    }

    private void jumpScope(int slot) {
        boolean all = Jump.everywhere();
        String is = all ? "everywhere" : "match only", to = all ? "match only" : "everywhere";
        put(slot, icon(all ? "ender_eye" : "iron_sword", "Jump cooldown: " + is, all ? ChatFormatting.GREEN : ChatFormatting.YELLOW,
                all ? "Also in the lobby and without a match." : "Only for players of a running match.", "Never in creative or edit mode.", "§eClick: " + to), all, (r, s) -> {
            Loot.setScore("mcv.config", "JumpEverywhere", all ? 0 : 1);
            changed("Jump cooldown area", is, to, NOW);
        });
    }

    private static String seconds(int ticks) { return ticks <= 0 ? "OFF" : ticks / 20.0 + " s"; }

    /** Two slots: what dead players may do (Spectate). */
    private void spectate(int at) {
        int is = Spectate.ghost() ? 1 : 0;
        for (int i = 0; i < 2; i++) {
            int to = i;
            put(at + i, icon(i == 0 ? "ender_eye" : "phantom_membrane", "Spectator mode: " + SPECTATE[i], is == i ? ChatFormatting.GREEN : ChatFormatting.GRAY,
                    i == 0 ? "Dead players see through a living teammate." : "Dead players fly around freely,", i == 0 ? "Left and right click change the teammate." : "but not out of the map.",
                    "", is == i ? "§aChosen" : "§eClick to choose"), is == i, (r, s) -> {
                if (is == to) {
                    deny("Spectator mode is already: " + SPECTATE[to]);
                    return;
                }
                Loot.setScore("mcv.config", "Spectate", to);
                changed("Spectator mode", SPECTATE[is], SPECTATE[to], NOW);
            });
        }
    }

    /** Six slots. */
    private void weather(int at) {
        int is = Loot.score("mcv.config", "Weather");
        for (int i = 0; i < WEATHER.length; i++) {
            int to = i;
            put(at + i, icon(WEATHER_ICON[i], "Weather: " + WEATHER[i], is == i ? ChatFormatting.GREEN : ChatFormatting.GRAY,
                    i == 0 ? "New every round: clear 50%, rain 20%," : "In every round, starts at once", i == 0 ? "snow 15%, thunder 10%, hail 5%" : "",
                    is == i ? "§aChosen" : "§eClick to choose"), is == i, (r, s) -> {
                if (is == to) {
                    deny("Weather is already: " + WEATHER[to]);
                    return;
                }
                run("function mcv:internal/settings/weather {n:" + to + "}");
                changed("Weather", WEATHER[is], WEATHER[to], to == 0 ? NEXT_ROUND : NOW);
            });
        }
    }

    private static String onOff(boolean on) { return on ? "ON" : "OFF"; }

    private void toggle(int slot, String key, String name, String item) {
        boolean on = Loot.score("mcv.config", key) == 1;
        put(slot, icon(on ? item : "gray_dye", name + ": " + onOff(on), on ? ChatFormatting.GREEN : ChatFormatting.RED, "Click to switch"), on, (r, s) -> {
            run("function mcv:internal/settings/toggle {key:\"" + key + "\"}");
            changed(name, onOff(on), onOff(!on), NOW);
        });
    }

    // ---------------------------------------------------------------- match control

    private String noMatch() { return match ? null : "No match is running"; }

    /** Five slots: start a mode now. */
    private void modes(int at) {
        List<JsonObject> modes = Maps.modes(player.server);
        for (int i = 0; i < Math.min(5, modes.size()); i++) {
            JsonObject m = modes.get(i);
            String name = m.get("name").getAsString();
            button(at + i, match ? "A match is running, stop it first" : null, m.get("icon").getAsString(), "Start " + name, ChatFormatting.GREEN, () -> {
                run("function mcv:internal/admin/mode {mode:\"" + m.get("key").getAsString() + "\"}");
                if (Loot.matchRunning()) did("Started: " + name, null); // match/start tells everybody
                else deny("Not started: the map is not placed in this world");
            }, "With everybody online, without the lobby");
        }
    }

    private void lobbyNext(int slot) {
        button(slot, match ? "A match is running" : !Lobby.on() ? "The lobby is off (Weather and Display)" : null, "redstone_torch", "Next lobby step now", ChatFormatting.AQUA, () -> {
            run("mcvfog lobby next");
            did("Lobby: next step", "Host started the next lobby step");
        }, "Vote, map, team, start:", "does not wait for the others");
    }

    private void pause(int slot) {
        boolean paused = Admin.paused();
        button(slot, noMatch(), paused ? "lime_concrete" : "yellow_concrete", paused ? "CONTINUE the match" : "PAUSE the match", paused ? ChatFormatting.GREEN : ChatFormatting.YELLOW, () -> {
            run("function mcv:internal/admin/" + (paused ? "resume" : "pause"));
            did(paused ? "The match goes on" : "The match is paused", paused ? "Host continued the match" : "Host paused the match");
        }, paused ? "The match goes on" : "Clock, bomb, zone and players stand still");
    }

    /** First click: the 5 s countdown. Second click: live at once. */
    private void skipBuy(int slot) {
        boolean now = game("#timer") <= 100;
        button(slot, !match ? noMatch() : game("#state") != 1 ? "No buy phase is running" : null, "golden_boots", now ? "Start the round NOW" : "Skip the buy phase", ChatFormatting.GREEN, () -> {
            Loot.setScore("mcv.game", "#timer", now ? 1 : 101); // the next tick takes 1 off
            did(now ? "The round starts" : "Buy phase skipped: 5 seconds left", now ? null : "Host skipped the buy phase");
        }, now ? "Without the rest of the countdown" : "The round starts in 5 seconds");
    }

    private void stop(int slot) {
        confirm(slot, noMatch(), "barrier", "Stop the match", () -> {
            run("function mcv:match/stop");
            did("The match is stopped", "Host stopped the match");
        }, "Ends the match at once, no winner");
    }

    private void admin() {
        int state = game("#state");
        String over = state == 4 || state == 5 ? "The round is already over" : null;
        for (int i = 0; i < 2; i++) { // score in the second row
            String team = i == 0 ? "CT" : "T", lock = !match ? noMatch() : game("#ffa") == 1 ? "Every player has own points: see Players" : null;
            int at = 10 + i * 4, is = Loot.score("mcv.score", team);
            button(at, lock != null ? lock : is <= 0 ? "Already 0" : null, "red_dye", team + " score -1", ChatFormatting.RED, () -> score(team, team + " score", "remove"));
            put(at + 1, icon(i == 0 ? "light_blue_banner" : "orange_banner", team + " score: " + is, i == 0 ? ChatFormatting.AQUA : ChatFormatting.GOLD, "Decides at the end of the round"), false, null);
            button(at + 2, lock, "lime_dye", team + " score +1", ChatFormatting.GREEN, () -> score(team, team + " score", "add"));
        }
        modes(18);
        lobbyNext(24);
        pause(25);
        stop(26);
        int[] seconds = {1, 10, 30, 60, 120};
        for (int i = 0; i < 5; i++) {
            int s = seconds[i];
            button(27 + i, noMatch(), "clock", "Clock to " + s + " s", ChatFormatting.AQUA, () -> {
                int from = Math.max(0, game("#timer")) / 20;
                run("function mcv:internal/admin/timer {s:" + s + "}");
                changed("Clock", from + " s", s + " s", NOW);
            }, "Time left in this phase");
        }
        customClock(32);
        String noBomb = !match ? noMatch() : game("#bomb") != 1 ? "This mode has no bomb" : null;
        test(33, noBomb != null ? noBomb : over != null ? over : state == 3 ? "The bomb is already planted" : null, "mcvfog:c4", "Plant the bomb here", "plant", "At your feet");
        test(34, noBomb != null ? noBomb : state != 3 ? "No bomb is planted" : null, "mcvfog:defuse_kit", "Defuse the bomb", "defuse", "CT win");
        test(35, noBomb != null ? noBomb : over, "tnt", "Explode the bomb", "explode", "Next tick");
        String noRound = !match ? noMatch() : game("#respawn") == 1 ? "This mode has no rounds" : state == 5 ? "The match is already over" : null;
        test(36, noRound != null ? noRound : over, "light_blue_concrete", "CT win this round", "round_win_ct", "Ends the round");
        test(37, noRound != null ? noRound : over, "orange_concrete", "T win this round", "round_win_t", "Ends the round");
        test(38, noRound, "repeater", "Halftime next", "halftime", "This is the last round of the half");
        test(39, noRound, "recovery_compass", "Overtime", "overtime", "Score to one before the end for both");
        test(40, noRound, "golden_helmet", "Match point", "match_point", "CT need one more round");
        String items = match ? "Only outside of a match" : Lobby.locked(player) ? "Not in the lobby: use creative mode" : null;
        boolean shop = player.getTags().contains("mcv.shoptest");
        button(42, shop ? null : items, "chest", "Test shop: " + onOff(shop), ChatFormatting.AQUA, () -> {
            run("function mcv:shop/test");
            did("Test shop: " + onOff(shop) + " -> " + onOff(!shop), null);
        }, "Everything to look at, with $16,000");
        button(43, items, "armor_stand", "Test targets", ChatFormatting.AQUA, () -> {
            run("function mcv:test/dummy");
            did("You have the eggs for test targets", null);
        }, "Spawn eggs for armor dummies", "and the control book");
    }

    private void test(int slot, String lock, String item, String name, String function, String lore) {
        button(slot, lock, item, name, ChatFormatting.YELLOW, () -> {
            run("function mcv:test/" + function);
            did("Done: " + name, "Host: " + name);
        }, lore);
    }

    /** Points of CT, T or a player. */
    private void score(String holder, String label, String op) {
        int from = Loot.score("mcv.score", holder);
        run("function mcv:internal/admin/score {who:\"" + holder + "\",op:\"" + op + "\",n:1}");
        changed(label, "" + from, "" + Loot.score("mcv.score", holder), NOW);
    }

    // ---------------------------------------------------------------- players

    private static String team(ServerPlayer p) {
        String team = p.getTeam() == null ? "" : p.getTeam().getName();
        return team.equals("mcv.ct") ? "CT" : team.equals("mcv.t") ? "T" : "none";
    }

    private static ItemStack head(ServerPlayer p, String... lore) {
        ItemStack head = icon("player_head", p.getScoreboardName(), switch (team(p)) {
            case "CT" -> ChatFormatting.AQUA;
            case "T" -> ChatFormatting.GOLD;
            default -> ChatFormatting.WHITE;
        }, lore);
        head.set(DataComponents.PROFILE, new ResolvableProfile(p.getGameProfile()));
        return head;
    }

    private void players() {
        ServerPlayer p = who == null ? null : player.server.getPlayerList().getPlayer(who);
        if (p == null) {
            who = null;
            int slot = 18;
            for (ServerPlayer q : player.server.getPlayerList().getPlayers()) {
                if (slot > 44) break; // ponytail: 27 heads, pages if a server ever gets bigger
                put(slot++, head(q, "§a" + dollars(Loot.score("mcv.cash", q.getScoreboardName())), state(q), "", "§eClick: money, health, team, ultimate, recoil, damage"), false, (r, s) -> {
                    who = q.getUUID();
                    click();
                });
            }
            return;
        }
        String n = p.getScoreboardName(), team = team(p), to = team.equals("CT") ? "T" : "CT";
        boolean alive = p.getTags().contains("mcv.alive"), ffa = match && game("#ffa") == 1;
        int cash = Loot.score("mcv.cash", n);
        put(13, head(p, "§a" + dollars(cash), state(p)), false, null);
        cash(19, n, "set", 0, cash);
        cash(20, n, "remove", 1000, cash);
        put(22, icon("emerald", "Money: " + dollars(cash), ChatFormatting.GREEN), false, null);
        cash(24, n, "add", 1000, cash);
        cash(25, n, "add", 5000, cash);

        String dead = match && !alive ? n + " does not live in this round" : null;
        act(28, dead, "golden_apple", "Heal " + n, "heal", n, "Full health");
        act(29, match ? dead : noMatch(), "iron_sword", "Kill " + n, "kill", n, n + " dies");
        act(30, !match ? noMatch() : alive ? n + " is alive" : !p.getTags().contains("mcv.player") ? n + " does not play in this match" : game("#state") == 5 ? "The match is already over" : null,
                "totem_of_undying", "Back to life: " + n, "revive", n, "Spawns again in this round");
        act(32, p == player ? "That is you" : null, "ender_pearl", "Teleport to " + n, "goto", n, "You go to " + n);
        button(33, ffa ? "This mode has no teams" : null, to.equals("T") ? "orange_banner" : "light_blue_banner", "Change team to " + to, ChatFormatting.YELLOW, () -> {
            run("function mcv:internal/admin/team {name:\"" + n + "\",team:\"" + to.toLowerCase(Locale.ROOT) + "\"}");
            changed("team of " + n, team, to, match ? "from the next spawn on the other side" : NOW);
        }, "From the next spawn on the other side");
        presetOf(34, p, "recoil");
        presetOf(35, p, "damage");

        String noPoints = !match ? noMatch() : !ffa ? "Only in Gun Game. Teams: see Admin Panel" : null;
        int points = Loot.score("mcv.score", n);
        button(36, noPoints != null ? noPoints : points <= 0 ? "Already 0" : null, "red_dye", "Points -1", ChatFormatting.RED, () -> score(n, "points of " + n, "remove"));
        put(37, icon("experience_bottle", "Points: " + (ffa ? points : "-"), ChatFormatting.AQUA), false, null);
        button(38, noPoints, "lime_dye", "Points +1", ChatFormatting.GREEN, () -> score(n, "points of " + n, "add"));

        int ult = Ultimate.choice(p), has = Ultimate.points(p), cost = Ultimate.cost(ult);
        for (int i = 1; i <= Ultimate.KEYS.length; i++) {
            int id = i;
            put(38 + i, icon(Ultimate.ICONS[i - 1], "Ultimate: " + Ultimate.NAMES[i - 1], ult == i ? ChatFormatting.GREEN : ChatFormatting.GRAY,
                    "Also during a match", ult == i ? "§aChosen" : "§eClick to choose"), ult == i, (r, s) -> {
                if (ult == id) {
                    deny(n + " already has " + Ultimate.NAMES[id - 1]);
                    return;
                }
                Loot.setScore("mcv.ult", n, id); // like /mcv ultimate select: on purpose also during a match
                changed("ultimate of " + n, Ultimate.NAMES[ult - 1], Ultimate.NAMES[id - 1], NOW);
            });
        }
        button(44, has >= cost ? "Already full" : null, "nether_star", "Fill ultimate", ChatFormatting.LIGHT_PURPLE, () -> {
            Ultimate.fill(p);
            did("Ultimate of " + n + " is ready", "Host filled the ultimate of " + n);
        }, Ultimate.NAMES[ult - 1] + ": " + has + " / " + cost + " points");
    }

    private String state(ServerPlayer p) {
        if (!match) return p.getTags().contains("mcv.in_lobby") ? "In the lobby" : "No match";
        return p.getTags().contains("mcv.alive") ? "Alive" : p.getTags().contains("mcv.player") ? "Dead" : "Does not play";
    }

    private void cash(int slot, String n, String op, int by, int is) {
        boolean add = op.equals("add");
        button(slot, !add && is <= 0 ? "Already $0" : null, add ? "lime_dye" : "red_dye", by == 0 ? "No money" : (add ? "+" : "-") + dollars(by), add ? ChatFormatting.GREEN : ChatFormatting.RED, () -> {
            run("function mcv:internal/admin/cash {name:\"" + n + "\",op:\"" + op + "\",n:" + by + "}");
            changed("money of " + n, dollars(is), dollars(Loot.score("mcv.cash", n)), NOW);
        }, "Money of " + n);
    }

    // ---------------------------------------------------------------- presets (Tune, RecoilLevel)

    /** Active preset (the game plays it, at once) or edited preset (the knobs here and /mcv tune change it). Kept in the world. */
    private void presetPick(int slot, boolean active) {
        int is = active ? Tune.active() : Tune.edit(), n = TuneEdit.PRESETS.length;
        List<String> lore = new java.util.ArrayList<>();
        for (int i = 1; i <= n; i++) lore.add((i == is ? "§a> " : "§7") + Tune.presetText(i));
        lore.add(active ? "§7" + RecoilLevel.ORDER : "§7The knobs on the right and /mcv tune change it");
        lore.add("§eClick: next, right click: back");
        put(slot, icon(active ? "target" : "writable_book", (active ? "Active preset: " : "Editing preset: ") + is,
                active ? ChatFormatting.GREEN : ChatFormatting.YELLOW, lore.toArray(String[]::new)), active, (right, s) -> {
            int to = Math.floorMod(is - 1 + (right ? -1 : 1), n) + 1;
            if (active) Tune.active(player.server, to); else Tune.edit(player.server, to);
            changed(active ? "Active preset" : "Edited preset", "" + is, "" + to, active ? NOW : "for the knobs");
        });
    }

    /** Lobby-wide factor of the edited preset: "pitch", "yaw" or "damage". */
    private void presetGlobal(int slot, String what, String name, String item) {
        int e = Tune.edit();
        Tune.Preset p = Tune.preset(e);
        double now = what.equals("pitch") ? p.pitch : what.equals("yaw") ? p.yaw : p.damage;
        put(slot, icon(item, name + " x" + TuneEdit.show(now) + " (preset " + e + ")", now != 1 ? ChatFormatting.YELLOW : ChatFormatting.WHITE,
                "§7All guns, for everybody who plays preset " + e, "§eLeft +0.05, right -0.05, shift: 0.25"), now != 1, (right, s) -> {
            Tune.global(player.server, e, what, now + (right ? -1 : 1) * (s ? 0.25 : 0.05));
            double to = what.equals("pitch") ? p.pitch : what.equals("yaw") ? p.yaw : p.damage;
            changed(name + " of preset " + e, TuneEdit.show(now), TuneEdit.show(to), NOW);
        });
    }

    /** Recoil or damage preset of one player, or the lobby default (0). */
    private void presetOf(int slot, ServerPlayer p, String what) {
        int is = RecoilLevel.own(p, what), n = TuneEdit.PRESETS.length + 1;
        String name = p.getScoreboardName();
        List<String> lore = new java.util.ArrayList<>();
        lore.add((is == 0 ? "§a> " : "§7") + "Lobby default (preset " + Tune.active() + ")");
        for (int i = 1; i < n; i++) {
            Tune.Preset f = Tune.preset(i);
            lore.add((i == is ? "§a> " : "§7") + "Preset " + i + " (" + TuneEdit.LEVELS[i - 1] + "): "
                    + (what.equals("damage") ? "x" + TuneEdit.show(f.damage) : "x" + TuneEdit.show(f.pitch) + " / x" + TuneEdit.show(f.yaw)));
        }
        lore.add("§7Only the preset's factor for all guns;");
        lore.add("§7each gun's own values come from the active preset");
        lore.add("§eClick: next, right click: back");
        String title = what.equals("damage") ? "Damage" : "Recoil";
        put(slot, icon(what.equals("damage") ? "iron_sword" : "target", title + ": " + RecoilLevel.name(is), is == 0 ? ChatFormatting.YELLOW : ChatFormatting.GREEN,
                lore.toArray(String[]::new)), is != 0, (right, s) -> {
            int to = Math.floorMod(is + (right ? -1 : 1), n);
            RecoilLevel.own(p, what, to);
            changed(what + " of " + name, RecoilLevel.name(is), RecoilLevel.name(to), NOW);
        });
    }

    private void act(int slot, String lock, String item, String name, String what, String n, String lore) {
        button(slot, lock, item, name, ChatFormatting.YELLOW, () -> {
            run("function mcv:internal/admin/player {name:\"" + n + "\",do:\"" + what + "\"}");
            did("Done: " + name, "Host: " + name);
        }, lore);
    }
}
