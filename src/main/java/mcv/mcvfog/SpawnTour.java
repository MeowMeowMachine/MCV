package mcv.mcvfog;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import net.minecraft.ChatFormatting;
import net.minecraft.core.BlockPos;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerPlayer;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/** Test help: takes the player through the spawn points of a playing area one after the other, the highest first. */
final class SpawnTour {
    private static final Map<UUID, Integer> AT = new HashMap<>();
    private static final Map<UUID, String> TOUR = new HashMap<>();

    private SpawnTour() { }

    /** team: ct, t or ffa. area: from 1, 0 = the one of the current mode (Gun Game outside of tdm). */
    static boolean next(ServerPlayer p, String team, int area) {
        var game = p.server.getCommandStorage().get(Maps.GAME);
        String key = game.getString("map"), mode = game.getString("mode");
        JsonObject map = Maps.map(p.server, key);
        BlockPos o = Maps.origin(p.server, key);
        if (map == null || o == null) return false;
        List<JsonObject> areas = Maps.areas(map);
        int n = area > 0 ? area : Maps.areaOf(map, Maps.AREA_MODES.contains(mode) ? mode : "gungame");
        if (n < 1 || n > areas.size() || !areas.get(n - 1).has(team)) return false;
        List<JsonArray> points = new ArrayList<>();
        areas.get(n - 1).getAsJsonArray(team).forEach(e -> points.add(e.getAsJsonArray()));
        if (points.isEmpty()) return false;
        points.sort(Comparator.comparingInt(a -> -a.get(1).getAsInt()));
        String tour = key + n + team;
        int i = tour.equals(TOUR.put(p.getUUID(), tour)) ? (AT.getOrDefault(p.getUUID(), -1) + 1) % points.size() : 0;
        AT.put(p.getUUID(), i);
        JsonArray a = points.get(i);
        p.teleportTo(p.server.overworld(), o.getX() + a.get(0).getAsInt() + 0.5, o.getY() + a.get(1).getAsInt(), o.getZ() + a.get(2).getAsInt() + 0.5,
                a.size() > 3 ? a.get(3).getAsFloat() : 0, 0);
        p.sendSystemMessage(Component.literal("[MCV] ").withStyle(ChatFormatting.GOLD).append(Component.literal(
                areas.get(n - 1).get("name").getAsString() + " " + team + " " + (i + 1) + "/" + points.size() + " " + a).withStyle(ChatFormatting.AQUA)));
        return true;
    }
}
