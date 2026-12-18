package mcv.mcvfog;

import net.minecraft.core.BlockPos;
import net.minecraft.gametest.framework.GameTestSequence;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.damagesource.DamageSource;
import net.minecraft.world.inventory.ClickType;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.entity.StructureBlockEntity;

import java.util.List;

import static mcv.mcvfog.RoundTest.*;

/** Second half of RoundTest: lobby with votes, teams, loading, watching, rejoin, and the four other modes up to the winner. */
final class FlowTest {
    private static ServerPlayer[] all() { return new ServerPlayer[]{ct1, ct2, t1, t2}; }

    private static int score(String objective, ServerPlayer p) { return Loot.score(objective, p.getScoreboardName()); }

    private static void score(String objective, ServerPlayer p, int v) { Loot.setScore(objective, p.getScoreboardName(), v); }

    private static void killedBy(ServerPlayer victim, ServerPlayer killer) {
        victim.removeAllEffects();
        victim.invulnerableTime = 0;
        victim.hurt(new DamageSource(level.damageSources().genericKill().typeHolder(), killer), 1000);
    }

    private static java.util.stream.Stream<Object> sent(ServerPlayer p) {
        var c = (io.netty.channel.embedded.EmbeddedChannel) p.connection.getConnection().channel();
        c.flushOutbound();
        return c.outboundMessages().stream();
    }

    private static long fogs(ServerPlayer p) {
        return sent(p).filter(m -> m instanceof net.minecraft.network.protocol.common.ClientboundCustomPayloadPacket c && c.payload() instanceof McvFog.Fog).count();
    }

    /** Last subtitle that was sent. */
    private static String subtitles(ServerPlayer p) {
        return sent(p).filter(m -> m instanceof net.minecraft.network.protocol.game.ClientboundSetSubtitleTextPacket)
                .map(m -> ((net.minecraft.network.protocol.game.ClientboundSetSubtitleTextPacket) m).text().getString()).reduce("", (x, y) -> y);
    }

    private static String chat(ServerPlayer p) {
        return String.join(" | ", sent(p).filter(m -> m instanceof net.minecraft.network.protocol.game.ClientboundSystemChatPacket c && !c.overlay())
                .map(m -> ((net.minecraft.network.protocol.game.ClientboundSystemChatPacket) m).content().getString()).toList());
    }

    /** One line per way to die. */
    private static void deathMessages(net.minecraft.world.entity.Entity grenade) {
        var s = level.damageSources();
        var kill = s.genericKill().typeHolder();
        var fist = new DamageSource(kill, ct1);
        record Case(DamageSource source, boolean hit, boolean head, String text) {}
        String v = t1.getScoreboardName(), k = ct1.getScoreboardName();
        for (Case c : new Case[]{new Case(fist, true, true, k + " shot " + v + " in the head with "), new Case(fist, true, false, k + " shot " + v + " with "),
                new Case(fist, false, false, k + " took down " + v + " up close with "), new Case(s.explosion(grenade, ct1), false, false, k + " blew up " + v + " with "),
                new Case(s.explosion(grenade, t1), false, false, v + " was killed by their own "), new Case(s.explosion(null, null), false, false, v + " did not get away from the bomb"),
                new Case(s.outOfBorder(), false, false, v + " fell first in sudden death"), new Case(s.fall(), false, false, v + " fell to their death"),
                new Case(s.onFire(), false, false, v + " burned to death"), new Case(new DamageSource(kill), false, false, v + " died")}) {
            Kills.hit(c.hit ? t1 : ct2, c.head);
            server.getCommandStorage().set(McvFog.KILL, Kills.message(t1, c.source, Kills.kill(t1, c.source)));
            drain();
            McvFog.function(t1, "round/death_msg");
            check("death message: " + chat(t1), chat(t1).contains(c.text) && chat(ct2).contains(c.text) && !chat(ct2).contains("|") && chat(t1).contains("health left") == (c.source.getEntity() == ct1));
        }
        var border = level.getWorldBorder();
        double x = border.getCenterX(), z = border.getCenterZ(), size = border.getSize();
        border.setCenter(t1.getX() + 500, t1.getZ());
        border.setSize(10);
        check("outside of the border: zone", Kills.message(t1, s.outOfBorder(), Kills.kill(t1, s.outOfBorder())).getString("case").equals("zone"));
        border.setCenter(x, z);
        border.setSize(size);
        int slot = ct1.getInventory().selected;
        for (int i = 0; i < 9; i++) {
            ct1.getInventory().selected = i;
            var held = ct1.getMainHandItem();
            if (Kit.isPane(held) || Kit.data(held).contains("mcv_ammo")) check("slot " + i + " is bare hands", Kills.kill(t1, fist).weapon().isEmpty());
        }
        ct1.getInventory().selected = slot;
        ct1.removeTag("mcv.alive");
        check("dead killer: no health line", Kills.message(t1, fist, Kills.kill(t1, fist)).getInt("hp") == -1);
        ct1.addTag("mcv.alive");
    }

    /** A real molotov cloud: the kill belongs to the thrower, teammates do not burn. */
    /** The same blast breaks a plank outside a match and leaves it during one. */
    private static void mapStaysWhole(net.minecraft.server.level.ServerLevel level) {
        var at = t1.blockPosition().offset(60, 20, 60);
        var planks = net.minecraft.world.level.block.Blocks.OAK_PLANKS.defaultBlockState();
        int mode = game("#mode");
        for (int on : new int[]{1, 0}) {
            set("#mode", on);
            level.setBlockAndUpdate(at, planks);
            level.explode(null, at.getX() + .5, at.getY() + 1.5, at.getZ() + .5, 4, net.minecraft.world.level.Level.ExplosionInteraction.TNT);
            check("blast " + (on == 1 ? "in a match leaves" : "outside breaks") + " the block", level.getBlockState(at).is(planks.getBlock()) == (on == 1));
        }
        level.removeBlock(at, false);
        set("#mode", mode);
    }

    /** A door opened by a player and a flying grenade are gone when the next round starts. */
    private static void doorsAndSmoke(net.minecraft.server.level.ServerLevel level) {
        var at = t1.blockPosition().offset(3, 10, 3);
        var type = net.minecraft.world.level.block.state.properties.DoubleBlockHalf.UPPER;
        var half = net.minecraft.world.level.block.DoorBlock.HALF;
        var open = net.minecraft.world.level.block.DoorBlock.OPEN;
        var door = net.minecraft.world.level.block.Blocks.OAK_DOOR.defaultBlockState();
        level.setBlock(at, door, 2 | 16);
        level.setBlock(at.above(), door.setValue(half, type), 2 | 16);
        var hit = new net.minecraft.world.phys.BlockHitResult(at.getCenter(), net.minecraft.core.Direction.NORTH, at, false);
        net.neoforged.neoforge.common.NeoForge.EVENT_BUS.post(new net.neoforged.neoforge.event.entity.player.PlayerInteractEvent.RightClickBlock(t1, net.minecraft.world.InteractionHand.MAIN_HAND, at, hit));
        for (var q : new net.minecraft.core.BlockPos[]{at, at.above()}) level.setBlock(q, level.getBlockState(q).setValue(open, true), 2 | 16);
        try {
            var thrown = (net.minecraft.world.entity.Entity) Class.forName("me.xjqsh.lrtactical.entity.GrenadeEntity").getConstructor(net.minecraft.world.entity.LivingEntity.class, net.minecraft.world.level.Level.class, int.class).newInstance(t1, level, 600);
            thrown.setPos(at.getX(), at.getY() + 4, at.getZ());
            level.addFreshEntity(thrown);
        } catch (ReflectiveOperationException e) {
            LOG.error("grenade", e);
        }
        java.util.function.BooleanSupplier flying = () -> java.util.stream.StreamSupport.stream(level.getAllEntities().spliterator(), false).anyMatch(q -> q.getType().toString().contains("explode_grenade"));
        boolean before = level.getBlockState(at).getValue(open) && flying.getAsBoolean();
        Kit.clean(level.getServer());
        check("round start: door closed, both halves, no old grenade (" + before + ")", before && !level.getBlockState(at).getValue(open) && !level.getBlockState(at.above()).getValue(open) && !flying.getAsBoolean());
        level.setBlock(at.above(), net.minecraft.world.level.block.Blocks.AIR.defaultBlockState(), 2 | 16);
        level.setBlock(at, net.minecraft.world.level.block.Blocks.AIR.defaultBlockState(), 2 | 16);
    }

    private static List<String> sounds(ServerPlayer p) {
        return sent(p).filter(m -> m instanceof net.minecraft.network.protocol.game.ClientboundSoundPacket).map(m -> ((net.minecraft.network.protocol.game.ClientboundSoundPacket) m).getSound().value().getLocation().toString()).toList();
    }

    /** The street has wind, the bells ring one minute before the end. */
    private static void ambience() {
        run("function mcv:weather/clear"); // the weather of the round is drawn
        int timer = game("#timer");
        drain();
        set("#timer", 1150);
        set("#amb", 9);
        run("function mcv:match/ambience");
        check("street: wind and bells " + sounds(t1), sounds(t1).contains("weather2:env.wind_calmfade") && sounds(t1).contains("minecraft:block.bell.use") && !sounds(t1).contains("minecraft:block.water.ambient"));
        set("#timer", timer);
    }

    private static void molotov() {
        var cloud = new net.minecraft.world.entity.AreaEffectCloud(level, t1.getX(), t1.getY(), t1.getZ());
        cloud.setRadius(3);
        cloud.setOwner(ct1);
        level.addFreshEntity(cloud);
        for (ServerPlayer p : new ServerPlayer[]{t1, ct2}) {
            p.removeAllEffects();
            p.invulnerableTime = 0;
        }
        var home = ct2.position();
        ct2.teleportTo(t1.getX(), t1.getY(), t1.getZ());
        check("molotov: both alive, no kill yet", t1.isAlive() && ct2.isAlive() && !ct2.isSpectator() && t1.getKillCredit() == null);
        ct2.hurt(level.damageSources().onFire(), 2);
        check("molotov: teammate does not burn", ct2.getHealth() == ct2.getMaxHealth());
        t1.hurt(level.damageSources().onFire(), 2);
        check("molotov: enemy burns", t1.getHealth() < t1.getMaxHealth());
        check("molotov: the kill belongs to the thrower", t1.getKillCredit() == ct1);
        cloud.discard();
        var source = level.damageSources().onFire(); // out of the cloud, still burning
        var k = Kills.kill(t1, source);
        server.getCommandStorage().set(McvFog.KILL, Kills.message(t1, source, k));
        drain();
        McvFog.function(t1, "round/death_msg");
        check("molotov: " + chat(ct2), chat(ct2).contains(ct1.getScoreboardName() + " burned " + t1.getScoreboardName() + " with Molotov"));
        t1.setLastHurtByPlayer(ct2); // shot by another one before
        Kills.onDeath(new net.neoforged.neoforge.event.entity.living.LivingDeathEvent(t1, source));
        check("molotov: not the earlier shooter", t1.getKillCredit() == ct1);
        Kills.killGun(ct1);
        var own = new net.minecraft.world.entity.AreaEffectCloud(level, t1.getX(), t1.getY(), t1.getZ());
        own.setRadius(3);
        own.setOwner(t2);
        level.addFreshEntity(own);
        t1.invulnerableTime = 0;
        float before = t1.getHealth();
        t1.hurt(source, 2);
        check("molotov: flames of a mate do not stop the burn", t1.getHealth() < before && Kills.kill(t1, source).killer().getString().equals(ct1.getScoreboardName()));
        own.discard();
        t1.setHealth(t1.getMaxHealth());
        t1.setLastHurtByPlayer(null);
        t1.setLastHurtByMob(null);
        ct2.teleportTo(home.x, home.y, home.z);
    }

    private static void clock(int ticks) { set("#countdown", ticks); }

    /** Every anchor of the real schematic file, loaded like a paste does it, must point to the same corner. */
    private static void schematic() {
        try {
            var root = net.minecraft.nbt.NbtIo.readCompressed(java.nio.file.Path.of("../../../maps/schematics/duomo_city2.schem"), net.minecraft.nbt.NbtAccounter.unlimitedHeap());
            if (root.contains("Schematic")) root = root.getCompound("Schematic");
            var list = root.contains("Blocks") ? root.getCompound("Blocks").getList("BlockEntities", 10) : root.getList("BlockEntities", 10);
            int good = 0, all = 0;
            for (var t : list) {
                var tag = ((net.minecraft.nbt.CompoundTag) t).copy();
                if (!tag.getString("Id").equals("minecraft:structure_block")) continue;
                all++;
                int[] at = tag.getIntArray("Pos");
                if (tag.contains("Data")) tag = tag.getCompound("Data");
                var be = new StructureBlockEntity(BlockPos.ZERO, Blocks.STRUCTURE_BLOCK.defaultBlockState());
                be.loadWithComponents(tag, level.registryAccess());
                if (be.getMetaData().equals("mcv:duomo_city2 " + at[0] + " " + at[1] + " " + at[2])) good++;
            }
            check("anchors in the schematic file: " + good + " of " + all, good > 0 && good == all);
        } catch (java.io.IOException e) {
            LOG.error("schematic", e);
            check("schematic can be read", false);
        }
    }

    private static List<? extends net.minecraft.world.entity.Entity> corpses() {
        return level.getEntities(net.minecraft.world.level.entity.EntityTypeTest.forClass(net.minecraft.world.entity.Entity.class),
                e -> net.minecraft.core.registries.BuiltInRegistries.ENTITY_TYPE.getKey(e.getType()).toString().equals("corpse:corpse"));
    }

    private static void mode(GameTestSequence s, String mode) {
        s.thenExecute(() -> {
            respawn();
            run("function mcv:match/stop");
            for (ServerPlayer p : all()) score("mcv.team", p, 0);
            run("scoreboard players set Lobby mcv.config 0");
        }).thenIdle(3).thenExecute(() -> {
            run("team join mcv.ct Ct_One"); run("team join mcv.ct Ct_Two"); run("team join mcv.t Te_One"); run("team join mcv.t Te_Two");
            run("function mcv:match/start {mode:\"" + mode + "\",map:\"duomo_city2\"}");
        }).thenIdle(5).thenExecute(() -> {
            check(mode + " runs", game("#mode") == 1 && game("#state") == 1);
            set("#timer", 1);
        }).thenIdle(4);
    }

    /** The real corpse window gives each item once, the death history gives nothing. */
    private static void corpseLoot(ServerPlayer p) {
        try {
            var c = corpses().getFirst();
            for (boolean history : new boolean[]{true, false}) {
                var menu = (net.minecraft.world.inventory.AbstractContainerMenu) Class.forName("de.maxhenkel.corpse.gui.CorpseInventoryContainer").getConstructors()[0]
                        .newInstance(99, p.getInventory(), c, !history, history);
                for (int i = 0; i < 9; i++) p.getInventory().setItem(i, ItemStack.EMPTY);
                var slot = menu.slots.stream().filter(x -> x.container != p.getInventory()).findFirst().orElseThrow();
                slot.set(Shop.gunStack(server, Maps.ladder(server).getFirst()));
                Kit.refuseClick(menu, menu.slots.indexOf(slot), 0, ClickType.PICKUP, p);
                check((history ? "death history gives nothing: " : "corpse gives the gun: ") + guns(p), guns(p) == (history ? 0 : 1) && slot.getItem().isEmpty() != history);
                slot.set(ItemStack.EMPTY);
            }
        } catch (ReflectiveOperationException e) {
            LOG.error("corpse", e);
            check("corpse window can be made", false);
        }
        Kit.fill(p);
    }

    /** A vest that was hit is not worth its price any more. */
    private static void vest(ServerPlayer p) {
        score("mcv.cash", p, 9000);
        Shop.open(p, false);
        p.containerMenu.clicked(7, 0, ClickType.PICKUP, p);
        for (int slot = 18; slot < 36 && !Kit.data(p.getInventory().getItem(38)).contains("mcv_pay"); slot++) p.containerMenu.clicked(slot, 0, ClickType.PICKUP, p);
        p.closeContainer();
        ItemStack worn = p.getInventory().getItem(38);
        check("vest bought", Kit.data(worn).contains("mcv_pay"));
        int cash = score("mcv.cash", p);
        worn.setDamageValue(1);
        Shop.refund(p, 38);
        check("no refund for a shot vest", score("mcv.cash", p) == cash);
    }

    /** Left or right click on the first perk of the shop. */
    private static void perk(ServerPlayer p, int button) {
        Shop.open(p, false);
        p.containerMenu.clicked(8, 0, ClickType.PICKUP, p);
        p.containerMenu.clicked(18, button, ClickType.PICKUP, p);
        p.closeContainer();
    }

    static void add(GameTestSequence s) {
        s.thenExecute(() -> {
            Perk.enabled = true; // the code stays tested while players do not see perks
            schematic();
            for (var a : Maps.map(server, "duomo_city2").getAsJsonObject("spawns").getAsJsonArray("ffa"))
                floor(a.getAsJsonArray().get(0).getAsInt(), a.getAsJsonArray().get(2).getAsInt());
            // the map is found by the block in the schematic, wherever it was pasted
            run("forceload add 590 590 615 615");
            server.setPvpAllowed(true); // off on the test server, then nobody can hit anybody
            run("data remove storage mcv:game origin");
            BlockPos at = ct1.blockPosition().offset(3, 0, 3);
            level.setBlockAndUpdate(at, Blocks.STRUCTURE_BLOCK.defaultBlockState());
            ((StructureBlockEntity) level.getBlockEntity(at)).setMetaData("mcv:duomo_city2 " + at.getX() + " " + (at.getY() - 64) + " " + at.getZ());
        }).thenIdle(110).thenExecute(() -> {
            check("map found by its anchor block", new BlockPos(0, 64, 0).equals(Maps.origin(server, "duomo_city2")));
            // ---- lobby
            level.setBlockAndUpdate(new BlockPos(600, 100, 600), Blocks.STONE.defaultBlockState());
            run("execute positioned 600.5 101 600.5 rotated 90 0 run function mcv:lobby/set_spawn");
            run("execute positioned 603.5 101 600.5 run function mcv:lobby/admin/pad_mode {mode:3}");
            run("function mcv:lobby/enable");
            for (ServerPlayer p : all()) p.removeTag("mcv.known");
        }).thenIdle(45).thenExecute(() -> {
            for (ServerPlayer p : all()) p.addTag("mcv.known");
            check("everybody in the lobby: " + ct1.position(), Lobby.all(server).size() == 4 && Math.abs(ct1.getX() - 600.5) < 2);
            check("compass in slot 5, nothing else", Lobby.isCompass(ct1.getInventory().getItem(4)) && ct1.getInventory().countItem(net.minecraft.world.item.Items.COMPASS) == 1);
            ct1.inventoryMenu.clicked(40, 0, ClickType.PICKUP, ct1);
            ct1.getInventory().selected = 4;
            ct1.drop(true);
            check("compass cannot be moved or dropped", Lobby.isCompass(ct1.getInventory().getItem(4)) && ct1.inventoryMenu.getCarried().isEmpty());
            check("waiting", game("#lstate") == Lobby.WAIT && game("#countdown") > 0);
            clock(150);
        }).thenIdle(3).thenExecute(() -> {
            check("no autostart: the clock stands still until everybody is ready", game("#lstate") == Lobby.WAIT && game("#countdown") == Lobby.LENGTH[Lobby.WAIT]);
            for (ServerPlayer p : all()) Lobby.ready(p, true);
        }).thenIdle(2).thenExecute(() -> {
            check("all ready: the vote comes in 5 s", game("#countdown") <= 100);
            clock(2);
        }).thenIdle(3).thenExecute(() -> {
            check("mode vote, the vote page opens", game("#lstate") == Lobby.MODE && ct1.containerMenu instanceof LobbyMenu);
            run("execute positioned 600.5 101 603.5 run function mcv:lobby/admin/figure {kind:\"mcv.pad.mode\",score:\"mcv.mode\",id:3,w:1.6,h:1.2}");
            var figures = level.getEntities(net.minecraft.world.entity.EntityType.INTERACTION, e -> e.getTags().contains("mcv.lobby_npc"));
            check("one click box", figures.size() == 1);
            ct1.attack(figures.getFirst());
            check("click on a figure votes", score("mcv.mode", ct1) == 3);
            Lobby.choose(ct1, "mcv.mode", 1);
            Lobby.click(ct1, figures.getFirst());
            check("second event of the same click does nothing", score("mcv.mode", ct1) == 1);
            Lobby.choose(ct1, "mcv.mode", 3);
            Lobby.choose(ct1, "mcv.perk_vote", 1);
            run("kill @e[tag=mcv.lobby_npc]");
            ct2.teleportTo(603.5, 101, 600.5);
        }).thenIdle(6).thenExecute(() -> {
            check("standing on a pad does not vote", score("mcv.mode", ct2) == 0);
            Lobby.choose(ct2, "mcv.mode", 3);
            Lobby.choose(t1, "mcv.mode", 1);
            Lobby.choose(t2, "mcv.team", Lobby.WATCH);
            clock(500);
        }).thenIdle(3).thenExecute(() -> {
            check("all voted: clock at 3 s " + game("#countdown"), game("#countdown") <= 60);
            clock(1);
        }).thenIdle(3).thenExecute(() -> {
            check("vote result with votes", chat(ct1).contains("Mode: Team Deathmatch  (2 votes)"));
            check("majority wins, only one map: team phase", game("#lmode") == 3 && game("#lmap") == 1 && game("#lstate") == Lobby.TEAM);
            Lobby.choose(ct1, "mcv.team", 2);
            Lobby.choose(ct2, "mcv.team", 2);
            for (ServerPlayer p : List.of(ct1, ct2, t1)) Lobby.ready(p, true);
            Lobby.ready(t2, true);
            check("watchers are not ready", score("mcv.ready", t2) == 0);
        }).thenIdle(3).thenExecute(() -> {
            check("all ready: clock at 5 s", game("#countdown") <= 100);
            clock(1);
        }).thenIdle(2).thenExecute(() -> check("loading", game("#lstate") == Lobby.LOAD || game("#mode") == 1))
        .thenWaitUntil(() -> { if (game("#mode") != 1) throw new net.minecraft.gametest.framework.GameTestAssertException("loading"); })
        .thenExecute(() -> {
            check("perk vote: one yes; reset", game("#perk_vote") == 1 && score("mcv.perk_vote", ct1) == 0);
            check("match started by the lobby: tdm", server.getCommandStorage().get(Maps.GAME).getString("mode").equals("tdm"));
            check("wishes: both got T", ct1.getTeam().getName().equals("mcv.t") && ct2.getTeam().getName().equals("mcv.t") && t1.getTeam().getName().equals("mcv.ct"));
            check("watcher watches", t2.isSpectator() && t2.getTags().contains("mcv.watching") && !t2.getTags().contains("mcv.player"));
            check("menu closed, compass gone", ct1.containerMenu == ct1.inventoryMenu && ct1.getInventory().countItem(net.minecraft.world.item.Items.COMPASS) == 0);
            check("no more than one standing on a spot", ct1.distanceToSqr(ct2) > 1);
            set("#timer", 1);
        }).thenIdle(4).thenExecute(() -> {
            check("tdm live, no C4", game("#state") == 2 && count(ct1, "mcvfog:c4") + count(ct2, "mcvfog:c4") == 0);
            Lobby.command(t2, false);
            check("watcher back in the lobby", t2.getTags().contains("mcv.in_lobby") && !t2.isSpectator());
            killedBy(t1, ct1);
        }).thenIdle(3).thenExecute(() -> {
            var fall = Kills.kill(t1, level.damageSources().fall());
            check("kill feed: fall has no killer and no weapon", fall.killer().getString().isEmpty() && fall.weapon().isEmpty() && !fall.head());
            Kills.hit(t1, true);
            var shot = Kills.kill(t1, new DamageSource(level.damageSources().genericKill().typeHolder(), ct1));
            check("kill feed: headshot of " + shot.killer().getString(), shot.head() && shot.killer().getString().equals(ct1.getScoreboardName()));
            check("kill feed: the bomb", Kills.kill(t1, level.damageSources().explosion(null, null)).weapon().is(McvFog.C4.get()));
            try {
                var type = Class.forName("me.xjqsh.lrtactical.entity.GrenadeEntity");
                var grenade = (net.minecraft.world.entity.projectile.Projectile) type.getConstructor(net.minecraft.world.entity.LivingEntity.class, net.minecraft.world.level.Level.class, int.class).newInstance(ct1, level, 60);
                var item = new ItemStack(net.minecraft.core.registries.BuiltInRegistries.ITEM.get(net.minecraft.resources.ResourceLocation.parse("lrtactical:throwable")));
                var throwable = new net.minecraft.nbt.CompoundTag();
                throwable.putString("ThrowableId", "lrtactical:m67");
                item.set(net.minecraft.core.component.DataComponents.CUSTOM_DATA, net.minecraft.world.item.component.CustomData.of(throwable));
                type.getMethod("setItem", ItemStack.class).invoke(grenade, item);
                deathMessages(grenade);
                var bullet = new com.tacz.guns.entity.EntityKineticBullet(com.tacz.guns.entity.EntityKineticBullet.TYPE, level);
                var id = com.tacz.guns.entity.EntityKineticBullet.class.getDeclaredField("gunId");
                id.setAccessible(true);
                id.set(bullet, net.minecraft.resources.ResourceLocation.parse("tacz:rpg7"));
                var rocket = level.damageSources().explosion(bullet, ct1);
                var rk = Kills.kill(t1, rocket);
                check("rocket: gun of the bullet, blown up: " + Kit.data(rk.weapon()).getString("GunId"), Kit.data(rk.weapon()).getString("GunId").equals("tacz:rpg7") && Kills.message(t1, rocket, rk).getString("case").equals("grenade"));
                var blast = Kills.kill(t1, level.damageSources().explosion(grenade, ct1));
                check("kill feed: grenade " + blast.weapon(), !item.isEmpty() && blast.weapon().is(item.getItem()) && blast.killer().getString().equals(ct1.getScoreboardName()));
            } catch (ReflectiveOperationException e) {
                LOG.error("grenade", e);
                check("kill feed: grenade can be made", false);
            }
            check("player list has kills and deaths: " + net.neoforged.neoforge.event.EventHooks.getPlayerTabListDisplayName(ct1).getString(),
                    net.neoforged.neoforge.event.EventHooks.getPlayerTabListDisplayName(ct1).getString().endsWith("1 / 0"));
            int paid = score("mcv.cash", ct1), pistol = server.getCommandStorage().get(net.minecraft.resources.ResourceLocation.parse("mcv:shop")).getCompound("reward").getInt(gun(ct1));
            check("kill with the pistol: start money + 1500: " + paid, paid == game("#start_cash") + pistol);
            check("held gun pays more than a grenade: " + pistol, pistol > 600 && Kit.isGun(ct1.getMainHandItem()));
            score("mcv.kills", ct1, 1); // a kill that the mod saw no gun for
            McvFog.function(ct1, "econ/kill");
            check("kill without a gun pays 600: " + (score("mcv.cash", ct1) - paid), score("mcv.cash", ct1) - paid == 600);
            score("mcv.frags", ct1, 1);
            Loot.setScore("mcv.score", "T", 1);
            check("tdm kill counts", Loot.score("mcv.score", "T") == 1 && score("mcv.frags", ct1) == 1 && score("mcv.died", t1) == 1);
            respawn();
            score("mcv.cash", t1, 100);
            check("dead player spectates", t1.isSpectator() || score("mcv.resp", t1) > 0);
        }).thenIdle(65).thenExecute(() -> {
            check("respawn after 3 s with shop and gun", t1.getTags().contains("mcv.alive") && !t1.isSpectator() && t1.getTags().contains("mcv.shopping") && Kit.isGun(t1.getInventory().getItem(1)));
            check("broke player has 2000 in the new life: " + score("mcv.cash", t1), score("mcv.cash", t1) == 2000);
            perk(t1, 0);
            check("no perk from the minimum money", score("mcv.cash", t1) == 2000);
            score("mcv.cash", t1, 9000);
            check("respawn far from enemies", t1.distanceTo(ct1) > 40);
            var border = level.getWorldBorder();
            check("tdm: smaller area, everybody inside", border.getSize() == 270 && border.isWithinBounds(t1.blockPosition()) && border.isWithinBounds(ct1.blockPosition()));
            var places = new java.util.HashSet<net.minecraft.core.BlockPos>();
            for (int i = 0; i < 60; i++) { // the enemy walks around: other places are the far ones
                ct1.teleportTo(level, 200 + i * 4, ct1.getY(), 100 + i * 37 % 230, 0, 0);
                Maps.respawn(t1);
                places.add(t1.blockPosition());
                if (!border.isWithinBounds(t1.blockPosition())) places.clear();
            }
            check("tdm: 8 or more respawn places: " + places.size(), places.size() >= 8);
            Maps.started(server); // the server restarts in the middle of the match
            set("#empty", 5);
            run("function mcv:match/tick");
            check("restart: the smaller area is back", border.getSize() == 270);
            run("function mcv:internal/settings/set {key:\"tdm_goal\",value:75}");
            check("setting: 75 kills to win", game("#win_rounds") == 75);
            run("function mcv:internal/settings/reset");
            check("settings reset: 50 kills to win", game("#win_rounds") == 50);
            server.getCommands().performPrefixedCommand(ct1.createCommandSourceStack().withPermission(2), "mcvsettings");
            check("settings only for operators", !(ct1.containerMenu instanceof SettingsMenu));
            var ops = server.getPlayerList().getOps();
            ops.add(new net.minecraft.server.players.ServerOpListEntry(ct1.getGameProfile(), 2, false));
            run("execute as " + ct1.getScoreboardName() + " run function mcv:settings");
            check("settings menu opens", ct1.containerMenu instanceof SettingsMenu);
            var menu = ct1.containerMenu;
            menu.clicked(28, 0, ClickType.PICKUP, ct1); // topic 5: deathmatch
            menu.clicked(21, 0, ClickType.PICKUP, ct1);
            check("menu: + is 5 kills more", game("#win_rounds") == 55 && chat(ct1).contains("TDM kills to win: 50 -> 55 (at once)"));
            menu.clicked(21, 0, ClickType.QUICK_MOVE, ct1);
            check("menu: shift click is 5 steps", game("#win_rounds") == 80);
            menu.clicked(20, 1, ClickType.PICKUP, ct1);
            check("menu: right click is the normal value", game("#win_rounds") == 50);
            menu.clicked(19, 0, ClickType.PICKUP, ct1);
            int perkCash = score("mcv.cash", t1);
            score("mcv.perk_health", t1, 2);
            menu.clicked(2, 0, ClickType.PICKUP, ct1); // topic 3 in the top row: round settings
            menu.clicked(37, 0, ClickType.PICKUP, ct1);
            check("perks off: levels gone, money back", game("#perks") == 0 && score("mcv.perk_health", t1) == 0 && score("mcv.cash", t1) > perkCash);
            perkCash = score("mcv.cash", t1);
            perk(t1, 0);
            check("perks off: nothing to buy", score("mcv.cash", t1) == perkCash && score("mcv.perk_health", t1) == 0);
            menu.clicked(38, 0, ClickType.PICKUP, ct1);
            check("perks on", game("#perks") == 1);
            ct1.closeContainer();
            check("the others hear the last value", chat(t1).contains("Host changed TDM kills to win to 45") && !chat(t1).contains("to win to 55"));
            ops.remove(ct1.getGameProfile());
            run("scoreboard players set Perks mcv.config 2");
            run("function mcv:internal/settings/reset");
            String host = ct1.getScoreboardName();
            run("function mcv:internal/admin/cash {name:\"" + host + "\",op:\"set\",n:1234}");
            run("function mcv:internal/admin/cash {name:\"" + host + "\",op:\"add\",n:1000}");
            check("admin: money of one player", Loot.score("mcv.cash", host) == 2234);
            run("function mcv:internal/admin/score {who:\"CT\",op:\"set\",n:7}");
            check("admin: score", Loot.score("mcv.score", "CT") == 7);
            run("scoreboard players set #timer mcv.game 500");
            run("function mcv:internal/admin/pause");
            run("function mcv:match/tick");
            var hit = new net.neoforged.neoforge.event.entity.living.LivingIncomingDamageEvent(ct1, new net.neoforged.neoforge.common.damagesource.DamageContainer(ct1.damageSources().fall(), 5));
            net.neoforged.neoforge.common.NeoForge.EVENT_BUS.post(hit);
            check("paused: clock stands still, nobody moves or is hurt", game("#timer") == 500 && McvFog.frozen(ct1) && hit.isCanceled());
            run("function mcv:internal/admin/resume");
            run("function mcv:match/tick");
            check("goes on after the pause", game("#timer") == 499 && !McvFog.frozen(ct1) && border.getSize() == 270);
            run("scoreboard players set CT mcv.score 0");
            int[] drawn = new int[6];
            for (int i = 1; i <= 100; i++) {
                run("scoreboard players set #draw mcv.tmp " + i);
                run("function mcv:round/weather_draw");
                drawn[Loot.score("mcv.tmp", "#w")]++;
            }
            check("weather: 50 clear, 20 rain, 15 snowstorm, 10 thunder, 5 hail", java.util.Arrays.equals(drawn, new int[]{0, 50, 20, 15, 10, 5}));
            run("function mcv:internal/settings/weather {n:3}");
            check("weather: fixed snowstorm starts at once and stays", Loot.score("mcv.fx", "$scene") == 2 && Loot.score("mcv.config", "Weather") == 3);
            run("function mcv:internal/settings/weather {n:1}");
            check("weather: no new snow on the map during a match", Loot.refuseSnow(ct1.level(), ct1.blockPosition(), net.minecraft.world.level.block.Blocks.SNOW.defaultBlockState()));
            check("weather: clear again", Loot.score("mcv.fx", "$scene") == 0);
            run("scoreboard players set Weather mcv.config 0");
            int cash = score("mcv.cash", t1);
            perk(t1, 0);
            int paid = cash - score("mcv.cash", t1);
            perk(t1, 1);
            check("perk $" + paid + " refunded in the same life", paid > 0 && score("mcv.cash", t1) == cash);
            perk(t1, 0);
            score("mcv.died", t1, 2);
            perk(t1, 1);
            check("tdm: no refund after the next death", score("mcv.cash", t1) == cash - paid);
            check("corpse to loot is there: " + corpses().size(), corpses().size() == 1);
            corpseLoot(t1);
            vest(t1);
            try {
                check("switching guns with Tab is blocked", java.util.Arrays.stream(Class.forName("com.mafuyu404.taczaddon.combat.network.SwitchGunPacket").getDeclaredMethods()).anyMatch(m -> m.getName().contains("fixedGuns")));
            } catch (ClassNotFoundException e) {
                check("taczaddon has no SwitchGunPacket", false);
            }
            run("scoreboard players set @e[type=corpse:corpse] mcv.resp 599");
        }).thenIdle(3).thenExecute(() -> {
            check("old corpse and its items are gone", corpses().isEmpty() && level.getEntities(net.minecraft.world.entity.EntityType.ITEM, e -> true).isEmpty());
            Loot.setScore("mcv.score", "T", 50);
        }).thenIdle(3).thenExecute(() -> {
            check("goal ends the match, T won", game("#state") == 5 && ct1.getTags().contains("mcv.won") && !t1.getTags().contains("mcv.won"));
            set("#timer", 1);
        }).thenIdle(4).thenExecute(() -> {
            check("all back in the lobby: " + ct1.position(), game("#mode") == 0 && Lobby.all(server).size() == 4 && Math.abs(ct1.getX() - 600.5) < 2 && ct1.getTeam() == null);
            check("chunks of the map released, waiting again", game("#lstate") == Lobby.WAIT && score("mcv.mode", ct1) == 0);
            // too few players
            for (ServerPlayer p : List.of(ct2, t1, t2)) Lobby.choose(p, "mcv.team", Lobby.WATCH);
            clock(3);
        }).thenIdle(6).thenExecute(() -> {
            check("one player: nothing starts", game("#lstate") == Lobby.WAIT && game("#countdown") == 200);
            Lobby.skip(server);
        }).thenIdle(3).thenExecute(() -> {
            check("host can force it alone", game("#lstate") == Lobby.MODE);
            check("watchers are told that they only watch", chat(ct2).contains("You only watch the next match") && !chat(ct1).contains("You only watch the next"));
        });

        // ---- last team standing
        mode(s, "lts");
        s.thenExecute(() -> {
            var border = level.getWorldBorder();
            double x = border.getCenterX(), z = border.getCenterZ(), full = border.getSize();
            int timer = game("#timer");
            set("#timer", timer / 2);
            Maps.started(server); // the server restarts in the middle of the round
            check("restart: world border back", border.getSize() > 1e6);
            set("#empty", 5);
            run("function mcv:match/tick");
            check("zone goes on: same centre, half the size " + (int) full + " " + (int) border.getSize(), border.getCenterX() == x && border.getCenterZ() == z && Math.abs(border.getSize() - full / 2) < full * 0.1);
            set("#timer", timer);
            check("lts live, zone shrinks", game("#state") == 2 && level.getWorldBorder().getSize() < 500 && level.getWorldBorder().getLerpRemainingTime() > 0);
            mapStaysWhole(level);
            doorsAndSmoke(level);
            ambience();
            molotov();
            McvFog.function(ct2, "match/reset_player"); // somebody in the lobby, far outside the zone, without its resistance
            ct2.removeAllEffects();
            kill(t1);
            // leaves and comes back in the same round
            run("gamerule doImmediateRespawn true");
        }).thenIdle(3).thenExecute(() -> {
            respawn();
            check("zone does not hurt the lobby", !level.getWorldBorder().isWithinBounds(ct2.blockPosition()) && ct2.getHealth() == ct2.getMaxHealth() && ct2.hurtTime == 0);
            check("gun in hand at round start", Kit.isGun(ct1.getInventory().getSelected()));
        }).thenIdle(50).thenExecute(() -> {
            check("zone still does not hurt the lobby", ct2.getHealth() == ct2.getMaxHealth() && ct2.hurtTime == 0);
            check("one T left: goes on", game("#state") == 2);
            check("dead player sees through the teammate: " + t1.isSpectator() + t1.tickCount, t1.getCamera() == t2);
            var box = Spectate.box(server);
            check("box around the map: " + box, box != null && box.contains(t2.position()) && box.getXsize() == 744 && box.getZsize() == 640);
            t1.attack(ct1); // a click on an enemy, or the teleport menu
            t1.setShiftKeyDown(true);
        }).thenIdle(3).thenExecute(() -> {
            check("competitive: stays with the teammate", t1.getCamera() == t2);
            Loot.setScore("mcv.config", "Spectate", 1);
        }).thenIdle(2).thenExecute(() -> {
            check("ghost: free camera", t1.getCamera() == t1);
            t1.teleportTo(t1.getX() + 5000, t1.getY(), t1.getZ());
            t1.setGameMode(net.minecraft.world.level.GameType.ADVENTURE); // no way to play on
        }).thenIdle(25).thenExecute(() -> {
            check("ghost: spectator again, back on the map", t1.isSpectator() && Spectate.box(server).contains(t1.position()));
            Loot.setScore("mcv.config", "Spectate", 0);
            kill(t2);
        }).thenIdle(3).thenExecute(() -> {
            check("lts money: start + win + survived = 5000: " + score("mcv.cash", ct1), score("mcv.cash", ct1) == 5000);
            check("round end says why: " + server.getCommandStorage().get(net.minecraft.resources.ResourceLocation.parse("mcv:game")).getString("why"), server.getCommandStorage().get(net.minecraft.resources.ResourceLocation.parse("mcv:game")).getString("why").equals("All T are dead"));
            check("survivors read their extra money: " + subtitles(ct1), subtitles(ct1).endsWith("+$2500 +$500   1 : 0"));
            check("last T dead: CT win, zone gone", game("#state") == 4 && Loot.score("mcv.score", "CT") == 1 && level.getWorldBorder().getSize() > 1e6);
            run("team join mcv.ct Ct_Two"); // plays again from the next round on
            ct2.addTag("mcv.player");
            score("mcv.match", ct2, game("#match"));
            respawn();
            set("#timer", 1);
        }).thenIdle(4).thenExecute(() -> {
            check("lts round 2", game("#round") == 2 && game("#state") == 1);
            set("#timer", 1);
        }).thenIdle(4).thenExecute(() -> {
            kill(t1);
            set("#timer", 2);
        }).thenIdle(5).thenExecute(() -> {
            check("time up: more alive wins", game("#state") == 4 && Loot.score("mcv.score", "CT") == 2);
            respawn();
            set("#timer", 1);
        }).thenIdle(4).thenExecute(() -> set("#timer", 1)).thenIdle(4).thenExecute(() -> set("#timer", 1)).thenIdle(45).thenExecute(() -> {
            check("time up and equal: everybody loses health", game("#state") == 4 || ct1.getHealth() < ct1.getMaxHealth());
            // comes back into the round after missing a start
            score("mcv.in_round", ct1, 0);
            McvFog.function(ct1, "join");
            check("rejoin after a missed round start: watches", ct1.isSpectator() && !ct1.getTags().contains("mcv.alive"));
            score("mcv.match", ct2, 0);
            McvFog.function(ct2, "join");
            check("rejoin after another match: lobby", ct2.getTags().contains("mcv.in_lobby") && ct2.getTeam() == null);
            // all CT gone
            McvFog.function(ct1, "match/reset_player");
            set("#timer", 500);
        }).thenIdle(4).thenExecute(() -> {
            check("one side left: paused at once", Admin.paused() && game("#autopause") == 1 && game("#timer") == 500 && McvFog.frozen(t1));
            Loot.setScore("mcv.left", ct1.getScoreboardName(), 1);
            Admin.rejoin(ct1);
            set("#back", 99);
        }).thenIdle(4).thenExecute(() -> {
            check("rejoin: same team, goes on by itself", !Admin.paused() && game("#autopause") == 0 && ct1.getTeam().getName().equals("mcv.ct") && !McvFog.frozen(t1));
            McvFog.function(ct1, "match/reset_player");
        }).thenIdle(4).thenExecute(() -> {
            run("function mcv:internal/admin/resume");
        }).thenIdle(4).thenExecute(() -> {
            check("host goes on by hand: no new pause", !Admin.paused() && game("#autopause") == 2);
            set("#autopause", 0);
        }).thenIdle(4).thenExecute(() -> {
            check("paused again", Admin.paused());
            set("#wait", 599); // left on purpose: 30 s
        }).thenIdle(4).thenExecute(() -> check("one side left: the others win", game("#state") == 5 && t1.getTags().contains("mcv.won")));

        // ---- one against one
        mode(s, "duel");
        s.thenExecute(() -> {
            check("duel: near each other " + (int) ct1.distanceTo(t1), ct1.distanceTo(t1) < 90 && ct1.distanceTo(t1) > 20);
            kill(t1); kill(t2);
        }).thenIdle(3).thenExecute(() -> {
            check("duel won by CT", Loot.score("mcv.score", "CT") == 1);
            set("#timer", 1); // the next round starts before t1 has a new body
        }).thenIdle(3).thenExecute(() -> {
            check("round 2, t1 still without a body", game("#round") == 2 && t1.isDeadOrDying());
            respawn();
            check("late body: alive, gun, frozen, at the spawn " + (int) ct1.distanceTo(t1), t1.getTags().contains("mcv.alive") && Kit.isGun(t1.getInventory().getItem(1))
                    && t1.getAttributeValue(net.minecraft.world.entity.ai.attributes.Attributes.MOVEMENT_SPEED) == 0 && ct1.distanceTo(t1) > 20);
            set("#timer", 1);
        }).thenIdle(4).thenExecute(() -> {
            kill(ct1); kill(ct2); kill(t1); kill(t2);
        }).thenIdle(3).thenExecute(() -> {
            check("double kill: no point", game("#state") == 4 && game("#won") == 0 && Loot.score("mcv.score", "CT") == 1 && Loot.score("mcv.score", "T") == 0);
            respawn();
            // the side swap while ct1 is offline (no tag = not found by the functions), back in the buy phase
            score("mcv.swaps", ct1, -1);
            set("#swaps", 0);
            score("mcv.cash", ct1, 12345);
            set("#timer", 1);
        }).thenIdle(3).thenExecute(() -> {
            score("mcv.in_round", ct1, 0);
            McvFog.function(ct1, "join");
            check("missed swap: other side, start money", ct1.getTeam().getName().equals("mcv.t") && score("mcv.cash", ct1) == game("#start_cash") && score("mcv.swaps", ct1) == 0);
            check("missed a round: the old defuse kit is gone", !ct1.getTags().contains("mcv.kit"));
            check("back in the buy phase: plays", ct1.getTags().contains("mcv.alive") && !ct1.isSpectator() && ct1.getTags().contains("mcv.shopping") && Kit.isGun(ct1.getInventory().getItem(1)));
            score("mcv.perk_speed", ct2, 2);
            ct2.addTag("mcv.kit");
            score("mcv.match", ct2, 0);
            McvFog.function(ct2, "join");
            check("back after the match: no perks, no kit", score("mcv.perk_speed", ct2) <= 0 && !ct2.getTags().contains("mcv.kit"));
            drain();
            McvFog.function(t1, "weather/fog/join");
            check("a join sends the fog only to this player: " + fogs(t1) + " " + fogs(t2), fogs(t1) == 1 && fogs(t2) == 0 && !t2.getTags().contains("mcv.has_fog"));
            for (ServerPlayer p : all()) p.removeTag("mcv.player");
            set("#timer", 100);
        }).thenIdle(5).thenExecute(() -> {
            check("nobody online: clock stands", game("#timer") == 100 && game("#empty") > 0);
            set("#empty", 1199);
        }).thenIdle(2).thenExecute(() -> check("nobody online for 60 s: over", game("#mode") == 0));

        // ---- leaving with the C4
        mode(s, "defuse");
        s.thenExecute(() -> {
            ServerPlayer carrier = count(t1, "mcvfog:c4") > 0 ? t1 : t2;
            check("no zone in the bomb mode", game("#zone") == 0 && game("#bomb") == 1 && level.getWorldBorder().getSize() > 1e6);
            check("a T has the C4", count(carrier, "mcvfog:c4") == 1);
            BlockPos pot = carrier.blockPosition().offset(1, 1, 0);
            level.setBlockAndUpdate(pot, Blocks.DECORATED_POT.defaultBlockState());
            for (int i = 0; i < 9; i++) if (carrier.getInventory().getItem(i).is(McvFog.C4.get())) carrier.getInventory().selected = i;
            carrier.gameMode.useItemOn(carrier, level, carrier.getMainHandItem(), net.minecraft.world.InteractionHand.MAIN_HAND,
                    new net.minecraft.world.phys.BlockHitResult(pot.getCenter(), net.minecraft.core.Direction.UP, pot, false));
            check("a pot does not take the C4", count(carrier, "mcvfog:c4") == 1);
            level.removeBlock(pot, false);
            Lobby.command(carrier, true);
            check("/lobby leave drops the C4", count(carrier, "mcvfog:c4") == 0 && level.getEntities(net.minecraft.world.entity.EntityType.ITEM, e -> e.getItem().is(McvFog.C4.get())).size() == 1);
        }).thenIdle(2);

        // ---- gun game
        mode(s, "gungame");
        s.thenExecute(() -> {
            check("gun game: no teams, one gun", ct1.getTeam().getName().equals("mcv.ffa") && guns(ct1) == 1 && !ct1.getTags().contains("mcv.shopping"));
            LOG.info("SLOTS gun game {}", slots(ct1));
            killedBy(t1, ct1);
        }).thenIdle(3).thenExecute(() -> {
            LOG.info("SLOTS gun game next {}", slots(ct1));
            check("kill: level 1, next gun, only one", score("mcv.score", ct1) == 1 && guns(ct1) == 1 && Maps.ladder(server).get(1).equals(gun(ct1)));
            respawn();
            for (int i = 0; i < Maps.ladder(server).size(); i++) {
                score("mcv.score", ct2, i);
                Kit.ladder(ct2);
                if (guns(ct2) != 1 || !Maps.ladder(server).get(i).equals(gun(ct2))) check("ladder gun " + Maps.ladder(server).get(i) + " got " + gun(ct2), false);
            }
            score("mcv.score", ct1, 14);
            killedBy(ct2, ct1);
        }).thenIdle(3).thenExecute(() -> {
            check("last gun wins", game("#state") == 5 && ct1.getTags().contains("mcv.won") && !ct2.getTags().contains("mcv.won"));
            respawn();
            run("function mcv:match/stop");
            run("scoreboard players set Lobby mcv.config 0");
        }).thenIdle(3);
    }

    private static int guns(ServerPlayer p) { return (int) p.getInventory().items.stream().filter(Kit::isGun).count(); }

    private static String gun(ServerPlayer p) {
        for (ItemStack i : p.getInventory().items) if (Kit.isGun(i)) return Kit.data(i).getString("GunId");
        return "";
    }

    private FlowTest() {}
}
