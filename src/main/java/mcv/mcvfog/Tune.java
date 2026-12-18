package mcv.mcvfog;

import com.google.common.collect.ImmutableMap;
import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.mojang.brigadier.arguments.DoubleArgumentType;
import com.mojang.brigadier.arguments.IntegerArgumentType;
import com.mojang.brigadier.arguments.StringArgumentType;
import com.mojang.brigadier.builder.LiteralArgumentBuilder;
import com.mojang.brigadier.context.CommandContext;
import com.mojang.logging.LogUtils;
import com.tacz.guns.api.item.IGun;
import com.tacz.guns.network.message.ServerMessageSyncGunPack;
import com.tacz.guns.resource.CommonAssetsManager;
import com.tacz.guns.resource.index.CommonGunIndex;
import com.tacz.guns.resource.manager.CommonDataManager;
import com.tacz.guns.resource.manager.GunDataManager;
import com.tacz.guns.resource.modifier.AttachmentPropertyManager;
import com.tacz.guns.resource.network.DataType;
import com.tacz.guns.resource.pojo.data.gun.GunData;
import net.minecraft.ChatFormatting;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.commands.Commands;
import net.minecraft.commands.SharedSuggestionProvider;
import net.minecraft.commands.arguments.ResourceLocationArgument;
import net.minecraft.core.component.DataComponents;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.network.chat.ClickEvent;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.HoverEvent;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.util.Unit;
import net.minecraft.world.SimpleContainer;
import net.minecraft.world.SimpleMenuProvider;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.inventory.ChestMenu;
import net.minecraft.world.inventory.ClickType;
import net.minecraft.world.inventory.MenuType;
import net.minecraft.world.item.ItemStack;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.ModList;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.neoforge.event.OnDatapackSyncEvent;
import net.neoforged.neoforge.event.server.ServerAboutToStartEvent;
import net.neoforged.neoforge.event.tick.ServerTickEvent;
import net.neoforged.neoforge.network.PacketDistributor;
import org.slf4j.Logger;

import java.io.Reader;
import java.io.Writer;
import java.lang.reflect.Field;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;

/**
 * /mcv tune: the host changes gun values while playing. The loaded TaCZ gun file is edited in memory (TuneEdit), parsed
 * again by TaCZ's own parser and sent to every player with TaCZ's own pack sync, the same way a /reload does it, so the
 * game holds exactly what a regenerated pack would hold. Price and kill money: shop catalog and storage mcv:shop.
 * Until the server stops; "save" writes config/mcv_tune.json for tools/guns/overrides.py --take-tuned.
 * Recoil can also be scaled for all guns or a class (/mcv tune recoil), on top of the gun's own factors.
 * Not live: attachments (Hollow-Point and so on), armor rules (Ballistics), sounds and animations.
 */
@EventBusSubscriber(modid = McvFog.MODID)
public final class Tune {
    private static final Logger LOG = LogUtils.getLogger();
    private static final Gson GSON = new GsonBuilder().setPrettyPrinting().create();
    private static final ResourceLocation SHOP = ResourceLocation.fromNamespaceAndPath("mcv", "shop");
    private static final String[] LEVELS = {"Free", "Scout", "Patrol", "Assault", "Juggernaut"};
    /** Ticks after the last click until the players get the new pack: one sync for many clicks. */
    private static final int SYNC_DELAY = 10;

    /** Gun id -> key -> tuned value. */
    private static final Map<String, Map<String, Double>> TUNED = new TreeMap<>();
    /** Gun id -> key -> value before tuning (pack and catalog), taken at the first change of the gun. */
    private static final Map<String, Map<String, Double>> OLD = new HashMap<>();
    /** Gun id -> its data file as the pack has it. */
    private static final Map<String, JsonObject> BASE = new HashMap<>();
    /** Reset in this session: "save" takes them out of the file too. */
    private static final Set<String> RESET = new HashSet<>();
    /** "all" or a shop class -> recoil factor, "tier" -> recoil preset (none = TuneEdit.TIER); saved as RECOIL in the file. */
    private static final Map<String, Double> FACTORS = new TreeMap<>();
    private static final String RECOIL = "recoil_factors";
    private static final List<String> CLASSES = List.of("all", "rifle", "smg", "pistol", "sniper", "shotgun", "mg", "heavy");
    private static int due = -1;

    // ---------------------------------------------------------------- state

    @SubscribeEvent
    static void onStart(ServerAboutToStartEvent e) {
        TUNED.clear();
        OLD.clear();
        BASE.clear();
        RESET.clear();
        FACTORS.clear();
        due = -1;
    }

    @SubscribeEvent
    static void onTick(ServerTickEvent.Post e) {
        if (due >= 0 && e.getServer().getTickCount() >= due) {
            due = -1;
            apply(e.getServer());
        }
    }

    /** After /reload TaCZ and the shop have the pack again, without the tuning: take the new pack as the base, tune it again. */
    @SubscribeEvent
    static void onReload(OnDatapackSyncEvent e) {
        if (e.getPlayer() != null || OLD.isEmpty()) return; // a joining player gets TaCZ's messages, already tuned
        MinecraftServer server = e.getPlayerList().getServer();
        OLD.clear();
        BASE.clear();
        new ArrayList<>(TUNED.keySet()).forEach(g -> snapshot(server, g));
        due = server.getTickCount() + 5; // after mcv:load has set the kill money again
    }

    private static boolean snapshot(MinecraftServer server, String gun) {
        if (OLD.containsKey(gun)) return true;
        JsonObject file = Pack.file(gun);
        if (file == null) return false;
        Map<String, Double> old = new HashMap<>();
        for (TuneEdit.Knob k : TuneEdit.KNOBS) if (TuneEdit.inFile(k.key())) {
            Double v = TuneEdit.get(file, k.key());
            if (v != null) old.put(k.key(), v);
            if (TuneEdit.MODE_KEYS.containsKey(k.key())) for (String m : TuneEdit.modes(file)) {
                String key = TuneEdit.inMode(file, k.key(), m);
                if (!key.equals(k.key()) && TuneEdit.get(file, key) != null) old.put(key, TuneEdit.get(file, key));
            }
        }
        old.put("class", (double) CLASSES.indexOf(Shop.category(server, gun))); // -1: not in the shop
        JsonObject g = Shop.gun(Shop.catalog(server), gun);
        if (g != null) {
            old.put("price", g.get("price").getAsDouble());
            old.put("kill", g.get("kill").getAsDouble());
        }
        BASE.put(gun, file);
        OLD.put(gun, old);
        return true;
    }

    /** Value now, null = the gun does not have it. */
    static Double value(String gun, String key) {
        Double t = TUNED.getOrDefault(gun, Map.of()).get(key);
        return t != null ? t : OLD.getOrDefault(gun, Map.of()).get(key);
    }

    static void change(MinecraftServer server, String gun, String key, double v) {
        if (!snapshot(server, gun)) return;
        Map<String, Double> t = TUNED.computeIfAbsent(gun, g -> new TreeMap<>());
        if (!key.contains("@") && OLD.get(gun).get(key) == v) t.remove(key); // a mode value stays: it moves with the base value otherwise
        else t.put(key, v);
        if (t.isEmpty()) TUNED.remove(gun);
        RESET.remove(gun);
        due = server.getTickCount() + SYNC_DELAY;
    }

    /** Recoil of all guns ("all") or of a shop class; 1 = as the pack. */
    static void factor(MinecraftServer server, String key, double v) {
        Pack.guns().forEach(g -> snapshot(server, g));
        if (v == 1) FACTORS.remove(key);
        else FACTORS.put(key, v);
        due = server.getTickCount() + SYNC_DELAY;
    }

    private static int tier() { return FACTORS.getOrDefault("tier", (double) TuneEdit.TIER).intValue(); }

    /** Recoil preset for all guns, absolute against the shipped data; per-gun and class factors stay on top. */
    static void tier(MinecraftServer server, int tier) {
        Pack.guns().forEach(g -> snapshot(server, g));
        if (tier == TuneEdit.TIER) FACTORS.remove("tier");
        else FACTORS.put("tier", (double) tier);
        due = server.getTickCount() + SYNC_DELAY;
    }

    private static String tierText(int t) {
        double[] p = TuneEdit.PRESETS[t - 1];
        return "Tier " + t + ": vertical x" + TuneEdit.show(p[0]) + ", horizontal x" + TuneEdit.show(p[1]);
    }

    private static double factor(String gun) {
        int c = OLD.get(gun).get("class").intValue();
        return FACTORS.getOrDefault("all", 1.0) * (c > 0 ? FACTORS.getOrDefault(CLASSES.get(c), 1.0) : 1);
    }

    static void reset(MinecraftServer server, String gun) {
        TUNED.remove(gun);
        RESET.add(gun);
        if (OLD.containsKey(gun)) due = server.getTickCount() + SYNC_DELAY;
    }

    /** The data file with the tuned values. */
    private static JsonObject tunedFile(String gun) {
        JsonObject d = BASE.get(gun).deepCopy();
        double[] p = TuneEdit.PRESETS[tier() - 1];
        TuneEdit.apply(d, TUNED.getOrDefault(gun, Map.of()), factor(gun) * p[0], factor(gun) * p[1]);
        return d;
    }

    /** Every gun touched in this session gets its tuned values, or its old ones back. */
    private static void apply(MinecraftServer server) {
        Map<String, JsonObject> files = new HashMap<>();
        BASE.keySet().forEach(g -> files.put(g, tunedFile(g)));
        try {
            Pack.apply(server, files);
        } catch (Exception ex) { // reflection on TaCZ: a new TaCZ version may have other names
            LOG.error("mcvfog: tuning guns failed", ex);
            server.getPlayerList().broadcastSystemMessage(Component.literal("[Tune] failed, see the log: " + ex).withStyle(ChatFormatting.RED), false);
        }
        JsonObject cat = Shop.catalog(server);
        CompoundTag storage = server.getCommandStorage().get(SHOP), reward = storage.getCompound("reward");
        for (String gun : OLD.keySet()) {
            JsonObject g = Shop.gun(cat, gun);
            if (g == null || value(gun, "price") == null) continue;
            g.addProperty("price", (int) Math.round(value(gun, "price")));
            g.addProperty("kill", (int) Math.round(value(gun, "kill")));
            reward.putInt(gun, (int) Math.round(value(gun, "kill")));
        }
        storage.put("reward", reward);
        server.getCommandStorage().set(SHOP, storage);
    }

    // ---------------------------------------------------------------- numbers for the menu

    private static int sniper(MinecraftServer server, String gun) {
        JsonObject g = Shop.gun(Shop.catalog(server), gun);
        return g != null && g.get("cat").getAsString().equals("sniper") ? g.get("tier").getAsInt() : 0;
    }

    private static float damage(JsonObject d, String mode, boolean head) {
        return (float) (TuneEdit.get(d, TuneEdit.inMode(d, "damage", mode)) * (head ? TuneEdit.get(d, TuneEdit.inMode(d, "head", mode)) : 1));
    }

    /** "7 / 9 / 11 / 14 / 18" */
    private static String hits(JsonObject d, String mode, boolean head, int sniper) {
        StringBuilder s = new StringBuilder();
        for (int x : DummyMeter.kills(damage(d, mode, head), head, sniper, false)) s.append(s.isEmpty() ? "" : " / ").append(x);
        return s.toString();
    }

    /** Body hits on the free armor, trigger held, fire rate plus pump or bolt time: what tools/guns/dps_table.py calls DPS. */
    private static double bodyDps(JsonObject d, String mode, int sniper) {
        Double bolt = TuneEdit.get(d, "bolt");
        return damage(d, mode, false) * (sniper > 0 ? 1 : DummyMeter.FREE) / (TuneEdit.gap(d, mode) + (bolt == null ? 0 : bolt));
    }

    /** "72 DPS, kill in 0.55 s" */
    private static String dps(JsonObject d, String mode, int sniper) {
        Double bolt = TuneEdit.get(d, "bolt");
        double gap = TuneEdit.gap(d, mode) + (bolt == null ? 0 : bolt);
        int body = DummyMeter.kills(damage(d, mode, false), false, sniper, false)[0];
        return String.format(Locale.ROOT, "%.0f body DPS, kill in %.2f s", bodyDps(d, mode, sniper), (body - 1) * gap);
    }

    /** The table DPS of a gun in a fire mode as loaded now (tuned), for the range readout; -1 = unknown. */
    static double tableDps(MinecraftServer server, String gun, String mode) {
        JsonObject d = Pack.file(gun);
        return d == null || TuneEdit.get(d, "damage") == null ? -1 : bodyDps(d, mode, sniper(server, gun));
    }

    private static List<String> summary(MinecraftServer server, String gun, String mode) {
        JsonObject now = tunedFile(gun), was = BASE.get(gun);
        int sniper = sniper(server, gun);
        List<String> out = new ArrayList<>();
        out.add("§7" + String.join(" / ", LEVELS));
        for (boolean head : new boolean[]{false, true}) {
            String a = hits(now, mode, head, sniper), b = hits(was, mode, head, sniper);
            out.add((head ? "§fHead hits: " : "§fBody hits: ") + (a.equals(b) ? a : "§e" + a + " §8(was " + b + ")"));
        }
        String a = dps(now, mode, sniper), b = dps(was, mode, sniper);
        out.add("§6" + a + (a.equals(b) ? "" : " §8(was " + b + ")"));
        if (factor(gun) != 1) out.add("§eRecoil x" + TuneEdit.show(factor(gun)) + " for all guns or the class");
        if (tier() != TuneEdit.TIER) out.add("§eRecoil preset " + tierText(tier()));
        if (TUNED.containsKey(gun) || factor(gun) != 1 || tier() != TuneEdit.TIER) out.add("§eTuned until the server stops, unless saved");
        return out;
    }

    // ---------------------------------------------------------------- commands

    static LiteralArgumentBuilder<CommandSourceStack> command() {
        return Commands.literal("tune").requires(s -> s.hasPermission(2) && ModList.get().isLoaded("tacz"))
                .executes(ctx -> {
                    ServerPlayer p = ctx.getSource().getPlayerOrException();
                    IGun gun = IGun.getIGunOrNull(p.getMainHandItem());
                    if (gun == null) return fail(ctx, "Hold a gun, or /mcv tune <gun>");
                    return open(ctx, p, gun.getGunId(p.getMainHandItem()).toString());
                })
                .then(Commands.literal("preset").executes(ctx -> say(ctx, Component.literal(tierText(tier()))))
                        .then(Commands.argument("tier", IntegerArgumentType.integer(1, TuneEdit.PRESETS.length)).executes(ctx -> {
                            int t = IntegerArgumentType.getInteger(ctx, "tier");
                            tier(ctx.getSource().getServer(), t);
                            return say(ctx, Component.literal("Recoil " + tierText(t)).withStyle(ChatFormatting.GRAY));
                        })))
                .then(Commands.literal("recoil").executes(ctx -> say(ctx, Component.literal("Recoil factors: " + (FACTORS.isEmpty() ? "none" : FACTORS.toString()))))
                        .then(Commands.argument("class", StringArgumentType.word()).suggests((c, b) -> SharedSuggestionProvider.suggest(CLASSES, b))
                                .then(Commands.argument("factor", DoubleArgumentType.doubleArg(0, 10)).executes(ctx -> {
                                    String c = StringArgumentType.getString(ctx, "class");
                                    if (!CLASSES.contains(c)) return fail(ctx, "Class: " + String.join(", ", CLASSES));
                                    factor(ctx.getSource().getServer(), c, TuneEdit.round(DoubleArgumentType.getDouble(ctx, "factor"), 3));
                                    return say(ctx, Component.literal("Recoil " + c + " x" + TuneEdit.show(DoubleArgumentType.getDouble(ctx, "factor"))
                                            + " on top of the gun's own").withStyle(ChatFormatting.GRAY));
                                }))))
                .then(Commands.literal("list").executes(ctx -> {
                    if (TUNED.isEmpty() && FACTORS.isEmpty()) return say(ctx, Component.literal("Nothing tuned"));
                    if (!FACTORS.isEmpty()) say(ctx, Component.literal("Recoil factors: " + FACTORS));
                    TUNED.forEach((gun, t) -> {
                        List<String> parts = new ArrayList<>();
                        t.forEach((k, v) -> parts.add(TuneEdit.knob(k).name() + (k.contains("@") ? " (" + k.substring(k.indexOf('@') + 1) + ")" : "") + " "
                                + (OLD.get(gun).containsKey(k) ? TuneEdit.show(OLD.get(gun).get(k)) : "?") + " -> " + TuneEdit.show(v)));
                        say(ctx, Shop.name(Shop.iconStack(gun)).append(Component.literal(": " + String.join(", ", parts)).withStyle(ChatFormatting.GRAY)));
                    });
                    return TUNED.size();
                }))
                .then(Commands.literal("export").executes(ctx -> {
                    Map<String, Object> all = new TreeMap<>(TUNED);
                    if (!FACTORS.isEmpty()) all.put(RECOIL, FACTORS);
                    String json = new Gson().toJson(all);
                    return say(ctx, Component.literal(json).withStyle(s -> s.withColor(ChatFormatting.YELLOW)
                            .withClickEvent(new ClickEvent(ClickEvent.Action.COPY_TO_CLIPBOARD, json))
                            .withHoverEvent(new HoverEvent(HoverEvent.Action.SHOW_TEXT, Component.literal("Click to copy")))));
                }))
                .then(Commands.literal("save").executes(ctx -> save(ctx.getSource())))
                .then(Commands.literal("reset")
                        .then(Commands.literal("all").executes(ctx -> {
                            resetAll(ctx.getSource().getServer());
                            return say(ctx, Component.literal("All guns back to the pack"));
                        }))
                        .then(Commands.argument("gun", ResourceLocationArgument.id()).suggests((c, b) -> SharedSuggestionProvider.suggest(TUNED.keySet(), b)).executes(ctx -> {
                            String gun = ResourceLocationArgument.getId(ctx, "gun").toString();
                            reset(ctx.getSource().getServer(), gun);
                            return say(ctx, Component.literal(gun + " back to the pack"));
                        })))
                .then(Commands.argument("gun", ResourceLocationArgument.id()).suggests((c, b) -> SharedSuggestionProvider.suggest(Pack.guns(), b)).executes(ctx ->
                        open(ctx, ctx.getSource().getPlayerOrException(), ResourceLocationArgument.getId(ctx, "gun").toString())));
    }

    private static void resetAll(MinecraftServer server) {
        new ArrayList<>(OLD.keySet()).forEach(g -> reset(server, g));
        FACTORS.clear();
    }

    private static int open(CommandContext<CommandSourceStack> ctx, ServerPlayer p, String gun) {
        if (!snapshot(p.server, gun)) return fail(ctx, "No such gun: " + gun);
        // the fire mode of the gun in the hand, else the first one of the gun
        IGun held = IGun.getIGunOrNull(p.getMainHandItem());
        List<String> modes = TuneEdit.modes(BASE.get(gun));
        String mode = held != null && held.getGunId(p.getMainHandItem()).toString().equals(gun) ? held.getFireMode(p.getMainHandItem()).name().toLowerCase(Locale.ROOT)
                : modes.isEmpty() ? "semi" : modes.get(0);
        p.openMenu(new SimpleMenuProvider((id, inv, q) -> new Menu(id, inv, p, gun, mode), Component.literal("Tune ").append(Shop.name(Shop.iconStack(gun)))));
        return 1;
    }

    private static int say(CommandContext<CommandSourceStack> ctx, Component text) {
        ctx.getSource().sendSuccess(() -> Component.literal("[Tune] ").withStyle(ChatFormatting.GOLD).append(text), false);
        return 1;
    }

    private static int fail(CommandContext<CommandSourceStack> ctx, String text) {
        ctx.getSource().sendFailure(Component.literal(text));
        return 0;
    }

    /** config/mcv_tune.json: guns of earlier saves stay, guns reset in this session go. */
    private static int save(CommandSourceStack src) {
        Path file = src.getServer().getServerDirectory().resolve("config").resolve("mcv_tune.json");
        try {
            Map<String, Map<String, Double>> all = new TreeMap<>(); // RECOIL has the same shape
            if (Files.exists(file)) try (Reader in = Files.newBufferedReader(file)) {
                JsonParser.parseReader(in).getAsJsonObject().entrySet().forEach(e -> {
                    Map<String, Double> t = new TreeMap<>();
                    e.getValue().getAsJsonObject().entrySet().forEach(x -> t.put(x.getKey(), x.getValue().getAsDouble()));
                    all.put(e.getKey(), t);
                });
            }
            RESET.forEach(all::remove);
            all.putAll(TUNED);
            if (FACTORS.isEmpty()) all.remove(RECOIL);
            else all.put(RECOIL, new TreeMap<>(FACTORS));
            int guns = all.size() - (all.containsKey(RECOIL) ? 1 : 0);
            Files.createDirectories(file.getParent());
            try (Writer out = Files.newBufferedWriter(file)) { GSON.toJson(all, out); }
            src.sendSuccess(() -> Component.literal("[Tune] ").withStyle(ChatFormatting.GOLD).append(Component.literal(guns + " guns" + (all.containsKey(RECOIL) ? " and the recoil factors" : "") + " saved to " + file
                    + ". Into the gun pack: python tools/guns/overrides.py --take-tuned <that file>").withStyle(ChatFormatting.GRAY)), true);
            return Math.max(1, guns);
        } catch (Exception ex) {
            src.sendFailure(Component.literal("Save failed: " + ex.getMessage()));
            return 0;
        }
    }

    // ---------------------------------------------------------------- menu

    private static final class Menu extends ChestMenu {
        private static final int SIZE = 54, GUN = 4, MODE = 6, RESET_GUN = 45, SAVE = 49, RESET_ALL = 53, ALL = 37, CLASS = 43, PRESET = 38;
        private static final int[] SLOTS = {10, 11, 12, 13, 14, 15, 16, 19, 20, 21, 22, 23, 24, 25, 28, 29, 30, 31, 32, 33, 34};

        private interface Click { void run(boolean right, boolean shift); }

        private final ServerPlayer player;
        private final String gun;
        private String mode;
        private final Click[] actions = new Click[SIZE];

        Menu(int id, Inventory inv, ServerPlayer player, String gun, String mode) {
            super(MenuType.GENERIC_9x6, id, inv, new SimpleContainer(SIZE), 6);
            this.player = player;
            this.gun = gun;
            this.mode = mode;
            render();
        }

        @Override public boolean stillValid(Player p) { return player.hasPermissions(2); }

        @Override public ItemStack quickMoveStack(Player p, int index) { return ItemStack.EMPTY; }

        @Override public void clicked(int slot, int button, ClickType type, Player p) {
            if ((type == ClickType.PICKUP || type == ClickType.QUICK_MOVE) && slot >= 0 && slot < SIZE && stillValid(p) && actions[slot] != null) {
                actions[slot].run(button == 1, type == ClickType.QUICK_MOVE);
                render();
            }
            sendAllDataToRemote(); // the client predicted a vanilla click, put everything back
        }

        private void render() {
            for (int i = 0; i < SIZE; i++) {
                getContainer().setItem(i, ItemStack.EMPTY);
                actions[i] = null;
            }
            MinecraftServer server = player.server;
            if (!snapshot(server, gun)) return; // after a /reload without this gun
            ItemStack icon = Shop.iconStack(gun);
            Kit.describe(icon, Shop.name(icon).getString(), ChatFormatting.GOLD, summary(server, gun, mode).toArray(String[]::new));
            put(GUN, icon, TUNED.containsKey(gun), null);
            JsonObject file = tunedFile(gun), base = BASE.get(gun);
            List<String> modes = TuneEdit.modes(base);
            if (modes.size() > 1) {
                ItemStack m = Shop.iconStack("minecraft:comparator");
                Kit.describe(m, "Fire mode: " + mode, ChatFormatting.AQUA, "§7Damage, headshot and fire rate of this mode", "§7Click: next mode");
                put(MODE, m, false, (right, shift) -> mode = modes.get((modes.indexOf(mode) + 1) % modes.size()));
            }
            for (int i = 0; i < TuneEdit.KNOBS.length; i++) {
                TuneEdit.Knob k = TuneEdit.KNOBS[i];
                String key = TuneEdit.inMode(base, k.key(), mode);
                boolean inFile = TuneEdit.inFile(key) && !TuneEdit.factor(key);
                Double now = inFile ? TuneEdit.get(file, key) : value(gun, key), was = inFile ? TuneEdit.get(base, key) : OLD.get(gun).get(key);
                if (now == null) {
                    ItemStack s = Shop.iconStack("minecraft:gray_dye");
                    Kit.describe(s, k.name(), ChatFormatting.DARK_GRAY, "This gun has none");
                    put(SLOTS[i], s, false, null);
                    continue;
                }
                boolean changed = Math.abs(now - was) > 1e-9;
                List<String> lore = new ArrayList<>();
                lore.add(changed ? "§8Pack: " + TuneEdit.show(was) : "§8As in the pack");
                if (TuneEdit.factor(key)) lore.add("§7First kick now " + TuneEdit.kick(file, key) + "°, pack " + TuneEdit.kick(base, key) + "°");
                if (key.contains("@")) lore.add("§7Only in " + mode);
                else if (TuneEdit.MODE_KEYS.containsKey(key) && modes.size() > 1) lore.add("§7All fire modes");
                lore.add("§7Left +" + TuneEdit.show(k.step()) + ", right -" + TuneEdit.show(k.step()) + ", shift: " + TuneEdit.show(k.big()));
                ItemStack s = Shop.iconStack(k.icon());
                Kit.describe(s, k.name() + ": " + TuneEdit.show(now), changed ? ChatFormatting.YELLOW : ChatFormatting.WHITE, lore.toArray(String[]::new));
                put(SLOTS[i], s, changed, (right, shift) -> change(server, gun, key, TuneEdit.step(k, now, right ? -1 : 1, shift)));
            }
            int c = OLD.get(gun).get("class").intValue();
            for (int t = 1; t <= TuneEdit.PRESETS.length; t++) {
                int tier = t;
                ItemStack b = Shop.iconStack(tier == tier() ? "minecraft:lime_dye" : "minecraft:gray_dye");
                Kit.describe(b, "Recoil preset " + tier + (tier == TuneEdit.TIER ? " (as shipped)" : ""), tier == tier() ? ChatFormatting.GREEN : ChatFormatting.WHITE,
                        "§7Vertical x" + TuneEdit.show(TuneEdit.PRESETS[tier - 1][0]) + ", horizontal x" + TuneEdit.show(TuneEdit.PRESETS[tier - 1][1]), "§7All guns");
                put(PRESET + tier - 1, b, tier == tier(), (right, shift) -> tier(server, tier));
            }
            factorKnob(server, ALL, "all", "Recoil, all guns");
            if (c > 0) factorKnob(server, CLASS, CLASSES.get(c), "Recoil, all " + CLASSES.get(c) + " guns");
            ItemStack r = Shop.iconStack("minecraft:barrier");
            Kit.describe(r, "Reset this gun", ChatFormatting.RED, "§7Back to the pack");
            put(RESET_GUN, r, false, (right, shift) -> reset(server, gun));
            ItemStack s = Shop.iconStack("minecraft:writable_book");
            Kit.describe(s, "Save", ChatFormatting.GREEN, "§7All tuned guns to config/mcv_tune.json", "§7Unsaved tuning ends when the server stops");
            put(SAVE, s, false, (right, shift) -> save(player.createCommandSourceStack()));
            ItemStack a = Shop.iconStack("minecraft:tnt");
            Kit.describe(a, "Reset all guns", ChatFormatting.RED, "§7Shift + click");
            put(RESET_ALL, a, false, (right, shift) -> {
                if (shift) resetAll(server);
            });
        }

        private void factorKnob(MinecraftServer server, int slot, String key, String name) {
            double now = FACTORS.getOrDefault(key, 1.0);
            ItemStack s = Shop.iconStack("minecraft:observer");
            Kit.describe(s, name + ": x" + TuneEdit.show(now), now != 1 ? ChatFormatting.YELLOW : ChatFormatting.WHITE,
                    "§7Factor on top of each gun's own recoil", "§7Left +0.1, right -0.1, shift: 0.5");
            put(slot, s, now != 1, (right, shift) -> factor(server, key, TuneEdit.round(Math.max(0, Math.min(10, now + (right ? -1 : 1) * (shift ? 0.5 : 0.1))), 3)));
        }

        private void put(int slot, ItemStack s, boolean glow, Click action) {
            s.set(DataComponents.ENCHANTMENT_GLINT_OVERRIDE, glow);
            s.set(DataComponents.HIDE_ADDITIONAL_TOOLTIP, Unit.INSTANCE);
            getContainer().setItem(slot, s);
            actions[slot] = action;
        }
    }

    // ---------------------------------------------------------------- TaCZ

    /** Own class: only loaded when TaCZ is installed. Its managers have no setters: reflection on its field names (TaCZ 1.2.0). */
    private static final class Pack {
        static List<String> guns() {
            CommonAssetsManager m = CommonAssetsManager.getInstance();
            List<String> out = new ArrayList<>();
            if (m != null) m.getAllGuns().forEach(e -> out.add(e.getKey().toString()));
            return out;
        }

        /** The data file of a gun as TaCZ loaded it, null = no such gun. */
        static JsonObject file(String gun) {
            CommonAssetsManager m = CommonAssetsManager.getInstance();
            ResourceLocation id = ResourceLocation.tryParse(gun);
            CommonGunIndex index = m == null || id == null ? null : m.getGunIndex(id);
            if (index == null) return null;
            String json = m.getNetworkCache().get(DataType.GUN_DATA).get(index.getPojo().getData());
            return json == null ? null : JsonParser.parseString(json).getAsJsonObject();
        }

        @SuppressWarnings("unchecked")
        static void apply(MinecraftServer server, Map<String, JsonObject> files) throws ReflectiveOperationException {
            CommonAssetsManager m = CommonAssetsManager.getInstance();
            if (m == null || files.isEmpty()) return;
            CommonDataManager<GunData> data = (CommonDataManager<GunData>) field(CommonAssetsManager.class, "gunData").get(m);
            Map<ResourceLocation, String> cache = new LinkedHashMap<>(data.getNetworkCache());
            for (var f : files.entrySet()) {
                CommonGunIndex index = m.getGunIndex(ResourceLocation.parse(f.getKey()));
                if (index == null) continue;
                ResourceLocation id = index.getPojo().getData();
                GunData parsed = CommonAssetsManager.GSON.fromJson(f.getValue(), GunData.class); // as GunDataManager.parseJson
                GunDataManager.initExclusiveAttachmentModifiers(parsed, f.getValue());
                data.getAllData().put(id, parsed);
                cache.put(id, f.getValue().toString());
            }
            field(CommonDataManager.class, "networkCache").set(data, ImmutableMap.copyOf(cache));
            for (var e : m.getAllGuns()) // the index keeps its data and the script parameters (pump time): a new index
                if (files.containsKey(e.getKey().toString())) e.setValue(CommonGunIndex.getInstance(e.getValue().getPojo()));
            // what TaCZ sends after a /reload, and from now on to everyone who joins
            // ponytail: the whole pack (a few 100 kB) per sync, and each client reloads its gun index; fine for a few clicks a second
            List<ServerMessageSyncGunPack> sync = ServerMessageSyncGunPack.createMessages(m.getNetworkCache());
            field(CommonAssetsManager.class, "networkSyncMessages").set(m, sync);
            for (ServerPlayer p : server.getPlayerList().getPlayers()) sync.forEach(msg -> PacketDistributor.sendToPlayer(p, msg));
            // cached damage, rpm and spread of everybody with a gun in the hand: players and armed dummies
            server.getAllLevels().forEach(level -> level.getAllEntities().forEach(x -> {
                if (x instanceof LivingEntity l && IGun.getIGunOrNull(l.getMainHandItem()) != null) AttachmentPropertyManager.postChangeEvent(l, l.getMainHandItem());
            }));
        }

        private static Field field(Class<?> c, String name) throws NoSuchFieldException {
            Field f = c.getDeclaredField(name);
            f.setAccessible(true);
            return f;
        }
    }

    private Tune() {}
}
