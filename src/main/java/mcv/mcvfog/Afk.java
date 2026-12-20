package mcv.mcvfog;

import com.mojang.authlib.GameProfile;
import com.mojang.brigadier.exceptions.CommandSyntaxException;
import com.mojang.logging.LogUtils;
import io.netty.channel.embedded.EmbeddedChannel;
import mcv.mcvfog.mixin.ConnectionAccess;
import net.minecraft.ChatFormatting;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.commands.Commands;
import net.minecraft.core.UUIDUtil;
import net.minecraft.network.Connection;
import net.minecraft.network.chat.Component;
import net.minecraft.network.protocol.PacketFlow;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.network.CommonListenerCookie;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.level.GameType;
import net.minecraft.world.phys.Vec3;
import net.minecraft.world.scores.ScoreHolder;
import net.neoforged.bus.api.EventPriority;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.neoforge.common.util.TriState;
import net.neoforged.neoforge.event.RegisterCommandsEvent;
import net.neoforged.neoforge.event.entity.living.LivingDamageEvent;
import net.neoforged.neoforge.event.entity.living.LivingDeathEvent;
import net.neoforged.neoforge.event.entity.player.ItemEntityPickupEvent;
import net.neoforged.neoforge.event.entity.player.PlayerEvent;
import net.neoforged.neoforge.event.server.ServerStoppedEvent;
import net.neoforged.neoforge.event.server.ServerStoppingEvent;
import net.neoforged.neoforge.event.tick.ServerTickEvent;
import net.neoforged.neoforge.network.PacketDistributor;
import net.neoforged.neoforge.network.registration.NetworkRegistry;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * AFK double: who loses the connection alive in a running round leaves a body behind that can be shot.
 * - No new entity. The body IS the ServerPlayer who left: AfkLeaveMixin stops the game from removing him when his connection closes.
 *   So tags, team, scores, armor, damage rules, kill feed, money, corpse, win checks and top bar treat him as the player he is.
 * - The connection used to tick him. Now onTick does it: damage timers, fire, gravity and death run, but he stays on his spot.
 * - C4, use key, running casts and skip votes end when he leaves. He picks up nothing and never gets the C4.
 * - Survives the round: the next round start spawns it like everybody, and it stands there for that round. Still away when that round,
 *   the first one without him from start to end, is over: he is AFK (Life).
 * - Dead: the datapack counts it like every death. The body becomes a dead spectator (the top bar keeps his square) until the round ends,
 *   then he is AFK. In modes with respawn at once, so nobody respawns while he is away.
 * - AFK has no state of its own: the body is gone (drop), so there is nobody to spawn until he logs in. Also gone with the match, on a
 *   server stop, or when no connected player is left in the match. drop is the normal logout: it saves position, health, armor, inventory, tags.
 * - Coming back: the login does not wait for the body (AfkLoginMixin). It is dropped right before the player is loaded (AfkJoinMixin),
 *   so he loads exactly what the body had, and no tick goes by without him. mcv:join does the rest: same round = goes on, alive or dead,
 *   another round = watches a teammate until the next one (in the buy phase he still gets in).
 * - No body: lobby, range, cinematics, dead players, /lobby leave, and the host of a singleplayer world (the server ends with him).
 */
@EventBusSubscriber(modid = McvFog.MODID)
public final class Afk {
    /** A body falls over like every player before it is taken away; the game removes it at 20. */
    private static final int FALLEN = 19;

    private static final class Body {
        ServerPlayer p;
        final Life life = new Life(game("#round"));
        final boolean match = Loot.matchRunning();
        UUID tester; // /mcv afk test
        boolean killed; // only a test without a match

        Body(ServerPlayer p) { this.p = p; }
    }

    private static final Map<UUID, Body> DOUBLES = new HashMap<>();
    private static UUID testing; // owner of the double that is being made
    private static boolean stopping;

    private static int game(String what) { return Loot.score("mcv.game", what); }

    /** The player is away and this is his body. */
    public static boolean is(UUID id) { return DOUBLES.containsKey(id); }

    static boolean is(Entity p) { return is(p.getUUID()); }

    /** Somebody else with a connection is in the match. Nobody: the match waits as before (match/empty). */
    private static boolean company(ServerPlayer p) {
        return p.server.getPlayerList().getPlayers().stream().anyMatch(q -> q != p && !is(q) && q.getTags().contains("mcv.player"));
    }

    // ---------------------------------------------------------------- rules (AfkCheck)

    enum Next { KEEP, BODY, DROP }

    /** plays: mcv.player, not a spectator. scene: a cinematic runs. */
    static boolean stands(boolean running, int state, boolean plays, boolean alive, boolean scene, boolean company) {
        return running && state >= 1 && state <= 4 && plays && alive && !scene && company;
    }

    /** What happened to a double so far. */
    static final class Life {
        int round;          // the round it stands in
        boolean full, dead; // this round began without him; killed in this round and a spectator by now

        Life(int round) { this.round = round; }

        /** Once per tick. BODY: just died, becomes a spectator. State 4 with the timer over: the next round starts, the survivors are paid. */
        Next next(boolean running, int state, int timer, int now, boolean company, boolean alive, int deathTime, boolean respawn) {
            if (!running || !company || state < 1 || state > 4) return Next.DROP;
            boolean began = now != round; // the host can end a round without state 4
            if ((began || state == 4 && timer <= 1) && (full || dead || !alive)) return Next.DROP;
            if (began) {
                round = now;
                full = true;
            }
            if (alive || deathTime < FALLEN) return Next.KEEP;
            if (respawn) return Next.DROP;
            dead = true;
            return Next.BODY;
        }
    }

    // ---------------------------------------------------------------- leaving

    /** AfkLeaveMixin, the connection is closed. True: the body stays, the game must not remove it. */
    public static boolean leave(ServerPlayer p) {
        if (p.connection.getConnection().isConnected() || stopping || is(p)) return false; // connected: only goes back to the configuration
        boolean test = testing != null;
        if (!test) {
            boolean plays = p.getTags().contains("mcv.player") && !p.isSpectator(), alive = p.getTags().contains("mcv.alive") && p.isAlive();
            if (p.server.isSingleplayerOwner(p.getGameProfile())
                    || !stands(Loot.matchRunning(), game("#state"), plays, alive, (Intro.on() || PassFilm.on()) || Cinematic.over(), company(p))) return false;
            Admin.onLeave(new PlayerEvent.PlayerLoggedOutEvent(p)); // "lost the connection": later the body goes without a word
        }
        p.disconnect();
        Bomb.leave(p);
        Skip.remove(p);
        p.stopRiding();
        p.stopUsingItem();
        p.setSprinting(false);
        if (p.containerMenu != p.inventoryMenu) p.doCloseContainer();
        Body d = new Body(p);
        d.tester = testing;
        DOUBLES.put(p.getUUID(), d);
        return true;
    }

    /** AfkJoinMixin: the player is back and gets loaded next. */
    public static void drop(UUID id) {
        Body d = DOUBLES.get(id);
        if (d != null) drop(d);
    }

    private static void drop(Body d) {
        try {
            if (!d.p.isAlive()) body(d); // nobody comes back as a corpse
            d.p.removeTag("mcv.ready");
            if (d.match && game("#round") != d.life.round) Loot.setScore("mcv.in_round", d.p.getScoreboardName(), 0); // a new round began around him: mcv:join lets him watch
        } catch (RuntimeException e) {
            LogUtils.getLogger().error("AFK double of {}", d.p.getScoreboardName(), e); // he must be able to log in
        }
        try {
            d.p.server.getPlayerList().remove(d.p); // saves him; Admin.onLeave still has to see the entry
            d.p.getTextFilter().leave();
            if (d.tester != null) forget(d.p);
        } finally {
            DOUBLES.remove(d.p.getUUID());
        }
    }

    /** What the client of a dead player asks for. */
    private static void body(Body d) {
        d.p = d.p.connection.player = d.p.server.getPlayerList().respawn(d.p, false, Entity.RemovalReason.KILLED);
        d.p.disconnect();
    }

    // ---------------------------------------------------------------- tick

    @SubscribeEvent
    public static void onTick(ServerTickEvent.Post e) {
        for (Body d : List.copyOf(DOUBLES.values())) {
            try {
                tick(d);
            } catch (RuntimeException x) {
                LogUtils.getLogger().error("AFK double of {}", d.p.getScoreboardName(), x);
                drop(d);
            }
        }
    }

    private static void tick(Body d) {
        ServerPlayer p = d.p;
        ((ConnectionAccess) p.connection.getConnection()).mcvfog$pending().clear(); // packets wait there for a connection that never comes
        if (!p.isRemoved() && (!p.isSpectator() || !p.isAlive())) stand(p); // the dead are spectators at once (round/death), their death time still has to run
        boolean lobbyTest = d.tester != null && !d.match;
        if (lobbyTest) {
            if (d.killed || Loot.matchRunning() || p.server.getPlayerList().getPlayer(d.tester) == null) drop(d);
            return;
        }
        boolean company = d.tester != null ? p.server.getPlayerList().getPlayer(d.tester) != null : company(p);
        if (game("#state") == 1) p.addTag("mcv.ready"); // the buy phase does not wait for him; shop/open takes the tag away in every round
        switch (d.life.next(Loot.matchRunning(), game("#state"), game("#timer"), game("#round"), company, p.isAlive(), p.deathTime, game("#respawn") == 1)) {
            case DROP -> drop(d);
            case BODY -> body(d);
            case KEEP -> {}
        }
    }

    /** One tick of a player as his connection does it, without walking: only falling. */
    static void stand(ServerPlayer p) { // also the test dummies (Dummy)
        Vec3 at = p.position();
        p.setDeltaMovement(0, Math.min(p.getDeltaMovement().y, 0), 0);
        p.setOldPosAndRot();
        p.doTick();
        p.setPos(at.x, p.isSpectator() ? at.y : p.getY(), at.z); // spectators would fall through the floor
        p.doCheckFallDamage(0, p.getY() - at.y, 0, p.onGround());
    }

    @SubscribeEvent(priority = EventPriority.LOWEST)
    public static void onPickup(ItemEntityPickupEvent.Pre e) { if (is(e.getPlayer())) e.setCanPickup(TriState.FALSE); } // Kit has its own line

    @SubscribeEvent(priority = EventPriority.LOWEST) // after Kills
    public static void onListName(PlayerEvent.TabListNameFormat e) {
        if (is(e.getEntity())) e.setDisplayName((e.getDisplayName() == null ? e.getEntity().getDisplayName() : e.getDisplayName()).copy()
                .append(Component.literal("   away").withStyle(ChatFormatting.YELLOW)));
    }

    @SubscribeEvent
    public static void onStopping(ServerStoppingEvent e) {
        stopping = true;
        List.copyOf(DOUBLES.values()).forEach(Afk::drop);
    }

    @SubscribeEvent
    public static void onStopped(ServerStoppedEvent e) {
        DOUBLES.clear();
        stopping = false;
    }

    // ---------------------------------------------------------------- /mcv afk test, /mcv afk clear

    @SubscribeEvent
    public static void onCommands(RegisterCommandsEvent e) { // merged into the /mcv of McvFog
        e.getDispatcher().register(Commands.literal("mcv").then(Commands.literal("afk").requires(s -> s.hasPermission(2))
                .then(Commands.literal("test").executes(ctx -> test(ctx.getSource())))
                .then(Commands.literal("clear").executes(ctx -> {
                    int n = clear();
                    ctx.getSource().sendSuccess(() -> Component.literal("Test doubles removed: " + n), false);
                    return n;
                }))));
    }

    private static int clear() {
        List<Body> tests = DOUBLES.values().stream().filter(d -> d.tester != null).toList();
        tests.forEach(Afk::drop);
        return tests.size();
    }

    /** A second player with the skin and gear of the tester joins 3 blocks in front, and his connection breaks: from there on everything is the real thing. */
    private static int test(CommandSourceStack src) throws CommandSyntaxException {
        ServerPlayer me = src.getPlayerOrException();
        MinecraftServer server = me.server;
        boolean match = Loot.matchRunning();
        if (match && (game("#state") < 1 || game("#state") > 4 || (Intro.on() || PassFilm.on()) || Cinematic.over())) {
            src.sendFailure(Component.literal("Not now"));
            return 0;
        }
        clear();
        String name = "AFK_" + me.getScoreboardName().substring(0, Math.min(12, me.getScoreboardName().length()));
        GameProfile profile = new GameProfile(UUIDUtil.createOfflinePlayerUUID(name), name);
        profile.getProperties().putAll(me.getGameProfile().getProperties());
        if (server.getPlayerList().getPlayer(profile.getId()) != null) return 0;
        var cookie = CommonListenerCookie.createInitial(profile, false);
        ServerPlayer p = new ServerPlayer(server, me.serverLevel(), profile, me.clientInformation());
        Connection c = new Connection(PacketFlow.SERVERBOUND);
        EmbeddedChannel channel = new EmbeddedChannel(c);
        NetworkRegistry.configureMockConnection(c);
        server.getPlayerList().placeNewPlayer(c, p, cookie);

        for (String tag : List.copyOf(p.getTags())) if (!tag.equals("mcv.known")) p.removeTag(tag);
        p.removeAllEffects();
        p.setGameMode(GameType.ADVENTURE);
        p.getInventory().replaceWith(me.getInventory());
        p.getInventory().clearOrCountMatchingItems(s -> s.is(McvFog.C4.get()), -1, p.inventoryMenu.getCraftSlots());
        p.setHealth(p.getMaxHealth());
        if (match) {
            String team = me.getTeam() == null ? "" : me.getTeam().getName();
            var board = server.getScoreboard();
            board.addPlayerToTeam(name, board.getPlayerTeam(team.equals("mcv.ffa") ? team : team.equals("mcv.ct") ? "mcv.t" : "mcv.ct"));
            for (String[] s : new String[][]{{"mcv.match", "#match"}, {"mcv.in_round", "#round"}, {"mcv.swaps", "#swaps"}}) Loot.setScore(s[0], name, game(s[1]));
            for (String s : List.of("mcv.deaths", "mcv.kills")) Loot.setScore(s, name, 0);
            p.addTag("mcv.player");
            p.addTag("mcv.alive");
        }
        Vec3 at = me.position().add(Vec3.directionFromRotation(0, me.getYRot()).scale(3));
        p.teleportTo(me.serverLevel(), at.x, at.y, at.z, me.getYRot() + 180, 0);
        p.setYHeadRot(me.getYRot() + 180);

        testing = me.getUUID();
        try {
            channel.close();
            c.handleDisconnection(); // the way of a lost connection, with the mixin
        } finally {
            testing = null;
        }
        if (!is(p)) {
            src.sendFailure(Component.literal("The double did not stay"));
            forget(p);
            return 0;
        }
        src.sendSuccess(() -> Component.literal(match ? "Enemy double, can be hit in 3 s. Its death counts in this match" : "Double, can be hit in 3 s. Kill feed only, stats need a match"), false);
        return 1;
    }

    /** Nothing of the made up player stays in the scoreboards. */
    private static void forget(ServerPlayer p) {
        var board = p.server.getScoreboard();
        board.removePlayerFromTeam(p.getScoreboardName());
        board.resetAllPlayerScores(ScoreHolder.forNameOnly(p.getScoreboardName()));
    }

    @SubscribeEvent
    public static void onHurt(LivingDamageEvent.Post e) {
        Body d = DOUBLES.get(e.getEntity().getUUID());
        if (d == null || d.tester == null || !(e.getSource().getEntity() instanceof ServerPlayer by)) return;
        by.sendSystemMessage(Component.literal(String.format(java.util.Locale.ROOT, "Double: -%.1f, %.1f left", e.getNewDamage(), Math.max(0, d.p.getHealth()))).withStyle(ChatFormatting.GRAY));
    }

    /** Test without a match: the kill feed line, but no corpse in the lobby. */
    @SubscribeEvent(priority = EventPriority.LOWEST)
    public static void onDeath(LivingDeathEvent e) {
        Body d = DOUBLES.get(e.getEntity().getUUID());
        if (d == null || d.tester == null || d.match) return;
        if (!d.killed && d.p.server.getPlayerList().getPlayer(d.tester) instanceof ServerPlayer me) {
            McvFog.Kill k = Kills.kill(d.p, e.getSource());
            PacketDistributor.sendToPlayer(me, new McvFog.Kill(k.killer(), k.weapon(), k.head(), k.victim(), true));
        }
        d.killed = true;
        e.setCanceled(true);
    }

    private Afk() {}
}
