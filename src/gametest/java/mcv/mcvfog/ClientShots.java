package mcv.mcvfog;

import com.mojang.logging.LogUtils;
import net.minecraft.client.Minecraft;
import net.minecraft.client.Screenshot;
import net.minecraft.client.gui.screens.inventory.InventoryScreen;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.inventory.ClickType;
import net.neoforged.api.distmarker.Dist;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.neoforge.client.event.ClientTickEvent;

import java.util.ArrayList;
import java.util.List;
import java.util.function.Consumer;

/** python src/gametest/run.py client: plays through every state on a real client, pictures in run-client/screenshots. */
@EventBusSubscriber(modid = McvFog.MODID, value = Dist.CLIENT)
public final class ClientShots {
    private record Step(int at, Runnable run) {}

    private static final List<Step> STEPS = new ArrayList<>();
    private static int end, now = -100;

    private static Minecraft mc() { return Minecraft.getInstance(); }

    private static void after(int ticks, Runnable r) { STEPS.add(new Step(end += ticks, r)); }

    private static void server(int ticks, Consumer<ServerPlayer> c) {
        after(ticks, () -> {
            MinecraftServer s = mc().getSingleplayerServer();
            s.execute(() -> c.accept(s.getPlayerList().getPlayers().getFirst()));
        });
    }

    private static void run(int ticks, String command) {
        server(ticks, p -> p.server.getCommands().performPrefixedCommand(p.createCommandSourceStack().withPermission(4), command));
    }

    private static void shot(int ticks, String name) {
        after(ticks, () -> Screenshot.grab(mc().gameDirectory, name + ".png", mc().getMainRenderTarget(), m -> {}));
    }

    private static void click(int slot) { server(6, p -> p.containerMenu.clicked(slot, 0, ClickType.PICKUP, p)); }

    /** -Dmcvfog.lobby: only the lobby, from the empty foyer into a match and back. */
    private static void lobby() {
        run(0, "datapack enable \"file/MCV\"");
        run(40, "datapack enable \"file/mcv_guns\"");
        run(60, "time set noon");
        run(1, "function mcv:match/stop");
        run(1, "forceload add 590 590 680 680");
        run(40, "mcvfog map anchor duomo_city2 0 64 0");
        run(1, "execute positioned 600 74 600 run function mcv:lobby/build");
        run(20, "function mcv:lobby/enable");
        run(20, "function mcv:lobby/rebuild");
        server(5, p -> {
            var spawn = p.serverLevel().getEntities(net.minecraft.world.entity.EntityType.MARKER, m -> m.getTags().contains("mcv.lobby"));
            LogUtils.getLogger().info("SHOTS lobby rebuilt in place: {}", spawn.size() == 1 && spawn.getFirst().position().equals(new net.minecraft.world.phys.Vec3(635.5, 76, 645.5)));
        });
        shot(80, "30_foyer");
        run(1, "tp @s 635.5 76 640.5 180 5");
        shot(15, "31_foyer_texts");
        run(1, "tp @s 635.5 76 614.5 180 5");
        shot(20, "36_map_room");
        run(1, "tp @s 626.5 76 636.5 135 8");
        shot(20, "37_ct");
        run(1, "tp @s 644.5 76 636.5 -135 8");
        shot(20, "38_t");
        run(1, "tp @s 611.5 76 645.5 160 5");
        shot(20, "39_armory");
        run(1, "gamemode spectator");
        run(1, "tp @s 580.5 95 690.5 -135 20");
        shot(60, "40_outside");
        run(1, "tp @s 635.5 79 624.5 180 0");
        run(1, "gamemode adventure");
        run(1, "tp @s 635.5 76 640.5 180 5");
        run(1, "mcvfog lobby next");
        shot(15, "32_vote_mode");
        server(1, p -> Lobby.choose(p, "mcv.mode", 3));
        shot(6, "33_vote_clicked");
        run(1, "tp @s 635.5 76 628.5 180 5");
        shot(20, "34_mode_hall");
        run(1, "scoreboard players set #countdown mcv.game 2");
        shot(20, "35_team_title");
        run(3, "mcvfog lobby next");
        shot(3, "41_loading");
        shot(60, "42_match");
        run(1, "scoreboard players set #timer mcv.game 1");
        shot(60, "43_tdm_live");
        run(1, "scoreboard players set CT mcv.score 50");
        run(1, "scoreboard players set T mcv.score 48");
        shot(40, "44_end");
        run(1, "scoreboard players set #timer mcv.game 1");
        shot(60, "45_back");
        run(1, "scoreboard players set Lobby mcv.config 0");
        run(1, "function mcv:test/mode {mode:\"gungame\"}");
        run(5, "scoreboard players set #timer mcv.game 1");
        shot(80, "46_gungame");
        after(5, () -> mc().stop());
    }

    /** Puts the real map at 0 64 0, like a paste does, block entities included. Only once per test world. */
    private static void paste(net.minecraft.server.level.ServerLevel level) { paste(level, 64); }

    private static void paste(net.minecraft.server.level.ServerLevel level, int y0) {
        boolean there = !level.getBlockState(new net.minecraft.core.BlockPos(327, y0 + 10, 136)).isAir(); // pasted in an earlier run: only compare
        var changed = new java.util.TreeMap<String, Integer>();
        var where = new java.util.HashMap<String, String>();
        try {
            var root = net.minecraft.nbt.NbtIo.readCompressed(java.nio.file.Path.of("../../../maps/schematics/duomo_city2.schem"), net.minecraft.nbt.NbtAccounter.unlimitedHeap());
            if (root.contains("Schematic")) root = root.getCompound("Schematic");
            int w = root.getShort("Width"), l = root.getShort("Length"), bad = 0;
            var names = root.getCompound("Palette");
            var pal = new net.minecraft.world.level.block.state.BlockState[names.getAllKeys().stream().mapToInt(names::getInt).max().orElse(0) + 1];
            for (String k : names.getAllKeys()) try {
                pal[names.getInt(k)] = net.minecraft.commands.arguments.blocks.BlockStateParser.parseForBlock(level.holderLookup(net.minecraft.core.registries.Registries.BLOCK), k, false).blockState();
            } catch (Exception e) {
                if (bad++ < 5) LogUtils.getLogger().info("SHOTS unknown block {}", k);
            }
            byte[] data = root.getByteArray("BlockData");
            var pos = new net.minecraft.core.BlockPos.MutableBlockPos();
            for (int i = 0, n = 0; i < data.length; n++) {
                int v = 0, shift = 0;
                do { v |= (data[i] & 127) << shift; shift += 7; } while (data[i++] < 0);
                pos.set(n % w, y0 + n / (w * l), n / w % l);
                if (there && pal[v] != null) {
                    var now = level.getBlockState(pos);
                    if (now.getBlock() != pal[v].getBlock()) {
                        String k = net.minecraft.core.registries.BuiltInRegistries.BLOCK.getKey(pal[v].getBlock()) + " > " + net.minecraft.core.registries.BuiltInRegistries.BLOCK.getKey(now.getBlock());
                        changed.merge(k, 1, Integer::sum);
                        where.putIfAbsent(k, pos.toShortString());
                    }
                } else if (pal[v] != null && !pal[v].isAir()) level.setBlock(pos, pal[v], 2 | 16);
            }
            if (there) {
                LogUtils.getLogger().info("SHOTS compared, {} kinds of changes", changed.size());
                changed.entrySet().stream().sorted((x, y) -> y.getValue() - x.getValue()).limit(60).forEach(e -> LogUtils.getLogger().info("SHOTS changed {} {} at {}", e.getValue(), e.getKey(), where.get(e.getKey())));
                return;
            }
            for (var t : root.getList("BlockEntities", 10)) {
                var c = (net.minecraft.nbt.CompoundTag) t;
                int[] p = c.getIntArray("Pos");
                var be = level.getBlockEntity(pos.set(p[0], y0 + p[1], p[2]));
                if (be != null) be.loadWithComponents(c, level.registryAccess());
            }
            LogUtils.getLogger().info("SHOTS map pasted, {} unknown of {} block states", bad, pal.length);
        } catch (Exception e) {
            LogUtils.getLogger().error("SHOTS paste failed", e);
        }
    }

    /** Light of every cell a player can walk to from the CT spawn, as build/<file>: x,y,z (offset of the map), block light, sky light. */
    private static void light(net.minecraft.server.level.ServerLevel level, String file) {
        record Cell(int x, int y, int z) {}
        java.util.function.Predicate<net.minecraft.core.BlockPos> free = p -> {
            var st = level.getBlockState(p);
            return st.getCollisionShape(level, p).isEmpty() && st.getFluidState().isEmpty() || st.getBlock() instanceof net.minecraft.world.level.block.DoorBlock
                    || st.getCollisionShape(level, p).max(net.minecraft.core.Direction.Axis.Y) <= 0.5;
        };
        var queue = new java.util.ArrayDeque<Cell>();
        var seen = new java.util.HashSet<Cell>();
        var at = new net.minecraft.core.BlockPos.MutableBlockPos();
        Cell first = new Cell(327, 75, 136);
        queue.add(first);
        seen.add(first);
        try (var out = new java.io.PrintWriter("../build/" + file)) {
            while (!queue.isEmpty()) {
                Cell c = queue.poll();
                at.set(c.x, c.y, c.z);
                out.println(c.x + "," + (c.y - 64) + "," + c.z + "," + level.getBrightness(net.minecraft.world.level.LightLayer.BLOCK, at) + "," + level.getBrightness(net.minecraft.world.level.LightLayer.SKY, at));
                for (var d : net.minecraft.core.Direction.Plane.HORIZONTAL) {
                    int x = c.x + d.getStepX(), z = c.z + d.getStepZ();
                    if (x < 1 || z < 1 || x > 622 || z > 518) continue;
                    for (int y = c.y + 1; y > c.y - 4; y--) {
                        if (!free.test(at.set(x, y, z)) || !free.test(at.set(x, y + 1, z))) { if (y <= c.y) break; continue; }
                        if (y > c.y && !free.test(at.set(c.x, c.y + 2, c.z))) continue;
                        if (level.getBlockState(at.set(x, y - 1, z)).getCollisionShape(level, at).isEmpty()) continue;
                        Cell n = new Cell(x, y, z);
                        if (seen.add(n)) queue.add(n);
                        break;
                    }
                }
            }
        } catch (java.io.IOException e) {
            LogUtils.getLogger().error("SHOTS light failed", e);
        }
        LogUtils.getLogger().info("SHOTS light of {} cells", seen.size());
    }

    /** -Dmcvfog.world=build: fills an empty world for tools/mcbuild/make_world.py. =check: plays in the finished one. */
    private static void world(boolean build) {
        String lobby = "execute positioned -280 172 230 run function mcv:lobby/build";
        if (build) {
            run(40, "datapack enable \"file/MCV\"");
            run(40, "datapack enable \"file/mcv_guns\"");
            run(40, "gamemode spectator");
            run(1, "tp @s 312 260 260 0 60");
            server(20, p -> paste(p.serverLevel(), 163));
            run(20, "mcvfog map anchor duomo_city2 0 163 0");
            run(20, "tp @s -240 190 260 180 20");
            run(60, lobby);
            run(60, "function mcv:lobby/enable");
            run(5, "data get storage mcv:game origin");
            // The empty surroundings too, so nobody waits for new chunks in the match
            for (int x = -520; x <= 920; x += 360) for (int z = -280; z <= 800; z += 360) run(160, "tp @s " + x + " 260 " + z);
            run(160, "tp @s -240 190 260 180 20");
            run(600, "save-all flush"); // the light of the paste needs its time
            after(200, () -> mc().stop());
            return;
        }
        if (System.getProperty("mcvfog.world").equals("light")) { // the light was deleted before (make_world.py relight): every chunk is lit when it loads
            run(40, "gamemode spectator");
            for (int x = 100; x <= 700; x += 200) for (int z = 100; z <= 700; z += 200) run(200, "tp @s " + x + " 260 " + z);
            run(200, "tp @s -240 190 260 180 20");
            run(300, "save-all flush");
            run(60, "tp @s 312 260 330 180 50");
            shot(200, "77_light");
            after(5, () -> mc().stop());
            return;
        }
        server(60, p -> LogUtils.getLogger().info("SHOTS joined at {} in lobby {} mode {}", p.position(), p.getTags().contains("mcv.in_lobby"), p.gameMode.getGameModeForPlayer()));
        shot(60, "70_join");
        run(1, "gamemode spectator");
        run(1, "tp @s -330 205 300 -130 22");
        shot(100, "71_lobby_outside");
        server(1, p -> paste(p.serverLevel(), 163)); // only compares
        run(1, "tp @s 312 260 330 180 50");
        shot(200, "72_city");
        run(1, "mcvsettings");
        shot(10, "73_settings");
        click(19);
        shot(5, "73_settings_quick");
        server(1, ServerPlayer::closeContainer);
        run(1, "function mcv:lobby/return");
        for (String mode : new String[]{"defuse", "lts", "tdm", "duel", "gungame"}) {
            run(20, "function mcv:test/mode {mode:\"" + mode + "\"}");
            if (mode.equals("defuse")) {
                run(10, "scoreboard players set @s mcv.cash 9000");
                run(1, "mcvfog shop @s");
                click(11);
                server(5, p -> {
                    for (int i = 0; i < 54; i++) if (p.containerMenu.getSlot(i).getItem().getHoverName().getString().startsWith("Patrol")) { p.containerMenu.clicked(i, 0, ClickType.PICKUP, p); break; }
                    p.getItemBySlot(net.minecraft.world.entity.EquipmentSlot.CHEST).setDamageValue(p.getItemBySlot(net.minecraft.world.entity.EquipmentSlot.CHEST).getMaxDamage() / 2);
                    p.closeContainer();
                });
                run(3, "mcvfog shop @s");
                click(11);
                server(5, p -> {
                    for (int i = 0; i < 54; i++) if (p.containerMenu.getSlot(i).getItem().getHoverName().getString().startsWith("Patrol"))
                        p.containerMenu.getSlot(i).getItem().get(net.minecraft.core.component.DataComponents.LORE).lines().forEach(l -> LogUtils.getLogger().info("SHOTS patrol: {}", l.getString()));
                });
                shot(5, "76_shop_worn");
                server(1, ServerPlayer::closeContainer);
            }
            if (mode.equals("lts")) run(1, "function mcv:internal/settings/weather {n:3}");
            if (mode.equals("tdm")) run(1, "function mcv:internal/settings/weather {n:2}");
            if (mode.equals("duel")) run(1, "function mcv:internal/settings/weather {n:0}");
            server(120, p -> LogUtils.getLogger().info("SHOTS {} starts at {}, on ground {}, border {}", mode, p.position(), p.onGround(), p.serverLevel().getWorldBorder().getSize()));
            run(1, "scoreboard players set #timer mcv.game 1");
            shot(40, "74_" + mode);
            if (mode.equals("defuse") || mode.equals("gungame")) {
                run(1, "function mcv:internal/admin/pause");
                run(5, "mcvsettings");
                click(32); // topic 7
                shot(10, "75_admin_" + mode);
                server(1, ServerPlayer::closeContainer);
                run(1, "function mcv:internal/admin/resume");
            }
            run(1, "function mcv:match/stop");
        }
        server(60, p -> LogUtils.getLogger().info("SHOTS after the match at {}", p.position()));
        // Every chunk must be done, or the game hangs at "Saving worlds" (see ChunkUnloadMixin)
        server(100, p -> LogUtils.getLogger().info("SHOTS chunks still busy (0 is right): {}", p.serverLevel().getChunkSource().getPendingTasksCount()));
        after(5, () -> mc().stop());
    }

    /** -Dmcvfog.map: every mode on the real map, the origin comes from the anchor blocks. */
    private static void map() {
        run(0, "datapack enable \"file/MCV\"");
        run(40, "datapack enable \"file/mcv_guns\"");
        run(40, "time set noon");
        run(1, "function mcv:match/stop");
        run(1, "gamerule doMobSpawning false");
        run(1, "kill @e[type=!player]");
        server(5, p -> paste(p.serverLevel()));
        run(5, "data remove storage mcv:game origin");
        run(1, "gamemode spectator");
        run(1, "tp @s 327 90 136 0 20");
        shot(300, "50_map_found");
        if (Boolean.getBoolean("mcvfog.light")) {
            boolean measure = !Boolean.getBoolean("mcvfog.views");
            if (measure) server(1200, p -> light(p.serverLevel(), "light.csv")); // the light of the paste needs its time
            run(1, "function mcv:map/lights");
            server(40, p -> paste(p.serverLevel())); // nothing may differ any more
            if (measure) server(300, p -> light(p.serverLevel(), "light_after.csv"));
            run(1, "gamerule doDaylightCycle false");
            String[] views = Boolean.getBoolean("mcvfog.views") ? new String[0] : new String[]{"c_dom 330 75 221 -90 5", "c_dom2 344 75 206 0 5", "c_east 391 75 262 0 0", "c_east2 388 75 262 180 0", "c_market 385 75 312 215 0", "c_a 209 75 232 180 0", "c_a2 209 75 232 0 0", "c_door 347 75 192 0 0", "c_b 426 75 211 -90 0"};
            for (String v : views) {
                run(1, "tp @s " + v.substring(v.indexOf(' ') + 1));
                shot(80, "60_" + v.substring(0, v.indexOf(' ')));
            }
            after(5, () -> mc().stop());
            return;
        }
        run(1, "data get storage mcv:game origin");
        for (String mode : new String[] {"defuse", "lts", "tdm", "duel", "gungame"}) {
            run(5, "function mcv:test/mode {mode:\"" + mode + "\"}");
            shot(100, "51_" + mode + "_buy");
            run(1, "scoreboard players set #timer mcv.game 1");
            shot(60, "52_" + mode + "_live");
            run(1, "function mcv:match/stop");
        }
        run(5, "gamemode spectator");
        run(1, "tp @s 224 84 205 180 40");
        shot(60, "53_site_a");
        run(1, "tp @s 415 84 203 180 40");
        shot(60, "53_site_b");
        after(5, () -> mc().stop());
    }

    /** -Dmcvfog.topbar: buy phase and middle of a round, as CT and as T. */
    private static void topbar() {
        after(1, () -> mc().getWindow().setWindowed(1920, 1080));
        run(0, "datapack enable \"file/MCV\"");
        run(40, "datapack enable \"file/mcv_guns\"");
        run(40, "time set noon");
        run(1, "function mcv:match/stop");
        run(1, "gamerule doMobSpawning false");
        run(1, "kill @e[type=!player]");
        // runs in a copy of the world MCV Duomo: the map is there since long, its light is finished
        for (int side = 1; side <= 2; side++) {
            int s = side;
            String name = s == 1 ? "ct" : "t";
            run(20, "function mcv:test/solo" + (s == 1 ? "_ct" : ""));
            run(5, "scoreboard players set @s mcv.cash 9000");
            run(1, "mcvfog shop @s");
            click(3);
            click(20);
            server(6, ServerPlayer::closeContainer);
            after(1, () -> mc().player.getInventory().selected = 0);
            run(s == 1 ? 200 : 60, "scoreboard players set #timer mcv.game 460");
            after(1, () -> TopBarShots.bar = TopBarShots.bar(1, s, 460, 0, 0, 1, -1, 1, new int[]{0, 4, 0, 4}, new int[]{4, 0, 0, 4}));
            after(10, () -> mc().gui.getChat().clearMessages(false));
            shot(3, "topbar_buy_" + name);
            run(1, "scoreboard players set #timer mcv.game 1");
            run(80, "tp @s 385 174 312 215 0");
            run(200, "scoreboard players set #timer mcv.game 1390");
            after(1, () -> TopBarShots.bar = TopBarShots.bar(2, s, 1390, 5, 3, 0, 2, 0, new int[]{6, -1, 4, -1}, new int[]{8, 4, 4, -1}));
            after(10, () -> mc().gui.getChat().clearMessages(false));
            shot(3, "topbar_round_" + name);
            if (s == 2) { // carrier next to the clock, long line
                after(1, () -> TopBarShots.bar = new TopBar.Bar(2, 2, TopBar.OVERTIME | TopBar.MATCH_POINT, 1390, 12, 12, 0, 0, TopBarShots.bar.cts(), TopBarShots.bar.ts()));
                shot(3, "topbar_long");
            }
            after(1, () -> TopBarShots.bar = null);
            run(1, "function mcv:match/stop");
        }
        run(5, "gamemode spectator");
        run(5, "tp @s 312 240 400 180 40");
        shot(300, "topbar_light_above");
        after(20, () -> mc().stop());
    }

    private static void script() {
        if (Boolean.getBoolean("mcvfog.topbar")) {
            topbar();
            return;
        }
        String world = System.getProperty("mcvfog.world", "");
        if (!world.isEmpty()) {
            world(world.equals("build"));
            return;
        }
        if (Boolean.getBoolean("mcvfog.map")) {
            map();
            return;
        }
        if (Boolean.getBoolean("mcvfog.lobby")) {
            lobby();
            return;
        }
        run(0, "datapack enable \"file/MCV\"");
        run(40, "datapack enable \"file/mcv_guns\"");
        run(60, "gamemode adventure");
        run(1, "time set noon");
        run(1, "forceload add 200 170 340 390");
        run(20, "fill 212 74 180 236 74 206 minecraft:smooth_sandstone");
        run(1, "fill 302 74 361 326 74 385 minecraft:smooth_sandstone");
        run(1, "mcvfog map anchor duomo_city2 0 64 0");
        run(20, "function mcv:test/solo");
        shot(30, "01_buy_phase");
        after(1, () -> mc().setScreen(new InventoryScreen(mc().player)));
        shot(6, "02_inventory");
        after(1, () -> mc().player.closeContainer());
        run(1, "scoreboard players set @s mcv.cash 9000");
        run(1, "mcvfog shop @s");
        shot(8, "03_shop_home");
        click(3);
        shot(6, "04_shop_rifles");
        click(20);
        shot(5, "05_shop_paid");
        click(37);
        shot(6, "06_shop_attachments");
        click(18);
        click(11);
        shot(30, "07_shop_armor");
        click(13);
        shot(6, "07_shop_healing");
        click(15);
        shot(6, "07_shop_utility");
        server(1, ServerPlayer::closeContainer);
        run(1, "scoreboard players set #timer mcv.game 80");
        shot(8, "09_buy_last");
        run(1, "scoreboard players set #timer mcv.game 1");
        shot(70, "10_live");
        run(1, "scoreboard players set #timer mcv.game 800");
        server(0, p -> {
            var gun = p.getMainHandItem();
            var ct = net.minecraft.network.chat.Component.literal("Steve").withStyle(net.minecraft.ChatFormatting.AQUA);
            var t = net.minecraft.network.chat.Component.literal("Alexander_99").withStyle(net.minecraft.ChatFormatting.GOLD);
            var none = net.minecraft.network.chat.Component.empty();
            for (var k : List.of(new McvFog.Kill(ct, gun, true, t, true), new McvFog.Kill(t, gun, false, ct, false), new McvFog.Kill(none, McvFog.C4.toStack(), false, ct, false),
                    new McvFog.Kill(none, net.minecraft.world.item.ItemStack.EMPTY, false, t, false))) net.neoforged.neoforge.network.PacketDistributor.sendToPlayer(p, k);
        });
        for (String what : List.of("head", "gun", "melee", "grenade", "self", "bomb", "zone", "fall", "fire", "other")) server(0, p -> {
            var d = new net.minecraft.nbt.CompoundTag();
            d.putString("case", what);
            d.putString("killer", "{\"text\":\"Steve\",\"color\":\"aqua\"}");
            d.putString("victim", "{\"text\":\"Alexander_99\",\"color\":\"gold\"}");
            d.putString("weapon", what.equals("melee") ? "\"bare hands\"" : what.equals("grenade") || what.equals("self") ? "{\"translate\":\"item.lrtactical.m67\"}" : "{\"translate\":\"tacz.gun.ak47.name\"}");
            d.putInt("dist", 23);
            d.putInt("hp", what.equals("other") ? 35 : -1);
            p.server.getCommandStorage().set(McvFog.KILL, d);
            McvFog.function(p, "round/death_msg");
        });
        shot(5, "11_live_yellow");
        run(1, "scoreboard players set #timer mcv.game 350");
        shot(5, "12_live_red");
        run(1, "tp @s 224.5 75 192.5 180 35");
        after(5, () -> mc().player.getInventory().selected = 7);
        shot(10, "13_c4_in_hand");
        after(1, () -> mc().options.keyUse.setDown(true)); // the real way: key, packet, server
        shot(45, "14_planting");
        shot(60, "15_planted");
        after(1, () -> mc().options.keyUse.setDown(false));
        run(1, "tp @s 224.5 75 194.5 180 45");
        for (int i = 0; i < 8; i++) shot(3, "16_bomb_" + i);
        run(1, "scoreboard players set #timer mcv.game 5");
        for (int i = 0; i < 10; i++) shot(12, "17_explosion_" + i); // the whole ride: blast 45 ticks after the line above
        run(0, "tp @s 224.5 84 232 180 15");
        shot(25, "18_round_end");
        run(150, "function mcv:test/match_point");
        run(1, "function mcv:test/skip");
        shot(60, "19_match_point");
        run(1, "function mcv:test/overtime");
        run(5, "function mcv:test/skip");
        shot(60, "20_overtime");
        run(1, "tp @s 224.5 75 192.5 180 45"); // CT now: defuse the real way
        run(1, "function mcv:test/plant");
        run(1, "tp @s 224.5 75 194.5 180 36");
        after(5, () -> mc().options.keyUse.setDown(true));
        shot(40, "20b_defusing");
        after(45, () -> mc().options.keyUse.setDown(false));
        shot(20, "20c_half_saved");
        after(1, () -> mc().options.keyUse.setDown(true));
        shot(80, "20d_defused");
        after(1, () -> mc().options.keyUse.setDown(false));
        run(1, "function mcv:test/match_win");
        shot(50, "21_match_end");
        run(1, "function mcv:match/stop");
        server(10, p -> {
            RoundTest.server = p.server;
            DummyTest.start(p);
        });
        run(1, "clear @s");
        run(1, "tp @s 218.5 75 197.5 180 5");
        shot(30, "22_dummies");
        run(1, "tp @s 221.5 75 198.5 180 5");
        shot(10, "22b_dummies");
        run(1, "gamemode adventure");
        run(1, "effect give @s minecraft:resistance 20 4 true");
        run(1, "function mcv:test/dummy_shoot");
        for (int i = 0; i < 4; i++) shot(7, "23_shooter_" + i);
        run(1, "function mcv:test/dummy_remove");
        run(1, "gamemode creative");
        run(1, "fill 218 79 249 230 79 255 minecraft:smooth_sandstone");
        run(1, "tp @s 224.5 80 251.5 180 0");
        run(20, "execute positioned 224.5 75 192.5 run function mcv:c4/explode");
        for (int i : new int[] {2, 3, 5, 10, 20, 60}) shot(i, "24_blast_" + i);
        after(5, () -> {
            for (var k : mc().options.keyMappings) if (k.getName().equals("key.mcvfog.breath")) LogUtils.getLogger().info("SHOTS breath key {}", k.saveString());
            LogUtils.getLogger().info("SHOTS done");
            mc().stop();
        });
    }

    @SubscribeEvent
    static void onTick(ClientTickEvent.Post e) {
        if (!Boolean.getBoolean("mcvfog.shots") || mc().level == null || mc().player == null) return;
        if (STEPS.isEmpty()) script();
        now++;
        for (Step s : STEPS) if (s.at == now) s.run.run();
    }

    private ClientShots() {}
}
