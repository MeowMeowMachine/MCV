package mcv.mcvfog;

import net.minecraft.ChatFormatting;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.MutableComponent;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerBossEvent;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.BossEvent.BossBarColor;
import net.minecraft.world.BossEvent.BossBarOverlay;
import net.neoforged.bus.api.EventPriority;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.neoforge.event.server.ServerStoppedEvent;
import net.neoforged.neoforge.event.tick.ServerTickEvent;

import java.util.List;
import java.util.function.Predicate;

/**
 * All bossbars, drawn from the scores of the datapack (mcv.game, mcv.score) once per tick.
 * Main bar: lobby (waiting, votes, teams, loading), modes without teams, and the blast of the bomb. Second bar: planting (T) and defusing (CT).
 * A match with teams has the TopBar instead of the main bar.
 */
@EventBusSubscriber(modid = McvFog.MODID)
public final class Hud {
    private static final int RED = 0xFF5555, YELLOW = 0xFFFF55, WHITE = 0xFFFFFF, GRAY = 0xAAAAAA, GREEN = 0x55FF55,
            CT = 0x55FFFF, T = 0xFFAA00;
    private static final ServerBossEvent MAIN = bar(), WORK = bar();

    private static ServerBossEvent bar() { return new ServerBossEvent(Component.empty(), BossBarColor.WHITE, BossBarOverlay.PROGRESS); }

    private static int score(String holder) { return Loot.score("mcv.game", holder); }

    @SubscribeEvent(priority = EventPriority.LOW) // after Bomb
    public static void onTick(ServerTickEvent.Post e) {
        MinecraftServer server = e.getServer();
        int now = server.getTickCount();
        boolean match = Loot.matchRunning(), blast = Cinematic.over(), teams = match && score("#ffa") != 1 && !blast;
        TopBar.tick(server, teams);
        if (match) {
            if (blast) blast(now);
            else if (!teams) alone(server);
            if (!teams && Admin.paused()) set(MAIN, MAIN.getProgress(), BossBarColor.YELLOW, bold("PAUSED   ", YELLOW).append(MAIN.getName()));
            show(server, MAIN, p -> !teams && Kills.sees(p));
            work(server);
        } else {
            boolean on = Lobby.on();
            if (on) lobby(server, now);
            show(server, MAIN, p -> on && p.getTags().contains("mcv.in_lobby"));
            show(server, WORK, p -> false);
        }
    }

    /** Exactly these online players see the bar (also after a relog, when the player object is a new one). */
    private static void show(MinecraftServer server, ServerBossEvent bar, Predicate<ServerPlayer> who) {
        List<ServerPlayer> online = server.getPlayerList().getPlayers();
        for (ServerPlayer p : List.copyOf(bar.getPlayers())) if (!online.contains(p) || !who.test(p)) bar.removePlayer(p);
        for (ServerPlayer p : online) if (who.test(p)) bar.addPlayer(p);
    }

    private static void set(ServerBossEvent bar, double progress, BossBarColor color, Component name) {
        bar.setProgress((float) Math.clamp(progress, 0, 1));
        bar.setColor(color);
        bar.setName(name);
    }

    private static MutableComponent text(String s, int color) { return Component.literal(s).withColor(color); }

    private static MutableComponent bold(String s, int color) { return text(s, color).withStyle(ChatFormatting.BOLD); }

    /** 1:05, rounded up: 0:00 is only shown when the time is really over. */
    private static String clock(int ticks) {
        int s = (Math.max(0, ticks) + 19) / 20;
        return s / 60 + ":" + (s % 60 < 10 ? "0" : "") + s % 60;
    }

    private static void lobby(MinecraftServer server, int now) {
        int state = Lobby.state(), t = Lobby.left(), n = Lobby.playing(server).size(), watch = Lobby.all(server).size() - n;
        boolean last = t <= 100;
        MutableComponent clock = bold(clock(t), last ? YELLOW : WHITE);
        BossBarColor color = last && now / 5 % 2 == 0 ? BossBarColor.YELLOW : BossBarColor.GREEN;
        double part = t / (double) Lobby.LENGTH[Math.clamp(state, 0, 4)];
        long ready = Lobby.playing(server).stream().filter(p -> Lobby.vote(p, "mcv.ready") == 1).count();
        boolean go = n > 0 && ready == n; // only then a clock runs
        MutableComponent wait = go ? bold("Start in ", GREEN).append(clock) : bold(ready + " / " + n + " ready", WHITE);
        double share = go ? Math.min(1, t / 100D) : ready / (double) Math.max(1, n);
        switch (state) {
            case Lobby.MODE, Lobby.MAP -> {
                String what = state == Lobby.MODE ? "mcv.mode" : "mcv.map_vote";
                set(MAIN, part, last ? color : BossBarColor.BLUE, bold(state == Lobby.MODE ? "Vote for a mode   " : "Vote for a map   ", CT).append(clock)
                        .append(text("   " + Lobby.playing(server).stream().filter(p -> Lobby.vote(p, what) > 0).count() + " / " + n + " voted", GRAY)));
            }
            case Lobby.TEAM -> set(MAIN, share, go ? color : BossBarColor.WHITE, bold("Team and ready   ", GREEN).append(wait).append(text("   ", GRAY)).append(next(server)));
            case Lobby.LOAD -> set(MAIN, 1, now / 10 % 2 == 0 ? BossBarColor.GREEN : BossBarColor.WHITE, bold("Loading the map   ", GREEN).append(next(server)));
            default -> {
                if (n < Lobby.least()) set(MAIN, n / (double) Lobby.least(), BossBarColor.WHITE, bold("Waiting for players   ", WHITE).append(text(n + " / " + Lobby.least() + (watch > 0 ? "   (" + watch + " only watching)" : ""), GRAY)));
                else set(MAIN, share, go ? color : BossBarColor.WHITE, bold("Lobby   ", GREEN).append(wait));
            }
        }
    }

    /** "Bomb Defuse on Duomo". */
    private static MutableComponent next(MinecraftServer server) {
        var mode = Lobby.mode(server);
        var map = Lobby.map(server);
        return mode == null || map == null ? Component.empty() : text(Lobby.str(mode, "name") + " on " + Lobby.str(map, "name"), YELLOW);
    }

    /** No time limit (TimeLimit mcv.config 0, only modes with respawn): the clock shows how long the match runs. */
    static boolean up() { return score("#state") == 2 && score("#respawn") == 1 && Loot.score("mcv.config", "TimeLimit", 1) == 0; }

    private static String played() { return clock(score("#round_time") - score("#timer") - 19); }

    /** Everyone for himself: the leader instead of the team score. */
    private static void alone(MinecraftServer server) {
        ServerPlayer first = null;
        int best = -1, t = score("#timer");
        if (score("#state") == 1) {
            boolean last = t <= 200, blink = t <= 100 && t / 5 % 2 == 0;
            set(MAIN, t / (double) Math.max(1, score("#buy")), blink ? BossBarColor.RED : last ? BossBarColor.YELLOW : BossBarColor.GREEN,
                    bold(score("#ladder") == 1 ? "Get ready " : "Buy phase ", GREEN).append(bold(clock(t), t <= 100 ? RED : last ? YELLOW : WHITE)));
            return;
        }
        for (ServerPlayer p : server.getPlayerList().getPlayers()) {
            int own = p.getTags().contains("mcv.player") ? Loot.score("mcv.score", p.getScoreboardName()) : -1;
            if (own <= best) continue;
            best = own;
            first = p;
        }
        String name = first == null ? "-" : first.getScoreboardName();
        if (score("#state") == 5) set(MAIN, t / (double) Math.max(1, score("#end_time")), BossBarColor.YELLOW,
                bold(name + " WINS   ", T).append(text("Lobby in " + clock(t), GRAY)));
        else if (up()) set(MAIN, best / (double) Math.max(1, score("#win_rounds")), BossBarColor.WHITE,
                text("Leader ", GRAY).append(bold(name, T)).append(text("   " + best + " / " + score("#win_rounds") + "   ", WHITE)).append(bold(played(), WHITE)));
        else set(MAIN, t / (double) Math.max(1, score("#round_time")), t <= 400 ? BossBarColor.RED : BossBarColor.WHITE,
                text("Leader ", GRAY).append(bold(name, T)).append(text("   " + best + " / " + score("#win_rounds") + "   ", WHITE)).append(bold(clock(t), t <= 400 ? RED : WHITE)));
    }

    /** Match over: kills and deaths of everybody in the chat, best first. */
    static void board(MinecraftServer server) {
        var players = server.getPlayerList().getPlayers().stream().filter(p -> p.getTags().contains("mcv.player"))
                .sorted(java.util.Comparator.<ServerPlayer>comparingInt(p -> -Loot.score("mcv.frags", p.getScoreboardName())).thenComparingInt(p -> Loot.score("mcv.died", p.getScoreboardName()))).toList();
        for (ServerPlayer to : server.getPlayerList().getPlayers()) {
            if (!to.getTags().contains("mcv.player") && !to.getTags().contains("mcv.watching")) continue;
            int i = 0;
            for (ServerPlayer p : players) to.sendSystemMessage(text("  " + ++i + ". ", GRAY).append(p.getDisplayName())
                    .append(text("   " + Loot.score("mcv.frags", p.getScoreboardName()) + " kills, " + Loot.score("mcv.died", p.getScoreboardName()) + " deaths", p == to ? YELLOW : GRAY)));
        }
    }

    /** Camera ride to the bomb: the bossbar is one of the few things left on the screen (CinematicClient). */
    private static void blast(int now) {
        boolean blink = now / 2 % 2 == 0;
        set(MAIN, 1, blink ? BossBarColor.WHITE : BossBarColor.RED, bold(score("#timer") > -Cinematic.BLAST ? "THE BOMB EXPLODES" : "THE BOMB EXPLODED", blink ? WHITE : RED));
    }

    /** Planting: seen by T. Defusing: seen by CT, stays at 50 % once that is reached. */
    private static void work(MinecraftServer server) {
        double plant = Bomb.planting(), defuse = Bomb.defused;
        String team = plant > 0 ? "mcv.t" : defuse > 0 ? "mcv.ct" : "";
        if (plant > 0) set(WORK, plant, BossBarColor.YELLOW, bold("Planting ", T).append(text((int) (plant * 100) + "%", WHITE)));
        else if (defuse > 0) set(WORK, defuse, BossBarColor.BLUE, bold("Defusing ", CT).append(text((int) (defuse * 100) + "%", WHITE))
                .append(text(defuse >= 0.5 ? "   50% saved" : "", GREEN)));
        show(server, WORK, p -> p.getTags().contains("mcv.player") && p.getTeam() != null && p.getTeam().getName().equals(team));
    }

    @SubscribeEvent
    public static void onStop(ServerStoppedEvent e) {
        MAIN.removeAllPlayers();
        WORK.removeAllPlayers();
        TopBar.clear();
    }

    private Hud() {}
}
