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
import io.netty.buffer.ByteBuf;
import net.minecraft.ChatFormatting;
import net.minecraft.network.codec.ByteBufCodecs;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.neoforged.neoforge.network.registration.PayloadRegistrar;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.commands.Commands;
import net.minecraft.commands.SharedSuggestionProvider;
import net.minecraft.commands.arguments.EntityArgument;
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
import net.neoforged.neoforge.event.server.ServerStartedEvent;
import net.minecraft.world.level.storage.LevelResource;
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

    /**
     * Everything the tuner changes, five times: gun id -> key -> tuned value, "all"/class -> recoil factor on the gun data,
     * and the lobby-wide recoil (vertical, horizontal) and damage factors that are applied per player (RecoilLevel).
     * Preset TIER (2) as shipped is the pack: nothing tuned, all factors 1.
     */
    static final class Preset {
        final Map<String, Map<String, Double>> tuned = new TreeMap<>();
        final Map<String, Double> factors = new TreeMap<>();
        double pitch = 1, yaw = 1, damage = 1;
    }

    private static final Preset[] PRESETS = new Preset[TuneEdit.PRESETS.length];
    /** Preset of the lobby (gun data, shop, everybody without an own choice) and the one the tuner changes; 1-5. */
    private static int active, edit;
    /** The edited preset's maps (point()). */
    private static Map<String, Map<String, Double>> TUNED;
    private static Map<String, Double> FACTORS;
    /** Gun id -> key -> value before tuning (pack and catalog), taken at the first change of the gun. */
    private static final Map<String, Map<String, Double>> OLD = new HashMap<>();
    /** Gun id -> its data file as the pack has it. */
    private static final Map<String, JsonObject> BASE = new HashMap<>();
    /** Reset in this session: "save" takes them out of the file too. */
    private static final Set<String> RESET = new HashSet<>();
    private static final String RECOIL = "recoil_factors", STORE = "mcv_presets.json";
    private static final List<String> CLASSES = List.of("all", "rifle", "smg", "pistol", "sniper", "shotgun", "mg", "heavy");
    /** Guns whose data changed since the last sync: only these are parsed and sent. */
    private static final Set<String> DIRTY = new HashSet<>();
    private static int due = -1;
    /** Self-check, shown by /mcv tune test: guns sent, guns whose loaded file differs from the tuned one, refused guns. */
    private static int sent, differ, refused;

    static { defaults(); }

    private static void defaults() {
        for (int i = 0; i < PRESETS.length; i++) {
            PRESETS[i] = new Preset();
            PRESETS[i].pitch = TuneEdit.PRESETS[i][0];
            PRESETS[i].yaw = TuneEdit.PRESETS[i][1];
        }
        active = edit = TuneEdit.TIER;
        point();
    }

    private static void point() {
        TUNED = PRESETS[edit - 1].tuned;
        FACTORS = PRESETS[edit - 1].factors;
    }

    static Preset preset(int n) { return PRESETS[n - 1]; }

    static int active() { return active; }

    static int edit() { return edit; }

    static String presetText(int n) {
        Preset p = PRESETS[n - 1];
        return "Preset " + n + " (" + TuneEdit.LEVELS[n - 1] + "): recoil x" + TuneEdit.show(p.pitch) + " / x" + TuneEdit.show(p.yaw)
                + ", damage x" + TuneEdit.show(p.damage) + ", " + p.tuned.size() + " guns tuned";
    }

    // ---------------------------------------------------------------- state

    @SubscribeEvent
    static void onStart(ServerAboutToStartEvent e) {
        defaults();
        OLD.clear();
        BASE.clear();
        RESET.clear();
        DIRTY.clear();
        due = -1;
        sent = differ = refused = 0;
    }

    /** The presets of this world, kept over restarts; the active one goes on the guns at once. */
    @SubscribeEvent
    static void onStarted(ServerStartedEvent e) {
        MinecraftServer server = e.getServer();
        Path file = server.getWorldPath(LevelResource.ROOT).resolve(STORE);
        if (!Files.exists(file) || !ModList.get().isLoaded("tacz")) return;
        try (Reader in = Files.newBufferedReader(file)) {
            JsonObject o = JsonParser.parseReader(in).getAsJsonObject();
            var list = o.getAsJsonArray("presets");
            for (int i = 0; i < Math.min(list.size(), PRESETS.length); i++) PRESETS[i] = GSON.fromJson(list.get(i), Preset.class);
            active = Math.clamp(o.get("active").getAsInt(), 1, PRESETS.length);
            edit = Math.clamp(o.get("edit").getAsInt(), 1, PRESETS.length);
            point();
        } catch (Exception ex) {
            LOG.error("mcvfog: cannot read {}", file, ex);
            return;
        }
        Preset a = PRESETS[active - 1];
        if (!a.factors.isEmpty()) Pack.guns().forEach(g -> snapshot(server, g));
        a.tuned.keySet().forEach(g -> snapshot(server, g));
        DIRTY.addAll(a.factors.isEmpty() ? a.tuned.keySet() : BASE.keySet());
        apply(server);
    }

    private static void store(MinecraftServer server) {
        Path file = server.getWorldPath(LevelResource.ROOT).resolve(STORE);
        Map<String, Object> o = new LinkedHashMap<>();
        o.put("active", active);
        o.put("edit", edit);
        o.put("presets", PRESETS);
        try (Writer out = Files.newBufferedWriter(file)) {
            GSON.toJson(o, out);
        } catch (Exception ex) {
            LOG.error("mcvfog: cannot write {}", file, ex);
        }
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
        Preset a = PRESETS[active - 1];
        new ArrayList<>(a.tuned.keySet()).forEach(g -> snapshot(server, g));
        if (!a.factors.isEmpty()) Pack.guns().forEach(g -> snapshot(server, g));
        DIRTY.addAll(a.factors.isEmpty() ? a.tuned.keySet() : BASE.keySet());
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

    /** Value in a preset, null = the gun does not have it. */
    static Double value(int preset, String gun, String key) {
        Double t = PRESETS[preset - 1].tuned.getOrDefault(gun, Map.of()).get(key);
        return t != null ? t : OLD.getOrDefault(gun, Map.of()).get(key);
    }

    /** Value in the game now (active preset). */
    static Double value(String gun, String key) { return value(active, gun, key); }

    /** Into the edited preset. null = done; else why TaCZ would refuse the gun with this value, and nothing changes. */
    static String change(MinecraftServer server, String gun, String key, double v) {
        if (!snapshot(server, gun)) return "No such gun: " + gun;
        Map<String, Double> t = new TreeMap<>(TUNED.getOrDefault(gun, Map.of()));
        if (!key.contains("@") && OLD.get(gun).get(key) == v) t.remove(key); // a mode value stays: it moves with the base value otherwise
        else t.put(key, v);
        String bad = TuneEdit.badRecoil(tunedFile(gun, t, PRESETS[edit - 1]));
        if (bad != null) return bad;
        if (t.isEmpty()) TUNED.remove(gun);
        else TUNED.put(gun, t);
        RESET.remove(gun);
        edited(server, gun);
        return null;
    }

    /** The edited preset changed for this gun: on the guns at once when it is the active one, kept in the world in any case. */
    private static void edited(MinecraftServer server, String gun) {
        if (edit == active) DIRTY.add(gun);
        due = server.getTickCount() + SYNC_DELAY; // apply() also stores
    }

    /** Recoil of all guns ("all") or of a shop class in the edited preset; 1 = as the pack. Scales both ends alike. */
    static void factor(MinecraftServer server, String key, double v) {
        Pack.guns().forEach(g -> snapshot(server, g));
        if (v == 1) FACTORS.remove(key);
        else FACTORS.put(key, v);
        int c = CLASSES.indexOf(key);
        BASE.keySet().forEach(g -> { if (c == 0 || OLD.get(g).get("class").intValue() == c) edited(server, g); });
    }

    private static double factor(String gun) { return factor(gun, PRESETS[edit - 1]); }

    private static double factor(String gun, Preset p) {
        int c = OLD.get(gun).get("class").intValue();
        return p.factors.getOrDefault("all", 1.0) * (c > 0 ? p.factors.getOrDefault(CLASSES.get(c), 1.0) : 1);
    }

    /** Only this gun of the edited preset back to the pack. */
    static void reset(MinecraftServer server, String gun) {
        TUNED.remove(gun);
        RESET.add(gun);
        if (OLD.containsKey(gun)) edited(server, gun);
    }

    /** The lobby plays this preset from now on: its gun values, its recoil and damage for everybody without an own choice. */
    static void active(MinecraftServer server, int n) {
        Preset from = PRESETS[active - 1], to = PRESETS[n - 1];
        active = n;
        if (!from.factors.isEmpty() || !to.factors.isEmpty()) Pack.guns().forEach(g -> snapshot(server, g));
        to.tuned.keySet().forEach(g -> snapshot(server, g));
        if (!from.factors.isEmpty() || !to.factors.isEmpty()) DIRTY.addAll(BASE.keySet());
        DIRTY.addAll(from.tuned.keySet());
        DIRTY.addAll(to.tuned.keySet());
        due = server.getTickCount() + 1; // apply() stores
        RecoilLevel.sendAll(server);
    }

    /** The tuner and the knobs of the settings change this preset; nothing changes in the game unless it is the active one. */
    static void edit(MinecraftServer server, int n) {
        edit = n;
        point();
        store(server);
    }

    /** Lobby-wide factors of a preset: "pitch", "yaw" or "damage". */
    static void global(MinecraftServer server, int n, String what, double v) {
        Preset p = PRESETS[n - 1];
        double x = TuneEdit.round(Math.clamp(v, 0, 10), 3);
        switch (what) {
            case "pitch" -> p.pitch = x;
            case "yaw" -> p.yaw = x;
            default -> p.damage = x;
        }
        store(server);
        RecoilLevel.sendAll(server);
    }

    /** The data file with the values of the active preset. */
    private static JsonObject tunedFile(String gun) { return tunedFile(gun, active); }

    private static JsonObject tunedFile(String gun, int preset) {
        Preset p = PRESETS[preset - 1];
        return tunedFile(gun, p.tuned.getOrDefault(gun, Map.of()), p);
    }

    private static JsonObject tunedFile(String gun, Map<String, Double> tune, Preset p) {
        JsonObject d = BASE.get(gun).deepCopy();
        TuneEdit.apply(d, tune, factor(gun, p));
        return d;
    }

    /** The guns changed since the last sync get their tuned values, or their old ones back. */
    private static void apply(MinecraftServer server) {
        store(server);
        Map<String, JsonObject> files = new HashMap<>();
        DIRTY.forEach(g -> { if (BASE.containsKey(g)) files.put(g, tunedFile(g)); });
        DIRTY.clear();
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

    // ---------------------------------------------------------------- counter weapon

    /** {partner id, null} or {null, why there is none}: same class and tier on the other team, nearest price. */
    static String[] partner(MinecraftServer server, String gun) {
        JsonObject cat = Shop.catalog(server), me = Shop.gun(cat, gun);
        if (me == null) return new String[]{null, "Not in the shop"};
        String side = me.get("side").getAsString(), other = side.equals("CT") ? "T" : "CT";
        List<JsonObject> found = new ArrayList<>();
        for (var e : cat.getAsJsonArray("guns")) {
            JsonObject g = e.getAsJsonObject();
            if (!g.get("side").getAsString().equals(other)) continue;
            if (g.get("id").getAsString().equals(gun)) return new String[]{null, "Sold to both teams"};
            if (g.get("cat").equals(me.get("cat")) && g.get("tier").equals(me.get("tier"))) found.add(g);
        }
        if (found.isEmpty()) return new String[]{null, "No " + other + " gun of this class and tier"};
        int price = me.get("price").getAsInt();
        found.sort(java.util.Comparator.comparingInt(g -> Math.abs(g.get("price").getAsInt() - price)));
        if (found.size() > 1 && Math.abs(found.get(1).get("price").getAsInt() - price) == Math.abs(found.get(0).get("price").getAsInt() - price)) {
            List<String> names = new ArrayList<>();
            found.forEach(g -> names.add(Shop.name(Shop.iconStack(g.get("id").getAsString())).getString()));
            return new String[]{null, "Several: " + String.join(", ", names)};
        }
        return new String[]{found.get(0).get("id").getAsString(), null};
    }

    /**
     * The values of this gun in the edited preset onto its partner: damage, headshot, fire rate, spread, magazine, pellets,
     * falloff, bolt time and the recoil factors (each gun keeps its own kick pattern, scaled alike), per fire mode where both
     * have it. Not price, kill reward, tier or side. Returns what happened.
     */
    static String syncPartner(MinecraftServer server, String gun) {
        String[] p = partner(server, gun);
        if (p[0] == null) return p[1];
        if (!snapshot(server, gun) || !snapshot(server, p[0])) return "Not loaded";
        int n = 0;
        List<String> bad = new ArrayList<>();
        for (String key : OLD.get(gun).keySet()) {
            if (key.equals("class") || key.equals("price") || key.equals("kill") || !OLD.get(p[0]).containsKey(key)) continue;
            String why = change(server, p[0], key, value(edit, gun, key));
            if (why == null) n++;
            else bad.add(why);
        }
        String name = Shop.name(Shop.iconStack(p[0])).getString();
        return n + " values copied to " + name + (bad.isEmpty() ? "" : ", refused: " + String.join("; ", bad));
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
        JsonObject now = tunedFile(gun, edit), was = BASE.get(gun);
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
        out.add("§7Editing preset " + edit + (edit == active ? " (active)" : ", active: " + active));
        out.add("§7" + RecoilLevel.ORDER);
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
                .then(Commands.literal("test").executes(ctx -> test(ctx, ctx.getSource().getPlayerOrException())))
                // presets: active = the game plays it, edit = the tuner changes it (also MCV Settings)
                .then(Commands.literal("preset").executes(Tune::presets)
                        .then(Commands.literal("active").then(Commands.argument("n", IntegerArgumentType.integer(1, TuneEdit.PRESETS.length)).executes(ctx -> {
                            active(ctx.getSource().getServer(), IntegerArgumentType.getInteger(ctx, "n"));
                            return presets(ctx);
                        })))
                        .then(Commands.literal("edit").then(Commands.argument("n", IntegerArgumentType.integer(1, TuneEdit.PRESETS.length)).executes(ctx -> {
                            edit(ctx.getSource().getServer(), IntegerArgumentType.getInteger(ctx, "n"));
                            return presets(ctx);
                        })))
                        .then(Commands.argument("n", IntegerArgumentType.integer(1, TuneEdit.PRESETS.length)).executes(ctx -> {
                                    active(ctx.getSource().getServer(), IntegerArgumentType.getInteger(ctx, "n"));
                                    return presets(ctx);
                                })
                                .then(Commands.literal("recoil").then(Commands.argument("vertical", DoubleArgumentType.doubleArg(0, 10))
                                        .then(Commands.argument("horizontal", DoubleArgumentType.doubleArg(0, 10)).executes(ctx -> {
                                            int n = IntegerArgumentType.getInteger(ctx, "n");
                                            global(ctx.getSource().getServer(), n, "pitch", DoubleArgumentType.getDouble(ctx, "vertical"));
                                            global(ctx.getSource().getServer(), n, "yaw", DoubleArgumentType.getDouble(ctx, "horizontal"));
                                            return presets(ctx);
                                        }))))
                                .then(Commands.literal("damage").then(Commands.argument("factor", DoubleArgumentType.doubleArg(0, 10)).executes(ctx -> {
                                    global(ctx.getSource().getServer(), IntegerArgumentType.getInteger(ctx, "n"), "damage", DoubleArgumentType.getDouble(ctx, "factor"));
                                    return presets(ctx);
                                })))))
                // per player: recoil and damage preset, 0 = lobby default
                .then(Commands.literal("player").then(Commands.argument("target", EntityArgument.player())
                        .executes(ctx -> say(ctx, Component.literal(RecoilLevel.text(EntityArgument.getPlayer(ctx, "target")))))
                        .then(playerArg("recoil")).then(playerArg("damage"))))
                .then(Commands.literal("level").then(Commands.argument("level", IntegerArgumentType.integer(0, TuneEdit.PRESETS.length)).executes(ctx -> {
                    ServerPlayer p = ctx.getSource().getPlayerOrException();
                    RecoilLevel.own(p, "recoil", IntegerArgumentType.getInteger(ctx, "level"));
                    return test(ctx, p);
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

    /** Command only (/mcv tune reset all), no longer in the menu. */
    private static void resetAll(MinecraftServer server) {
        new ArrayList<>(OLD.keySet()).forEach(g -> reset(server, g));
        FACTORS.clear();
    }

    /** For one player alone: effective recoil, the self-check counters, and clickable steps. */
    private static int test(CommandContext<CommandSourceStack> ctx, ServerPlayer p) {
        IGun held = IGun.getIGunOrNull(p.getMainHandItem());
        String gun = held == null ? null : held.getGunId(p.getMainHandItem()).toString();
        int own = RecoilLevel.own(p, "recoil");
        String g = "";
        if (gun != null && snapshot(p.server, gun)) {
            Map<String, Double> t = TUNED.getOrDefault(gun, Map.of());
            g = "gun up x" + TuneEdit.show(t.getOrDefault("pitch_min", 1.0) * factor(gun)) + "-" + TuneEdit.show(t.getOrDefault("pitch_max", 1.0) * factor(gun))
                    + ", sideways x" + TuneEdit.show(t.getOrDefault("yaw_min", 1.0) * factor(gun)) + "-" + TuneEdit.show(t.getOrDefault("yaw_max", 1.0) * factor(gun)) + "; ";
        }
        say(ctx, Component.literal(g + RecoilLevel.text(p)));
        say(ctx, Component.literal("Gun syncs: " + sent + ", differing after sync: " + differ + ", refused: " + refused).withStyle(differ + refused > 0 ? ChatFormatting.RED : ChatFormatting.GRAY));
        int nextLobby = active % TuneEdit.PRESETS.length + 1, nextOwn = (own + 1) % (TuneEdit.PRESETS.length + 1);
        Component line = Component.empty()
                .append(link("[Tune]", "/mcv tune"))
                .append(gun == null ? Component.empty() : link(" [Reset this gun]", "/mcv tune reset " + gun))
                .append(link(" [Active: " + RecoilLevel.name(nextLobby) + "]", "/mcv tune preset active " + nextLobby))
                .append(link(" [My recoil: " + RecoilLevel.name(nextOwn) + "]", "/mcv tune level " + nextOwn));
        return say(ctx, line);
    }

    private static int presets(CommandContext<CommandSourceStack> ctx) {
        for (int i = 1; i <= PRESETS.length; i++)
            say(ctx, Component.literal((i == active ? "> " : "  ") + presetText(i) + (i == active ? ", active" : "") + (i == edit ? ", edited" : ""))
                    .withStyle(i == active ? ChatFormatting.GREEN : ChatFormatting.GRAY));
        return active;
    }

    private static com.mojang.brigadier.builder.LiteralArgumentBuilder<CommandSourceStack> playerArg(String what) {
        return Commands.literal(what)
                .then(Commands.literal("default").executes(ctx -> playerSet(ctx, what, 0)))
                .then(Commands.argument("preset", IntegerArgumentType.integer(0, TuneEdit.PRESETS.length))
                        .executes(ctx -> playerSet(ctx, what, IntegerArgumentType.getInteger(ctx, "preset"))));
    }

    private static int playerSet(CommandContext<CommandSourceStack> ctx, String what, int preset) throws com.mojang.brigadier.exceptions.CommandSyntaxException {
        ServerPlayer p = EntityArgument.getPlayer(ctx, "target");
        RecoilLevel.own(p, what, preset);
        return say(ctx, Component.literal(RecoilLevel.text(p)));
    }

    private static Component link(String text, String command) {
        return Component.literal(text).withStyle(s -> s.withColor(ChatFormatting.YELLOW).withClickEvent(new ClickEvent(ClickEvent.Action.RUN_COMMAND, command)));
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
        private static final int SIZE = 54, GUN = 4, MODE = 6, RESET_GUN = 53, SAVE = 49, SYNC = 45, ALL = 37, CLASS = 43, PRESET = 38;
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
            JsonObject file = tunedFile(gun, edit), base = BASE.get(gun);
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
                Double now = inFile ? TuneEdit.get(file, key) : value(edit, gun, key), was = inFile ? TuneEdit.get(base, key) : OLD.get(gun).get(key);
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
                put(SLOTS[i], s, changed, (right, shift) -> {
                    String bad = change(server, gun, key, TuneEdit.step(k, now, right ? -1 : 1, shift));
                    if (bad != null) player.displayClientMessage(Component.literal(bad).withStyle(ChatFormatting.RED), true);
                });
            }
            int c = OLD.get(gun).get("class").intValue();
            presetKnob(server, PRESET, true);
            presetKnob(server, PRESET + 1, false);
            globalKnob(server, PRESET + 2, "pitch", "Recoil up", "minecraft:piston");
            globalKnob(server, PRESET + 3, "yaw", "Recoil sideways", "minecraft:oak_trapdoor");
            globalKnob(server, PRESET + 4, "damage", "Damage", "minecraft:iron_sword");
            factorKnob(server, ALL, "all", "Recoil, all guns");
            if (c > 0) factorKnob(server, CLASS, CLASSES.get(c), "Recoil, all " + CLASSES.get(c) + " guns");
            String[] partner = partner(server, gun);
            ItemStack x = Shop.iconStack(partner[0] != null ? partner[0] : "minecraft:gray_dye");
            if (partner[0] != null) Kit.describe(x, "Sync with " + Shop.name(Shop.iconStack(partner[0])).getString(), ChatFormatting.AQUA,
                    "§7Counter weapon of the other team", "§7Copies damage, headshot, fire rate, spread,", "§7magazine, pellets, falloff, bolt and recoil factors",
                    "§7Not price, kill reward, tier or side", "§eShift + click");
            else Kit.describe(x, "Sync with counter weapon", ChatFormatting.DARK_GRAY, "§c" + partner[1]);
            put(SYNC, x, false, (right, shift) -> {
                if (partner[0] != null && shift) player.displayClientMessage(Component.literal(syncPartner(server, gun)).withStyle(ChatFormatting.AQUA), false);
            });
            ItemStack r = Shop.iconStack("minecraft:tnt");
            Kit.describe(r, "Reset this gun", ChatFormatting.RED, "§7Only this gun back to the pack, in preset " + edit);
            put(RESET_GUN, r, false, (right, shift) -> reset(server, gun));
            ItemStack s = Shop.iconStack("minecraft:writable_book");
            Kit.describe(s, "Save", ChatFormatting.GREEN, "§7Tuned guns of preset " + edit + " to config/mcv_tune.json", "§7For the gun pack; presets stay in the world anyway");
            put(SAVE, s, false, (right, shift) -> save(player.createCommandSourceStack()));
        }

        /** Active preset (the game plays it) or edited preset (this menu changes it): click next, right click back. */
        private void presetKnob(MinecraftServer server, int slot, boolean isActive) {
            int is = isActive ? active : edit, n = PRESETS.length;
            String[] lore = new String[n + 2];
            for (int i = 1; i <= n; i++) lore[i - 1] = (i == is ? "§a> " : "§7") + presetText(i);
            lore[n] = isActive ? "§7The game plays it now" : "§7This menu changes it; the game only if it is active";
            lore[n + 1] = "§eClick: next, right click: back";
            ItemStack b = Shop.iconStack(isActive ? "minecraft:target" : "minecraft:writable_book");
            Kit.describe(b, (isActive ? "Active preset: " : "Editing preset: ") + is, isActive ? ChatFormatting.GREEN : ChatFormatting.YELLOW, lore);
            put(slot, b, isActive, (right, shift) -> {
                int to = Math.floorMod(is - 1 + (right ? -1 : 1), n) + 1;
                if (isActive) active(server, to); else edit(server, to);
            });
        }

        /** Lobby-wide factor of the edited preset, for every player who plays it. */
        private void globalKnob(MinecraftServer server, int slot, String what, String name, String icon) {
            Preset p = PRESETS[edit - 1];
            double now = what.equals("pitch") ? p.pitch : what.equals("yaw") ? p.yaw : p.damage;
            ItemStack s = Shop.iconStack(icon);
            Kit.describe(s, name + " x" + TuneEdit.show(now) + " (preset " + edit + ")", now != 1 ? ChatFormatting.YELLOW : ChatFormatting.WHITE,
                    "§7All guns, for everybody who plays preset " + edit, "§7Left +0.05, right -0.05, shift: 0.25");
            put(slot, s, now != 1, (right, shift) -> global(server, edit, what, now + (right ? -1 : 1) * (shift ? 0.25 : 0.05)));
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

    // ---------------------------------------------------------------- network

    /** One tuned gun data file for the clients. */
    record GunSync(String gun, String json) implements CustomPacketPayload {
        static final Type<GunSync> TYPE = new Type<>(McvFog.id("tune_gun"));
        static final StreamCodec<ByteBuf, GunSync> CODEC = StreamCodec.composite(
                ByteBufCodecs.STRING_UTF8, GunSync::gun, ByteBufCodecs.stringUtf8(1 << 18), GunSync::json, GunSync::new);
        @Override public Type<GunSync> type() { return TYPE; }
    }

    /** One line in McvFog.registerPayloads. TuneClient only inside the lambdas: never loaded on a dedicated server. */
    static void register(PayloadRegistrar r) {
        r.playToClient(GunSync.TYPE, GunSync.CODEC, (p, ctx) -> ctx.enqueueWork(() -> TuneClient.gun(p.gun(), p.json())))
                .playToClient(RecoilLevel.Level.TYPE, RecoilLevel.Level.CODEC, (p, ctx) -> ctx.enqueueWork(() -> RecoilLevel.set(p.pitch(), p.yaw())));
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

        /**
         * Only the given guns. Each one is checked by TaCZ's own index check before anything is kept: a gun TaCZ refuses
         * keeps its old data, the others go on (before, one refused gun left half-written data on the server and stopped
         * every later sync). Players get the changed gun files only (GunSync), never TaCZ's full pack sync: that one makes
         * every client rebuild all gun models and animations on the render thread (freeze) and draw the held gun again
         * (hands in front of the head). TaCZ's join messages are rebuilt, so who joins later gets the tuned pack.
         */
        @SuppressWarnings("unchecked")
        static void apply(MinecraftServer server, Map<String, JsonObject> files) throws ReflectiveOperationException {
            CommonAssetsManager m = CommonAssetsManager.getInstance();
            if (m == null || files.isEmpty()) return;
            CommonDataManager<GunData> data = (CommonDataManager<GunData>) field(CommonAssetsManager.class, "gunData").get(m);
            Map<ResourceLocation, String> cache = new LinkedHashMap<>(data.getNetworkCache());
            Map<String, String> ok = new LinkedHashMap<>();
            for (var e : m.getAllGuns()) {
                JsonObject f = files.get(e.getKey().toString());
                if (f == null) continue;
                ResourceLocation id = e.getValue().getPojo().getData();
                GunData was = data.getAllData().get(id);
                try {
                    String bad = TuneEdit.badRecoil(f);
                    if (bad != null) throw new IllegalArgumentException(bad);
                    GunData parsed = CommonAssetsManager.GSON.fromJson(f, GunData.class); // as GunDataManager.parseJson
                    GunDataManager.initExclusiveAttachmentModifiers(parsed, f);
                    data.getAllData().put(id, parsed);
                    // the index keeps its data and the script parameters (pump time): a new index, checked by TaCZ
                    e.setValue(CommonGunIndex.getInstance(e.getValue().getPojo()));
                } catch (RuntimeException ex) {
                    if (was != null) data.getAllData().put(id, was);
                    refused++;
                    LOG.warn("mcvfog: tuned {} refused, it keeps its data: {}", e.getKey(), ex.toString());
                    server.getPlayerList().broadcastSystemMessage(Component.literal("[Tune] " + e.getKey() + " not changed: " + ex.getMessage()).withStyle(ChatFormatting.RED), false);
                    continue;
                }
                cache.put(id, f.toString());
                ok.put(e.getKey().toString(), f.toString());
            }
            if (ok.isEmpty()) return;
            field(CommonDataManager.class, "networkCache").set(data, ImmutableMap.copyOf(cache));
            // ponytail: rebuilding the join messages compresses the whole pack (a few 100 kB) on the server thread, once per sync, not per click
            field(CommonAssetsManager.class, "networkSyncMessages").set(m, ServerMessageSyncGunPack.createMessages(m.getNetworkCache()));
            ok.forEach((gun, json) -> {
                PacketDistributor.sendToAllPlayers(new GunSync(gun, json));
                sent++;
                JsonObject now = file(gun);
                if (now == null || !now.equals(JsonParser.parseString(json))) differ++;
            });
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
