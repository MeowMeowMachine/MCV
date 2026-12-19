package mcv.mcvfog;

import net.minecraft.ChatFormatting;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.MutableComponent;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.level.entity.EntityTypeTest;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.scores.PlayerScoreEntry;
import net.minecraft.commands.Commands;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.neoforge.event.RegisterCommandsEvent;
import net.neoforged.neoforge.event.tick.ServerTickEvent;

import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.TreeSet;
import java.util.UUID;
import java.util.function.ToDoubleFunction;

/**
 * Numbers of every player over all matches, shown in the hall of fame of the lobby. They are scoreboards, so they stay in the world and
 * also know players who are offline: mcv.s_kills, s_heads (kills with a headshot), s_deaths, s_wins, s_games, s_time (seconds in matches).
 * Wins and games: match/end of the datapack. Only matches with players on both sides count. Ranking of the podium: Podium.
 */
@EventBusSubscriber(modid = McvFog.MODID)
public final class Stats {
    /** K/D and headshot rate say nothing after two kills. */
    private static final int LEAST_KILLS = 10;

    /** /mcv podium test: made-up numbers (kills, heads, deaths, wins, games, time) that replace the real ones in the ranking. Never written to the scoreboards. */
    private static Map<String, int[]> fake;
    private static final List<String> FIELDS = List.of("kills", "heads", "deaths", "wins", "games", "time");

    private static int get(String what, String name) {
        if (fake != null && fake.containsKey(name)) return fake.get(name)[FIELDS.indexOf(what)];
        return Loot.score("mcv.s_" + what, name);
    }

    private static void add(String what, ServerPlayer p) {
        if (Loot.score("mcv.game", "#both") == 1) Loot.setScore("mcv.s_" + what, p.getScoreboardName(), get(what, p.getScoreboardName()) + 1);
    }

    static void kill(ServerPlayer p, boolean head) {
        add("kills", p);
        if (head) add("heads", p);
    }

    static void death(ServerPlayer p) { add("deaths", p); }

    @SubscribeEvent
    public static void onTick(ServerTickEvent.Post e) {
        if (e.getServer().getTickCount() % 100 == 0) statues(e.getServer());
        if (e.getServer().getTickCount() % 20 != 0 || !Loot.matchRunning() || Loot.score("mcv.game", "#paused") == 1 || Loot.score("mcv.game", "#state") == 5) return;
        for (ServerPlayer p : e.getServer().getPlayerList().getPlayers()) if (p.getTags().contains("mcv.player")) {
            add("time", p);
            face(p);
        }
    }

    /** Account and arm width of everybody who played: the statue of an offline player needs them. */
    private static final ResourceLocation FACES = ResourceLocation.fromNamespaceAndPath("mcv", "faces");

    private static void face(ServerPlayer p) {
        CompoundTag all = p.server.getCommandStorage().get(FACES), f = new CompoundTag();
        f.putUUID("uuid", p.getUUID());
        f.putBoolean("slim", p.getGameProfile().getProperties().get("textures").stream()
                .anyMatch(t -> new String(Base64.getDecoder().decode(t.value()), StandardCharsets.UTF_8).contains("\"slim\"")));
        if (all.getCompound(p.getScoreboardName()).equals(f)) return;
        all = all.copy();
        all.put(p.getScoreboardName(), f);
        p.server.getCommandStorage().set(FACES, all);
    }

    static double kd(int kills, int deaths) { return (double) kills / Math.max(1, deaths); }

    private static double kd(String n) { return kd(get("kills", n), get("deaths", n)); }

    private static double heads(String n) { return 100.0 * get("heads", n) / Math.max(1, get("kills", n)); }

    static String time(int seconds) { return seconds < 3600 ? seconds / 60 + " min" : String.format(Locale.ROOT, "%d h %02d min", seconds / 3600, seconds / 60 % 60); }

    /** Names with at least this score, best first. */
    private static List<String> best(MinecraftServer server, String what, int least, ToDoubleFunction<String> value) {
        var o = server.getScoreboard().getObjective("mcv.s_" + what);
        return o == null ? List.of() : server.getScoreboard().listPlayerScores(o).stream().filter(s -> s.value() >= least).map(PlayerScoreEntry::owner)
                .sorted(Comparator.comparingDouble(value).reversed().thenComparing(n -> -kd(n)).thenComparing(n -> n)).toList();
    }

    /** The statues on the podium (Easy NPC, lobby/npcs, tags mcv.statue.top.1 to 3) get the skins of the top 3. Gun, armor and pose stay as they are.
     *  An empty place: the statue and the gun on its back sink DEPTH blocks into the ground, nobody sees them, and npcs does not summon a new one. */
    static void statues(MinecraftServer server) {
        List<Podium.Row> top = ranking(server);
        ServerLevel level = server.overworld();
        rankingBoard(level);
        for (Entity old : List.copyOf(level.getEntities(EntityTypeTest.forClass(Mob.class), m -> m.getTags().contains("mcv.statue.top")))) {
            int place = old.getTags().contains("mcv.statue.top.1") ? 1 : old.getTags().contains("mcv.statue.top.2") ? 2 : 3;
            String name = top.size() >= place ? top.get(place - 1).name() : null;
            CompoundTag face = name == null ? null : face(server, name);
            sink(level, old, face == null);
            if (face == null) continue;
            CompoundTag t = new CompoundTag(), skin = new CompoundTag();
            if (!old.save(t) || t.getCompound("SkinData").getString("Name").equals(name)) continue;
            skin.putString("Type", "PLAYER_SKIN");
            skin.putString("Name", name);
            skin.putUUID("UUID", face.getUUID("uuid"));
            t.put("SkinData", skin);
            t.putString("id", face.getBoolean("slim") ? "easy_npc:humanoid_slim" : "easy_npc:humanoid"); // thin arms are another entity
            t.remove("UUID");
            Entity fresh = EntityType.loadEntityRecursive(t, level, e -> e);
            if (fresh != null && level.addFreshEntity(fresh)) old.discard();
        }
    }

    private static final int DEPTH = 90; // under the lobby floor, still inside the distance=..100 of lobby/npcs (no new Steve)

    private static boolean sunk(Entity e) { return e.getPersistentData().getBoolean("mcv_sunk"); }

    /** Statue and the displays at its place (mcv.statue_back) go down or come back up. A gun that npcs summoned again above goes down too. */
    private static void sink(ServerLevel level, Entity statue, boolean down) {
        double home = statue.getY() + (sunk(statue) ? DEPTH : 0);
        AABB up = new AABB(statue.getX() - 1, home - 0.5, statue.getZ() - 1, statue.getX() + 1, home + 2.5, statue.getZ() + 1);
        List<Entity> all = new java.util.ArrayList<>(List.of(statue));
        all.addAll(level.getEntities(EntityType.ITEM_DISPLAY, up, d -> d.getTags().contains("mcv.statue_back")));
        all.addAll(level.getEntities(EntityType.ITEM_DISPLAY, up.move(0, -DEPTH, 0), d -> d.getTags().contains("mcv.statue_back")));
        for (Entity e : all) {
            if (sunk(e) == down) continue;
            e.getPersistentData().putBoolean("mcv_sunk", down);
            e.teleportTo(e.getX(), e.getY() + (down ? -DEPTH : DEPTH), e.getZ());
        }
    }

    /** Account and arm width for a statue: test entry, stored face, the online player, or the profile cache. Null: unknown, no statue. */
    private static CompoundTag face(MinecraftServer server, String name) {
        CompoundTag f = fake != null && FAKE_FACES.containsKey(name) ? FAKE_FACES.get(name) : server.getCommandStorage().get(FACES).getCompound(name);
        if (!f.isEmpty()) return f;
        UUID id = null;
        ServerPlayer p = server.getPlayerList().getPlayerByName(name);
        if (p != null) id = p.getUUID();
        else if (server.getProfileCache() != null) id = server.getProfileCache().get(name).map(com.mojang.authlib.GameProfile::getId).orElse(null);
        if (id == null) return null;
        f = new CompoundTag();
        f.putUUID("uuid", id);
        return f;
    }

    /** Who counts: at least one match to the end, or a minute in matches (matches that were stopped count no game). */
    private static boolean played(String n) { return get("games", n) >= 1 || get("time", n) >= 60; }

    private static List<Podium.Row> cache = List.of();
    private static int cacheTick = -1;

    /** Everybody with points, best first (Podium has the rule). Worked out once per tick. */
    static List<Podium.Row> ranking(MinecraftServer server) {
        if (cacheTick == server.getTickCount()) return cache;
        TreeSet<String> names = new TreeSet<>();
        if (fake != null) names.addAll(fake.keySet());
        else for (String what : List.of("games", "time")) {
            var o = server.getScoreboard().getObjective("mcv.s_" + what);
            if (o != null) server.getScoreboard().listPlayerScores(o).forEach(s -> names.add(s.owner()));
        }
        Map<String, double[]> values = new LinkedHashMap<>();
        for (String n : names) if (played(n)) values.put(n, new double[]{get("kills", n), get("heads", n),
                get("kills", n) >= LEAST_KILLS ? kd(n) : 0, get("wins", n), get("time", n)});
        cacheTick = server.getTickCount();
        return cache = Podium.rank(values);
    }

    /** The three on the podium. */
    static List<String> top(MinecraftServer server) { return ranking(server).stream().limit(3).map(Podium.Row::name).toList(); }

    private static String bestLine(Podium.Row r) {
        String cat = Podium.CATEGORIES[r.best()];
        return r.place() == 1 ? "Top " + cat : cat + " #" + r.place();
    }

    /** Text above a place of the podium, 1 to 3. Empty place: no text. */
    static Component podium(MinecraftServer server, int place) {
        List<Podium.Row> top = ranking(server);
        if (top.size() < place) return Component.empty();
        Podium.Row r = top.get(place - 1);
        return Component.literal("#" + place + "  ").withStyle(ChatFormatting.GOLD, ChatFormatting.BOLD)
                .append(Component.literal(r.name()).withStyle(ChatFormatting.WHITE))
                .append(Component.literal("\nKills " + get("kills", r.name()) + "\nWins " + get("wins", r.name()) + "\nK/D " + String.format(Locale.ROOT, "%.2f", kd(r.name())))
                        .withStyle(s -> s.withColor(ChatFormatting.GRAY).withBold(false)));
    }

    /** The ranking board (tag mcv.text.best.5) stands 5 blocks in front of the podium texts, at the height of the other boards. Made here once, no datapack change. */
    private static void rankingBoard(ServerLevel level) {
        if (!level.getEntities(EntityType.TEXT_DISPLAY, d -> d.getTags().contains("mcv.text.best.5")).isEmpty()) return;
        Entity first = null, third = null;
        for (Entity d : level.getEntities(EntityType.TEXT_DISPLAY, d -> d.getTags().contains("mcv.lobby_text")))
            if (d.getTags().contains("mcv.text.top.1")) first = d; else if (d.getTags().contains("mcv.text.top.3")) third = d;
        if (first == null || third == null) return;
        try {
            CompoundTag t = net.minecraft.nbt.TagParser.parseTag("{id:\"minecraft:text_display\",Tags:[\"mcv.lobby_npc\",\"mcv.lobby_text\",\"mcv.text.best.5\"],billboard:\"fixed\",Rotation:[0f,0f],"
                    + "brightness:{sky:15,block:15},shadow:1b,background:0,line_width:240,transformation:{translation:[0f,0f,0f],left_rotation:[0f,0f,0f,1f],right_rotation:[0f,0f,0f,1f],scale:[0.8f,0.8f,0.8f]},text:'{\"text\":\"RANKING\"}'}");
            net.minecraft.nbt.ListTag pos = new net.minecraft.nbt.ListTag();
            pos.add(net.minecraft.nbt.DoubleTag.valueOf(first.getX()));
            pos.add(net.minecraft.nbt.DoubleTag.valueOf(third.getY() - 0.85));
            pos.add(net.minecraft.nbt.DoubleTag.valueOf(first.getZ() + 5));
            t.put("Pos", pos);
            Entity e = EntityType.loadEntityRecursive(t, level, x -> x);
            if (e != null) level.addFreshEntity(e);
        } catch (com.mojang.brigadier.exceptions.CommandSyntaxException ex) { throw new IllegalStateException(ex); }
    }

    // ---------------------------------------------------------------- /mcv podium refresh | test | test clear

    @SubscribeEvent
    public static void onStart(net.neoforged.neoforge.event.server.ServerAboutToStartEvent e) { fake = null; } // singleplayer keeps statics: test numbers of the last world stayed on

    @SubscribeEvent
    public static void onCommands(RegisterCommandsEvent e) { // merged into the /mcv of McvFog
        e.getDispatcher().register(Commands.literal("mcv").then(Commands.literal("podium").requires(s -> s.hasPermission(2))
                .then(Commands.literal("refresh").executes(ctx -> refresh(ctx.getSource().getServer(), "Podium refreshed")))
                .then(Commands.literal("test").executes(ctx -> {
                    fake = FAKE;
                    return refresh(ctx.getSource().getServer(), "Podium shows test numbers. Back: /mcv podium test clear");
                }).then(Commands.literal("clear").executes(ctx -> {
                    fake = null;
                    return refresh(ctx.getSource().getServer(), "Podium shows the real numbers again");
                })))));
    }

    private static int refresh(MinecraftServer server, String msg) {
        cacheTick = -1;
        statues(server);
        LobbyMenu.texts(server);
        server.getPlayerList().broadcastSystemMessage(Component.literal("[MCV] ").withStyle(ChatFormatting.GOLD)
                .append(Component.literal(msg + ": " + top(server)).withStyle(ChatFormatting.GRAY)), false);
        return 1;
    }

    /** Test numbers: kills, heads, deaths, wins, games, seconds. Default skins. */
    private static final Map<String, int[]> FAKE = new LinkedHashMap<>();
    private static final Map<String, CompoundTag> FAKE_FACES = new LinkedHashMap<>();

    private static void fake(String name, boolean slim, int[] uuid, int... stats) {
        FAKE.put(name, stats);
        CompoundTag f = new CompoundTag();
        f.putUUID("uuid", net.minecraft.core.UUIDUtil.uuidFromIntArray(uuid));
        f.putBoolean("slim", slim);
        FAKE_FACES.put(name, f);
    }

    static {
        fake("Player1", false, new int[]{1, 2, 3, 5}, 120, 40, 60, 9, 15, 9000);
        fake("Player2", true, new int[]{1, 2, 3, 6}, 95, 55, 40, 7, 14, 8200);
        fake("Player3", false, new int[]{1, 2, 3, 7}, 80, 20, 70, 10, 18, 11000);
        fake("Player4", false, new int[]{1, 2, 3, 8}, 40, 10, 45, 3, 8, 4000);
        fake("Player5", true, new int[]{1, 2, 3, 9}, 8, 2, 12, 1, 2, 900);
        fake("Nobody", false, new int[]{1, 2, 3, 4}, 0, 0, 0, 0, 0, 30); // under a minute, no full match: does not rank
    }

    /** A board on the wall: 1 ranking (points of the podium), 2 K/D, 4 play time. Place 3 is the figure that shows everybody himself (actor/Mirror). */
    static Component board(MinecraftServer server, int id) {
        if (id == 5) {
            List<Podium.Row> rows = ranking(server);
            MutableComponent out = Component.empty().append(Component.literal("RANKING").withStyle(ChatFormatting.GOLD, ChatFormatting.BOLD));
            for (int i = 0; i < 5; i++) {
                out.append(Component.literal("\n" + (i + 1) + ".  ").withStyle(ChatFormatting.GRAY));
                if (i >= rows.size()) out.append(Component.literal("-").withStyle(ChatFormatting.DARK_GRAY));
                else out.append(Component.literal(rows.get(i).name() + "  ").withStyle(ChatFormatting.WHITE))
                        .append(Component.literal(rows.get(i).points() + " pts").withStyle(ChatFormatting.GREEN));
            }
            return out;
        }
        ToDoubleFunction<String> value = switch (id) { case 1 -> n -> get("kills", n); case 2 -> Stats::kd; default -> n -> get("time", n); };
        // K/D and kills: everybody who played (the ranking list), not only those with kills or a score entry
        List<String> names = id == 4 ? best(server, "time", 60, value)
                : ranking(server).stream().map(Podium.Row::name).sorted(Comparator.comparingDouble(value).reversed().thenComparing(n -> n)).toList();
        MutableComponent t = Component.literal(id == 1 ? "TOTAL KILLS" : id == 2 ? "K / D" : "PLAY TIME").withStyle(ChatFormatting.GOLD, ChatFormatting.BOLD);
        MutableComponent out = Component.empty().append(t);
        for (int i = 0; i < 5; i++) {
            String n = i < names.size() ? names.get(i) : null;
            out.append(Component.literal("\n" + (i + 1) + ".  ").withStyle(ChatFormatting.GRAY));
            if (n == null) out.append(Component.literal("-").withStyle(ChatFormatting.DARK_GRAY));
            else out.append(Component.literal(n + "  ").withStyle(ChatFormatting.WHITE)).append(Component.literal(switch (id) {
                case 1 -> String.valueOf(get("kills", n));
                case 2 -> String.format(Locale.ROOT, "%.2f", kd(n));
                default -> time(get("time", n));
            }).withStyle(ChatFormatting.GREEN));
        }
        return out;
    }

    /** Own name above the figure in the hall of fame. */
    public static Component name(ServerPlayer p) { return Component.literal(p.getScoreboardName()).withStyle(ChatFormatting.GOLD, ChatFormatting.BOLD); }

    /** Own numbers below the name. */
    public static Component numbers(ServerPlayer p) {
        String n = p.getScoreboardName();
        int wins = get("wins", n), games = get("games", n);
        MutableComponent t = Component.empty();
        line(t, "Kills ", get("kills", n), " / Deaths ", get("deaths", n), "\nK/D ", String.format(Locale.ROOT, "%.2f", kd(n)));
        line(t, "\nWins ", wins, " / Losses ", Math.max(0, games - wins), "");
        line(t, "\nHeadshots ", String.format(Locale.ROOT, "%.0f%%", heads(n)), "", "", "");
        line(t, "\nGames ", games, "", "", "");
        line(t, "\nPlay time ", time(get("time", n)), "", "", "");
        return t;
    }

    private static void line(MutableComponent t, Object... parts) {
        for (int i = 0; i < parts.length; i++) t.append(Component.literal(parts[i].toString()).withStyle(i % 2 == 0 ? ChatFormatting.GRAY : ChatFormatting.WHITE));
    }

    private Stats() {}
}
