package mcv.mcvfog;

import com.google.gson.JsonObject;
import com.mojang.brigadier.arguments.StringArgumentType;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.commands.Commands;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.MinecraftServer;
import net.minecraft.util.Mth;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.neoforge.event.RegisterCommandsEvent;

import java.util.List;

/**
 * Weather a map brings along: node "weather" of data/mcv/map/<key>.json (docs/plan_map2/INTERFACE.md). While a match runs on that map it
 * replaces the weather of the settings; score Weather mcv.config is never touched, so the next map or the end of the match brings it back
 * (mcv:weather/map/*). Its fog values go to storage mcv:map_weather, the snowstorm fog of the datapack pastes them.
 */
@EventBusSubscriber(modid = McvFog.MODID)
public final class MapWeather {
    /** Index + 1 = scene number of round/weather (#w mcv.tmp). */
    private static final List<String> SCENES = List.of("clear", "rain", "snowstorm", "thunder", "hail");
    private static final ResourceLocation STORE = ResourceLocation.fromNamespaceAndPath("mcv", "map_weather");
    /** /mcv weather mapoverride off: maps keep the weather of the settings until "on" or a restart. */
    private static boolean enabled = true;

    @SubscribeEvent
    public static void onCommands(RegisterCommandsEvent e) { // merged into the /mcv of McvFog
        e.getDispatcher().register(Commands.literal("mcv").then(Commands.literal("weather").requires(s -> s.hasPermission(2))
                .then(Commands.literal("mapoverride")
                        .then(Commands.literal("pick").executes(ctx -> pick(ctx.getSource().getServer())))
                        .then(Commands.literal("on").executes(ctx -> on(ctx.getSource())))
                        .then(Commands.literal("off").executes(ctx -> off(ctx.getSource())))
                        .then(Commands.literal("test").executes(ctx -> test(ctx.getSource(), "alpine_pass"))
                                .then(Commands.argument("map", StringArgumentType.word()).executes(ctx -> test(ctx.getSource(), StringArgumentType.getString(ctx, "map"))))))));
    }

    /** From round/weather: scene of the current map's own weather (0 = none, the settings decide), its fog into the storage. */
    private static int pick(MinecraftServer server) {
        if (!enabled || !Loot.matchRunning()) return 0;
        try {
            JsonObject map = Maps.map(server, server.getCommandStorage().get(Maps.GAME).getString("map"));
            if (map == null || !map.has("weather")) return 0;
            JsonObject w = map.getAsJsonObject("weather");
            // "clear_stays": clear weather of the settings (or drawn by random) stays clear; every other weather becomes the map's own
            if (w.has("clear_stays") && w.get("clear_stays").getAsBoolean() && Loot.score("mcv.tmp", "#w") == 1) return 0;
            return store(server, w);
        } catch (RuntimeException e) { // a broken node must not stop round/start
            com.mojang.logging.LogUtils.getLogger().error("mcvfog: bad \"weather\" in the map json, settings weather used", e);
            return 0;
        }
    }

    /**
     * Writes the fog of the node, missing values from the defaults below. Strings, so the macro gets "160" and not "160.0f".
     * fog = radius of FogTools (where the fog is total), density: the fog starts at fog * (1 - density). See INTERFACE.md for the numbers.
     */
    private static int store(MinecraftServer server, JsonObject w) {
        int scene = SCENES.indexOf(w.has("scene") ? w.get("scene").getAsString() : "snowstorm") + 1;
        CompoundTag t = new CompoundTag();
        t.putString("fog", num(w, "fog", 160, 24, 400));
        t.putString("density", num(w, "density", 0.75F, 0, 1));
        t.putString("gust", num(w, "gust", 110, 24, 400));
        t.putString("gust_density", num(w, "gust_density", 0.6F, 0, 1));
        server.getCommandStorage().set(STORE, t);
        return scene;
    }

    private static String num(JsonObject w, String key, float normal, float min, float max) {
        float v = Mth.clamp(w.has(key) ? w.get(key).getAsFloat() : normal, min, max);
        return v == Math.floor(v) ? String.valueOf((int) v) : String.valueOf(v);
    }

    private static int on(CommandSourceStack src) {
        enabled = true;
        int scene = pick(src.getServer());
        if (scene > 0) start(src, scene);
        say(src, scene > 0 ? "Map weather on, started now" : "Map weather on: from the next round on a map with its own weather");
        return 1;
    }

    private static int off(CommandSourceStack src) {
        enabled = false;
        run(src, "execute if score $mapweather mcv.fx matches 1.. run function mcv:weather/map/off");
        say(src, "Map weather off: the weather of the settings is back");
        return 1;
    }

    /** The map's weather now, also without a match and with one player. A map without its node (or not written yet) shows the defaults. */
    private static int test(CommandSourceStack src, String key) {
        JsonObject map = Maps.map(src.getServer(), key);
        JsonObject w = map != null && map.has("weather") ? map.getAsJsonObject("weather") : new JsonObject();
        int scene = store(src.getServer(), w);
        if (scene <= 0) { say(src, "Unknown scene in the weather of " + key); return 0; }
        start(src, scene);
        CompoundTag t = src.getServer().getCommandStorage().get(STORE);
        say(src, String.format("Weather of %s%s: %s, fog to %s blocks (density %s), gusts to %s. Off: /mcv weather mapoverride off",
                key, w.size() == 0 ? " (defaults)" : "", SCENES.get(scene - 1), t.getString("fog"), t.getString("density"), t.getString("gust")));
        return 1;
    }

    /** Light snowfall while a film runs (on), then the round's weather again (off): in a match round/weather, else the settings. */
    static void film(MinecraftServer server, boolean on) {
        CommandSourceStack src = server.createCommandSourceStack();
        if (on) run(src, "function mcv:weather/film_snow");
        else if (Loot.matchRunning()) run(src, "execute as @a[limit=1] run function mcv:round/weather");
        else run(src, "function mcv:weather/map/off");
    }

    private static void start(CommandSourceStack src, int scene) { run(src, "function mcv:weather/map/test {scene:" + scene + "}"); }

    private static void run(CommandSourceStack src, String command) {
        src.getServer().getCommands().performPrefixedCommand(src.withPermission(2).withSuppressedOutput(), command);
    }

    private static void say(CommandSourceStack src, String text) { src.sendSuccess(() -> Component.literal(text), false); }

    private MapWeather() {}
}
