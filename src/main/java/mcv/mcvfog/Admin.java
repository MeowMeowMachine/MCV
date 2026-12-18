package mcv.mcvfog;

import net.minecraft.ChatFormatting;
import net.minecraft.network.chat.ClickEvent;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.HoverEvent;
import net.minecraft.network.chat.MutableComponent;
import net.minecraft.network.protocol.game.ClientboundSetSubtitleTextPacket;
import net.minecraft.network.protocol.game.ClientboundSetTitleTextPacket;
import net.minecraft.network.protocol.game.ClientboundSetTitlesAnimationPacket;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.ai.attributes.AttributeModifier;
import net.minecraft.world.entity.ai.attributes.Attributes;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.neoforge.event.entity.player.PlayerEvent;

import java.util.ArrayList;
import java.util.List;

/** The admin part of /mcvsettings that needs names: one line per player, the pause of a match, and who leaves it or comes back. */
@EventBusSubscriber(modid = McvFog.MODID)
public final class Admin {
    private static final ResourceLocation FREEZE = ResourceLocation.parse("mcv:freeze");
    private static final List<net.minecraft.core.Holder<net.minecraft.world.entity.ai.attributes.Attribute>> MOVES = List.of(Attributes.MOVEMENT_SPEED, Attributes.JUMP_STRENGTH);
    private static final String[] TEAMS = {"mcv.ct", "mcv.t", "mcv.ffa"};

    static boolean paused() { return Loot.matchRunning() && Loot.score("mcv.game", "#paused") == 1; }

    /** Clock, bomb, zone and respawns stand still, nobody can move, shoot or be hurt. */
    static void pause(MinecraftServer server, boolean on) {
        if (on == paused() || on && !Loot.matchRunning()) return;
        Loot.setScore("mcv.game", "#paused", on ? 1 : 0);
        var border = server.overworld().getWorldBorder();
        if (on) border.setSize(border.getSize()); // stops shrinking
        else if (Loot.score("mcv.game", "#state") == 2) Maps.zoneResume(server);
        // gun game: everybody stands still until the round is live
        boolean stay = Loot.score("mcv.game", "#state") == 1 && Loot.score("mcv.game", "#ladder") == 1;
        for (ServerPlayer p : server.getPlayerList().getPlayers()) {
            if (!p.getTags().contains("mcv.player")) continue;
            if (on) freeze(p);
            else if (!stay) unfreeze(p);
        }
    }

    /** Also for players who join or come back to life during the pause. */
    static void freeze(ServerPlayer p) {
        for (var a : MOVES)
            p.getAttribute(a).addOrReplacePermanentModifier(new AttributeModifier(FREEZE, -1, AttributeModifier.Operation.ADD_MULTIPLIED_TOTAL));
    }

    static void unfreeze(ServerPlayer p) { for (var a : MOVES) p.getAttribute(a).removeModifier(FREEZE); }

    // ---------------------------------------------------------------- not enough players

    private static int game(String what) { return Loot.score("mcv.game", what); }

    private static void game(String what, int value) { Loot.setScore("mcv.game", what, value); }

    private static List<ServerPlayer> in(MinecraftServer server) {
        return server.getPlayerList().getPlayers().stream().filter(p -> p.getTags().contains("mcv.player")).toList();
    }

    private static boolean in(ServerPlayer p, String team) { return p.getTeam() != null && p.getTeam().getName().equals(team); }

    /**
     * Every tick in the states 1 to 4 (match/tick) when the match began with two sides. One side empty: pause, wait, the others win.
     * #autopause: 0 = no, 1 = paused by this, 2 = the host went on by hand. #wait and #back count ticks, #seen = players in the last tick.
     */
    static void gone(MinecraftServer server) {
        List<ServerPlayer> in = in(server);
        if (in.isEmpty()) return;
        boolean ffa = game("#ffa") == 1, ct = in.stream().anyMatch(p -> in(p, "mcv.ct")), t = in.stream().anyMatch(p -> in(p, "mcv.t"));
        boolean enough = ffa ? in.size() > 1 : ct && t;
        int auto = game("#autopause");
        if (auto == 1 && !paused()) auto = 2; // resumed, but not from here
        if (auto == 2 && (enough || in.size() != game("#seen"))) auto = 0;
        game("#autopause", auto);
        game("#seen", in.size());
        if (enough) {
            if (auto != 1) return;
            int back = game("#back");
            game("#back", back + 1);
            if (back >= 100) {
                goOn(server);
                title(in, 5, 20, Component.literal("GO!").withStyle(ChatFormatting.RED, ChatFormatting.BOLD), Component.empty());
            } else if (back % 20 == 0) title(in, 0, 30, Component.literal("" + (5 - back / 20)).withStyle(ChatFormatting.YELLOW, ChatFormatting.BOLD),
                    Component.literal("Everybody is back, the match goes on").withStyle(ChatFormatting.GREEN));
            return;
        }
        if (auto == 2 || auto == 0 && paused()) return; // the host decides
        if (auto == 0) {
            pause(server, true);
            game("#autopause", 1);
            game("#wait", 0);
        }
        game("#back", 0);
        List<String> missing = missing(server, ffa, ct, t);
        int wait = game("#wait"), left = (missing.isEmpty() ? Math.min(600, game("#wait_max")) : game("#wait_max")) - wait;
        game("#wait", wait + 1);
        if (left <= 0) {
            goOn(server);
            McvFog.function(in.getFirst(), "match/gone");
        } else if (wait % 20 == 0) {
            int s = (left + 19) / 20;
            title(in, 0, 30, Component.literal("PAUSED").withStyle(ChatFormatting.YELLOW, ChatFormatting.BOLD),
                    Component.literal((missing.isEmpty() ? "The other side left" : "Waiting for " + String.join(", ", missing)) + "   " + s / 60 + ":" + (s % 60 < 10 ? "0" : "") + s % 60).withStyle(ChatFormatting.GRAY));
        }
    }

    private static void goOn(MinecraftServer server) {
        game("#autopause", 0);
        pause(server, false);
    }

    /** Players of the empty side who only lost the connection: offline players stay in their team, /lobby leave takes them out of it. */
    private static List<String> missing(MinecraftServer server, boolean ffa, boolean ct, boolean t) {
        List<String> out = new ArrayList<>();
        for (String team : TEAMS) for (String name : server.getScoreboard().getPlayerTeam(team).getPlayers()) {
            if (server.getPlayerList().getPlayerByName(name) != null || Loot.score("mcv.match", name) != game("#match")) continue;
            // sides swapped while he was away (round/missed_swap)
            boolean isCt = team.equals("mcv.ct") ^ (game("#swaps") - Loot.score("mcv.swaps", name)) % 2 != 0;
            if (ffa || !(isCt ? ct : t)) out.add(name);
        }
        return out;
    }

    /** Above the hotbar is the money, so the countdown is a title that is sent again every second. */
    private static void title(List<ServerPlayer> to, int fade, int stay, Component title, Component line) {
        for (ServerPlayer p : to) {
            p.connection.send(new ClientboundSetTitlesAnimationPacket(fade, stay, 10));
            p.connection.send(new ClientboundSetSubtitleTextPacket(line));
            p.connection.send(new ClientboundSetTitleTextPacket(title));
        }
    }

    // ---------------------------------------------------------------- leaving and coming back

    private static void say(ServerPlayer about, String what, ChatFormatting color) {
        for (ServerPlayer p : in(about.server)) if (p != about) Lobby.tell(p, Lobby.text(about.getScoreboardName() + what, color));
    }

    @SubscribeEvent
    public static void onLeave(PlayerEvent.PlayerLoggedOutEvent e) {
        if (e.getEntity() instanceof ServerPlayer p && !Afk.is(p) && Loot.matchRunning() && game("#state") < 5 && p.getTags().contains("mcv.player"))
            say(p, " lost the connection and can come back.", ChatFormatting.YELLOW);
    }

    /** /lobby leave: out for good, or back with /lobby rejoin while this match runs. */
    static void leave(ServerPlayer p) {
        Bomb.leave(p);
        say(p, " left the match.", ChatFormatting.RED);
        // nobody left to wait for: the lobby is free at once
        if (in(p.server).stream().allMatch(q -> q == p) && missing(p.server, true, false, false).isEmpty()) {
            McvFog.function(p, "match/stop");
            return;
        }
        int side = 0;
        for (int i = 0; i < TEAMS.length; i++) if (in(p, TEAMS[i])) side = i + 1;
        if (game("#state") == 5) side = 0;
        Loot.setScore("mcv.left", p.getScoreboardName(), side);
        McvFog.function(p, "match/reset_player");
        if (side > 0) Lobby.tell(p, Lobby.text("You left the match. ", ChatFormatting.GRAY).append(Component.literal("[Rejoin]")
                .withStyle(s -> s.withColor(ChatFormatting.GREEN).withClickEvent(new ClickEvent(ClickEvent.Action.RUN_COMMAND, "/lobby rejoin")))));
    }

    /** Same team and money. mcv:join does the rest, like for a player who was offline at the start of this round. */
    static int rejoin(ServerPlayer p) {
        String name = p.getScoreboardName();
        int side = Loot.score("mcv.left", name);
        if (!Loot.matchRunning() || game("#state") > 4 || side < 1 || p.getTags().contains("mcv.player") || Loot.score("mcv.match", name) != game("#match")) {
            Lobby.tell(p, Lobby.text("There is no match you can come back to.", ChatFormatting.RED));
            return 0;
        }
        Loot.setScore("mcv.left", name, 0);
        for (String s : List.of("mcv.in_round", "mcv.deaths", "mcv.kills")) Loot.setScore(s, name, 0);
        for (String tag : List.of("mcv.in_lobby", "mcv.watching", "mcv.alive")) p.removeTag(tag);
        if (p.containerMenu != p.inventoryMenu) p.closeContainer();
        p.addTag("mcv.player");
        p.server.getScoreboard().addPlayerToTeam(name, p.server.getScoreboard().getPlayerTeam(TEAMS[side - 1]));
        Maps.border(p);
        Maps.spawn(p); // from the lobby to the map
        say(p, " is back.", ChatFormatting.GREEN);
        McvFog.function(p, "join");
        return 1;
    }

    private Admin() {}
}
