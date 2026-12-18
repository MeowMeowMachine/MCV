package mcv.mcvfog;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.mojang.brigadier.arguments.IntegerArgumentType;
import com.mojang.brigadier.builder.LiteralArgumentBuilder;
import com.mojang.logging.LogUtils;
import com.mojang.serialization.JsonOps;
import com.tacz.guns.api.TimelessAPI;
import com.tacz.guns.api.entity.IGunOperator;
import com.tacz.guns.api.entity.ShootResult;
import com.tacz.guns.api.event.common.EntityHurtByGunEvent;
import com.tacz.guns.api.item.IGun;
import com.tacz.guns.api.item.gun.FireMode;
import com.tacz.guns.entity.EntityKineticBullet;
import com.tacz.guns.entity.shooter.ShooterDataHolder;
import com.tacz.guns.resource.pojo.data.gun.Bolt;
import com.tacz.guns.resource.pojo.data.gun.GunData;
import com.tacz.guns.util.time.GunTime;
import net.minecraft.ChatFormatting;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.commands.Commands;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.Holder;
import net.minecraft.core.component.DataComponents;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.network.chat.ClickEvent;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.MutableComponent;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.network.Filterable;
import net.minecraft.tags.DamageTypeTags;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.damagesource.DamageSource;
import net.minecraft.world.damagesource.DamageTypes;
import net.minecraft.world.effect.MobEffectInstance;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EntityDimensions;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.EquipmentSlot;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.Marker;
import net.minecraft.world.entity.ai.attributes.Attribute;
import net.minecraft.world.entity.ai.attributes.Attributes;
import net.minecraft.world.entity.monster.Husk;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.component.CustomData;
import net.minecraft.world.item.component.ItemLore;
import net.minecraft.world.item.component.WrittenBookContent;
import net.minecraft.world.level.entity.EntityTypeTest;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.Vec3;
import net.minecraft.world.scores.PlayerTeam;
import net.minecraft.world.scores.Scoreboard;
import net.neoforged.bus.api.EventPriority;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.ModList;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.neoforge.common.CommonHooks;
import net.neoforged.neoforge.common.NeoForge;
import net.neoforged.neoforge.common.damagesource.DamageContainer;
import net.neoforged.neoforge.event.entity.EntityEvent;
import net.neoforged.neoforge.event.entity.EntityJoinLevelEvent;
import net.neoforged.neoforge.event.entity.living.LivingDamageEvent;
import net.neoforged.neoforge.event.entity.living.LivingDeathEvent;
import net.neoforged.neoforge.event.entity.living.LivingIncomingDamageEvent;
import net.neoforged.neoforge.event.entity.living.MobDespawnEvent;
import net.neoforged.neoforge.event.entity.player.PlayerInteractEvent;
import net.neoforged.neoforge.event.server.ServerAboutToStartEvent;
import net.neoforged.neoforge.event.tick.EntityTickEvent;
import org.slf4j.Logger;
import top.theillusivec4.curios.api.CuriosApi;

import com.mojang.authlib.GameProfile;
import io.netty.channel.embedded.EmbeddedChannel;
import mcv.mcvfog.mixin.ConnectionAccess;
import net.minecraft.core.UUIDUtil;
import net.minecraft.network.Connection;
import net.minecraft.network.protocol.PacketFlow;
import net.minecraft.network.protocol.game.ClientboundPlayerInfoRemovePacket;
import net.minecraft.network.protocol.game.ClientboundPlayerInfoUpdatePacket;
import net.minecraft.resources.ResourceKey;
import net.minecraft.server.level.ClientInformation;
import net.minecraft.server.network.CommonListenerCookie;
import net.minecraft.server.network.ServerGamePacketListenerImpl;
import net.minecraft.world.level.Level;
import net.neoforged.neoforge.event.entity.player.PlayerEvent;
import net.neoforged.neoforge.event.server.ServerStartedEvent;
import net.neoforged.neoforge.event.server.ServerStoppingEvent;
import net.neoforged.neoforge.event.tick.ServerTickEvent;
import net.neoforged.neoforge.network.registration.NetworkRegistry;

import java.io.Reader;
import java.lang.reflect.Field;
import java.util.EnumSet;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/**
 * Balance test box: stand-ins for a player, one per armor level of the shop catalog, plus shooters.
 * /mcvfog dummy give hands out the spawn eggs, the respawn items and the control book (operators and creative only).
 *
 * A stand-in is a real ServerPlayer like the AFK double (Afk): player hitbox and head zone, skin of who placed it, real armor
 * items, the damage path of a player (Ballistics, armor wear). Unlike the AFK double it never joins the player list: no join line,
 * no tab entry, no player slot, no playerdata file, and the datapack (@a) never sees it, so it never counts for a round.
 * Clients only get its profile (player info, not listed) to draw it. It ticks like the AFK double (Afk.stand).
 * Nothing is saved: dummies and their respawn places end with the server. Old husk dummies and their markers are swept.
 */
@EventBusSubscriber(modid = McvFog.MODID)
public final class Dummy {
    private static final Logger LOG = LogUtils.getLogger();
    private static final String TAG = "mcv.dummy", DEAD = "mcv.dummy.dead", KEY = "mcv_dummy", SHOOTER = "shooter";
    private static final ResourceLocation CATALOG = ResourceLocation.fromNamespaceAndPath("mcv", "shop/catalog.json");
    private static final EquipmentSlot[] ARMOR = {EquipmentSlot.FEET, EquipmentSlot.LEGS, EquipmentSlot.CHEST, EquipmentSlot.HEAD};
    private static final Set<String> ARMOR_KEYS = Set.of("head", "chest", "legs", "feet");
    private static final int STEP = 10;

    // ---------------------------------------------------------------- catalog

    /** level: armor level against guns (Ballistics), -1 = none at all. */
    private record Loadout(String name, JsonObject give, JsonArray effects, int level) {}

    /** Shop vests (with "chest") and helmets (only "head"), each by price: level 1 to 4 (Ballistics.ARMOR). */
    private static List<List<JsonObject>> armor(JsonObject cat) {
        List<JsonObject> vests = new ArrayList<>(), helmets = new ArrayList<>();
        for (JsonElement e : cat.getAsJsonArray("gear")) {
            JsonObject x = e.getAsJsonObject(), give = x.getAsJsonObject("give");
            if (give == null) continue;
            if (give.has("chest")) vests.add(x);
            else if (give.has("head")) helmets.add(x);
        }
        vests.sort(Comparator.comparingInt(x -> x.get("price").getAsInt()));
        helmets.sort(Comparator.comparingInt(x -> x.get("price").getAsInt()));
        return List.of(vests, helmets);
    }

    /** Every loadout by id: none, standard, vest and helmet of each level, shooter. */
    private static Map<String, Loadout> loadouts(MinecraftServer server) {
        Map<String, Loadout> out = new LinkedHashMap<>();
        out.put("none", new Loadout("No Armor", new JsonObject(), new JsonArray(), -1));
        try (Reader in = server.getResourceManager().getResourceOrThrow(CATALOG).openAsReader()) {
            JsonObject cat = JsonParser.parseReader(in).getAsJsonObject();
            if (cat.has("standard")) out.put("standard", new Loadout("Standard", cat.getAsJsonObject("standard"), new JsonArray(), 0));
            List<List<JsonObject>> armor = armor(cat);
            List<JsonObject> vests = armor.get(0), helmets = armor.get(1);
            for (int i = 0; i < vests.size(); i++) {
                JsonObject vest = vests.get(i), give = vest.getAsJsonObject("give").deepCopy();
                JsonArray effects = vest.has("effects") ? vest.getAsJsonArray("effects").deepCopy() : new JsonArray();
                if (i < helmets.size()) {
                    give.add("head", helmets.get(i).getAsJsonObject("give").get("head"));
                    if (helmets.get(i).has("effects")) effects.addAll(helmets.get(i).getAsJsonArray("effects"));
                }
                out.put("level" + (i + 1), new Loadout(vest.get("name").getAsString().replace(" Vest", ""), give, effects, i + 1));
            }
        } catch (Exception e) {
            LOG.error("mcvfog: cannot read {}", CATALOG, e);
        }
        out.put(SHOOTER, new Loadout("Shooter", new JsonObject(), new JsonArray(), -1));
        return out;
    }

    /** Level of a worn shop vest or helmet as Ballistics counts it: worn out = 0. */
    private static int level(MinecraftServer server, ItemStack worn) {
        if (worn.isEmpty() || worn.isDamageableItem() && worn.getMaxDamage() - worn.getDamageValue() <= 1) return 0;
        String id = BuiltInRegistries.ITEM.getKey(worn.getItem()).toString();
        JsonObject cat = Shop.catalog(server);
        if (cat != null) for (List<JsonObject> kind : armor(cat))
            for (int i = 0; i < kind.size(); i++) for (JsonElement item : kind.get(i).getAsJsonObject("give").asMap().values())
                if (item.isJsonObject() && item.getAsJsonObject().get("id").getAsString().equals(id)) return i + 1;
        return 0;
    }

    /** Health of a player in a match against body hits of guns, armor included (Ballistics.Damage). */
    private static int effective(int level, boolean ap) {
        return Math.round(DummyMeter.HEALTH * Ballistics.TOUGH * DummyMeter.LIFE[DummyMeter.armor(Math.max(0, level), ap)] / DummyMeter.FREE);
    }

    // ---------------------------------------------------------------- command

    static LiteralArgumentBuilder<CommandSourceStack> command() {
        return Commands.literal("dummy")
                .then(Commands.literal("give").executes(ctx -> {
                    give(ctx.getSource().getPlayerOrException());
                    return 1;
                }))
                .then(Commands.literal("heal").executes(ctx -> done(ctx.getSource(), heal(ctx.getSource().getServer()) + " healed, armor repaired")))
                .then(Commands.literal("respawn").executes(ctx -> done(ctx.getSource(), respawnAll(ctx.getSource().getServer()) + " respawned")))
                .then(Commands.literal("remove").executes(ctx -> {
                    int n = BODIES.size();
                    List.copyOf(BODIES.values()).forEach(Dummy::leave);
                    BODIES.clear();
                    int old = sweep(ctx.getSource().getServer());
                    return done(ctx.getSource(), n + " removed" + (old > 0 ? ", " + old + " old husks and markers" : ""));
                }))
                .then(Commands.literal("shoot").executes(ctx -> {
                    List<ServerPlayer> armed = alive();
                    armed.removeIf(z -> z.getMainHandItem().isEmpty());
                    boolean off = armed.stream().anyMatch(z -> !data(z).getBoolean("off"));
                    armed.forEach(z -> data(z).putBoolean("off", off));
                    return done(ctx.getSource(), armed.size() + " shooters " + (off ? "OFF" : "ON"));
                }))
                .then(Commands.literal("move").then(Commands.argument("blocks", IntegerArgumentType.integer(-200, 200)).executes(ctx -> {
                    int blocks = IntegerArgumentType.getInteger(ctx, "blocks");
                    List<ServerPlayer> all = alive();
                    all.forEach(z -> move(z, blocks));
                    Vec3 from = ctx.getSource().getPosition();
                    double near = all.stream().mapToDouble(z -> z.position().distanceTo(from)).min().orElse(0);
                    return done(ctx.getSource(), all.size() + " moved " + Math.abs(blocks) + (blocks < 0 ? " back" : " forward")
                            + String.format(Locale.ROOT, ", nearest: %.1f m", near));
                })));
    }

    private static int done(CommandSourceStack src, String what) {
        src.sendSuccess(() -> text("[Dummy] ", ChatFormatting.GOLD).append(text(what, ChatFormatting.GRAY)), false);
        return 1;
    }

    private static List<ServerPlayer> alive() {
        List<ServerPlayer> out = new ArrayList<>();
        for (Body b : BODIES.values()) if (b.p != null) out.add(b.p);
        return out;
    }

    private static int heal(MinecraftServer server) {
        Map<String, Loadout> loadouts = loadouts(server);
        List<ServerPlayer> all = alive();
        all.forEach(z -> outfit(z, loadouts.get(data(z).getString("kit"))));
        return all.size();
    }

    private static int respawnAll(MinecraftServer server) {
        int n = 0;
        for (Body b : List.copyOf(BODIES.values())) if (b.p == null && enter(server, b)) n++;
        return n;
    }

    // ---------------------------------------------------------------- items

    private static MutableComponent text(String s, ChatFormatting... style) {
        return Component.literal(s).withStyle(st -> st.withItalic(false).applyFormats(style));
    }

    private static CompoundTag customData(ItemStack stack) {
        return stack.getOrDefault(DataComponents.CUSTOM_DATA, CustomData.EMPTY).copyTag();
    }

    private static void give(ServerPlayer p) {
        Inventory inv = p.getInventory();
        inv.clearOrCountMatchingItems(s -> customData(s).contains(KEY), -1, p.inventoryMenu.getCraftSlots());
        inv.placeItemBackInInventory(tool(Items.NETHER_STAR, "respawn", "Respawn dummies", "Right click: dead ones back, all healed"));
        inv.placeItemBackInInventory(tool(Items.CLOCK, "auto", "Auto respawn", "Right click: on/off. Dead ones come back after 1 s"));
        inv.placeItemBackInInventory(book());
        loadouts(p.server).forEach((id, l) -> {
            List<Component> lore = new ArrayList<>();
            if (id.equals(SHOOTER)) {
                lore.add(text("Shoots a copy of the gun in your OFF HAND,", ChatFormatting.GRAY));
                lore.add(text("else of the first gun in your hotbar.", ChatFormatting.GRAY));
                lore.add(text("Endless ammo, aims straight ahead.", ChatFormatting.GRAY));
            } else {
                if (l.level > 0) lore.add(text("Vest and helmet of armor level " + l.level, ChatFormatting.GRAY));
                lore.add(text("Health against body hits: " + effective(l.level, false) + ", AP ammo: " + effective(l.level, true), ChatFormatting.GRAY));
            }
            lore.add(text("Right click a block. It looks at you, with your skin.", ChatFormatting.YELLOW));
            ItemStack egg = new ItemStack(Items.ZOMBIE_SPAWN_EGG);
            egg.set(DataComponents.CUSTOM_NAME, text("Dummy: " + l.name, id.equals(SHOOTER) ? ChatFormatting.RED : ChatFormatting.GREEN));
            egg.set(DataComponents.LORE, new ItemLore(lore));
            mark(egg, id);
            inv.placeItemBackInInventory(egg);
        });
    }

    private static ItemStack tool(net.minecraft.world.item.Item item, String id, String name, String lore) {
        ItemStack s = new ItemStack(item);
        s.set(DataComponents.CUSTOM_NAME, text(name, ChatFormatting.AQUA));
        s.set(DataComponents.LORE, new ItemLore(List.of(text(lore, ChatFormatting.GRAY))));
        mark(s, id);
        return s;
    }

    private static void mark(ItemStack stack, String id) {
        CompoundTag d = new CompoundTag();
        d.putString(KEY, id);
        stack.set(DataComponents.CUSTOM_DATA, CustomData.of(d));
    }

    private static ItemStack book() {
        Component buttons = Component.empty().append(Component.literal("Test dummies\n\n").withStyle(ChatFormatting.BOLD))
                .append(button("Heal all", "heal")).append("\n\n")
                .append(button("Respawn dead", "respawn")).append("\n\n")
                .append(button("Remove all", "remove")).append("\n\n")
                .append(button("Shooters on/off", "shoot")).append("\n\nMove all:\n")
                .append(button(STEP + " back", "move -" + STEP)).append(" ")
                .append(button(STEP + " forward", "move " + STEP));
        Component help = Component.literal("One dummy, empty hand:\nRight click: " + STEP + " forward\nSneak + right click: " + STEP + " back\n\n"
                + "Arm a dummy: gun in the off hand, main hand empty, right click.\n\nForward = where it looks.");
        ItemStack book = new ItemStack(Items.WRITTEN_BOOK);
        book.set(DataComponents.WRITTEN_BOOK_CONTENT, new WrittenBookContent(Filterable.passThrough("Test dummies"), "MCV", 0,
                List.of(Filterable.passThrough(buttons), Filterable.passThrough(help)), true));
        mark(book, "book");
        return book;
    }

    private static Component button(String label, String command) {
        return Component.literal("[" + label + "]").withStyle(s -> s.withColor(ChatFormatting.DARK_BLUE)
                .withClickEvent(new ClickEvent(ClickEvent.Action.RUN_COMMAND, "/mcvfog dummy " + command)));
    }

    // ---------------------------------------------------------------- dummies

    /** One test dummy. Alive: p is in the world. Dead: p is null and the place waits for "respawn". */
    private static final class Body {
        final GameProfile profile;
        /** kit, name, off and the numbers of the burst. */
        final CompoundTag data = new CompoundTag();
        ResourceKey<Level> dim;
        Vec3 at;
        float yaw;
        ItemStack gun = ItemStack.EMPTY;
        ServerPlayer p;
        /** Game time of the auto respawn, -1: none. */
        long back = -1;

        Body(GameProfile profile) { this.profile = profile; }
    }

    /** By UUID. The UUIDs come from a small pool, so the stats and advancements the game keeps per player stay a handful. */
    private static final Map<UUID, Body> BODIES = new LinkedHashMap<>();

    private static UUID uuid(int slot) { return UUIDUtil.createOfflinePlayerUUID("mcv.dummy." + slot); }

    private static Body body(Entity e) { return e instanceof ServerPlayer ? BODIES.get(e.getUUID()) : null; }

    /** Server only. */
    private static boolean is(Entity e) {
        Body b = body(e);
        return b != null && b.p == e;
    }

    private static CompoundTag data(Entity e) { return body(e).data; }

    private static void spawn(ServerLevel level, String id, Vec3 at, float yaw, ItemStack gun, ServerPlayer skin) {
        Loadout l = loadouts(level.getServer()).get(id);
        if (l == null) return;
        int slot = 0;
        while (BODIES.containsKey(uuid(slot))) slot++;
        GameProfile profile = new GameProfile(uuid(slot), l.name.length() > 16 ? l.name.substring(0, 16) : l.name);
        profile.getProperties().putAll(skin.getGameProfile().getProperties());
        Body b = new Body(profile);
        b.data.putString("kit", id);
        b.data.putString("name", l.name);
        b.dim = level.dimension();
        b.at = at;
        b.yaw = yaw;
        b.gun = gun;
        BODIES.put(profile.getId(), b);
        if (!enter(level.getServer(), b)) BODIES.remove(profile.getId());
    }

    /** The body comes into the world: a player with a connection that goes nowhere, as the AFK double, but outside the player list. */
    private static boolean enter(MinecraftServer server, Body b) {
        ServerLevel level = server.getLevel(b.dim);
        Loadout l = loadouts(server).get(b.data.getString("kit"));
        if (level == null || l == null || b.p != null) return false;
        ServerPlayer p = new ServerPlayer(server, level, b.profile, ClientInformation.createDefault());
        Connection c = new Connection(PacketFlow.SERVERBOUND);
        EmbeddedChannel channel = new EmbeddedChannel(c);
        NetworkRegistry.configureMockConnection(c);
        channel.close(); // packets wait in the connection, onTick throws them away
        new ServerGamePacketListenerImpl(server, c, p, CommonListenerCookie.createInitial(b.profile, false));
        p.moveTo(b.at.x, b.at.y, b.at.z, b.yaw, 0);
        p.setYHeadRot(b.yaw);
        p.setYBodyRot(b.yaw);
        base(p, Attributes.MAX_HEALTH, DummyMeter.HEALTH); // 20 + Perk.HEARTS, as a player in a match
        base(p, Attributes.KNOCKBACK_RESISTANCE, 1);
        shield(p);
        server.getPlayerList().broadcastAll(new ClientboundPlayerInfoUpdatePacket(EnumSet.of(ClientboundPlayerInfoUpdatePacket.Action.ADD_PLAYER), List.of(p)));
        level.addNewPlayer(p);
        Scoreboard board = level.getScoreboard();
        PlayerTeam team = board.getPlayerTeam(TAG);
        board.addPlayerToTeam(p.getScoreboardName(), team != null ? team : board.addPlayerTeam(TAG));
        b.p = p;
        b.back = -1;
        outfit(p, l);
        if (!b.gun.isEmpty()) arm(p, b.gun.copy());
        return true;
    }

    /** A new player cannot be hurt for 3 s. Not a dummy. */
    private static void shield(ServerPlayer p) {
        try {
            Field f = ServerPlayer.class.getDeclaredField("spawnInvulnerableTime");
            f.setAccessible(true);
            f.setInt(p, 0);
        } catch (ReflectiveOperationException e) {
            LOG.warn("mcvfog: dummies cannot be hit in their first 3 s", e);
        }
    }

    /** Out of the world, the place stays. */
    private static void leave(Body b) {
        ServerPlayer p = b.p;
        if (p == null) return;
        b.p = null;
        if (!p.isRemoved()) p.serverLevel().removePlayerImmediately(p, Entity.RemovalReason.DISCARDED);
        p.server.getPlayerList().broadcastAll(new ClientboundPlayerInfoRemovePacket(List.of(p.getUUID())));
    }

    private static void base(LivingEntity e, Holder<Attribute> attribute, double value) {
        e.getAttribute(attribute).setBaseValue(value);
    }

    /** New armor, effects and full health; the burst starts again. */
    private static void outfit(ServerPlayer z, Loadout l) {
        if (l == null) return; // kit is no longer in the catalog
        boolean curios = ModList.get().isLoaded("curios");
        z.removeAllEffects();
        z.setAbsorptionAmount(0);
        for (EquipmentSlot s : ARMOR) z.setItemSlot(s, ItemStack.EMPTY);
        if (curios) Curio.clear(z);
        for (Map.Entry<String, JsonElement> e : l.give.entrySet()) {
            String key = e.getKey();
            if (ARMOR_KEYS.contains(key)) z.setItemSlot(EquipmentSlot.byName(key), parse(z, e.getValue()));
            else if (curios && key.startsWith("curio:")) Curio.set(z, key.substring("curio:".length()), parse(z, e.getValue()));
        }
        for (JsonElement e : l.effects) {
            JsonObject x = e.getAsJsonObject();
            BuiltInRegistries.MOB_EFFECT.getHolder(ResourceLocation.parse(x.get("id").getAsString())).ifPresent(effect -> z.addEffect(
                    new MobEffectInstance(effect, MobEffectInstance.INFINITE_DURATION, x.get("amp").getAsInt(), false, false, true)));
        }
        z.setHealth(z.getMaxHealth());
        z.clearFire();
        endBurst(data(z));
    }

    private static ItemStack parse(Entity e, JsonElement json) {
        return ItemStack.CODEC.parse(e.registryAccess().createSerializationContext(JsonOps.INSTANCE), json)
                .resultOrPartial(err -> LOG.error("mcvfog: bad shop item {}: {}", json, err)).orElse(ItemStack.EMPTY);
    }

    private static void arm(ServerPlayer z, ItemStack gun) {
        z.setItemSlot(EquipmentSlot.MAINHAND, gun);
        body(z).gun = gun.copy();
        if (isGun(gun)) Gun.draw(z);
    }

    private static boolean isGun(ItemStack stack) { return ModList.get().isLoaded("tacz") && Gun.is(stack); }

    /** Along its look axis, positive = forward. Steps up or down to the ground if there is some within 4 blocks. */
    private static void move(ServerPlayer z, int blocks) {
        Vec3 by = Vec3.atLowerCornerOf(z.getDirection().getNormal()).scale(blocks);
        int up = 0;
        for (int i = 0; i <= 8; i++) { // 0, -1, 1, -2, 2, ...
            int dy = i % 2 == 0 ? i / 2 : -(i + 1) / 2;
            AABB box = z.getBoundingBox().move(by.x, dy, by.z).deflate(0.001);
            if (!z.level().noCollision(z, box) || z.level().noCollision(z, box.expandTowards(0, -0.9, 0))) continue;
            up = dy;
            break;
        }
        z.teleportTo(z.getX() + by.x, z.getY() + up, z.getZ() + by.z);
        body(z).at = z.position();
    }

    /**
     * Leftovers of the husk dummies: husks tagged mcv.dummy, markers tagged mcv.dummy.dead (one per death that was never
     * respawned; they never despawn) and the entries of team mcv.dummy. Loaded ones now; the rest in onOld when their chunk loads.
     */
    private static int sweep(MinecraftServer server) {
        List<Entity> old = new ArrayList<>();
        for (ServerLevel l : server.getAllLevels()) l.getAllEntities().forEach(x -> { if (x != null && old(x)) old.add(x); });
        old.forEach(Entity::discard);
        PlayerTeam team = server.getScoreboard().getPlayerTeam(TAG);
        if (team != null) server.getScoreboard().removePlayerTeam(team);
        return old.size();
    }

    private static boolean old(Entity x) {
        return x instanceof Husk && x.getTags().contains(TAG) || x instanceof Marker && x.getTags().contains(DEAD);
    }

    @SubscribeEvent
    static void onOld(EntityJoinLevelEvent e) {
        if (!e.getLevel().isClientSide() && old(e.getEntity())) e.setCanceled(true); // not added: gone with the next save of its chunk
    }

    // ---------------------------------------------------------------- using eggs and dummies

    private static boolean allowed(Player p) { return p.isCreative() || p.hasPermissions(2); }

    private static String eggId(ItemStack stack) { return stack.is(Items.ZOMBIE_SPAWN_EGG) ? customData(stack).getString(KEY) : ""; }

    @SubscribeEvent
    static void onEggInAir(PlayerInteractEvent.RightClickItem e) {
        String tool = e.getItemStack().is(Items.ZOMBIE_SPAWN_EGG) ? "" : customData(e.getItemStack()).getString(KEY);
        if (eggId(e.getItemStack()).isEmpty() && !tool.equals("respawn") && !tool.equals("auto")) return;
        e.setCanceled(true);
        e.setCancellationResult(InteractionResult.SUCCESS);
        if (!(e.getEntity() instanceof ServerPlayer p) || !allowed(p) || tool.isEmpty()) return;
        if (tool.equals("auto")) {
            auto = !auto;
            p.displayClientMessage(text("Auto respawn " + (auto ? "ON" : "OFF"), auto ? ChatFormatting.GREEN : ChatFormatting.RED), true);
        } else {
            int back = respawnAll(p.server);
            p.displayClientMessage(text(back + " respawned, " + heal(p.server) + " healed", ChatFormatting.GREEN), true);
        }
    }

    /** Dead dummies come back after 1 s. Until the server stops. */
    private static boolean auto;

    @SubscribeEvent
    static void onEgg(PlayerInteractEvent.RightClickBlock e) {
        String id = eggId(e.getItemStack());
        if (id.isEmpty()) return;
        e.setCanceled(true);
        e.setCancellationResult(InteractionResult.SUCCESS);
        if (!(e.getEntity() instanceof ServerPlayer p) || !allowed(p)) return;
        ItemStack gun = ItemStack.EMPTY;
        if (id.equals(SHOOTER)) {
            gun = p.getOffhandItem();
            for (int i = 0; i < 9 && !isGun(gun); i++) gun = p.getInventory().getItem(i);
            if (!isGun(gun)) {
                p.displayClientMessage(text("No gun in your off hand or hotbar", ChatFormatting.RED), true);
                return;
            }
        }
        ServerLevel level = p.serverLevel();
        BlockHitResult hit = e.getHitVec();
        BlockPos at = hit.getBlockPos();
        double y = at.getY();
        if (!level.getBlockState(at).getCollisionShape(level, at).isEmpty()) {
            at = at.relative(hit.getDirection());
            y = hit.getDirection() == Direction.UP ? hit.getLocation().y : at.getY(); // UP: the real surface (slabs, snow)
        }
        spawn(level, id, new Vec3(at.getX() + 0.5, y, at.getZ() + 0.5), p.getDirection().getOpposite().toYRot(), gun.copy(), p);
    }

    @SubscribeEvent(priority = EventPriority.HIGHEST)
    static void onInteract(PlayerInteractEvent.EntityInteract e) {
        if (!is(e.getTarget())) return;
        e.setCanceled(true);
        e.setCancellationResult(InteractionResult.SUCCESS);
        if (e.getHand() != InteractionHand.MAIN_HAND || !(e.getEntity() instanceof ServerPlayer p) || !allowed(p)) return;
        ServerPlayer z = (ServerPlayer) e.getTarget();
        MutableComponent name = text(data(z).getString("name"), ChatFormatting.YELLOW);
        // TaCZ swallows the use key on the client while the main hand holds a gun. Only its interact key gets through,
        // and only for players and entities in the entity tag tacz:interact_key/whitelist. The off hand always works.
        ItemStack gun = isGun(p.getMainHandItem()) ? p.getMainHandItem() : p.getMainHandItem().isEmpty() ? p.getOffhandItem() : ItemStack.EMPTY;
        if (isGun(gun)) {
            arm(z, gun.copy());
            p.displayClientMessage(name.append(text(" now shoots ", ChatFormatting.GRAY)).append(Gun.name(gun)), true);
        } else if (p.getMainHandItem().isEmpty()) {
            move(z, p.isShiftKeyDown() ? -STEP : STEP);
            p.displayClientMessage(name.append(text(String.format(Locale.ROOT, ": %.1f m", p.distanceTo(z)), ChatFormatting.WHITE)), true);
        }
    }

    // ---------------------------------------------------------------- behavior

    @SubscribeEvent
    static void onStarted(ServerStartedEvent e) { sweep(e.getServer()); }

    @SubscribeEvent
    static void onStopping(ServerStoppingEvent e) {
        List.copyOf(BODIES.values()).forEach(Dummy::leave);
        BODIES.clear();
    }

    /** Who joins needs the profiles of the dummies to draw them. */
    @SubscribeEvent
    static void onLogin(PlayerEvent.PlayerLoggedInEvent e) {
        List<ServerPlayer> all = alive();
        if (!all.isEmpty() && e.getEntity() instanceof ServerPlayer p)
            p.connection.send(new ClientboundPlayerInfoUpdatePacket(EnumSet.of(ClientboundPlayerInfoUpdatePacket.Action.ADD_PLAYER), all));
    }

    @SubscribeEvent
    static void onTick(ServerTickEvent.Post e) {
        if (BODIES.isEmpty()) return;
        long time = e.getServer().overworld().getGameTime();
        for (Body b : List.copyOf(BODIES.values())) {
            try {
                if (b.p == null) {
                    if (b.back >= 0 && time >= b.back) enter(e.getServer(), b);
                    continue;
                }
                tick(b, b.p);
            } catch (RuntimeException x) {
                LOG.error("mcvfog: test dummy {}", b.profile.getName(), x);
                leave(b);
            }
        }
    }

    private static void tick(Body b, ServerPlayer z) {
        ((ConnectionAccess) z.connection.getConnection()).mcvfog$pending().clear(); // packets to nowhere
        if (z.isRemoved()) {
            b.p = null;
            return;
        }
        Afk.stand(z);
        CompoundTag d = b.data;
        // ponytail: a burst ends after 1.5 s without a hit; bolt-action snipers fire slower, every shot of theirs is a burst
        if (d.contains("last") && z.level().getGameTime() - d.getLong("last") > 30) {
            if (d.hasUUID("by") && z.server.getPlayerList().getPlayer(d.getUUID("by")) instanceof ServerPlayer p) report(z, p, false);
            endBurst(d);
        }
        if (z.isAlive() && !d.getBoolean("off") && isGun(z.getMainHandItem())) Gun.shoot(z);
    }

    private static String num(float f) { return String.format(Locale.ROOT, "%.1f", f); }

    @SubscribeEvent
    static void onIncoming(LivingIncomingDamageEvent e) {
        if (e.getSource().is(DamageTypes.IN_WALL) && is(e.getEntity())) e.setCanceled(true); // moved into a wall
    }

    @SubscribeEvent
    static void onDamage(LivingDamageEvent.Post e) {
        if (!is(e.getEntity())) return;
        ServerPlayer z = (ServerPlayer) e.getEntity(); // a player: the game wears down its armor itself
        DamageSource source = e.getSource();
        float damage = e.getNewDamage() + e.getReduction(DamageContainer.Reduction.ABSORPTION);
        if (!(source.getEntity() instanceof ServerPlayer p) || damage <= 0 || is(p)) return;
        CompoundTag d = data(z);
        long now = z.level().getGameTime();
        int src = source.getDirectEntity() == null ? 0 : source.getDirectEntity().getId();
        boolean sameTick = d.contains("last") && d.getLong("last") == now;
        if (!d.contains("first")) d.putLong("first", now);
        if (!sameTick || d.getInt("src") != src) { // TaCZ can hurt twice per bullet
            d.putInt("hits", d.getInt("hits") + 1);
            if (d.getBoolean("hd") && ModList.get().isLoaded("tacz") && Gun.isBullet(source)) d.putInt("heads", d.getInt("heads") + 1);
        }
        d.remove("hd");
        d.putFloat("sum", d.getFloat("sum") + damage);
        d.putUUID("by", p.getUUID());
        d.putFloat("dmg", sameTick ? d.getFloat("dmg") + damage : damage); // all pellets of a shotgun together
        d.putLong("last", now);
        d.putInt("src", src);
        p.displayClientMessage(weapon(p).append(" > " + d.getString("name") + ": " + num(d.getFloat("dmg")) + " dmg, "
                + num(z.getHealth() + z.getAbsorptionAmount()) + " left, " + stats(z, p)), true);
    }

    private static MutableComponent weapon(ServerPlayer p) {
        ItemStack stack = p.getMainHandItem();
        return Component.empty().append(stack.isEmpty() ? Component.literal("Fist") : isGun(stack) ? Gun.name(stack) : stack.getHoverName())
                .append(isGun(stack) ? Gun.mode(stack) : "");
    }

    /** "3 hits, 0.15 s, 24 m"; the time is exact to one tick (0.05 s). */
    private static String stats(ServerPlayer z, ServerPlayer p) {
        CompoundTag d = data(z);
        int hits = d.getInt("hits");
        return String.format(Locale.ROOT, "%d %s, %.2f s, %.0f m", hits, hits == 1 ? "hit" : "hits",
                (d.getLong("last") - d.getLong("first")) / 20.0, p.distanceTo(z));
    }

    /** No real death: no drops, death line, kill credit, money or stats. The body leaves, its place waits for "respawn". */
    @SubscribeEvent(priority = EventPriority.HIGHEST)
    static void onDeath(LivingDeathEvent e) {
        if (!is(e.getEntity())) return;
        ServerPlayer z = (ServerPlayer) e.getEntity();
        e.setCanceled(true);
        if (e.getSource().getEntity() instanceof ServerPlayer p && !is(p)) report(z, p, true);
        Body b = body(z);
        if (auto) b.back = z.server.overworld().getGameTime() + 20;
        endBurst(b.data);
        leave(b);
    }

    private static void endBurst(CompoundTag d) {
        for (String k : List.of("hits", "heads", "sum", "first", "last", "src", "dmg", "by", "base", "hm", "hd", "sn", "ap")) d.remove(k);
    }

    private static final String[] LEVELS = {"Free", "Scout", "Patrol", "Assault", "Juggernaut"};

    /** Chat line after a burst or a kill: hits, damage, time, the armor rule that applied and hits to kill by the rules. */
    private static void report(ServerPlayer z, ServerPlayer p, boolean killed) {
        CompoundTag d = data(z);
        if (!d.contains("hits")) return;
        int hits = d.getInt("hits"), heads = d.getInt("heads"), sniper = d.getInt("sn");
        int vest = level(p.server, z.getItemBySlot(EquipmentSlot.CHEST)), helmet = level(p.server, z.getItemBySlot(EquipmentSlot.HEAD));
        boolean ap = d.getBoolean("ap");
        double time = (d.getLong("last") - d.getLong("first")) / 20.0;
        MutableComponent out = text("[Dummy] ", ChatFormatting.GOLD).append(weapon(p)).append(" > ").append(text(d.getString("name"), ChatFormatting.YELLOW))
                .append(text(String.format(Locale.ROOT, ": %d %s%s, %s damage, ", hits, hits == 1 ? "hit" : "hits", heads > 0 ? " (" + heads + " head)" : "", num(d.getFloat("sum")))
                        + (killed ? String.format(Locale.ROOT, "killed in %.2f s", time) : String.format(Locale.ROOT, "%.2f s, %s left", time, num(z.getHealth() + z.getAbsorptionAmount()))), ChatFormatting.WHITE));
        String rule = sniper > 0 ? "sniper tier " + sniper : "vest " + LEVELS[vest] + ", helmet " + LEVELS[helmet] + (ap ? ", AP: one level lower" : "");
        out.append(text(" | " + rule, ChatFormatting.GRAY));
        if (d.contains("base")) {
            float base = d.getFloat("base");
            out.append(text(" | to kill: " + DummyMeter.kills(base, false, sniper, ap)[vest] + " body, "
                    + DummyMeter.kills(base * d.getFloat("hm"), true, sniper, ap)[helmet] + " head", ChatFormatting.AQUA));
        }
        p.sendSystemMessage(out);
    }


    // ---------------------------------------------------------------- shooting range: target dummies of the mod dummmmmmy

    /*
     * That mod shows "damage since the first hit / (seconds since then + 1)" and only starts again after 15 s without a hit:
     * one shot of a .50 is its whole damage per "second", a short burst of a rifle far too little, pauses and the gun before count too.
     * Its line above the hotbar is replaced by ours (DummyMeter), sent in the same tick right after it.
     */
    private static final ResourceLocation TARGET = ResourceLocation.fromNamespaceAndPath("dummmmmmy", "target_dummy");
    private static final String TEST = "mcv.dummy.test";

    private static final class Line {
        final DummyMeter meter = new DummyMeter();
        LivingEntity target;
        boolean head, fresh, blast, ap;
        int sniper;
        /** Gun id and fire mode ("auto") of the last hit, "" = no gun. */
        String gun = "", mode = "";
        /** Gun damage of the last shot before armor (times the head multiplier), 0 = unknown. */
        float raw;
    }

    /** By player; a handful of numbers each, so nobody is removed before the server stops. */
    private static final Map<UUID, Line> LINES = new HashMap<>();

    private static boolean target(Entity e) { return BuiltInRegistries.ENTITY_TYPE.getKey(e.getType()).equals(TARGET); }

    @SubscribeEvent
    static void onStart(ServerAboutToStartEvent e) {
        LINES.clear();
        auto = false;
        if (ModList.get().isLoaded("tacz")) Gun.register();
    }

    /** TaCZ hurts twice per bullet (the part that ignores armor on its own): two numbers fly off the dummy. Put together into one. */
    @SubscribeEvent(priority = EventPriority.HIGH)
    static void onTargetIncoming(LivingIncomingDamageEvent e) {
        if (!target(e.getEntity()) || !ModList.get().isLoaded("tacz") || !Gun.isBullet(e.getSource())) return;
        float all = Gun.takeDamage(e.getSource().getDirectEntity(), e.getEntity());
        if (all > 0) e.setAmount(all);
        else if (all == 0) e.setAmount(0); // not canceled: NeoForge would keep the damage container of every canceled hit
    }

    @SubscribeEvent
    static void onTargetDamage(LivingDamageEvent.Post e) {
        if (!target(e.getEntity()) || e.getNewDamage() <= 0 || !(e.getSource().getEntity() instanceof ServerPlayer p)) return;
        Line line = LINES.computeIfAbsent(p.getUUID(), u -> new Line());
        ItemStack stack = p.getMainHandItem();
        double now = p.serverLevel().getGameTime() / 20.0;
        line.target = e.getEntity();
        line.fresh = true;
        line.head = line.blast = line.ap = false;
        line.sniper = 0;
        line.gun = line.mode = "";
        if (isGun(stack)) Gun.measure(line, p, stack, e.getSource(), now, e.getNewDamage());
        else line.meter.hit(stack.getItem().toString(), 0, now, now, e.getNewDamage(), false);
    }

    /** After the tick of the dummy, so after the line of its own mod. */
    @SubscribeEvent
    static void onTargetTick(EntityTickEvent.Post e) {
        if (LINES.isEmpty() || e.getEntity().level().isClientSide || !target(e.getEntity())) return;
        LINES.forEach((id, line) -> {
            if (!line.fresh || line.target != e.getEntity()) return;
            line.fresh = false;
            ServerPlayer p = e.getEntity().getServer().getPlayerList().getPlayer(id);
            if (p != null) p.displayClientMessage(line(p, line), true);
            line.target = null;
        });
    }

    /**
     * "M4A1 (auto): 5.7 damage | 76 body DPS, 1.4 s (table 72) | Hits to kill 6, armor 8 / 11 / 14 / 16".
     * Body, head or "3/12 head": the hits in the time the DPS is over. Table: body DPS of docs/balance_dps.md for this mode.
     */
    private static Component line(ServerPlayer p, Line line) {
        double dps = line.meter.dps();
        MutableComponent out = weapon(p).append(": ").append(text(num(line.meter.last()) + (line.head ? " head damage" : " damage"), line.head ? ChatFormatting.RED : ChatFormatting.WHITE));
        if (dps > 0) {
            int heads = line.meter.heads(), shots = line.meter.shots();
            String kind = heads == 0 ? " body DPS" : heads == shots ? " head DPS" : " DPS, " + heads + "/" + shots + " head";
            double table = line.gun.isEmpty() ? -1 : Tune.tableDps(p.server, line.gun, line.mode);
            out.append(text(" | ", ChatFormatting.DARK_GRAY)).append(text(Math.round(dps) + kind + String.format(Locale.ROOT, ", %.1f s", line.meter.seconds())
                    + (table > 0 ? " (table " + Math.round(table) + ")" : ""), ChatFormatting.GOLD));
        }
        boolean bare = line.target.getItemBySlot(EquipmentSlot.CHEST).isEmpty() && line.target.getItemBySlot(EquipmentSlot.HEAD).isEmpty();
        if (dps > 0 && bare && !line.blast && line.raw > 0) { // a dummy with armor has already taken it off; blasts have their own armor rules
            int[] n = DummyMeter.kills(line.raw, line.head, line.sniper, line.ap);
            out.append(text(" | ", ChatFormatting.DARK_GRAY)).append(text("Hits to kill " + n[0] + ", armor " + n[1] + " / " + n[2] + " / " + n[3] + " / " + n[4], ChatFormatting.GRAY));
        }
        return out;
    }

    /** /mcv dummy: a target dummy like those of the range 5 blocks in front of the caller; again = away with it. */
    static LiteralArgumentBuilder<CommandSourceStack> testCommand() {
        return Commands.literal("dummy").executes(ctx -> {
            CommandSourceStack src = ctx.getSource();
            ServerPlayer p = src.getPlayerOrException();
            List<Entity> old = new ArrayList<>();
            for (ServerLevel l : src.getServer().getAllLevels()) l.getAllEntities().forEach(x -> { if (x != null && x.getTags().contains(TEST)) old.add(x); });
            old.forEach(Entity::discard);
            if (!old.isEmpty()) return done(src, "test dummy removed");
            ServerLevel level = p.serverLevel();
            Entity z = BuiltInRegistries.ENTITY_TYPE.getOptional(TARGET).map(t -> t.create(level)).orElse(null);
            if (z == null) {
                src.sendFailure(Component.literal("The mod MmmMmmMmmMmm (dummmmmmy) is missing"));
                return 0;
            }
            Direction to = p.getDirection();
            BlockPos at = null;
            for (int i = 0; i <= 8 && at == null; i++) { // same height, 1 down, 1 up, 2 down, ...; it falls apart without a block below
                BlockPos b = p.blockPosition().relative(to, 5).above(i % 2 == 0 ? i / 2 : -(i + 1) / 2);
                if (level.getBlockState(b.below()).isFaceSturdy(level, b.below(), Direction.UP) && level.noCollision(z.getType().getSpawnAABB(b.getX() + 0.5, b.getY(), b.getZ() + 0.5))) at = b;
            }
            if (at == null) {
                src.sendFailure(Component.literal("No room for a dummy 5 blocks in front of you"));
                return 0;
            }
            float yaw = to.getOpposite().toYRot();
            z.addTag(TEST);
            z.moveTo(at.getX() + 0.5, at.getY(), at.getZ() + 0.5, yaw, 0);
            z.setYHeadRot(yaw);
            z.setYBodyRot(yaw);
            level.addFreshEntity(z);
            return done(src, "Shoot it. The line above the hotbar: damage of the last shot, damage per second, hits to kill with the free armor, then Scout / Patrol / Assault / Juggernaut. /mcv dummy again removes it.");
        });
    }

    // ---------------------------------------------------------------- other mods

    /** Own class: only loaded when TaCZ is installed. */
    private static final class Gun {
        static boolean is(ItemStack stack) { return IGun.getIGunOrNull(stack) != null; }

        /** " (auto)" for a gun with more than one fire mode, else "". */
        static String mode(ItemStack stack) {
            IGun gun = IGun.getIGunOrNull(stack);
            var index = TimelessAPI.getCommonGunIndex(gun.getGunId(stack)).orElse(null);
            return index == null || index.getGunData().getFireModeSet().size() < 2 ? "" : " (" + gun.getFireMode(stack).name().toLowerCase(Locale.ROOT) + ")";
        }

        static Component name(ItemStack stack) {
            return TimelessAPI.getCommonGunIndex(IGun.getIGunOrNull(stack).getGunId(stack))
                    .<Component>map(i -> Component.translatable(i.getPojo().getName())).orElseGet(stack::getHoverName);
        }

        private static boolean registered;
        /** The bullet that hits right now: whom, its whole damage (0 = already dealt) and if it is a hit on the head. */
        private static Entity bullet, victim;
        private static float damage, raw;
        private static boolean head;
        private static Entity rawBullet;
        private static float rawBase, rawHead;

        static void register() {
            if (registered) return; // a singleplayer world is started again and again
            registered = true;
            // Gun damage before armor, as Ballistics takes it: ZeroContact replaces the base amount with the damage after armor
            NeoForge.EVENT_BUS.addListener(EventPriority.HIGHEST, (EntityHurtByGunEvent.Pre e) -> {
                if (e.getLogicalSide().isClient() || e.getHurtEntity() == null || !Dummy.is(e.getHurtEntity()) && !target(e.getHurtEntity())) return;
                rawBullet = e.getBullet();
                rawBase = e.getBaseAmount();
                rawHead = e.getHeadshotMultiplier();
            });
            NeoForge.EVENT_BUS.addListener(EventPriority.LOWEST, (EntityHurtByGunEvent.Pre e) -> { // after ZeroContact and Ballistics
                if (e.getLogicalSide().isClient() || e.getHurtEntity() == null) return;
                if (Dummy.is(e.getHurtEntity())) { // the burst report of our dummies
                    CompoundTag d = data(e.getHurtEntity());
                    var server = e.getHurtEntity().getServer();
                    String gun = e.getGunId().toString();
                    if (rawBullet == e.getBullet()) {
                        d.putFloat("base", rawBase);
                        d.putFloat("hm", rawHead);
                    }
                    d.putBoolean("hd", e.isHeadShot()); // ZeroContact decides the head zone
                    d.putBoolean("ap", Ballistics.armorPiercing(e.getBullet()));
                    d.putInt("sn", server != null && Shop.category(server, gun).equals("sniper") ? Shop.gun(Shop.catalog(server), gun).get("tier").getAsInt() : 0);
                    return;
                }
                if (!target(e.getHurtEntity())) return;
                bullet = e.getBullet();
                victim = e.getHurtEntity();
                head = e.isHeadShot();
                damage = e.getBaseAmount() * (head ? e.getHeadshotMultiplier() : 1);
                raw = rawBullet == bullet ? rawBase * (head ? rawHead : 1) : 0;
            });
        }

        static boolean isBullet(DamageSource s) { return s.getDirectEntity() instanceof EntityKineticBullet && !s.is(DamageTypeTags.IS_EXPLOSION); }

        /** First call per hit: the whole damage. Second: 0. Not a hit we know: -1. */
        static float takeDamage(Entity by, Entity on) {
            if (by != bullet || on != victim) return -1;
            float all = Math.max(damage, 0);
            damage = 0;
            return all;
        }

        static void measure(Line line, ServerPlayer p, ItemStack stack, DamageSource source, double now, float dealt) {
            IGun gun = IGun.getIGunOrNull(stack);
            ResourceLocation id = gun.getGunId(stack);
            var index = TimelessAPI.getCommonGunIndex(id).orElse(null);
            boolean shot = isBullet(source), blast = source.is(DamageTypeTags.IS_EXPLOSION);
            if (index == null || !shot && !blast) { // hit with the gun in the hand
                line.meter.hit("melee", 0, now, now, dealt, false);
                return;
            }
            FireMode mode = gun.getFireMode(stack);
            GunData data = index.getGunData();
            double fired = source.getDirectEntity() instanceof EntityKineticBullet b ? (p.serverLevel().getGameTime() - b.tickCount) / 20.0 : now; // whole ticks first: pellets compare equal
            line.head = shot && head;
            line.raw = shot && source.getDirectEntity() == bullet ? raw : 0;
            line.blast = blast;
            line.ap = Ballistics.armorPiercing(source.getDirectEntity());
            var cat = Shop.category(p.server, id.toString());
            if (cat.equals("sniper")) line.sniper = Shop.gun(Shop.catalog(p.server), id.toString()).get("tier").getAsInt();
            line.gun = id.toString();
            line.mode = mode.name().toLowerCase(Locale.ROOT);
            line.meter.hit(id + "/" + mode, interval(p, stack, data, mode), fired, now, dealt, blast || data.getBulletData().getBulletAmount() > 1, line.head);
        }

        /** Seconds from shot to shot when the trigger is held: fire rate, pause between bursts, bolt, and the reload of guns with one shot. */
        private static double interval(ServerPlayer p, ItemStack stack, GunData data, FireMode mode) {
            double s = mode == FireMode.BURST ? data.getBurstData().getMinInterval() / Math.max(1, data.getBurstData().getCount())
                    : data.getShootInterval(p, mode, stack) / 1000.0;
            if (data.getBolt() == Bolt.MANUAL_ACTION) // pump guns have it in their script
                s += data.getScriptParam() != null && data.getScriptParam().get("bolt_time") instanceof Number n ? n.doubleValue() : Math.max(0, data.getBoltActionTime());
            return data.getAmmoAmount() == 1 ? Math.max(s, data.getReloadData().getCooldown().getEmptyTime()) : s;
        }

        static void draw(LivingEntity z) { IGunOperator.fromLivingEntity(z).draw(z::getMainHandItem); }

        /** Once per tick. Shots are dated inside the tick, so the rate is that of the gun, not a multiple of 50 ms. */
        static void shoot(LivingEntity z) {
            ItemStack stack = z.getMainHandItem();
            IGun gun = IGun.getIGunOrNull(stack);
            var index = TimelessAPI.getCommonGunIndex(gun.getGunId(stack)).orElse(null);
            if (index == null) return;
            IGunOperator op = IGunOperator.fromLivingEntity(z);
            ShooterDataHolder d = op.getDataHolder();
            if (d.currentGunItem == null) op.draw(z::getMainHandItem); // after a world reload
            if (!d.isAiming) op.aim(true); // the spread of somebody who stands and aims
            if (gun.getCurrentAmmoCount(stack) < 10) gun.setCurrentAmmoCount(stack, 30);
            FireMode mode = gun.getFireMode(stack);
            // burst: TaCZ's own pause between bursts decides, tried once per tick
            long interval = mode == FireMode.BURST ? 0 : Math.max(1, index.getGunData().getShootInterval(z, mode, stack));
            long now = GunTime.nowMillis() - d.baseTimestamp, at = Math.max(d.shootTimestamp + interval, now - (interval == 0 ? 0 : 50));
            ShootResult result = ShootResult.SUCCESS;
            for (; at <= now && result == ShootResult.SUCCESS; at += Math.max(1, interval)) result = op.shoot(z::getXRot, z::getYRot, at);
            if (result == ShootResult.NEED_BOLT) op.bolt();
        }
    }

    /** Own class: only loaded when Curios is installed. */
    private static final class Curio {
        static void set(LivingEntity e, String slot, ItemStack stack) {
            CuriosApi.getCuriosInventory(e).ifPresent(c -> c.setEquippedCurio(slot, 0, stack));
        }

        static void clear(LivingEntity e) {
            CuriosApi.getCuriosInventory(e).ifPresent(c -> c.getCurios().forEach((id, h) -> {
                for (int i = 0; i < h.getSlots(); i++) c.setEquippedCurio(id, i, ItemStack.EMPTY);
            }));
        }
    }

    private Dummy() {}
}
