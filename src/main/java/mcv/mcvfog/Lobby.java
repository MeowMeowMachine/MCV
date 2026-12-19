package mcv.mcvfog;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import net.minecraft.ChatFormatting;
import net.minecraft.core.BlockPos;
import net.minecraft.core.GlobalPos;
import net.minecraft.core.component.DataComponents;
import net.minecraft.core.particles.ParticleTypes;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.network.chat.ClickEvent;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.MutableComponent;
import net.minecraft.network.protocol.game.ClientboundSetSubtitleTextPacket;
import net.minecraft.network.protocol.game.ClientboundSetTitleTextPacket;
import net.minecraft.network.protocol.game.ClientboundSetTitlesAnimationPacket;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.sounds.SoundEvent;
import net.minecraft.sounds.SoundEvents;
import net.minecraft.sounds.SoundSource;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.Marker;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.component.CustomData;
import net.minecraft.world.item.component.LodestoneTracker;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.GameType;
import net.neoforged.bus.api.EventPriority;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.neoforge.event.entity.player.AttackEntityEvent;
import net.neoforged.neoforge.event.entity.player.PlayerInteractEvent;
import net.neoforged.neoforge.event.server.ServerStartedEvent;
import net.neoforged.neoforge.event.tick.ServerTickEvent;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;
import java.util.Optional;
import java.util.Random;

/**
 * The way into a match: waiting, mode vote, map vote, teams and ready, loading the map, match/start of the datapack.
 * Only runs while the lobby is switched on (Lobby mcv.config 1). Everybody in the lobby votes at the places of the building: stand
 * on a pad (markers of lobby/points) or click the figure beside it (lobby/figures). The compass points there and says what to do.
 * Nothing starts by itself: the vote and the match both wait until everybody is ready or the host goes on. Ties and missing votes are drawn at random.
 * State: scores #lstate, #countdown, #lmode, #lmap in mcv.game. Votes: mcv.mode, mcv.map_vote, mcv.team (3 = watch), mcv.ready, mcv.perk_vote (1 yes, 2 no).
 * Host page of the compass, scores in mcv.config: ForceMode, ForceMap (id, 0 = vote), MaxPlayers (0 = as the mode says),
 * LockVotes, LockTeams, HoldLobby (1 = on).
 */
@EventBusSubscriber(modid = McvFog.MODID)
public final class Lobby {
    static final int WAIT = 0, MODE = 1, MAP = 2, TEAM = 3, LOAD = 4;
    /** Map id of "random map". */
    static final int RANDOM = 5;
    static final int WATCH = 3;
    /** Length of each state in ticks. */
    static final int[] LENGTH = {200, 400, 400, 600, 600};

    private static final Random DICE = new Random();

    // ---------------------------------------------------------------- scores and data

    static boolean on() { return Loot.score("mcv.config", "Lobby") == 1; }

    static int state() { return Loot.score("mcv.game", "#lstate"); }

    static int left() { return Loot.score("mcv.game", "#countdown"); }

    private static void left(int ticks) { Loot.setScore("mcv.game", "#countdown", ticks); }

    /** Players needed. 1 after the host pressed "next step now" (until the next match starts). */
    static int least() { return Loot.score("mcv.game", "#forced") == 1 ? 1 : 2; }

    static int vote(ServerPlayer p, String what) { return Loot.score(what, p.getScoreboardName()); }

    private static void vote(ServerPlayer p, String what, int value) { Loot.setScore(what, p.getScoreboardName(), value); }

    static String str(JsonObject o, String key) { return o.get(key).getAsString(); }

    static int num(JsonObject o, String key) { return o.get(key).getAsInt(); }

    static List<ServerPlayer> all(MinecraftServer server) {
        return server.getPlayerList().getPlayers().stream().filter(p -> p.getTags().contains("mcv.in_lobby")).toList();
    }

    /** Lobby players who want to play. */
    static List<ServerPlayer> playing(MinecraftServer server) { return all(server).stream().filter(p -> vote(p, "mcv.team") != WATCH).toList(); }

    static long count(MinecraftServer server, String what, int id) { return all(server).stream().filter(p -> vote(p, what) == id).count(); }

    static JsonObject mode(MinecraftServer server) { return byId(Maps.modes(server), Loot.score("mcv.game", "#lmode")); }

    static JsonObject map(MinecraftServer server) { return byId(Maps.all(server), Loot.score("mcv.game", "#lmap")); }

    static JsonObject byId(List<JsonObject> list, int id) {
        for (JsonObject o : list) if (num(o, "id") == id) return o;
        return null;
    }

    /** Placed maps that know this mode. */
    static List<JsonObject> maps(MinecraftServer server, JsonObject mode) {
        List<JsonObject> out = new ArrayList<>();
        if (mode != null) for (JsonObject m : Maps.all(server)) {
            if (Maps.origin(server, str(m, "key")) == null) continue;
            for (JsonElement e : m.getAsJsonArray("modes")) if (e.getAsString().equals(str(mode, "key"))) out.add(m);
        }
        return out;
    }

    /** Null = can be voted for, else the reason why not. */
    static String modeLock(MinecraftServer server, JsonObject mode) {
        if (maps(server, mode).isEmpty()) return "No map for this mode";
        int need = Math.min(num(mode, "min"), least());
        return playing(server).size() < need ? "Needs " + need + " players" : null;
    }

    static String mapLock(MinecraftServer server, JsonObject map) {
        List<JsonObject> fit = maps(server, mode(server));
        if (!fit.contains(map)) return "Not for this mode";
        return fit.size() >= 3 && num(map, "id") == Loot.score("mcv.game", "#last_map") ? "Played last time" : null;
    }

    // ---------------------------------------------------------------- host

    static int host(String key) { return Loot.score("mcv.config", key); }

    private static String force(String what) { return what.equals("mcv.mode") ? "ForceMode" : "ForceMap"; }

    /** Nothing to vote for: the host chose it, locked the votes or starts right now. */
    private static boolean decided(String what) { return host(force(what)) > 0 || host("LockVotes") == 1 || now(); }

    /** Why there is no vote, so nobody looks for a bug: the host page decides. */
    private static String why(String what) {
        return host(force(what)) > 0 ? "The host chose the " + (what.equals("mcv.mode") ? "mode" : "map") + " (host page: set it back to vote)"
                : host("LockVotes") == 1 ? "The host locked the votes (host page)" : "The host started without votes";
    }

    private static boolean now() { return Loot.score("mcv.game", "#now") == 1; }

    /** 1 v 1 always has two players. */
    static int max(JsonObject mode) { return host("MaxPlayers") == 0 || num(mode, "max") == 2 ? num(mode, "max") : host("MaxPlayers"); }

    static int team(JsonObject mode) { return host("MaxPlayers") == 0 || num(mode, "team") <= 1 ? num(mode, "team") : (host("MaxPlayers") + 1) / 2; }

    /** A choice of the host counts at once, also when the vote is over already. */
    static void force(MinecraftServer server, String what, int id) {
        Loot.setScore("mcv.config", force(what), id);
        int from = what.equals("mcv.mode") ? MODE : MAP;
        if (id > 0 && !Loot.matchRunning() && state() >= from && state() < LOAD) begin(server, from);
    }

    static void lockVotes(boolean on) {
        Loot.setScore("mcv.config", "LockVotes", on ? 1 : 0);
        if (on && !Loot.matchRunning() && (state() == MODE || state() == MAP)) left(1);
    }

    /** Team of another player, works with locked teams too. */
    static void team(ServerPlayer p, int team) {
        vote(p, "mcv.team", team);
        if (team == WATCH) vote(p, "mcv.ready", 0);
        tell(p, text("The host put you in: " + (team == 1 ? "CT" : team == 2 ? "T" : team == WATCH ? "watchers" : "random team"), ChatFormatting.YELLOW));
    }

    /** No more votes and no waiting: open choices are drawn, then the map loads and the match begins. */
    static void startNow(ServerPlayer host) {
        if (Loot.matchRunning() || !on()) return;
        if (playing(host.server).isEmpty()) {
            tell(host, text("Nobody wants to play: everybody only watches.", ChatFormatting.RED));
            return;
        }
        Loot.setScore("mcv.game", "#forced", 1);
        Loot.setScore("mcv.game", "#now", 1);
    }

    // ---------------------------------------------------------------- tick

    @SubscribeEvent
    public static void onTick(ServerTickEvent.Post e) {
        MinecraftServer server = e.getServer();
        int now = server.getTickCount();
        if (!on()) {
            if (state() != WAIT) {
                Loot.setScore("mcv.game", "#lstate", WAIT);
                if (!Loot.matchRunning()) Maps.release(server);
            }
            left(LENGTH[WAIT]);
            return;
        }
        for (ServerPlayer p : List.copyOf(server.getPlayerList().getPlayers()))
            if (!p.getTags().contains("mcv.known") || vote(p, "mcv.leave") > 0) {
                vote(p, "mcv.perk_vote", 0);
                McvFog.function(p, "lobby/join");
            }
        if (now % 5 == 0) pads(server);
        if (now % 20 == 0) {
            LobbyMenu.texts(server);
            guide(server);
        }
        for (ServerPlayer p : all(server)) {
            compass(p);
            if (now % 10 == 0 && p.containerMenu instanceof LobbyMenu m) m.render();
        }
        if (Loot.matchRunning()) {
            if (state() != WAIT) Loot.setScore("mcv.game", "#lstate", WAIT);
            left(LENGTH[WAIT]);
        } else step(server);
    }

    private static void step(MinecraftServer server) {
        List<ServerPlayer> in = playing(server);
        int state = state(), left = left() - 1;
        if (in.size() < least()) {
            if (state != WAIT) {
                say(server, text("Not enough players. The vote starts again with " + least() + ".", ChatFormatting.RED));
                begin(server, WAIT);
            }
            left(LENGTH[WAIT]);
            return;
        }
        // everybody is done: no need to wait for the clock
        if (state == MODE && in.stream().allMatch(p -> vote(p, "mcv.mode") > 0) || state == MAP && in.stream().allMatch(p -> vote(p, "mcv.map_vote") > 0))
            left = Math.min(left, 60);
        if (state == WAIT || state == TEAM) {
            if (in.stream().allMatch(p -> vote(p, "mcv.ready") == 1)) left = Math.min(left, 100);
            else if (left > 0) left = LENGTH[state]; // no clock; 0 = the host goes on
        }
        if (state == LOAD && Maps.loaded(server)) left = 0;
        if (state != LOAD && now()) left = 0;
        if (state != LOAD && left > 0 && host("HoldLobby") == 1) return; // the clock stands still
        left(left);
        if ((state == TEAM || state == WAIT) && left > 0 && left <= 100 && left % 20 == 0) for (ServerPlayer p : in) sound(p, SoundEvents.NOTE_BLOCK_HAT.value(), 1);
        if (left > 0) return;
        switch (state) {
            case WAIT -> begin(server, MODE);
            case MODE -> {
                JsonObject mode = draw(server, "Mode", Maps.modes(server).stream().filter(m -> modeLock(server, m) == null).toList(), in, "mcv.mode");
                if (mode == null) {
                    say(server, text("No map is placed yet. Paste a map, or stand on its CT spawn: /mcvfog map anchor <map> ct", ChatFormatting.RED));
                    begin(server, WAIT);
                    return;
                }
                Loot.setScore("mcv.game", "#lmode", num(mode, "id"));
                List<JsonObject> maps = maps(server, mode);
                if (maps.size() > 1) begin(server, MAP);
                else {
                    won(server, "Map", str(maps.getFirst(), "name"), "");
                    map(server, maps.getFirst());
                }
            }
            case MAP -> {
                JsonObject map = draw(server, "Map", maps(server, mode(server)).stream().filter(m -> mapLock(server, m) == null || num(m, "id") == host("ForceMap")).toList(), in, "mcv.map_vote");
                if (map == null) begin(server, WAIT);
                else map(server, map);
            }
            case TEAM -> {
                if (mode(server) == null || map(server) == null || !Maps.use(server, str(map(server), "key"))) {
                    say(server, text("The map cannot be used, a new vote starts.", ChatFormatting.RED));
                    begin(server, WAIT);
                    return;
                }
                Maps.preload(server, str(map(server), "key"));
                begin(server, LOAD);
            }
            case LOAD -> start(server);
            default -> begin(server, WAIT);
        }
    }

    private static void map(MinecraftServer server, JsonObject map) {
        Loot.setScore("mcv.game", "#lmap", num(map, "id"));
        begin(server, TEAM);
    }

    /** Most votes wins, ties are drawn. Nobody voted: any of them. A vote for "random map" counts for a random one. */
    private static JsonObject draw(MinecraftServer server, String label, List<JsonObject> options, List<ServerPlayer> voters, String what) {
        if (options.isEmpty()) return null;
        JsonObject forced = byId(options, host(force(what)));
        if (forced != null) {
            won(server, label, str(forced, "name"), "chosen by the host");
            return forced;
        }
        int[] votes = new int[options.size()];
        for (ServerPlayer p : voters) {
            int v = vote(p, what);
            if (v == RANDOM && what.equals("mcv.map_vote")) votes[DICE.nextInt(votes.length)]++;
            else for (int i = 0; i < votes.length; i++) if (num(options.get(i), "id") == v) votes[i]++;
        }
        int best = Arrays.stream(votes).max().getAsInt();
        List<JsonObject> top = new ArrayList<>();
        for (int i = 0; i < votes.length; i++) if (votes[i] == best) top.add(options.get(i));
        JsonObject out = top.get(DICE.nextInt(top.size()));
        won(server, label, str(out, "name"), best == 0 ? "nobody voted, random" : best + (best == 1 ? " vote" : " votes") + (top.size() > 1 ? ", drawn from " + top.size() : ""));
        return out;
    }

    static void begin(MinecraftServer server, int state) {
        if (state == WAIT) {
            Maps.release(server);
            Loot.setScore("mcv.game", "#now", 0);
        }
        boolean quiet = state == MODE && decided("mcv.mode") || state == MAP && decided("mcv.map_vote") || state == TEAM && now();
        Loot.setScore("mcv.game", "#lstate", state);
        left(quiet ? 1 : LENGTH[state]);
        for (ServerPlayer p : all(server)) {
            if (state == WAIT || state == MODE) for (String what : new String[]{"mcv.mode", "mcv.map_vote", "mcv.ready"}) vote(p, what, 0);
            if (state == TEAM) vote(p, "mcv.ready", 0); // else a ready clicked during the votes starts the match before anybody can change the team
            if (quiet || state == WAIT || state == LOAD) continue;
            if (vote(p, "mcv.team") == WATCH) {
                if (state == MODE) tell(p, text("You only watch the next match. To play: click the spyglass in the lounge.", ChatFormatting.YELLOW));
                continue;
            }
            sound(p, SoundEvents.NOTE_BLOCK_PLING.value(), 1.4F);
            p.connection.send(new ClientboundSetTitlesAnimationPacket(5, 50, 10));
            p.connection.send(new ClientboundSetSubtitleTextPacket(text(state == MODE ? "Mode hall" : state == MAP ? "Map room" : "Team rooms, then the green check mark", ChatFormatting.WHITE)));
            p.connection.send(new ClientboundSetTitleTextPacket(text(state == MODE ? "Vote for a mode" : state == MAP ? "Vote for a map" : "Choose a team", ChatFormatting.GOLD)));
            tell(p, hint(p));
            if (state == MODE && p.containerMenu == p.inventoryMenu) LobbyMenu.openVote(p); // stays open for map and team
        }
        if (!quiet) guide(server);
        LobbyMenu.texts(server);
    }

    private static void start(MinecraftServer server) {
        JsonObject mode = mode(server), map = map(server);
        List<ServerPlayer> rest = new ArrayList<>(all(server));
        Loot.setScore("mcv.game", "#lstate", WAIT);
        Loot.setScore("mcv.game", "#forced", 0);
        Loot.setScore("mcv.game", "#now", 0);
        left(LENGTH[WAIT]);
        if (mode != null && map != null) {
            rest.removeAll(assign(server, mode));
            Loot.setScore("mcv.game", "#last_map", num(map, "id"));
            perks(server);
            // a choice of the host counts for one match: the next one gets its votes again
            for (String key : new String[]{"ForceMode", "ForceMap", "LockVotes"}) Loot.setScore("mcv.config", key, 0);
            server.getCommands().performPrefixedCommand(server.createCommandSourceStack().withSuppressedOutput(),
                    "function mcv:match/start {mode:\"" + str(mode, "key") + "\",map:\"" + str(map, "key") + "\"}");
        }
        if (!Loot.matchRunning()) {
            Maps.release(server);
            say(server, text("The match could not start, a new vote begins.", ChatFormatting.RED));
            begin(server, WAIT);
            return;
        }
        for (ServerPlayer p : rest) {
            if (vote(p, "mcv.team") != WATCH) tell(p, text("The match is full. You watch and play in the next one.", ChatFormatting.YELLOW));
            watch(p);
        }
    }

    /** Majority of the perk vote for match/start: #perk_vote 1 on, 0 off. A tie or no votes: on. Counts only with Perks mcv.config 2. */
    private static void perks(MinecraftServer server) {
        List<ServerPlayer> in = playing(server);
        long yes = in.stream().filter(p -> vote(p, "mcv.perk_vote") == 1).count(), no = in.stream().filter(p -> vote(p, "mcv.perk_vote") == 2).count();
        Loot.setScore("mcv.game", "#perk_vote", yes >= no ? 1 : 0);
        if (perkMode() == 2) won(server, "Perks", yes >= no ? "ON" : "OFF", yes + " yes, " + no + " no");
        for (ServerPlayer p : all(server)) vote(p, "mcv.perk_vote", 0);
    }

    /** 0 off, 1 on, 2 the players vote. */
    static int perkMode() { return !Perk.enabled ? 0 : Loot.score("mcv.config", "Perks", 2); }

    // ---------------------------------------------------------------- teams

    /** Puts up to max players into the teams: wishes first, never more than one player difference (unless the host locked the teams). Returns who plays. */
    static List<ServerPlayer> assign(MinecraftServer server, JsonObject mode) {
        List<ServerPlayer> in = new ArrayList<>(playing(server));
        Collections.shuffle(in, DICE);
        in.sort(Comparator.comparingInt(p -> -vote(p, "mcv.ready"))); // a full match: ready players first
        in = in.subList(0, Math.min(in.size(), max(mode)));
        int cap = team(mode), side = host("LockTeams") == 1 ? cap : Math.min(cap, (in.size() + 1) / 2); // the host may make uneven teams
        var board = server.getScoreboard();
        for (ServerPlayer p : all(server)) board.removePlayerFromTeam(p.getScoreboardName());
        List<ServerPlayer> ct = new ArrayList<>(), t = new ArrayList<>(), free = new ArrayList<>();
        for (ServerPlayer p : in) {
            if (cap == 0) {
                board.addPlayerToTeam(p.getScoreboardName(), board.getPlayerTeam("mcv.ffa"));
                continue;
            }
            List<ServerPlayer> want = vote(p, "mcv.team") == 1 ? ct : vote(p, "mcv.team") == 2 ? t : free;
            (want.size() >= side ? free : want).add(p);
        }
        for (ServerPlayer p : free) (ct.size() < t.size() || ct.size() == t.size() && DICE.nextBoolean() ? ct : t).add(p);
        for (ServerPlayer p : ct) board.addPlayerToTeam(p.getScoreboardName(), board.getPlayerTeam("mcv.ct"));
        for (ServerPlayer p : t) board.addPlayerToTeam(p.getScoreboardName(), board.getPlayerTeam("mcv.t"));
        return in;
    }

    // ---------------------------------------------------------------- watching, leaving

    /** Spectator at a player of the running match. Back with /lobby. */
    static void watch(ServerPlayer p) {
        List<ServerPlayer> alive = p.server.getPlayerList().getPlayers().stream().filter(q -> q != p && q.getTags().contains("mcv.alive")).toList();
        if (!Loot.matchRunning() || alive.isEmpty()) return;
        if (p.containerMenu instanceof LobbyMenu) p.closeContainer();
        ServerPlayer at = alive.get(DICE.nextInt(alive.size()));
        p.removeTag("mcv.in_lobby");
        p.addTag("mcv.watching");
        p.setGameMode(GameType.SPECTATOR);
        Maps.border(p);
        p.teleportTo(at.serverLevel(), at.getX(), at.getY() + 1, at.getZ(), at.getYRot(), at.getXRot());
        tell(p, text("You are watching. ", ChatFormatting.GRAY).append(button("[Back to the lobby]", "/lobby")));
    }

    /** /lobby: menu in the lobby, back from watching. Players of a match leave it with /lobby leave. */
    static int command(ServerPlayer p, boolean leave) {
        var tags = p.getTags();
        if (tags.contains("mcv.watching")) McvFog.function(p, "lobby/return");
        else if (tags.contains("mcv.player") && Loot.matchRunning()) {
            if (leave) Admin.leave(p);
            else tell(p, text("You are in a match. ", ChatFormatting.GRAY).append(button("[Leave it]", "/lobby leave")));
        } else if (on() && tags.contains("mcv.in_lobby")) LobbyMenu.open(p);
        else tell(p, text("The lobby is switched off.", ChatFormatting.RED));
        return 1;
    }

    /** To the lobby spawn. Its place is remembered, so this works while the lobby is not loaded. */
    static void spawn(ServerPlayer p) {
        scan(p.server);
        CompoundTag at = p.server.getCommandStorage().get(Maps.GAME).getCompound("lobby_spawn");
        if (at.isEmpty()) return;
        ServerLevel level = p.server.overworld();
        Maps.border(p);
        p.teleportTo(level, at.getDouble("x"), at.getDouble("y"), at.getDouble("z"), at.getFloat("yaw"), 0);
        p.setRespawnPosition(level.dimension(), p.blockPosition(), at.getFloat("yaw"), true, false);
    }

    /** Keeps the place of the lobby marker in the storage. */
    private static void scan(MinecraftServer server) {
        for (Marker m : markers(server, "mcv.lobby")) {
            CompoundTag at = new CompoundTag(), game = server.getCommandStorage().get(Maps.GAME).copy();
            at.putDouble("x", m.getX());
            at.putDouble("y", m.getY());
            at.putDouble("z", m.getZ());
            at.putFloat("yaw", m.getYRot());
            if (at.equals(game.getCompound("lobby_spawn"))) return;
            game.put("lobby_spawn", at);
            server.getCommandStorage().set(Maps.GAME, game);
            return;
        }
    }

    private static List<? extends Marker> markers(MinecraftServer server, String tag) {
        return server.overworld().getEntities(EntityType.MARKER, m -> m.getTags().contains(tag));
    }

    // ---------------------------------------------------------------- pads

    private static void pads(MinecraftServer server) {
        if (server.getTickCount() % 40 == 0) scan(server);
        List<ServerPlayer> in = all(server);
        if (in.isEmpty()) return;
        if (server.getTickCount() % 40 == 0) figures(server);
    }

    /** The vote a symbol belongs to; its score there is the choice. */
    private static String what(Entity e) {
        var tags = e.getTags();
        return tags.contains("mcv.pad.mode") ? "mcv.mode" : tags.contains("mcv.pad.team") ? "mcv.team" : tags.contains("mcv.pad.perk") ? "mcv.perk_vote" : "mcv.map_vote";
    }

    /** Version of lobby/figures, the function writes it to #figures mcv.game. One more with Easy NPC: then lobby/npcs puts the statues there. */
    private static final int FIGURES = net.neoforged.fml.ModList.get().isLoaded("easy_npc") ? 13 : 12;

    /** A lobby built before this version gets its figures once, as soon as the whole building is loaded. Other lobbies (own pads) are left alone. */
    private static void figures(MinecraftServer server) {
        if (Loot.score("mcv.game", "#figures") >= FIGURES) return;
        ServerLevel level = server.overworld();
        for (Marker a : markers(server, "mcv.pad.mode")) {
            if (Loot.score("mcv.mode", a.getScoreboardName()) != 1) continue;
            // mode pad 1 and map pad 1 of the generated building, see lobby.py
            if (markers(server, "mcv.slot").stream().noneMatch(m -> m.position().distanceToSqr(a.position().add(-2, 0, -10)) < 0.01)) continue;
            BlockPos min = a.blockPosition().offset(-25, -2, -20);
            boolean loaded = ChunkPos.rangeClosed(new ChunkPos(min), new ChunkPos(min.offset(71, 0, 62))).allMatch(c -> level.hasChunk(c.x, c.z) && level.areEntitiesLoaded(c.toLong()));
            if (loaded) {
                server.getCommands().performPrefixedCommand(server.createCommandSourceStack().withSuppressedOutput(), "function mcv:lobby/admin/figures");
                Loot.setScore("mcv.game", "#figures", FIGURES); // once, also when a function did not load
            }
            return;
        }
    }

    // before Kit refuses the click
    @SubscribeEvent(priority = EventPriority.HIGH)
    public static void onFigure(PlayerInteractEvent.EntityInteract e) {
        if (!click(e.getEntity(), e.getTarget())) return;
        e.setCancellationResult(InteractionResult.SUCCESS);
        e.setCanceled(true);
    }

    @SubscribeEvent(priority = EventPriority.HIGH)
    public static void onFigureAt(PlayerInteractEvent.EntityInteractSpecific e) {
        if (!click(e.getEntity(), e.getTarget())) return;
        e.setCancellationResult(InteractionResult.SUCCESS);
        e.setCanceled(true);
    }

    @SubscribeEvent(priority = EventPriority.HIGH)
    public static void onFigureHit(AttackEntityEvent e) { if (click(e.getEntity(), e.getTarget())) e.setCanceled(true); }

    /** Left or right click on a figure. Both hands, both events and a held button are one click. */
    static boolean click(Player who, Entity e) {
        if (!(who instanceof ServerPlayer p) || !e.getTags().contains("mcv.lobby_npc")) return false;
        // the tools of Easy NPC change a statue, they do not vote
        if (p.isCreative() && net.minecraft.core.registries.BuiltInRegistries.ITEM.getKey(p.getMainHandItem().getItem()).getNamespace().startsWith("easy_npc")) return false;
        if (!p.getTags().contains("mcv.in_lobby") || again(p)) return true;
        if (e.getTags().contains("mcv.case_stand")) {   // case room: tag mcv.case.<id> picks the case
            Cases.open(p, e.getTags().stream().filter(t -> t.startsWith("mcv.case.")).map(t -> t.substring(9)).findFirst().orElse(null));
            return true;
        }
        if (e.getTags().contains("mcv.zone.ready")) {
            if (vote(p, "mcv.team") == WATCH) p.displayClientMessage(text("You only watch. Click the spyglass to play.", ChatFormatting.RED), true);
            else ready(p, vote(p, "mcv.ready") != 1);
            return true;
        }
        String what = what(e);
        int v = Loot.score(what, e.getScoreboardName());
        choose(p, what, what.equals("mcv.team") && vote(p, what) == v ? 0 : v); // the own team again: random team, watchers play
        return true;
    }

    /** Less than half a second since the last click (a held button repeats every 4 ticks). */
    private static boolean again(ServerPlayer p) {
        long now = p.server.overworld().getGameTime(), last = p.getPersistentData().getLong("mcv_click");
        p.getPersistentData().putLong("mcv_click", now);
        return last > 0 && now >= last && now - last < 10;
    }

    /** One vote, from a pad or a figure. Says why if it does not count. */
    static void choose(ServerPlayer p, String what, int v) {
        MinecraftServer server = p.server;
        String no = null, name = "";
        switch (what) {
            case "mcv.mode" -> {
                JsonObject m = byId(Maps.modes(server), v);
                no = decided(what) ? why(what) : state() != MODE ? "No mode vote right now" : m == null ? "Coming soon" : modeLock(server, m);
                if (no == null) name = "Vote: " + str(m, "name");
            }
            case "mcv.map_vote" -> {
                JsonObject m = byId(Maps.all(server), v);
                no = decided(what) ? why(what) : state() != MAP ? "No map vote right now" : v == RANDOM ? null : m == null ? "Coming soon" : mapLock(server, m);
                if (no == null) name = "Vote: " + (v == RANDOM ? "Random map" : str(m, "name"));
            }
            case "mcv.perk_vote" -> {
                no = Loot.matchRunning() ? "A match is running" : perkMode() != 2 ? "Perks: " + (perkMode() == 1 ? "on" : "off") + " (host)" : null;
                name = "Perks: " + (v == 1 ? "YES" : "NO");
            }
            default -> {
                int cap = state() < TEAM || mode(server) == null ? Math.max(8, (host("MaxPlayers") + 1) / 2) : team(mode(server));
                boolean side = v == 1 || v == 2;
                if (host("LockTeams") == 1 && v != WATCH && vote(p, what) != v && (side || vote(p, what) != WATCH)) no = "The host locked the teams";
                else if (side && cap == 0) no = "No teams in this mode";
                else if (side && playing(server).stream().filter(q -> q != p && vote(q, what) == v).count() >= cap) {
                    int old = vote(p, what);
                    ServerPlayer other = old == WATCH || host("LockTeams") == 1 ? null : playing(server).stream().filter(q -> q != p && vote(q, what) == v)
                            .min(java.util.Comparator.comparingInt(q -> vote(q, "mcv.ready"))).orElse(null);
                    if (other == null) no = "Team is full";
                    else {
                        vote(other, what, old);
                        vote(other, "mcv.ready", 0);
                        tell(other, text(p.getScoreboardName() + " changed teams with you: " + (old == 1 ? "CT" : old == 2 ? "T" : "random team"), ChatFormatting.YELLOW));
                    }
                }
                name = v == WATCH ? "You only watch. Click the spyglass to play" : v == 0 ? vote(p, what) == WATCH ? "You play" : "Team: random" : "Team: " + (v == 1 ? "CT" : "T");
            }
        }
        p.displayClientMessage(Component.literal(no != null ? no : name).withStyle(no != null ? ChatFormatting.RED : ChatFormatting.GREEN), true);
        if (no != null) return;
        vote(p, what, v);
        if (what.equals("mcv.team") && v == WATCH) vote(p, "mcv.ready", 0);
        sound(p, SoundEvents.UI_BUTTON_CLICK.value(), 1);
        LobbyMenu.texts(server);
    }

    static void ready(ServerPlayer p, boolean ready) {
        if (ready && vote(p, "mcv.team") == WATCH || (vote(p, "mcv.ready") == 1) == ready) return;
        if (ready && !Loot.matchRunning() && state() != WAIT && state() != TEAM) return; // during the votes there is nothing to be ready for
        vote(p, "mcv.ready", ready ? 1 : 0);
        p.displayClientMessage(Component.literal(state() == WAIT && !Loot.matchRunning() ? ready ? "You want to start the vote" : "Start of the vote taken back" : ready ? "READY" : "Not ready").withStyle(ready ? ChatFormatting.GREEN : ChatFormatting.RED), true);
        sound(p, ready ? SoundEvents.EXPERIENCE_ORB_PICKUP : SoundEvents.UI_BUTTON_CLICK.value(), 1);
        LobbyMenu.texts(p.server);
    }

    /** Host: ends the current step at once, also with too few players. */
    static void skip(MinecraftServer server) {
        if (Loot.matchRunning() || playing(server).isEmpty()) return;
        if (playing(server).size() < least()) Loot.setScore("mcv.game", "#forced", 1);
        left(1);
    }

    // ---------------------------------------------------------------- compass

    /** Lobby players own nothing but the compass (builders in creative mode keep their things). */
    static boolean locked(ServerPlayer p) { return on() && p.getTags().contains("mcv.in_lobby") && !p.isCreative() && !p.isSpectator() && !p.getTags().contains("mcv.shoptest"); }

    static boolean isVote(ItemStack s) { return s.is(Items.PAPER) && Kit.has(s, "mcv_vote"); }

    static boolean isCompass(ItemStack s) { return s.is(Items.COMPASS) && Kit.has(s, "mcv_menu"); }

    private static void compass(ServerPlayer p) {
        if (!locked(p)) return;
        // nothing else: leftovers of a match kit or a restored shop test (slot panes, knife, ammo box) go
        for (int i = 0; i < p.getInventory().getContainerSize(); i++) if (i != 0 && i != 4 && !p.getInventory().getItem(i).isEmpty()) p.getInventory().setItem(i, ItemStack.EMPTY);
        if (!isVote(p.getInventory().getItem(0))) {
            ItemStack v = new ItemStack(Items.PAPER);
            Kit.describe(v, "Vote and ready", ChatFormatting.GREEN, "Right click: ready, mode, map, team");
            CompoundTag d = new CompoundTag();
            d.putBoolean("mcv_vote", true);
            v.set(DataComponents.CUSTOM_DATA, CustomData.of(d));
            v.set(DataComponents.ENCHANTMENT_GLINT_OVERRIDE, true);
            p.getInventory().setItem(0, v);
        }
        ItemStack s = p.getInventory().getItem(4);
        if (!isCompass(s)) {
            s = new ItemStack(Items.COMPASS);
            Kit.describe(s, "Lobby compass", ChatFormatting.GOLD, "Points to the place that matters now", p.hasPermissions(2) ? "Right click: host page" : "Right click: vote and ready");
            CompoundTag d = new CompoundTag();
            d.putBoolean("mcv_menu", true);
            s.set(DataComponents.CUSTOM_DATA, CustomData.of(d));
            s.set(DataComponents.ENCHANTMENT_GLINT_OVERRIDE, false); // a lodestone compass shines
            p.getInventory().setItem(4, s);
            Kit.hold(p, 4);
        }
        LodestoneTracker to = target == null ? null : new LodestoneTracker(Optional.of(target), false);
        if (java.util.Objects.equals(to, s.get(DataComponents.LODESTONE_TRACKER))) return;
        if (to == null) s.remove(DataComponents.LODESTONE_TRACKER);
        else s.set(DataComponents.LODESTONE_TRACKER, to);
    }

    /** Where the compass points, null = no pads loaded. */
    private static GlobalPos target;

    /** Once a second: particles at the pads of this step, the compass points to their middle. */
    private static void guide(MinecraftServer server) {
        List<ServerPlayer> in = all(server);
        if (in.isEmpty()) return;
        int state = Loot.matchRunning() ? LOAD : state();
        String step = state == MODE ? "mcv.pad.mode" : state == MAP ? "mcv.slot" : "mcv.zone.ready";
        List<? extends Marker> pads = markers(server, step);
        double x = pads.stream().mapToDouble(Entity::getX).average().orElse(0), z = pads.stream().mapToDouble(Entity::getZ).average().orElse(0);
        target = pads.isEmpty() ? null : GlobalPos.of(server.overworld().dimension(), BlockPos.containing(x, pads.getFirst().getY(), z));
        if (state == LOAD) return;
        List<Marker> show = new ArrayList<>(pads);
        if (state == TEAM) show.addAll(markers(server, "mcv.pad.team"));
        if (state == WAIT && perkMode() == 2) show.addAll(markers(server, "mcv.pad.perk"));
        for (ServerPlayer p : in) for (Marker m : show)
            server.overworld().sendParticles(p, ParticleTypes.HAPPY_VILLAGER, false, m.getX(), m.getY() + 0.4, m.getZ(), 4, 0.5, 0.2, 0.5, 0);
    }

    /** What this player can do now and where. */
    static Component hint(ServerPlayer p) {
        int n = playing(p.server).size();
        boolean perks = perkMode() == 2 && vote(p, "mcv.perk_vote") == 0;
        return text(state() == LOAD ? "The map loads, the match starts soon."
                : vote(p, "mcv.team") == WATCH ? "You only watch. To play: click the spyglass in the lounge."
                : switch (state()) {
                    case MODE -> "Vote for a mode: paper in slot 1, or click a symbol in the mode hall.";
                    case MAP -> "Vote for a map: paper in slot 1, or click a symbol in the map room.";
                    case TEAM -> "Choose CT or T in the team rooms, then click the green check mark.";
                    default -> (n < least() ? "Waiting for players (" + n + " / " + least() + ")." : "Get ready for the vote: paper in slot 1, or click the green check mark in the foyer.")
                            + (perks ? " Perks yes or no: foyer, beside the tree and the desk." : "");
                }, ChatFormatting.YELLOW);
    }

    // ---------------------------------------------------------------- small things

    static MutableComponent text(String s, ChatFormatting... style) { return Component.literal(s).withStyle(style); }

    private static MutableComponent button(String s, String command) {
        return text(s, ChatFormatting.AQUA).withStyle(st -> st.withClickEvent(new ClickEvent(ClickEvent.Action.RUN_COMMAND, command)));
    }

    static void tell(ServerPlayer p, Component c) { p.sendSystemMessage(text("[MCV] ", ChatFormatting.GOLD).append(c)); }

    private static void say(MinecraftServer server, Component c) { for (ServerPlayer p : all(server)) tell(p, c); }

    private static void won(MinecraftServer server, String what, String name, String how) {
        say(server, text(what + ": ", ChatFormatting.GRAY).append(text(name, ChatFormatting.GREEN, ChatFormatting.BOLD)).append(text(how.isEmpty() ? "" : "  (" + how + ")", ChatFormatting.GRAY)));
    }

    private static void sound(ServerPlayer p, SoundEvent s, float pitch) { p.playNotifySound(s, SoundSource.MASTER, 1, pitch); }

    @SubscribeEvent
    public static void onStart(ServerStartedEvent e) {
        Loot.setScore("mcv.game", "#lstate", WAIT);
        Loot.setScore("mcv.game", "#now", 0);
        left(LENGTH[WAIT]);
    }

    private Lobby() {}
}
