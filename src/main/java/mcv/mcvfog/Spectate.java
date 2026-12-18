package mcv.mcvfog;

import net.minecraft.world.phys.HitResult;
import net.minecraft.world.level.ClipContext;
import net.minecraft.world.entity.Entity;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import net.minecraft.core.BlockPos;
import net.minecraft.network.chat.Component;
import net.minecraft.network.protocol.game.ClientboundSetCameraPacket;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.util.Mth;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.GameType;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.neoforge.event.entity.player.PlayerEvent;
import net.neoforged.neoforge.event.server.ServerStoppedEvent;
import net.neoforged.neoforge.event.tick.ServerTickEvent;
import net.neoforged.neoforge.network.PacketDistributor;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * Dead players of a match with rounds, until the next round. Score "Spectate mcv.config" (SettingsMenu):
 * 0 Competitive: locked in the eyes of a living teammate, so nobody can look for enemies. Left / right click: next / previous.
 *   Nobody left in the team: living enemies. Nobody at all: the own death place.
 * 1 Ghost: free flight, but not out of the map.
 * The camera goes back by itself before a spawn: the datapack sets the game mode first, and that resets it.
 */
@EventBusSubscriber(modid = McvFog.MODID)
public final class Spectate {
    /** Ticks: own corpse after the death, pause after the death of the watched player, not a spectator for this long = put back. */
    private static final int OWN = 40, PAUSE = 30, WRONG = 20;
    /** Free space around the map in blocks: sides, below the sewers, above the highest roof. */
    private static final int SIDE = 60, BELOW = 40, ABOVE = 120;

    /** One dead player. A new body (respawn, relog) gets a new one. */
    private static final class Seat {
        final ServerPlayer p;
        boolean locked;
        ServerPlayer at;      // watched, only when locked
        int last, since, wait, wrong;
        Vec3 home, pin, safe; // own death place, where he is held without a camera, last place inside the map
        McvFog.Watch sent;

        Seat(ServerPlayer p) { this.p = p; }
    }

    private static final Map<UUID, Seat> SEATS = new HashMap<>();

    static boolean ghost() { return Loot.score("mcv.config", "Spectate") == 1; }

    /** Waits for the next round. Modes with respawn do not count. */
    private static boolean waits(ServerPlayer p) {
        var tags = p.getTags();
        return tags.contains("mcv.player") && !tags.contains("mcv.alive") && !tags.contains("mcv.shoptest") && !p.isCreative()
                && Loot.matchRunning() && Loot.score("mcv.game", "#respawn") != 1;
    }

    /** Sneak would leave the camera in this tick. The client does not send it, this is for the ones that do. */
    @SubscribeEvent
    public static void onTickStart(ServerTickEvent.Pre e) {
        for (Seat s : SEATS.values()) if (s.locked) s.p.setShiftKeyDown(false);
    }

    @SubscribeEvent
    public static void onTick(ServerTickEvent.Post e) {
        for (ServerPlayer p : List.copyOf(e.getServer().getPlayerList().getPlayers())) if (p.isAlive()) tick(p, e.getServer().getTickCount());
    }

    private static void tick(ServerPlayer p, int now) {
        Seat s = SEATS.get(p.getUUID());
        if (!waits(p)) {
            if (s == null) return;
            SEATS.remove(p.getUUID());
            if (p.getCamera() != p) p.setCamera(p);
            PacketDistributor.sendToPlayer(p, McvFog.Watch.NONE);
            return;
        }
        AABB box = box(p.server);
        if (s == null || s.p != p) SEATS.put(p.getUUID(), s = seat(p, box, now));
        if (Killcam.runs(p)) s.wait = Math.max(s.wait, now + 10); // spectating starts when the replay is over
        if (!p.isSpectator()) {
            if (++s.wrong >= WRONG) p.setGameMode(GameType.SPECTATOR);
            return;
        }
        s.wrong = 0;
        if (s.locked == ghost()) { // the first tick in Competitive, or the host changed it
            s.locked = !s.locked;
            s.at = null;
            s.pin = s.home;
            if (p.getCamera() != p) p.setCamera(p);
        }
        if (s.locked) locked(p, s, now);
        if (s.at == null && box != null && !inside(p, box)) back(p, s, box);
        else if (p.getCamera() == p) s.safe = p.position();
        if (now % 4 == 0 || s.sent == null || s.since == now) show(p, s);
    }

    private static Seat seat(ServerPlayer p, AABB box, int now) {
        Seat s = new Seat(p);
        s.wait = now + Math.max(0, OWN - p.tickCount);
        s.home = p.getLastDeathLocation().filter(at -> at.dimension() == p.server.overworld().dimension())
                .map(at -> at.pos().getBottomCenter().add(0, 1, 0)).filter(v -> box == null || box.contains(v)).orElse(p.position());
        return s;
    }

    // ---------------------------------------------------------------- Competitive

    /** Who may be watched now: living teammates, without any the living enemies. */
    private static List<ServerPlayer> living(ServerPlayer p) {
        List<ServerPlayer> all = p.server.getPlayerList().getPlayers().stream()
                .filter(q -> q != p && q.isAlive() && !q.isSpectator() && q.getTags().contains("mcv.alive") && q.level() == p.server.overworld())
                .sorted(Comparator.comparingInt(ServerPlayer::getId)).toList();
        List<ServerPlayer> mates = all.stream().filter(q -> p.getTeam() != null && q.getTeam() == p.getTeam()).toList();
        return mates.isEmpty() ? all : mates;
    }

    private static void locked(ServerPlayer p, Seat s, int now) {
        List<ServerPlayer> living = living(p);
        Vec3 view = bombView(p, living);
        if (view != null) { // planted and no attacker alive: the dead attackers watch the bomb, not through the eyes of the defenders
            s.at = null;
            if (p.getCamera() != p) p.setCamera(p);
            if (!view.equals(s.pin)) {
                s.pin = view;
                Vec3 d = Bomb.bomb.position().subtract(view);
                p.teleportTo(p.server.overworld(), view.x, view.y, view.z, (float) (Mth.atan2(d.z, d.x) * Mth.RAD_TO_DEG) - 90,
                        (float) -(Mth.atan2(d.y, Math.sqrt(d.x * d.x + d.z * d.z)) * Mth.RAD_TO_DEG));
            } else if (p.position().distanceToSqr(s.pin) > 1) to(p, s.pin);
            return;
        }
        if (s.at != null && !living.contains(s.at)) { // dead or gone: a moment at his place
            s.pin = s.at.position();
            s.at = null;
            s.wait = now + PAUSE;
        }
        if (s.at == null && now >= s.wait) {
            int last = s.last;
            if (!living.isEmpty()) take(s, living.stream().filter(q -> q.getId() > last).findFirst().orElse(living.getFirst()), now);
            else s.pin = s.home;
        }
        if (s.at != null) {
            if (p.getCamera() != s.at) p.setCamera(s.at); // also after the teleport menu or a click on somebody else
            // a far player is unknown to the client at first and the packet is lost: say it again
            else if ((now - s.since) % (now - s.since < 20 ? 5 : 20) == 0) p.connection.send(new ClientboundSetCameraPacket(s.at));
            return;
        }
        if (p.getCamera() != p) p.setCamera(p);
        if (p.level() != p.server.overworld() || p.position().distanceToSqr(s.pin) > 1) to(p, s.pin);
    }

    /** Where a dead attacker stands to watch the planted bomb, null while an attacker lives or nothing is planted. */
    private static Vec3 bombView(ServerPlayer p, List<ServerPlayer> living) {
        Entity bomb = Bomb.bomb;
        if (bomb == null || !bomb.isAlive() || p.getTeam() == null || !p.getTeam().getName().equals("mcv.t")) return null;
        if (living.stream().anyMatch(q -> q.getTeam() == p.getTeam())) return null;
        for (int[] o : new int[][] {{3, 0}, {-3, 0}, {0, 3}, {0, -3}}) { // first side with free air at the eyes and a free line to the bomb
            Vec3 at = bomb.position().add(o[0], 2, o[1]), eye = at.add(0, 1.62, 0);
            if (bomb.level().getBlockState(BlockPos.containing(eye)).isAir() && bomb.level().clip(new ClipContext(eye, bomb.position().add(0, 0.3, 0),
                    ClipContext.Block.VISUAL, ClipContext.Fluid.NONE, bomb)).getType() == HitResult.Type.MISS) return at;
        }
        return bomb.position().add(0, 2, 0);
    }

    private static void take(Seat s, ServerPlayer at, int now) {
        s.at = at;
        s.last = at.getId();
        s.since = now;
        s.p.setCamera(at);
    }

    /** Click of a locked player. */
    static void next(ServerPlayer p, boolean back) {
        Seat s = SEATS.get(p.getUUID());
        int now = p.server.getTickCount();
        if (s == null || s.p != p || !s.locked || s.at == null || s.since == now || !waits(p)) return;
        List<ServerPlayer> living = living(p);
        int i = living.indexOf(s.at);
        if (i >= 0 && living.size() > 1) take(s, living.get(Math.floorMod(i + (back ? -1 : 1), living.size())), now);
    }

    // ---------------------------------------------------------------- screen

    /** Name, hotbar and held slot of the watched player, when something changed. */
    private static void show(ServerPlayer p, Seat s) {
        McvFog.Watch w = new McvFog.Watch(s.locked, Component.empty(), false, 0, List.of());
        if (p.getCamera() instanceof ServerPlayer q && q != p) {
            List<ItemStack> bar = new ArrayList<>();
            for (int i = 0; i < 9; i++) bar.add(q.getInventory().getItem(i).copy());
            w = new McvFog.Watch(s.locked, q.getDisplayName(), s.locked && living(p).size() > 1, q.getInventory().selected, bar);
        }
        McvFog.Watch o = s.sent;
        if (o != null && o.locked() == w.locked() && o.more() == w.more() && o.slot() == w.slot() && o.name().equals(w.name()) && ItemStack.listMatches(o.bar(), w.bar())) return;
        s.sent = w;
        PacketDistributor.sendToPlayer(p, w);
    }

    // ---------------------------------------------------------------- edge of the map

    /** The current map with free space around it. Null: no map. */
    static AABB box(MinecraftServer server) {
        String key = server.getCommandStorage().get(Maps.GAME).getString("map");
        JsonObject map = Maps.map(server, key);
        BlockPos o = Maps.origin(server, key);
        if (map == null || o == null) return null;
        AABB b = null;
        if (map.has("size")) {
            JsonArray size = map.getAsJsonArray("size");
            b = new AABB(0, 0, 0, size.get(0).getAsInt(), size.get(1).getAsInt(), size.get(2).getAsInt());
        } else for (JsonElement team : map.getAsJsonObject("spawns").asMap().values()) for (JsonElement e : team.getAsJsonArray()) {
            JsonArray a = e.getAsJsonArray(); // houses behind the last spawn: 100 blocks more
            AABB at = new AABB(new BlockPos(a.get(0).getAsInt(), a.get(1).getAsInt(), a.get(2).getAsInt())).inflate(100, 20, 100);
            b = b == null ? at : b.minmax(at);
        }
        return b == null ? null : new AABB(b.minX - SIDE, b.minY - BELOW, b.minZ - SIDE, b.maxX + SIDE, b.maxY + ABOVE, b.maxZ + SIDE).move(o);
    }

    private static boolean inside(ServerPlayer p, AABB box) { return p.level() == p.server.overworld() && box.contains(p.position()); }

    private static void to(ServerPlayer p, Vec3 v) { p.teleportTo(p.server.overworld(), v.x, v.y, v.z, p.getYRot(), Mth.clamp(p.getXRot(), -90, 90)); }

    /** Last place inside the map, else a living player of the round, else a spawn point. */
    private static void back(ServerPlayer p, Seat s, AABB box) {
        Vec3 v = s.safe != null && box.contains(s.safe) ? s.safe
                : living(p).stream().filter(q -> inside(q, box)).map(ServerPlayer::position).findFirst().orElse(null);
        if (v != null) to(p, v);
        else Maps.spawn(p);
        if (inside(p, box)) s.home = s.pin = s.safe = p.position();
    }

    // ---------------------------------------------------------------- end

    @SubscribeEvent
    public static void onLeave(PlayerEvent.PlayerLoggedOutEvent e) { SEATS.remove(e.getEntity().getUUID()); }

    @SubscribeEvent
    public static void onStop(ServerStoppedEvent e) { SEATS.clear(); }

    private Spectate() {}
}
