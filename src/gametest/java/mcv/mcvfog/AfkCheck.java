package mcv.mcvfog;

import mcv.mcvfog.Afk.Next;
import org.objectweb.asm.ClassReader;
import org.objectweb.asm.Opcodes;
import org.objectweb.asm.tree.ClassNode;
import org.objectweb.asm.tree.MethodInsnNode;

import java.io.IOException;

/** AFK double without a game: who leaves a body, when it goes, and that the places the mixins hook into exist. Plain main, needs only the class path of the mod. */
public final class AfkCheck {
    /**
     * One player and his double through a match. The rules of the double are Afk.Life. Round start and login are a model of the datapack
     * (round/start spawns everybody who is there; mcv:join, round/late).
     */
    private static final class Game {
        int state = 2, round = 4, inRound = 4, deathTime;
        boolean respawn, online = true, plays = true, spawned = true; // plays: alive in this round, as himself or as double. spawned: at the last round start
        Afk.Life life;

        void leave() { check(Afk.stands(true, state, true, plays, false, true), "leaves a double"); online = false; life = new Afk.Life(round); }

        void kill() { plays = false; deathTime = 0; }

        void tick(int timer) {
            if (life == null) return;
            boolean body = plays || life.dead; // a spectator is alive for the game
            if (!body) deathTime++;
            if (life.next(true, state, timer, round, true, body, deathTime, respawn) == Next.DROP) life = null;
        }

        void live() { state = 2; for (int i = 0; i < 100; i++) tick(1000 - i); }

        void nextRound() {
            state = 4;
            for (int i = 100; i > 0; i--) tick(i);
            round++;
            state = 1;
            spawned = online || life != null;
            if (spawned) { plays = true; inRound = round; } else plays = false;
            tick(600);
            live();
        }

        void rejoin() {
            life = null;
            online = true;
            if (inRound != round) { plays = state == 1; if (plays) inRound = round; }
        }

        boolean stands() { return life != null && plays; }
    }

    public static void main(String[] args) throws IOException {
        // leaving
        for (int s = 0; s <= 5; s++) check(Afk.stands(true, s, true, true, false, true) == (s >= 1 && s <= 4), "leave in state " + s);
        check(!Afk.stands(false, 2, true, true, false, true), "no match");
        check(!Afk.stands(true, 2, false, true, false, true), "watcher");
        check(!Afk.stands(true, 2, true, false, false, true), "dead");
        check(!Afk.stands(true, 2, true, true, true, true), "cinematic");
        check(!Afk.stands(true, 2, true, true, false, false), "last player");

        // leaves in the round, survives: double in the next round, then AFK after that full round
        Game g = new Game();
        g.live(); g.leave(); g.live();
        check(g.stands() && !g.life.full, "stands in the round he left");
        g.nextRound();
        check(g.stands() && g.life.full && g.inRound == 5, "double spawns in the next round");
        g.nextRound();
        check(g.life == null && !g.spawned, "a full round away: AFK");
        g.nextRound();
        check(!g.spawned, "still AFK");
        // back while AFK: watches, plays from the next round, and the count starts again
        g.rejoin();
        check(!g.plays, "watches");
        g.nextRound();
        check(g.spawned && g.plays && g.life == null, "spawns in the next round");
        g.leave(); g.nextRound();
        check(g.stands(), "AFK is over: a double again");

        // the same when he leaves in the buy phase: he saw the start of that round
        g = new Game();
        g.state = 1; g.leave(); g.live(); g.nextRound();
        check(g.stands(), "left in the buy phase");
        // or on the win screen
        g = new Game();
        g.state = 4; g.leave(); g.nextRound();
        check(g.stands(), "left on the win screen");

        // killed in the round he left, or in the next one: no spawn until he is back
        for (int later = 0; later <= 1; later++) {
            g = new Game();
            g.leave();
            if (later == 1) g.nextRound();
            g.kill(); g.live();
            check(g.life != null && g.life.dead && !g.stands(), "dead spectator until the end of the round");
            g.nextRound();
            check(g.life == null && !g.spawned, "killed: AFK");
            g.rejoin();
            check(!g.plays, "watches after a killed double");
            g.nextRound();
            check(g.spawned && g.plays, "and spawns in the next round");
        }
        // back in the round in which the double died
        g = new Game();
        g.leave(); g.kill(); g.live(); g.rejoin();
        check(!g.plays, "dead for this round");
        g.nextRound();
        check(g.plays, "next round");
        // back with a living double, in the same round and in the next one
        for (int later = 0; later <= 1; later++) {
            g = new Game();
            g.leave(); g.live();
            if (later == 1) g.nextRound();
            g.rejoin();
            check(g.plays && g.life == null, "takes the place of the double");
            g.nextRound();
            check(g.spawned && g.plays, "goes on");
        }

        // modes with respawn: gone right after death, before the respawn (60 ticks)
        g = new Game();
        g.respawn = true;
        g.leave(); g.live();
        check(g.stands(), "respawn mode: stands");
        g.kill();
        for (int i = 0; i < 18; i++) g.tick(900);
        check(g.life != null, "falls over");
        g.tick(900);
        check(g.life == null, "respawn mode: AFK after death");

        // the host jumps to the next round, match over or stopped, everybody left
        Afk.Life l = new Afk.Life(4);
        check(l.next(true, 1, 600, 5, true, true, 0, false) == Next.KEEP && l.full && l.next(true, 1, 600, 6, true, true, 0, false) == Next.DROP, "rounds without a win screen");
        check(new Afk.Life(4).next(true, 5, 100, 4, true, true, 0, false) == Next.DROP, "match over");
        check(new Afk.Life(4).next(false, 0, 0, 4, true, true, 0, false) == Next.DROP, "match stopped");
        check(new Afk.Life(4).next(true, 2, 500, 4, false, true, 0, false) == Next.DROP, "everybody left");
        for (int s = 1; s <= 3; s++) {
            l = new Afk.Life(4);
            l.full = true;
            check(l.next(true, s, -50, 4, true, true, 0, false) == Next.KEEP, "timer only counts in state 4");
        }

        // mixins: each place exactly once, before what must not happen
        String net = "net/minecraft/server/network/", list = "net/minecraft/server/players/PlayerList";
        once(net + "ServerGamePacketListenerImpl", "removePlayerFromWorld", "net/minecraft/server/level/ServerPlayer", "disconnect");
        order(net + "ServerGamePacketListenerImpl", "removePlayerFromWorld", "disconnect", "remove");
        once(net + "ServerConfigurationPacketListenerImpl", "handleConfigurationFinished", "net/minecraft/server/MinecraftServer", "getPlayerList");
        order(net + "ServerConfigurationPacketListenerImpl", "handleConfigurationFinished", "ensureRunningOnSameThread", "getPlayerList");
        order(net + "ServerConfigurationPacketListenerImpl", "handleConfigurationFinished", "getPlayerList", "getPlayer");
        once(net + "ServerLoginPacketListenerImpl", "isPlayerAlreadyInWorld", list, "getPlayer");
        once(list, "canPlayerLogin", list, "canBypassPlayerLimit");
        check(read("net/minecraft/network/Connection").fields.stream().anyMatch(f -> f.name.equals("pendingActions") && f.desc.equals("Ljava/util/Queue;")), "pendingActions");
        check(read(net + "ServerConfigurationPacketListenerImpl").fields.stream().anyMatch(f -> f.name.equals("gameProfile")), "gameProfile");
        System.out.println("AfkCheck ok");
    }

    private static ClassNode read(String name) throws IOException {
        ClassNode n = new ClassNode(Opcodes.ASM9);
        try (var in = AfkCheck.class.getClassLoader().getResourceAsStream(name + ".class")) { new ClassReader(in).accept(n, 0); }
        return n;
    }

    private static java.util.List<MethodInsnNode> calls(String type, String method) throws IOException {
        var found = read(type).methods.stream().filter(m -> m.name.equals(method)).toList();
        check(found.size() == 1, type + "." + method + " exists once");
        var out = new java.util.ArrayList<MethodInsnNode>();
        found.getFirst().instructions.forEach(i -> { if (i instanceof MethodInsnNode m) out.add(m); });
        return out;
    }

    private static void once(String type, String method, String owner, String call) throws IOException {
        check(calls(type, method).stream().filter(m -> m.owner.equals(owner) && m.name.equals(call)).count() == 1, method + " calls " + call + " once");
    }

    private static void order(String type, String method, String first, String then) throws IOException {
        var names = calls(type, method).stream().map(m -> m.name).toList();
        check(names.contains(first) && names.indexOf(first) < names.lastIndexOf(then), method + ": " + first + " before " + then);
    }

    private static void check(boolean ok, String what) { if (!ok) throw new AssertionError(what); }
}
