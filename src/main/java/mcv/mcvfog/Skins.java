package mcv.mcvfog;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.mojang.brigadier.arguments.StringArgumentType;
import net.minecraft.commands.Commands;
import net.minecraft.commands.SharedSuggestionProvider;
import net.minecraft.commands.arguments.EntityArgument;
import net.minecraft.core.component.DataComponents;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.network.chat.Component;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.component.CustomData;
import net.minecraft.world.level.storage.LevelResource;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.neoforge.event.RegisterCommandsEvent;
import net.neoforged.neoforge.event.entity.player.PlayerEvent;
import net.neoforged.neoforge.event.server.ServerStoppedEvent;
import net.neoforged.neoforge.event.tick.ServerTickEvent;
import net.neoforged.neoforge.network.PacketDistributor;
import net.neoforged.neoforge.network.event.RegisterPayloadHandlersEvent;

import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.*;

/**
 * Weapon skins (look only, never stats). Registry from data/mcvfog/skins.json (written by tools/mcbuild/gunskins/pack.py),
 * ownership + equipped skin per player UUID in the world folder (mcv_skins.json).
 * A gun skin is the TACZ item data GunDisplayId (custom_data string, a display id like mcvfog:ak47_emberwyrm_display): the
 * server sets it, the stack sync carries it, TACZ looks the display up on the client by id and does not check it.
 * The knife skin is a knife item with another MeleeWeaponId (mcvfog:karambit_nebula = dagger stats, karambit look), see knifeId.
 */
@EventBusSubscriber(modid = McvFog.MODID)
public final class Skins {
    public record Skin(String id, String gun, String caseId, String rarity, String name, String display, String cat) {
        public Skin(String id, String gun, String caseId, String rarity, String name, String display) { this(id, gun, caseId, rarity, name, display, ""); }
    }

    /** craft: factor on the crafting material of the skins of this case (premium case 1.5; missing in skins.json = 1). */
    public record CaseDef(String id, String name, int price, Map<String, Double> odds, String legendary, double craft) {}

    private static final org.slf4j.Logger LOG = com.mojang.logging.LogUtils.getLogger();

    public static final String KNIFE_GUN = "lrtactical:karambit", DAGGER = "mcvfog:dagger";

    /** owned: skin id -> count. equipped: gun id -> skin id. */
    record Sync(Map<String, Integer> owned, Map<String, String> equipped) implements CustomPacketPayload {
        static final Type<Sync> TYPE = new Type<>(ResourceLocation.fromNamespaceAndPath(McvFog.MODID, "skins"));
        static final StreamCodec<FriendlyByteBuf, Sync> CODEC = StreamCodec.of((b, s) -> {
            b.writeVarInt(s.owned.size());
            s.owned.forEach((k, v) -> { b.writeUtf(k); b.writeVarInt(v); });
            b.writeVarInt(s.equipped.size());
            s.equipped.forEach((k, v) -> { b.writeUtf(k); b.writeUtf(v); });
        }, b -> {
            Map<String, Integer> o = new LinkedHashMap<>();
            for (int i = b.readVarInt(); i > 0; i--) o.put(b.readUtf(), b.readVarInt());
            Map<String, String> q = new LinkedHashMap<>();
            for (int i = b.readVarInt(); i > 0; i--) q.put(b.readUtf(), b.readUtf());
            return new Sync(o, q);
        });

        @Override public Type<Sync> type() { return TYPE; }
    }

    /** Client asks to equip skin id, or (id "") to unequip the skin of gun. */
    record Equip(String id, String gun) implements CustomPacketPayload {
        static final Type<Equip> TYPE = new Type<>(ResourceLocation.fromNamespaceAndPath(McvFog.MODID, "skin_equip"));
        static final StreamCodec<FriendlyByteBuf, Equip> CODEC = StreamCodec.of((b, s) -> { b.writeUtf(s.id); b.writeUtf(s.gun); }, b -> new Equip(b.readUtf(), b.readUtf()));

        @Override public Type<Equip> type() { return TYPE; }
    }

    /** Own registrar, so McvFog needs no line. SkinsClient only inside the lambda: never loaded on a dedicated server. */
    @EventBusSubscriber(modid = McvFog.MODID, bus = EventBusSubscriber.Bus.MOD)
    public static final class Setup {
        @SubscribeEvent
        public static void payloads(RegisterPayloadHandlersEvent e) {
            var r = e.registrar("skins1");
            r.playToClient(Sync.TYPE, Sync.CODEC, (p, ctx) -> ctx.enqueueWork(() -> SkinsClient.set(p.owned(), p.equipped())));
            r.playToServer(Equip.TYPE, Equip.CODEC, (p, ctx) -> ctx.enqueueWork(() -> {
                if (!(ctx.player() instanceof ServerPlayer sp)) return;
                if (p.id().isEmpty()) unequip(sp, p.gun());
                else equip(sp, p.id()); // equip checks the ownership
            }));
        }
    }

    // ---------------------------------------------------------------- registry

    private static List<Skin> SKINS;
    private static List<CaseDef> CASES;
    private static final Map<String, Skin> BY_ID = new HashMap<>();

    private static synchronized void load() {
        if (SKINS != null) return;
        List<Skin> skins = new ArrayList<>();
        List<CaseDef> cases = new ArrayList<>();
        try (var in = Skins.class.getResourceAsStream("/data/mcvfog/skins.json")) {
            if (in != null) {
                JsonObject o = JsonParser.parseReader(new InputStreamReader(in, StandardCharsets.UTF_8)).getAsJsonObject();
                for (var e : o.getAsJsonArray("cases")) {
                    JsonObject c = e.getAsJsonObject();
                    Map<String, Double> odds = new LinkedHashMap<>();
                    c.getAsJsonObject("odds").entrySet().forEach(x -> odds.put(x.getKey(), x.getValue().getAsDouble()));
                    cases.add(new CaseDef(c.get("id").getAsString(), c.get("name").getAsString(), c.get("price").getAsInt(), odds, c.get("legendary").getAsString(),
                            c.has("craft") ? c.get("craft").getAsDouble() : 1.0));
                }
                for (var e : o.getAsJsonArray("skins")) {
                    JsonObject s = e.getAsJsonObject();
                    skins.add(new Skin(s.get("id").getAsString(), s.get("gun").getAsString(), s.get("case").getAsString(), s.get("rarity").getAsString(),
                            s.get("name").getAsString(), s.get("display").getAsString(), s.has("cat") ? s.get("cat").getAsString() : ""));
                }
            }
        } catch (Exception ex) {
            LOG.error("skins.json unreadable", ex);
        }
        skins.forEach(s -> BY_ID.put(s.id(), s));
        CASES = List.copyOf(cases);
        SKINS = List.copyOf(skins);
    }

    public static List<Skin> all() { load(); return SKINS; }

    public static Skin get(String id) { load(); return BY_ID.get(id); }

    public static List<CaseDef> cases() { load(); return CASES; }

    // ---------------------------------------------------------------- saved data: <world>/mcv_skins.json

    private static final Gson GSON = new GsonBuilder().setPrettyPrinting().create();

    private static final class Data {
        Map<String, Integer> owned = new TreeMap<>();
        Map<String, String> equipped = new TreeMap<>();
    }

    private static Map<UUID, Data> DB;
    private static Path file;

    private static Data data(MinecraftServer server, UUID id) {
        if (DB == null) {
            DB = new HashMap<>();
            file = server.getWorldPath(LevelResource.ROOT).resolve("mcv_skins.json");
            try {
                if (Files.exists(file)) {
                    Map<String, Data> m = GSON.fromJson(Files.readString(file), new com.google.gson.reflect.TypeToken<Map<String, Data>>() {}.getType());
                    if (m != null) m.forEach((k, v) -> DB.put(UUID.fromString(k), v));
                }
            } catch (Exception ex) {
                LOG.error("mcv_skins.json unreadable, starting empty", ex);
            }
        }
        return DB.computeIfAbsent(id, k -> new Data());
    }

    private static void save() {
        if (DB == null || file == null) return;
        try {
            Map<String, Data> m = new TreeMap<>();
            DB.forEach((k, v) -> m.put(k.toString(), v));
            Files.writeString(file, GSON.toJson(m));
        } catch (Exception ex) {
            LOG.error("mcv_skins.json not saved", ex);
        }
    }

    // ---------------------------------------------------------------- API

    public static Map<String, Integer> owned(ServerPlayer p) { return data(p.server, p.getUUID()).owned; }

    public static void give(ServerPlayer p, String skinId) {
        if (get(skinId) == null) return;
        owned(p).merge(skinId, 1, Integer::sum);
        changed(p);
    }

    /** Needs an owned skin; replaces the equipped skin of the same gun. */
    public static void equip(ServerPlayer p, String skinId) {
        Skin s = get(skinId);
        if (s == null || !owned(p).containsKey(skinId)) return;
        data(p.server, p.getUUID()).equipped.put(s.gun(), skinId);
        changed(p);
    }

    public static void unequip(ServerPlayer p, String gun) {
        if (data(p.server, p.getUUID()).equipped.remove(gun) != null) changed(p);
    }

    /** Skin id equipped for this gun id (e.g. "tacz:ak47"), null = none. */
    public static String equipped(ServerPlayer p, String gun) { return data(p.server, p.getUUID()).equipped.get(gun); }

    /** MeleeWeaponId of the knife the player must carry: the dagger, or the knife skin (same stats, other look). For Kit. */
    static String knifeId(ServerPlayer p) {
        String id = equipped(p, KNIFE_GUN);
        Skin s = id == null ? null : get(id);
        return s == null ? DAGGER : s.display();
    }

    /** For Karambit: the dagger, the plain karambit and every knife skin follow the true damage rule. */
    static boolean isKnife(String meleeId) {
        if (meleeId.equals(DAGGER) || meleeId.equals("lrtactical:dagger") || meleeId.equals(KNIFE_GUN)) return true;
        for (Skin s : all()) if (s.gun().equals(KNIFE_GUN) && s.display().equals(meleeId)) return true;
        return false;
    }

    private static void changed(ServerPlayer p) {
        save();
        sync(p);
        apply(p);
        Kit.fill(p); // the knife skin: the knife in the hand is swapped at once
    }

    private static void sync(ServerPlayer p) {
        Data d = data(p.server, p.getUUID());
        PacketDistributor.sendToPlayer(p, new Sync(new LinkedHashMap<>(d.owned), new LinkedHashMap<>(d.equipped)));
    }

    // ---------------------------------------------------------------- guns: GunDisplayId

    /** Every gun in the inventory shows the skin its owner has equipped for that gun, or none. Writes only when different. */
    static void apply(ServerPlayer p) {
        var inv = p.getInventory();
        for (int i = 0; i < inv.getContainerSize(); i++) apply(p, inv.getItem(i));
    }

    /** One gun stack (also a copy that is not in an inventory yet): GunDisplayId = the display of the equipped skin, removed without one. Every place that builds a gun for a player calls this. */
    static ItemStack apply(ServerPlayer p, ItemStack s) {
        if (s.isEmpty() || !Kit.isGun(s)) return s;
        var tag = Kit.data(s);
        String skin = equipped(p, tag.getString("GunId"));
        Skin k = skin == null ? null : get(skin);
        String want = k == null ? "" : k.display();
        if (want.equals(tag.getString("GunDisplayId"))) return s;
        s.update(DataComponents.CUSTOM_DATA, CustomData.EMPTY, cd -> cd.update(t -> {
            if (want.isEmpty()) t.remove("GunDisplayId");
            else t.putString("GunDisplayId", want);
        }));
        return s;
    }

    @SubscribeEvent
    public static void onTick(ServerTickEvent.Post e) {
        if (e.getServer().getTickCount() % 10 != 0) return;
        for (ServerPlayer p : e.getServer().getPlayerList().getPlayers()) apply(p);
    }

    @SubscribeEvent
    public static void onLogin(PlayerEvent.PlayerLoggedInEvent e) {
        if (e.getEntity() instanceof ServerPlayer p) sync(p);
    }

    @SubscribeEvent
    public static void onStop(ServerStoppedEvent e) {
        save();
        DB = null;
        file = null;
    }

    // ---------------------------------------------------------------- /mcv skins test|give <player> <id>|list

    @SubscribeEvent
    public static void onCommands(RegisterCommandsEvent e) { // merged into the /mcv of McvFog
        e.getDispatcher().register(Commands.literal("mcv").then(Commands.literal("skins")
                .then(Commands.literal("list").executes(ctx -> {
                    ServerPlayer p = ctx.getSource().getPlayerOrException();
                    var o = owned(p);
                    StringBuilder sb = new StringBuilder();
                    o.forEach((id, n) -> {
                        Skin s = get(id);
                        if (sb.length() > 0) sb.append(", ");
                        sb.append(id).append(n > 1 ? " x" + n : "").append(s != null && id.equals(equipped(p, s.gun())) ? " (equipped)" : "");
                    });
                    ctx.getSource().sendSuccess(() -> Component.literal(o.isEmpty() ? "No skins yet" : sb.toString()), false);
                    return o.size();
                }))
                .then(Commands.literal("test").requires(s -> s.hasPermission(2)).executes(ctx -> {
                    ServerPlayer p = ctx.getSource().getPlayerOrException();
                    for (Skin s : all()) owned(p).putIfAbsent(s.id(), 1);
                    data(p.server, p.getUUID()).equipped.clear();
                    changed(p);
                    ctx.getSource().sendSuccess(() -> Component.literal(all().size() + " skins in the inventory, none equipped"), false);
                    return all().size();
                }))
                .then(Commands.literal("show").requires(s -> s.hasPermission(2)) // one skin alone: own it, equip it, gun in the hand
                        .then(Commands.argument("id", StringArgumentType.word()).suggests((c, b) -> SharedSuggestionProvider.suggest(all().stream().map(Skin::id), b))
                                .executes(ctx -> show(ctx.getSource().getPlayerOrException(), StringArgumentType.getString(ctx, "id"), ctx.getSource()))))
                .then(Commands.literal("give").requires(s -> s.hasPermission(2)).then(Commands.argument("player", EntityArgument.player())
                        .then(Commands.argument("id", StringArgumentType.word()).suggests((c, b) -> SharedSuggestionProvider.suggest(all().stream().map(Skin::id), b))
                                .executes(ctx -> {
                                    ServerPlayer p = EntityArgument.getPlayer(ctx, "player");
                                    String id = StringArgumentType.getString(ctx, "id");
                                    if (get(id) == null) { ctx.getSource().sendFailure(Component.literal("Unknown skin " + id)); return 0; }
                                    give(p, id);
                                    ctx.getSource().sendSuccess(() -> Component.literal(p.getScoreboardName() + " got " + id), true);
                                    return 1;
                                }))))));
    }

    /** /mcv skins show <id>: the caller owns and equips the skin and gets the gun (knife skins: Kit swaps the knife). */
    private static int show(ServerPlayer p, String id, net.minecraft.commands.CommandSourceStack src) {
        Skin s = get(id);
        if (s == null) { src.sendFailure(Component.literal("Unknown skin " + id)); return 0; }
        owned(p).putIfAbsent(id, 1);
        data(p.server, p.getUUID()).equipped.put(s.gun(), id);
        changed(p);
        if (!s.gun().equals(KNIFE_GUN)) {
            ItemStack gun = Shop.gunStack(p.server, s.gun());
            if (!gun.isEmpty()) { apply(p, gun); if (!p.getInventory().add(gun)) p.drop(gun, false); }
        }
        src.sendSuccess(() -> Component.literal(s.name() + " (" + s.gun() + ", " + s.rarity() + ", " + s.caseId() + ") equipped"), false);
        return 1;
    }

    private Skins() {}
}
