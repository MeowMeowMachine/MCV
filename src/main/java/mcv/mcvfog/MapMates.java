package mcv.mcvfog;

import net.minecraft.server.MinecraftServer;
import net.minecraft.world.entity.player.Player;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.ModList;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.neoforge.event.server.ServerStartedEvent;

/**
 * Xaero's minimap and world map show team mates, never enemies: the mod's own server side tracker (the one FTB Teams uses)
 * gets the MCV teams. Without a system nobody is tracked, so enemies stay hidden as long as Xaero's
 * "everyone tracks everyone" stays off.
 */
@EventBusSubscriber(modid = McvFog.MODID)
public final class MapMates {
    private static final int PARTY = 2; // Xaero: 2 same party, 1 ally, 0 not tracked

    /** Same rule as Kills.mate: the free-for-all team allows friendly fire and is no team. */
    static int level(Player a, Player b) {
        return a != b && a.getTeam() != null && a.isAlliedTo(b) && !a.getTeam().isAllowFriendlyFire() ? PARTY : 0;
    }

    @SubscribeEvent
    public static void onStarted(ServerStartedEvent e) { // Xaero builds its server data earlier
        if (ModList.get().isLoaded("xaerominimap")) Minimap.add(e.getServer());
        if (ModList.get().isLoaded("xaeroworldmap")) WorldMap.add(e.getServer());
    }

    /** /mcv map test: who the caller sees on the map right now. */
    @SubscribeEvent
    public static void onCommands(net.neoforged.neoforge.event.RegisterCommandsEvent e) { // merged into the /mcv of McvFog
        e.getDispatcher().register(net.minecraft.commands.Commands.literal("mcv").then(net.minecraft.commands.Commands.literal("map")
                .then(net.minecraft.commands.Commands.literal("test").executes(ctx -> {
                    var me = ctx.getSource().getPlayerOrException();
                    String mates = String.join(", ", me.server.getPlayerList().getPlayers().stream()
                            .filter(p -> level(me, p) > 0).map(p -> p.getScoreboardName()).toList());
                    ctx.getSource().sendSuccess(() -> net.minecraft.network.chat.Component.literal("Map tracker: minimap "
                            + ModList.get().isLoaded("xaerominimap") + ", world map " + ModList.get().isLoaded("xaeroworldmap")
                            + ". On your map: " + (mates.isEmpty() ? "nobody" : mates)), false);
                    return 1;
                }))));
    }

    // One holder per mod: each is only loaded when its mod is there.
    private static final class Minimap {
        static void add(MinecraftServer server) {
            xaero.common.server.MinecraftServerData.get(server).getSyncedPlayerTrackerSystemManager().register("mcv",
                    new xaero.common.server.radar.tracker.ISyncedPlayerTrackerSystem() {
                        @Override public int getTrackingLevel(Player a, Player b) { return level(a, b); }
                        @Override public boolean isPartySystem() { return true; }
                    });
        }
    }

    private static final class WorldMap {
        static void add(MinecraftServer server) {
            xaero.map.server.MinecraftServerData.get(server).getSyncedPlayerTrackerSystemManager().register("mcv",
                    new xaero.map.server.radar.tracker.ISyncedPlayerTrackerSystem() {
                        @Override public int getTrackingLevel(Player a, Player b) { return level(a, b); }
                        @Override public boolean isPartySystem() { return true; }
                    });
        }
    }

    private MapMates() {}
}
