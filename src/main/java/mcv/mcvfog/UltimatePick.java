package mcv.mcvfog;

import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.sounds.SoundSource;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.neoforge.event.server.ServerStoppedEvent;
import net.neoforged.neoforge.event.tick.ServerTickEvent;
import net.neoforged.neoforge.network.PacketDistributor;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.UUID;

/**
 * Pick phase of the ultimates: round 1 of Bomb Defuse, before the intro film. 10 seconds, every match player picks on a screen (UltimatePickScreen).
 * Per team an ultimate is held by at most cap(team size) players, first click wins. No pick: random among the free ones, unheld ones first.
 * The pick is the score mcv.ult (0 = none yet), so host tools (/mcv ultimate select, SettingsMenu) show up here too and pass the cap.
 * round/start: "mcv ultimate pick start" returns 1 while the phase holds the round; at its end this class runs the intro or mcv:intro/buy.
 */
@EventBusSubscriber(modid = McvFog.MODID)
public final class UltimatePick {
    static final int TICKS = 200;

    // ---------------------------------------------------------------- the rule, pure (UltimateCheck)

    /** Most holders of one ultimate in a team of this size: 2, more from 11 players on so everybody fits. */
    static int cap(int size) { return Math.max(2, (size + 4) / 5); }

    /** others: picks of the teammates (0 none), not the own one. */
    static boolean allowed(List<Integer> others, int size, int id) {
        return id >= 1 && id <= Ultimate.KEYS.length && others.stream().filter(o -> o == id).count() < cap(size);
    }

    /** Random among the allowed ones, those nobody of the team holds first. All full (host tools): any. */
    static int random(List<Integer> others, int size, Random r) {
        List<Integer> free = new ArrayList<>(), none = new ArrayList<>();
        for (int id = 1; id <= Ultimate.KEYS.length; id++) if (allowed(others, size, id)) (others.contains(id) ? free : none).add(id);
        List<Integer> from = !none.isEmpty() ? none : !free.isEmpty() ? free : List.of(1, 2, 3, 4, 5);
        return from.get(r.nextInt(from.size()));
    }

    // ---------------------------------------------------------------- payload

    /** seconds 0: close. own: own pick, 0 none. t: the receiver attacks (Lockdown works as Sabotage). holders: names per ultimate (index id - 1), own team. */
    record Board(int seconds, int own, boolean t, int cap, List<Integer> costs, List<List<String>> holders) implements CustomPacketPayload {
        static final Board SHUT = new Board(0, 0, false, 2, List.of(), List.of());
        static final Type<Board> TYPE = new Type<>(ResourceLocation.fromNamespaceAndPath(McvFog.MODID, "ult_pick"));
        static final StreamCodec<FriendlyByteBuf, Board> CODEC = StreamCodec.of(
                (b, v) -> {
                    b.writeByte(v.seconds).writeByte(v.own).writeBoolean(v.t).writeByte(v.cap);
                    b.writeCollection(v.costs, (o, c) -> o.writeByte(c));
                    b.writeCollection(v.holders, (o, l) -> o.writeCollection(l, (q, s) -> q.writeUtf(s, 64)));
                },
                b -> new Board(b.readByte(), b.readByte(), b.readBoolean(), b.readByte(), b.readList(o -> (int) o.readByte()),
                        b.readList(o -> o.readList(q -> q.readUtf(64)))));
        @Override public Type<Board> type() { return TYPE; }
    }

    // ---------------------------------------------------------------- phase

    private static final class Phase {
        final int match; // #match, -1 = test
        final UUID tester;
        int left = TICKS;
        final Map<String, String> team = new LinkedHashMap<>(); // name -> team, everybody in the phase
        final Map<String, Integer> fake = new HashMap<>(), fakeAt = new HashMap<>(); // test: picks and the tick (left) they pick at

        Phase(int match, UUID tester) { this.match = match; this.tester = tester; }

        int pick(String name) {
            if (fake.containsKey(name)) return fake.get(name);
            return valid(Loot.score("mcv.ult", name));
        }

        List<Integer> others(String name) {
            String t = team.get(name);
            return team.entrySet().stream().filter(e -> e.getValue().equals(t) && !e.getKey().equals(name)).map(e -> pick(e.getKey())).filter(i -> i > 0).toList();
        }

        int size(String name) { return (int) team.values().stream().filter(team.get(name)::equals).count(); }
    }

    private static Phase phase;
    /** #match whose phase has run. */
    private static int done;
    private static final Map<UUID, Board> SENT = new HashMap<>();
    private static final Random RANDOM = new Random();

    static boolean open() { return phase != null; }

    private static int valid(int id) { return id >= 1 && id <= Ultimate.KEYS.length ? id : 0; }

    private static int game(String what) { return Loot.score("mcv.game", what); }

    /** Late joiners and who was not in the phase: random by the same rule, against the scores of the scoreboard team. */
    static int draw(ServerPlayer p) {
        var t = p.getTeam();
        if (t == null) return RANDOM.nextInt(Ultimate.KEYS.length) + 1;
        String me = p.getScoreboardName();
        List<Integer> others = t.getPlayers().stream().filter(n -> !n.equals(me)).map(n -> valid(Loot.score("mcv.ult", n))).filter(i -> i > 0).toList();
        return random(others, t.getPlayers().size(), RANDOM);
    }

    /** No pick of anybody: a new match starts from random. */
    static void forget(MinecraftServer server) {
        var board = server.getScoreboard();
        var all = board.getObjective("mcv.ult");
        if (all != null) board.listPlayerScores(all).stream().map(s -> s.owner()).toList().forEach(n -> Loot.setScore("mcv.ult", n, 0));
    }

    /** round/start of round 1. 1: the phase runs and continues the round itself. */
    static int start(MinecraftServer server) {
        if (!Ultimate.on() || !Loot.matchRunning() || game("#bomb") != 1 || game("#round") != 1 || game("#state") != 1 || done == game("#match")) return 0;
        List<ServerPlayer> in = server.getPlayerList().getPlayers().stream().filter(p -> p.getTags().contains("mcv.player") && p.getTeam() != null).toList();
        if (in.isEmpty()) return 0;
        close(server);
        done = game("#match");
        forget(server);
        phase = new Phase(done, null);
        for (ServerPlayer p : in) {
            phase.team.put(p.getScoreboardName(), p.getTeam().getName());
            if (p.containerMenu != p.inventoryMenu) p.closeContainer(); // a lobby chest would keep the pick screen away
        }
        return 1;
    }

    /** /mcv ultimate test pick: alone, with four made-up teammates who pick at random seconds. */
    static void test(ServerPlayer p) {
        MinecraftServer server = p.server;
        close(server);
        phase = new Phase(-1, p.getUUID());
        String team = p.getTeam() != null && p.getTeam().getName().equals("mcv.t") ? "mcv.t" : "mcv.ct";
        Loot.setScore("mcv.ult", p.getScoreboardName(), 0);
        phase.team.put(p.getScoreboardName(), team);
        for (int i = 1; i <= 4; i++) {
            phase.team.put("Mate" + i, team);
            phase.fake.put("Mate" + i, 0);
            phase.fakeAt.put("Mate" + i, 20 * (1 + RANDOM.nextInt(9)));
        }
        phase.fakeAt.put("Mate1", 20 * (1 + RANDOM.nextInt(3))); // before Mate2, who takes the same
        phase.fakeAt.put("Mate2", phase.fakeAt.get("Mate1") + 20 * (1 + RANDOM.nextInt(4)));
    }

    /** Client click, id 1..5 (checked: it comes from the client). */
    static void pick(ServerPlayer p, int id) {
        String me = p.getScoreboardName();
        if (phase == null || !phase.team.containsKey(me) || id < 1 || id > Ultimate.KEYS.length || phase.pick(me) == id) return;
        if (!allowed(phase.others(me), phase.size(me), id)) {
            p.playNotifySound(McvFog.sound("ult_denied"), SoundSource.MASTER, 1, 1);
            return;
        }
        Loot.setScore("mcv.ult", me, id);
        p.playNotifySound(McvFog.sound("buy"), SoundSource.MASTER, 1, 1);
    }

    @SubscribeEvent
    public static void onTick(ServerTickEvent.Post e) {
        if (phase == null) return;
        MinecraftServer server = e.getServer();
        boolean test = phase.match < 0;
        if (test ? Loot.matchRunning() || server.getPlayerList().getPlayer(phase.tester) == null
                : !Loot.matchRunning() || game("#match") != phase.match || game("#state") != 1 || game("#round") != 1) {
            close(server); // match stopped, a match started during the test, or the tester left
            return;
        }
        if (!test) Loot.setScore("mcv.game", "#timer", game("#buy")); // the buy phase waits, as for the intro
        boolean paused = !test && Admin.paused();
        if (!paused) phase.left--;
        if (test) fakes();
        if (phase.left <= 0) {
            end(server);
            return;
        }
        boolean second = !paused && phase.left % 20 == 19; // 199, 179 ... 19: one tick per shown second
        for (ServerPlayer p : members(server)) {
            if (second) p.playNotifySound(McvFog.sound("intro_tick"), SoundSource.MASTER, 1, 1);
            send(p, paused ? Board.SHUT : board(p)); // paused: the screen goes, so Esc and chat work; it comes back with the game
        }
    }

    /** Made-up teammates: the first two want the same, so FULL shows. */
    private static void fakes() {
        for (var e : phase.fakeAt.entrySet()) {
            String name = e.getKey();
            if (TICKS - phase.left != e.getValue()) continue;
            int want = name.equals("Mate2") && phase.fake.getOrDefault("Mate1", 0) > 0 ? phase.fake.get("Mate1") : 0;
            phase.fake.put(name, want > 0 && allowed(phase.others(name), phase.size(name), want) ? want : random(phase.others(name), phase.size(name), RANDOM));
        }
    }

    private static List<ServerPlayer> members(MinecraftServer server) {
        return server.getPlayerList().getPlayers().stream().filter(p -> phase.team.containsKey(p.getScoreboardName())).toList();
    }

    private static Board board(ServerPlayer p) {
        String me = p.getScoreboardName(), team = phase.team.get(me);
        List<List<String>> holders = new ArrayList<>();
        for (int id = 1; id <= Ultimate.KEYS.length; id++) {
            int i = id;
            holders.add(phase.team.entrySet().stream().filter(e -> e.getValue().equals(team) && phase.pick(e.getKey()) == i).map(Map.Entry::getKey).sorted().toList());
        }
        List<Integer> costs = new ArrayList<>();
        for (int id = 1; id <= Ultimate.KEYS.length; id++) costs.add(Ultimate.cost(id));
        return new Board((phase.left + 19) / 20, phase.pick(me), team.equals("mcv.t"), cap(phase.size(me)), costs, holders);
    }

    private static void send(ServerPlayer p, Board b) {
        if (b.equals(SENT.get(p.getUUID()))) return;
        SENT.put(p.getUUID(), b);
        PacketDistributor.sendToPlayer(p, b);
    }

    /** Time is up: who has no pick gets one by the rule, in random order. Then the round goes on as without the phase. */
    private static void end(MinecraftServer server) {
        Phase was = phase;
        List<String> names = new ArrayList<>(was.team.keySet());
        java.util.Collections.shuffle(names, RANDOM);
        for (String n : names) if (was.pick(n) == 0) {
            int id = random(was.others(n), was.size(n), RANDOM);
            if (was.fake.containsKey(n)) was.fake.put(n, id);
            else Loot.setScore("mcv.ult", n, id);
        }
        close(server);
        if (was.match < 0) {
            ServerPlayer p = server.getPlayerList().getPlayer(was.tester);
            if (p != null) p.displayClientMessage(net.minecraft.network.chat.Component.literal("Your ultimate: " + Ultimate.NAMES[was.pick(p.getScoreboardName()) - 1])
                    .withStyle(net.minecraft.ChatFormatting.YELLOW), false);
            return;
        }
        if (!Intro.match(server) && !PassIntro.match(server)) // the rest of round/start: the intro film, else the buy phase
            server.getPlayerList().getPlayers().stream().filter(p -> p.getTags().contains("mcv.player")).findFirst().ifPresent(p -> McvFog.function(p, "intro/buy"));
    }

    private static void close(MinecraftServer server) {
        phase = null;
        for (UUID id : SENT.keySet()) {
            ServerPlayer p = server.getPlayerList().getPlayer(id);
            if (p != null) PacketDistributor.sendToPlayer(p, Board.SHUT);
        }
        SENT.clear();
    }

    @SubscribeEvent
    public static void onStop(ServerStoppedEvent e) {
        phase = null;
        SENT.clear();
        done = 0;
    }

    private UltimatePick() {}
}
