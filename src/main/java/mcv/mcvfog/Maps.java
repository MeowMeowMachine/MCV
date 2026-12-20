package mcv.mcvfog;

import net.minecraft.world.level.block.state.BlockState;
import net.neoforged.neoforge.event.server.ServerStoppingEvent;
import java.util.stream.LongStream;
import java.util.Deque;
import java.util.ArrayDeque;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.mojang.logging.LogUtils;
import net.minecraft.ChatFormatting;
import net.minecraft.core.BlockPos;
import net.minecraft.core.particles.ParticleTypes;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.IntTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.nbt.Tag;
import net.minecraft.network.chat.ClickEvent;
import net.minecraft.network.chat.Component;
import net.minecraft.network.protocol.game.ClientboundInitializeBorderPacket;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.level.TicketType;
import net.minecraft.server.packs.resources.ResourceManager;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.border.WorldBorder;
import net.minecraft.world.level.block.entity.StructureBlockEntity;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.phys.Vec3;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.neoforge.event.server.ServerStartedEvent;
import net.neoforged.neoforge.event.tick.ServerTickEvent;
import org.slf4j.Logger;

import java.io.Reader;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * Maps: one file data/mcv/map/<key>.json each. All coordinates in it are offsets from the anchor = min corner of the schematic.
 * The anchor of a placed map is kept in storage mcv:game origin.<key>. It is set by a command, or found by itself: structure
 * blocks in data mode with the text "mcv:<key> <dx> <dy> <dz>" (own offset) are part of the schematic.
 */
@EventBusSubscriber(modid = McvFog.MODID)
public final class Maps {
    private static final Logger LOG = LogUtils.getLogger();
    static final ResourceLocation GAME = ResourceLocation.fromNamespaceAndPath("mcv", "game");
    private static final TicketType<String> TICKET = TicketType.create("mcvfog_map", Comparator.<String>naturalOrder());

    // ---------------------------------------------------------------- data files

    private static ResourceManager loadedFrom;
    private static final List<JsonObject> MAPS = new ArrayList<>();
    private static JsonObject modes = new JsonObject();

    private static void load(MinecraftServer server) {
        ResourceManager rm = server.getResourceManager(); // a new object after every /reload
        if (rm == loadedFrom) return;
        loadedFrom = rm;
        MAPS.clear();
        rm.listResources("map", id -> id.getNamespace().equals("mcv") && id.getPath().endsWith(".json")).forEach((id, res) -> {
            try (Reader in = res.openAsReader()) {
                MAPS.add(JsonParser.parseReader(in).getAsJsonObject());
            } catch (Exception e) {
                LOG.error("mcvfog: cannot read {}", id, e);
            }
        });
        MAPS.sort(Comparator.comparingInt(m -> m.get("id").getAsInt()));
        try (Reader in = rm.getResourceOrThrow(ResourceLocation.fromNamespaceAndPath("mcv", "lobby/modes.json")).openAsReader()) {
            modes = JsonParser.parseReader(in).getAsJsonObject();
        } catch (Exception e) {
            LOG.error("mcvfog: cannot read lobby/modes.json", e);
        }
    }

    static List<JsonObject> all(MinecraftServer server) {
        load(server);
        return MAPS;
    }

    static List<JsonObject> modes(MinecraftServer server) {
        load(server);
        List<JsonObject> out = new ArrayList<>();
        if (modes.has("modes")) for (JsonElement e : modes.getAsJsonArray("modes")) out.add(e.getAsJsonObject());
        return out;
    }

    /** Guns of the gun game, first to last. */
    static List<String> ladder(MinecraftServer server) {
        load(server);
        List<String> out = new ArrayList<>();
        if (modes.has("ladder")) for (JsonElement e : modes.getAsJsonArray("ladder")) out.add(e.getAsString());
        return out;
    }

    /** Gear ids of the armor for this gun of the gun game (1 = first), empty = only the standard armor. */
    static List<String> ladderArmor(MinecraftServer server, int gun) {
        load(server);
        JsonObject a = modes.getAsJsonObject("ladder_armor");
        List<String> out = new ArrayList<>();
        if (a != null && gun >= a.get("from").getAsInt()) for (JsonElement e : a.getAsJsonArray("gear")) out.add(e.getAsString());
        return out;
    }

    /** Attachments a gun of the gun game comes with (slot: id, or a list = a random one) and its rounds with them ("ammo"), null = none. */
    static JsonObject ladderParts(MinecraftServer server, String gun) {
        load(server);
        return modes.has("ladder_parts") ? modes.getAsJsonObject("ladder_parts").getAsJsonObject(gun) : null;
    }

    static JsonObject map(MinecraftServer server, String key) {
        for (JsonObject m : all(server)) if (m.get("key").getAsString().equals(key)) return m;
        return null;
    }

    // ---------------------------------------------------------------- anchor

    private static CompoundTag game(MinecraftServer server) { return server.getCommandStorage().get(GAME).copy(); }

    /** Min corner of the placed map, null = not placed yet. */
    static BlockPos origin(MinecraftServer server, String key) {
        ListTag l = server.getCommandStorage().get(GAME).getCompound("origin").getList(key, Tag.TAG_INT);
        return l.size() == 3 ? new BlockPos(l.getInt(0), l.getInt(1), l.getInt(2)) : null;
    }

    static void anchor(MinecraftServer server, String key, BlockPos pos) {
        CompoundTag game = game(server), all = game.getCompound("origin");
        ListTag l = new ListTag();
        for (int v : new int[]{pos.getX(), pos.getY(), pos.getZ()}) l.add(IntTag.valueOf(v));
        all.put(key, l);
        game.put("origin", all);
        server.getCommandStorage().set(GAME, game);
        Component text = Component.literal("[MCV] ").withStyle(ChatFormatting.GOLD)
                .append(Component.literal("Map " + key + " is at " + pos.toShortString() + ". It can be played now.").withStyle(ChatFormatting.GREEN));
        LOG.info("{}", text.getString());
        for (ServerPlayer p : server.getPlayerList().getPlayers()) if (p.hasPermissions(2)) p.sendSystemMessage(text);
    }

    /** Looks for anchor blocks near the players every 5 s, so a pasted or moved map is known without any command. */
    @SubscribeEvent
    public static void onTick(ServerTickEvent.Post e) {
        MinecraftServer server = e.getServer();
        fence(server, PER_TICK);
        if (server.getTickCount() % 100 != 0 || Loot.matchRunning()) return;
        for (ServerPlayer p : server.getPlayerList().getPlayers()) {
            if (p.level() != server.overworld()) continue;
            ChunkPos c = p.chunkPosition();
            for (int x = -8; x <= 8; x++) for (int z = -8; z <= 8; z++) {
                LevelChunk chunk = p.serverLevel().getChunkSource().getChunkNow(c.x + x, c.z + z);
                if (chunk == null) continue;
                for (var be : chunk.getBlockEntities().values()) if (be instanceof StructureBlockEntity s) found(server, s);
            }
        }
    }

    private static void found(MinecraftServer server, StructureBlockEntity s) {
        String[] t = s.getMetaData().split(" ");
        if (t.length != 4 || !t[0].startsWith("mcv:")) return;
        String key = t[0].substring(4);
        if (map(server, key) == null) return;
        try {
            BlockPos pos = s.getBlockPos().offset(-Integer.parseInt(t[1]), -Integer.parseInt(t[2]), -Integer.parseInt(t[3]));
            if (!pos.equals(origin(server, key))) anchor(server, key, pos);
        } catch (NumberFormatException ex) {
            LOG.warn("mcvfog: bad anchor text {}", s.getMetaData());
        }
    }

    // ---------------------------------------------------------------- points of the current map

    private static String current(MinecraftServer server) { return server.getCommandStorage().get(GAME).getString("map"); }

    private static Vec3 at(BlockPos o, JsonArray p) {
        return new Vec3(o.getX() + p.get(0).getAsInt() + 0.5, o.getY() + p.get(1).getAsInt(), o.getZ() + p.get(2).getAsInt() + 0.5);
    }

    private static JsonArray spawns(JsonObject map, String team) {
        JsonObject all = map.getAsJsonObject("spawns");
        return all.has(team) ? all.getAsJsonArray(team) : new JsonArray();
    }

    /** Makes this the current map. False: unknown, not placed, or it has no spawns. */
    static boolean use(MinecraftServer server, String key) {
        JsonObject map = map(server, key);
        if (map == null || origin(server, key) == null || spawns(map, "ct").isEmpty()) return false;
        CompoundTag game = game(server);
        game.putString("map", key);
        game.putString("map_name", map.get("name").getAsString());
        server.getCommandStorage().set(GAME, game);
        return true;
    }

    private static final List<ChunkPos> LOADED = new ArrayList<>();

    /** Loads the chunks around all spawns and sites and keeps them until release (end of the match). */
    static void preload(MinecraftServer server, String key) {
        release(server);
        JsonObject map = map(server, key);
        BlockPos o = origin(server, key);
        if (map == null || o == null) return;
        List<JsonElement> points = new ArrayList<>();
        for (String team : new String[]{"ct", "t", "ffa"}) {
            spawns(map, team).forEach(points::add);
            for (String mode : AREA_MODES) { // the mode of this match is not in the storage yet
                JsonObject own = own(map, mode, areaOf(map, mode));
                if (own != null && own.has(team)) own.getAsJsonArray(team).forEach(points::add);
            }
        }
        // ponytail: 5x5 chunks around every point, about 600 chunks for a big map. Only the points of the mode if memory gets short
        for (JsonElement site : map.getAsJsonObject("sites").asMap().values()) points.add(site);
        for (JsonElement p : points) {
            ChunkPos c = new ChunkPos(BlockPos.containing(at(o, p.getAsJsonArray())));
            if (LOADED.contains(c)) continue;
            LOADED.add(c);
            server.overworld().getChunkSource().addRegionTicket(TICKET, c, 2, "map");
        }
    }

    static void release(MinecraftServer server) {
        open(server);
        Kit.clean(server);
        for (ChunkPos c : LOADED) server.overworld().getChunkSource().removeRegionTicket(TICKET, c, 2, "map");
        LOADED.clear();
    }

    static boolean loaded(MinecraftServer server) {
        for (ChunkPos c : LOADED) if (!server.overworld().isPositionEntityTicking(c.getWorldPosition())) return false;
        return true;
    }

    private static final Map<String, Integer> NEXT = new HashMap<>();
    /** Spawn point and the tick somebody was put there. */
    private static final Map<JsonArray, Integer> USED = new HashMap<>();

    /** Modes whose playing area the host can choose. */
    static final List<String> AREA_MODES = List.of("tdm", "gungame");

    /** Playing areas of a map ("areas": name, border, own spawns), empty = always the whole map. */
    static List<JsonObject> areas(JsonObject map) {
        List<JsonObject> out = new ArrayList<>();
        if (map != null && map.has("areas")) for (JsonElement e : map.getAsJsonArray("areas")) out.add(e.getAsJsonObject());
        return out;
    }

    /** Number of the area (from 1): choice of the host (Area_<mode> mcv.config), else the one of the map file ("area_of"), 0 = none. */
    static int areaOf(JsonObject map, String mode) {
        int n = areas(map).size();
        if (n == 0 || !AREA_MODES.contains(mode)) return 0;
        int own = Loot.score("mcv.config", "Area_" + mode);
        return own >= 1 && own <= n ? own : map.getAsJsonObject("area_of").get(mode).getAsInt();
    }

    /** Own points and border of a mode, null = those of the map. */
    private static JsonObject own(JsonObject map, String mode, int area) {
        return area > 0 && area <= areas(map).size() && AREA_MODES.contains(mode) ? areas(map).get(area - 1) : map.getAsJsonObject(mode);
    }

    private static JsonObject own(MinecraftServer server, JsonObject map) { return own(map, game(server).getString("mode"), Loot.score("mcv.game", "#area")); }

    /** 1 v 1: the two places of this round (CT, T), near each other. Null in all other modes. */
    private static JsonArray[] pair;

    /** Before the players of a round are placed. */
    static void round(MinecraftServer server) {
        Kit.clean(server);
        Ultimate.round(server);
        NEXT.clear();
        USED.clear();
        pair = null;
        JsonObject map = map(server, current(server));
        Loot.setScore("mcv.game", "#area", map == null ? 0 : areaOf(map, game(server).getString("mode"))); // stays until the next round
        area(server, map);
        pair(server, map);
        close(server, map);
    }

    private static void pair(MinecraftServer server, JsonObject map) {
        if (map == null || !game(server).getString("mode").equals("duel") || spawns(map, "ffa").size() < 2) return;
        JsonArray all = spawns(map, "ffa");
        JsonArray a = all.get(server.overworld().random.nextInt(all.size())).getAsJsonArray(), b = null;
        for (JsonElement e : all) if (e != a && (b == null || far(a, e.getAsJsonArray()) < far(a, b))) b = e.getAsJsonArray();
        pair = server.overworld().random.nextBoolean() ? new JsonArray[]{a, b} : new JsonArray[]{b, a};
    }

    // ---------------------------------------------------------------- buy phase: barriers around the spawns

    /** Half width of the square around the spawn points of a side, in blocks. */
    private static final int FENCE = 16, FENCE_T = 10;

    /**
     * The host marks the T barrier with yellow wool around the spawn (one block per side is enough): the rectangle around all of it
     * {x0, x1, z0, z1}, null = none. Wool that belongs to the map is listed in the map file ("own_wool": boxes x0 y0 z0 x1 y1 z1).
     */
    private static int[] wool(ServerLevel level, BlockPos o, JsonObject map, BlockPos c) {
        int[] out = null;
        for (BlockPos at : BlockPos.betweenClosed(c.offset(-40, -8, -40), c.offset(40, 16, 40))) {
            if (!level.getBlockState(at).is(Blocks.YELLOW_WOOL) || own(map, at.subtract(o))) continue;
            int x = at.getX(), z = at.getZ();
            if (out == null) out = new int[]{x, x, z, z};
            out[0] = Math.min(out[0], x); out[1] = Math.max(out[1], x);
            out[2] = Math.min(out[2], z); out[3] = Math.max(out[3], z);
        }
        return out;
    }

    private static boolean own(JsonObject map, BlockPos p) {
        if (map.has("own_wool")) for (JsonElement e : map.getAsJsonArray("own_wool")) {
            JsonArray b = e.getAsJsonArray();
            if (p.getX() >= b.get(0).getAsInt() && p.getY() >= b.get(1).getAsInt() && p.getZ() >= b.get(2).getAsInt()
                    && p.getX() <= b.get(3).getAsInt() && p.getY() <= b.get(4).getAsInt() && p.getZ() <= b.get(5).getAsInt()) return true;
        }
        return false;
    }

    /** Walls of barriers in the air around both spawns until the round is live. Their places are in the storage, so only they go away again. */
    private static void close(MinecraftServer server, JsonObject map) {
        open(server);
        fence(server, Integer.MAX_VALUE);
        BlockPos o = origin(server, current(server));
        if (map == null || o == null || Loot.score("mcv.game", "#ladder") == 1) return;
        ServerLevel level = server.overworld();
        List<Long> walls = new ArrayList<>();
        for (int side = 0; side < 2; side++) {
            JsonArray points = pair != null ? new JsonArray() : points(server, side == 0 ? "ct" : "t");
            if (pair != null) points.add(pair[side]);
            if (points.isEmpty()) continue;
            int x0 = Integer.MAX_VALUE, x1 = Integer.MIN_VALUE, y0 = x0, y1 = x1, z0 = x0, z1 = x1;
            for (JsonElement e : points) {
                BlockPos at = BlockPos.containing(at(o, e.getAsJsonArray()));
                x0 = Math.min(x0, at.getX()); x1 = Math.max(x1, at.getX());
                y0 = Math.min(y0, at.getY()); y1 = Math.max(y1, at.getY());
                z0 = Math.min(z0, at.getZ()); z1 = Math.max(z1, at.getZ());
            }
            int minX = x0, maxX = x1, minZ = z0, maxZ = z1;
            // 1 v 1: the two places are near each other, the squares must not touch
            int r = pair == null ? side == 0 ? FENCE : FENCE_T : (int) Math.clamp(far(pair[0], pair[1]) / 3, 4, FENCE), cx = (x0 + x1) / 2, cz = (z0 + z1) / 2;
            x0 = Math.min(x0 - 3, cx - r); x1 = Math.max(x1 + 3, cx + r);
            z0 = Math.min(z0 - 3, cz - r); z1 = Math.max(z1 + 3, cz + r);
            int[] wool = side == 1 && pair == null ? wool(level, o, map, new BlockPos(cx, y0, cz)) : null;
            if (wool != null) { // never closer than the spawns themselves
                x0 = Math.min(minX - 2, wool[0]); x1 = Math.max(maxX + 2, wool[1]);
                z0 = Math.min(minZ - 2, wool[2]); z1 = Math.max(maxZ + 2, wool[3]);
            }
            // from the bottom of the map (sewers) to above the roofs; no lid, that would count as a roof for the weather (Indoor)
            for (BlockPos at : BlockPos.betweenClosed(x0, o.getY(), z0, x1, y1 + 30, z1)) {
                // two thick: a door in the wall is no air and stays, behind it is the second layer
                boolean wall = at.getX() <= x0 + 1 || at.getX() >= x1 - 1 || at.getZ() <= z0 + 1 || at.getZ() >= z1 - 1;
                if (wall && level.getBlockState(at).isAir()) walls.add(at.asLong());
            }
        }
        CompoundTag game = game(server);
        game.putLongArray("fence", walls);
        server.getCommandStorage().set(GAME, game); // first the note, then the blocks: a crash leaves nothing behind
        later(walls, o.getY() + 11, true);
    }

    /** The round is live, or the match is over. */
    static void open(MinecraftServer server) {
        CompoundTag game = game(server);
        if (game.contains("fence")) later(LongStream.of(game.getLongArray("fence")).boxed().toList(), origin(server, current(server)) instanceof BlockPos o ? o.getY() + 11 : 64, false);
    }

    /** Blocks of the fence still to change. All 15,000 in one tick were a hitch for everybody at both ends of the buy phase. */
    private static final Deque<Long> FENCES = new ArrayDeque<>();
    private static final int PER_TICK = 1000;
    private static boolean closing;

    /** Street height first: whoever walks meets a whole wall (or a whole gap) from the first tick on. */
    private static void later(List<Long> blocks, int street, boolean close) {
        FENCES.clear();
        blocks.stream().sorted(Comparator.comparingInt(at -> Math.abs(BlockPos.getY(at) - street))).forEach(FENCES::add);
        closing = close;
    }

    private static void fence(MinecraftServer server, int count) {
        if (FENCES.isEmpty()) return;
        ServerLevel level = server.overworld();
        for (; count > 0 && !FENCES.isEmpty(); count--) {
            BlockPos at = BlockPos.of(FENCES.poll());
            BlockState is = level.getBlockState(at);
            if (closing ? is.isAir() : is.is(Blocks.BARRIER)) level.setBlock(at, (closing ? Blocks.BARRIER : Blocks.AIR).defaultBlockState(), 2 | 16);
        }
        if (!FENCES.isEmpty() || closing) return;
        CompoundTag game = game(server); // the note goes last: after a crash the next round still knows the walls
        game.remove("fence");
        server.getCommandStorage().set(GAME, game);
    }

    @SubscribeEvent
    public static void onStopping(ServerStoppingEvent e) { fence(e.getServer(), Integer.MAX_VALUE); }

    private static double far(JsonArray a, JsonArray b) { return Math.hypot(a.get(0).getAsInt() - b.get(0).getAsInt(), a.get(2).getAsInt() - b.get(2).getAsInt()); }

    /** Round start: the points of the team one after the other, so nobody stands inside a teammate. */
    static void spawn(ServerPlayer p) {
        String team = team(p);
        if (team.equals("ffa")) {
            respawn(p);
            return;
        }
        if (pair != null) {
            teleport(p, pair[team.equals("ct") ? 0 : 1]);
            return;
        }
        JsonArray points = points(p, team);
        if (points.isEmpty()) return;
        int i = NEXT.merge(team, 1, Integer::sum);
        for (int k = 0; k < points.size(); k++) if (fresh(p, points.get((i + k) % points.size()).getAsJsonArray())) {
            i += k;
            break;
        }
        teleport(p, points.get(i % points.size()).getAsJsonArray());
    }

    /** Respawn: the point of all that is far from living enemies (one of the best third, so it cannot be camped). */
    static void respawn(ServerPlayer p) {
        JsonArray points = points(p, "ffa");
        if (points.isEmpty()) points = points(p, "ct");
        if (points.isEmpty()) return;
        BlockPos o = origin(p.server, current(p.server));
        List<JsonArray> all = new ArrayList<>();
        points.forEach(e -> all.add(e.getAsJsonArray()));
        // one point, one player
        List<JsonArray> free = all.stream().filter(a -> fresh(p, a) && p.server.getPlayerList().getPlayers().stream().noneMatch(q ->
                q != p && q.getTags().contains("mcv.alive") && !q.isSpectator() && q.position().distanceToSqr(at(o, a)) < 25)).toList();
        if (!free.isEmpty()) all.retainAll(free);
        all.sort(Comparator.comparingDouble(a -> -nearestEnemy(p, at(o, a))));
        teleport(p, all.get(p.getRandom().nextInt(Math.min(Math.max(3, all.size() / 3), all.size()))));
    }

    /** Nobody was put there in the last 5 seconds, and the place is not built over. */
    private static boolean fresh(ServerPlayer p, JsonArray point) {
        Integer used = USED.get(point);
        if (used != null && p.server.getTickCount() - used < 100) return false;
        BlockPos at = BlockPos.containing(at(origin(p.server, current(p.server)), point));
        ServerLevel level = p.server.overworld();
        return level.getBlockState(at).getCollisionShape(level, at).isEmpty() && level.getBlockState(at.above()).getCollisionShape(level, at.above()).isEmpty();
    }

    private static double nearestEnemy(ServerPlayer p, Vec3 at) {
        double best = 1e9;
        for (ServerPlayer q : p.server.getPlayerList().getPlayers())
            if (q != p && q.getTags().contains("mcv.alive") && !q.isSpectator() && (team(p).equals("ffa") || q.getTeam() != p.getTeam()))
                best = Math.min(best, q.position().distanceToSqr(at));
        return best;
    }

    private static String team(ServerPlayer p) {
        String t = p.getTeam() == null ? "" : p.getTeam().getName();
        return t.equals("mcv.ct") ? "ct" : t.equals("mcv.t") ? "t" : "ffa";
    }

    private static JsonArray points(ServerPlayer p, String team) { return points(p.server, team); }

    private static JsonArray points(MinecraftServer server, String team) {
        JsonObject map = map(server, current(server));
        if (map == null || origin(server, current(server)) == null) return new JsonArray();
        JsonObject own = own(server, map); // a mode can have its own points and a smaller area
        return own != null && own.has(team) ? own.getAsJsonArray(team) : spawns(map, team);
    }

    private static void teleport(ServerPlayer p, JsonArray point) {
        ServerLevel level = p.server.overworld();
        USED.put(point, p.server.getTickCount());
        Vec3 v = at(origin(p.server, current(p.server)), point);
        p.teleportTo(level, v.x, v.y, v.z, point.size() > 3 ? point.get(3).getAsFloat() : 0, 0);
        p.setRespawnPosition(level.dimension(), BlockPos.containing(v), 0, true, false);
    }

    /** 1 = A, 2 = B, 0 = no bomb site here. Height: 3 blocks up and down. */
    static int site(Entity e) {
        MinecraftServer server = e.getServer();
        JsonObject map = map(server, current(server));
        BlockPos o = origin(server, current(server));
        if (map == null || o == null) return 0;
        for (var site : map.getAsJsonObject("sites").entrySet()) {
            JsonArray a = site.getValue().getAsJsonArray();
            if (a.size() >= 8) { // [x, y, z, r, x0, z0, x1, z1]: plant cells x0..x1, z0..z1 (local), y as the point +-3
                BlockPos l = e.blockPosition().subtract(o);
                if (l.getX() >= a.get(4).getAsInt() && l.getX() <= a.get(6).getAsInt() && l.getZ() >= a.get(5).getAsInt() && l.getZ() <= a.get(7).getAsInt()
                        && Math.abs(e.getY() - o.getY() - a.get(1).getAsInt()) <= 3) return site.getKey().equals("b") ? 2 : 1;
                continue;
            }
            Vec3 d = e.position().subtract(at(o, a));
            double r = a.get(3).getAsInt() + 0.5; // a square like the yellow marking on the ground
            if (Math.abs(d.x) <= r && Math.abs(d.z) <= r && Math.abs(d.y) <= 3) return site.getKey().equals("b") ? 2 : 1;
        }
        return 0;
    }

    /** Test help: to ct, t, a or b of a map. */
    static boolean go(ServerPlayer p, String key, String where) {
        String k = key.isEmpty() ? current(p.server) : key;
        JsonArray a = point(p.server, k, where);
        BlockPos o = origin(p.server, k);
        if (a == null || o == null) return false;
        Vec3 v = at(o, a);
        while (v.y < o.getY() + 300 && !p.server.overworld().getBlockState(BlockPos.containing(v)).isAir()) v = v.add(0, 1, 0); // the middle of a site may be a statue
        p.teleportTo(p.server.overworld(), v.x, v.y, v.z, p.getYRot(), p.getXRot());
        return true;
    }

    private static JsonArray point(MinecraftServer server, String key, String where) {
        JsonObject map = map(server, key);
        if (map == null) return null;
        if (map.getAsJsonObject("sites").has(where)) return map.getAsJsonObject("sites").getAsJsonArray(where);
        return spawns(map, where).isEmpty() ? null : spawns(map, where).get(0).getAsJsonArray();
    }

    /** Anchor from a point the player can stand on (ct, t, a, b) instead of the corner under the ground. */
    static boolean anchorFrom(ServerPlayer p, String key, String where) {
        JsonArray a = point(p.server, key, where);
        if (a == null) return false;
        anchor(p.server, key, p.blockPosition().offset(-a.get(0).getAsInt(), -a.get(1).getAsInt(), -a.get(2).getAsInt()));
        return true;
    }

    /** For new maps: own position as an offset, a click copies it for the map file. */
    static boolean position(ServerPlayer p, String key) {
        BlockPos o = origin(p.server, key);
        if (o == null) return false;
        BlockPos d = p.blockPosition().subtract(o);
        String text = "[" + d.getX() + ", " + d.getY() + ", " + d.getZ() + ", " + Math.round(p.getYRot() / 45) * 45 % 360 + "]";
        p.sendSystemMessage(Component.literal("[MCV] ").withStyle(ChatFormatting.GOLD).append(Component.literal(text).withStyle(s -> s
                .withColor(ChatFormatting.AQUA).withClickEvent(new ClickEvent(ClickEvent.Action.COPY_TO_CLIPBOARD, text)))));
        return true;
    }

    /** Particles at all points of a map: sites as circles, spawns as columns. */
    static boolean show(ServerPlayer p, String key) {
        JsonObject map = map(p.server, key);
        BlockPos o = origin(p.server, key);
        if (map == null || o == null) return false;
        ServerLevel level = p.serverLevel();
        for (JsonElement s : map.getAsJsonObject("sites").asMap().values()) {
            Vec3 v = at(o, s.getAsJsonArray());
            double r = s.getAsJsonArray().get(3).getAsInt();
            for (int i = 0; i < 48; i++) {
                double a = i * Math.PI / 24;
                level.sendParticles(p, ParticleTypes.END_ROD, true, v.x + r * Math.cos(a), v.y + 1, v.z + r * Math.sin(a), 1, 0, 0, 0, 0);
            }
        }
        for (String team : new String[]{"ct", "t", "ffa"}) for (JsonElement s : spawns(map, team)) {
            Vec3 v = at(o, s.getAsJsonArray());
            level.sendParticles(p, team.equals("ct") ? ParticleTypes.SOUL_FIRE_FLAME : team.equals("t") ? ParticleTypes.FLAME : ParticleTypes.HAPPY_VILLAGER,
                    true, v.x, v.y + 1, v.z, 20, 0.2, 0.6, 0.2, 0);
        }
        return true;
    }

    // ---------------------------------------------------------------- zone (world border)

    /** Keeps the border of the world, once. */
    private static void zoneSave(MinecraftServer server) {
        var border = server.overworld().getWorldBorder();
        CompoundTag game = game(server);
        if (!game.contains("border")) {
            CompoundTag old = new CompoundTag();
            old.putDouble("x", border.getCenterX());
            old.putDouble("z", border.getCenterZ());
            old.putDouble("size", border.getSize());
            game.put("border", old);
            server.getCommandStorage().set(GAME, game);
        }
    }

    /** Border around a random centre, gets small within the round time. The old border of the world is kept in the storage. */
    static void zoneStart(MinecraftServer server, int ticks) {
        JsonObject map = map(server, current(server));
        BlockPos o = origin(server, current(server));
        if (map == null || o == null || !map.has("zones")) return;
        zoneSave(server);
        CompoundTag game = game(server);
        JsonArray zones = map.getAsJsonArray("zones");
        JsonArray c = zones.get(server.overworld().random.nextInt(zones.size())).getAsJsonArray();
        double x = c.get(0).getAsInt(), z = c.get(1).getAsInt(), size = map.get("zone_size").getAsDouble();
        if (pair != null) {
            x = (pair[0].get(0).getAsInt() + pair[1].get(0).getAsInt()) / 2.0;
            z = (pair[0].get(2).getAsInt() + pair[1].get(2).getAsInt()) / 2.0;
            size = far(pair[0], pair[1]) * 2 + 40;
        }
        CompoundTag zone = new CompoundTag(); // for zoneResume
        zone.putDouble("x", o.getX() + x + 0.5);
        zone.putDouble("z", o.getZ() + z + 0.5);
        zone.putDouble("size", size);
        zone.putInt("ticks", ticks);
        game.put("zone", zone);
        server.getCommandStorage().set(GAME, game);
        shrink(server, zone, ticks);
    }

    /** A mode with a smaller area (tdm): the border stands still around it until the end of the match. */
    private static void area(MinecraftServer server, JsonObject map) {
        JsonObject own = map == null ? null : own(server, map);
        BlockPos o = origin(server, current(server));
        if (own == null || o == null || !own.has("area")) return;
        zoneSave(server);
        JsonArray a = own.getAsJsonArray("area");
        var border = server.overworld().getWorldBorder();
        border.setDamageSafeZone(0);
        border.setDamagePerBlock(0.5);
        border.setCenter(o.getX() + a.get(0).getAsInt() + 0.5, o.getZ() + a.get(1).getAsInt() + 0.5);
        border.setSize(a.get(2).getAsInt());
        for (ServerPlayer p : server.getPlayerList().getPlayers()) border(p);
    }

    /** The match stood still (nobody online, restart): same centre, as small as it belongs to the time that is left. */
    static void zoneResume(MinecraftServer server) {
        area(server, map(server, current(server)));
        if (Loot.score("mcv.game", "#zone") != 1) return;
        CompoundTag zone = game(server).getCompound("zone");
        int left = Loot.score("mcv.game", "#timer");
        if (left <= 0 || zone.getInt("ticks") <= 0) return;
        zoneSave(server);
        shrink(server, zone, Math.min(left, zone.getInt("ticks")));
    }

    private static void shrink(MinecraftServer server, CompoundTag zone, int left) {
        var border = server.overworld().getWorldBorder();
        border.setDamageSafeZone(0);
        border.setDamagePerBlock(0.5);
        border.setCenter(zone.getDouble("x"), zone.getDouble("z"));
        border.lerpSizeBetween(5 + (zone.getDouble("size") - 5) * left / zone.getInt("ticks"), 5, left * 50L);
        for (ServerPlayer p : server.getPlayerList().getPlayers()) border(p);
    }

    /** The lobby is in the same world: players outside the match see no border, and it does not hurt them. */
    static void border(ServerPlayer p) {
        boolean match = p.getTags().contains("mcv.player") || p.getTags().contains("mcv.watching");
        p.connection.send(new ClientboundInitializeBorderPacket(match || !game(p.server).contains("border") ? p.server.overworld().getWorldBorder() : new WorldBorder()));
    }

    @SubscribeEvent
    public static void onDamage(net.neoforged.neoforge.event.entity.living.LivingIncomingDamageEvent e) {
        if (e.getSource().is(net.minecraft.world.damagesource.DamageTypes.OUTSIDE_BORDER) && e.getEntity().getServer() != null
                && game(e.getEntity().getServer()).contains("border") && !e.getEntity().getTags().contains("mcv.alive")) e.setCanceled(true);
    }

    static void zoneStop(MinecraftServer server) {
        CompoundTag game = game(server);
        if (!game.contains("border")) return;
        CompoundTag old = game.getCompound("border");
        var border = server.overworld().getWorldBorder();
        border.setCenter(old.getDouble("x"), old.getDouble("z"));
        border.setSize(old.getDouble("size"));
        border.setDamageSafeZone(5);
        border.setDamagePerBlock(0.2);
        game.remove("border");
        server.getCommandStorage().set(GAME, game);
    }

    /** After a crash in the middle of a match the world must not keep the small border. */
    @SubscribeEvent
    public static void onStart(ServerStartedEvent e) { started(e.getServer()); }

    static void started(MinecraftServer server) {
        LOADED.clear();
        NEXT.clear();
        open(server);
        zoneStop(server);
    }

    private Maps() {}
}
