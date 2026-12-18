package mcv.mcvfog;

import com.mojang.authlib.GameProfile;
import com.mojang.logging.LogUtils;
import io.netty.channel.embedded.EmbeddedChannel;
import net.minecraft.commands.arguments.EntityAnchorArgument;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.gametest.framework.GameTest;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.gametest.framework.GameTestSequence;
import net.minecraft.network.Connection;
import net.minecraft.network.protocol.PacketFlow;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.network.CommonListenerCookie;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.inventory.ClickType;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.GameType;
import net.minecraft.world.level.block.Blocks;
import net.neoforged.neoforge.gametest.GameTestHolder;
import net.neoforged.neoforge.gametest.PrefixGameTestTemplate;
import org.slf4j.Logger;

import java.util.UUID;

/** One whole match with four fake players on an empty world. Every failed check is logged, the test fails at the end. */
@GameTestHolder(McvFog.MODID)
@PrefixGameTestTemplate(false)
public final class RoundTest {
    static final Logger LOG = LogUtils.getLogger();
    private static final java.util.List<EmbeddedChannel> CHANNELS = new java.util.ArrayList<>();
    private static int failed;
    static MinecraftServer server;
    static ServerLevel level;
    static ServerPlayer ct1, ct2, t1, t2;
    private static ServerPlayer carrier;

    static void check(String what, boolean ok) {
        if (!ok) failed++;
        LOG.info("CHECK {} {}", ok ? "ok  " : "FAIL", what);
    }

    static void run(String command) { server.getCommands().performPrefixedCommand(server.createCommandSourceStack().withPermission(4), command); }

    static void runAs(ServerPlayer p, String command) { server.getCommands().performPrefixedCommand(p.createCommandSourceStack().withPermission(4), command); }

    static int game(String s) { return Loot.score("mcv.game", s); }

    static void set(String s, int v) { Loot.setScore("mcv.game", s, v); }

    static String slots(ServerPlayer p) {
        StringBuilder b = new StringBuilder();
        for (int i = 0; i < 9; i++) b.append(i).append('=').append(p.getInventory().getItem(i).getHoverName().getString()).append("; ");
        return b.toString();
    }

    static ServerPlayer join(String name) {
        var cookie = CommonListenerCookie.createInitial(new GameProfile(UUID.randomUUID(), name), false);
        ServerPlayer p = new ServerPlayer(server, level, cookie.gameProfile(), cookie.clientInformation());
        Connection c = new Connection(PacketFlow.SERVERBOUND);
        CHANNELS.add(new EmbeddedChannel(c));
        net.neoforged.neoforge.network.registration.NetworkRegistry.configureMockConnection(c);
        server.getPlayerList().placeNewPlayer(c, p, cookie);
        p.setGameMode(GameType.ADVENTURE);
        return p;
    }

    static void floor(int x, int z) {
        run("forceload add " + (x - 16) + " " + (z - 16) + " " + (x + 16) + " " + (z + 16));
        for (BlockPos b : BlockPos.betweenClosed(x - 12, 74, z - 12, x + 12, 74, z + 12)) level.setBlockAndUpdate(b, Blocks.STONE.defaultBlockState());
    }

    private static void to(ServerPlayer p, double x, double z) {
        p.teleportTo(x, 75, z);
        p.setOnGround(true);
    }

    /** The fake connections keep every packet. Without this thousands of shop clicks in one tick fill the memory. */
    static void drain() { CHANNELS.forEach(c -> { c.flushOutbound(); c.releaseOutbound(); }); }

    static int count(ServerPlayer p, String item) {
        return p.getInventory().countItem(BuiltInRegistries.ITEM.get(net.minecraft.resources.ResourceLocation.parse(item)));
    }

    private static ServerPlayer alive(ServerPlayer p) {
        if (p.isAlive()) return p;
        return p.connection.player = server.getPlayerList().respawn(p, false, Entity.RemovalReason.KILLED);
    }

    static void respawn() {
        ct1 = alive(ct1); ct2 = alive(ct2); t1 = alive(t1); t2 = alive(t2);
    }

    static void kill(ServerPlayer p) {
        p.removeAllEffects();
        p.hurt(level.damageSources().genericKill(), 1000);
    }

    /** Shooting, throwing and hurting: not in the buy phase, all of it in the live round. */
    private static void noFight(boolean locked) {
        var bus = net.neoforged.neoforge.common.NeoForge.EVENT_BUS;
        boolean shot = bus.post(new com.tacz.guns.api.event.common.GunShootEvent(t1, t1.getInventory().getItem(1), net.neoforged.fml.LogicalSide.SERVER)).isCanceled();
        var held = t1.getMainHandItem();
        t1.setItemInHand(net.minecraft.world.InteractionHand.MAIN_HAND, new net.minecraft.world.item.ItemStack(net.minecraft.core.registries.BuiltInRegistries.ITEM.get(net.minecraft.resources.ResourceLocation.parse("lrtactical:throwable"))));
        boolean thrown = bus.post(new net.neoforged.neoforge.event.entity.player.PlayerInteractEvent.RightClickItem(t1, net.minecraft.world.InteractionHand.MAIN_HAND)).isCanceled();
        t1.setItemInHand(net.minecraft.world.InteractionHand.MAIN_HAND, held);
        boolean unhurt = bus.post(new net.neoforged.neoforge.event.entity.living.LivingIncomingDamageEvent(ct1,
                new net.neoforged.neoforge.common.damagesource.DamageContainer(level.damageSources().playerAttack(t1), 8))).isCanceled();
        check((locked ? "buy phase: no" : "live round: free") + " shooting, throwing, hurting", shot == locked && thrown == locked && unhurt == locked);
    }

    private static void nextLive() { // from round end into the next live round
        set("#timer", 1);
    }

    @GameTest(template = "empty", timeoutTicks = 6000)
    public static void match(GameTestHelper h) {
        level = h.getLevel();
        server = level.getServer();
        GameTestSequence s = h.startSequence();
        s.thenExecute(() -> {
            for (String c : new String[]{"net.minecraft.world.inventory.AbstractContainerMenu", "com.tacz.guns.network.message.ClientMessageRefitGun",
                    "me.xjqsh.lrtactical.util.ParticleUtil", "com.mafuyu404.taczaddon.ammo.network.AmmoBoxCollectPacket"}) {
                try {
                    boolean mixed = false;
                    for (var m : Class.forName(c).getDeclaredMethods()) mixed |= m.getName().contains("mcvfog$");
                    check("mixin in " + c, mixed);
                } catch (Throwable t) {
                    LOG.error("load {}", c, t);
                    check("load " + c, false);
                }
            }
            floor(327, 136); floor(314, 373); floor(224, 192); floor(415, 190);
            run("gamerule fallDamage false");
            ct1 = join("Ct_One"); ct2 = join("Ct_Two"); t1 = join("Te_One"); t2 = join("Te_Two");
            run("mcvfog map anchor duomo_city2 0 64 0");
        }).thenIdle(20).thenExecute(() -> {
            run("team join mcv.ct Ct_One"); run("team join mcv.ct Ct_Two"); run("team join mcv.t Te_One"); run("team join mcv.t Te_Two");
            run("function mcv:match/start {mode:\"defuse\",map:\"duomo_city2\"}");
        }).thenIdle(5).thenExecute(() -> {
            check("match runs, buy phase", game("#mode") == 1 && game("#state") == 1);
            noFight(true);
            check("4 players", game("#ct_n") == 2 && game("#t_n") == 2);
            LOG.info("SLOTS ct1 {}", slots(ct1));
            LOG.info("SLOTS t1 {}", slots(t1));
            LOG.info("ARMOR ct1 {} {}", ct1.getInventory().armor, ct1.getArmorValue());
            check("ammo box in slot 9", count(ct1, "tacz:ammo_box") == 1);
            check("free pistol", Kit.isGun(ct1.getInventory().getItem(1)));
            // try to steal the ammo box in every way
            var m = ct1.inventoryMenu;
            for (ClickType type : ClickType.values()) for (int slot : new int[]{44, 36, -999, 9}) for (int b = 0; b < 9; b++) m.clicked(slot, b, type, ct1);
            check("clicks: ammo box stays single", count(ct1, "tacz:ammo_box") == 1 && m.getCarried().isEmpty());
            ct1.getInventory().selected = 8;
            ct1.drop(false); ct1.drop(true);
            ct1.getInventory().selected = 1;
            ct1.drop(true);
            check("drop: nothing on the ground", level.getEntities(net.minecraft.world.entity.EntityType.ITEM, e -> true).isEmpty());
            check("free pistol cannot be dropped", Kit.isGun(ct1.getInventory().getItem(1)));
            ct1.getInventory().setItem(20, ct1.getInventory().getItem(Kit.AMMO).copy());
            ShopTest.shop(ct1, t1);
        }).thenIdle(3).thenExecute(() -> {
            check("second ammo box removed", count(ct1, "tacz:ammo_box") == 1);
            set("#timer", 1);
        }).thenIdle(4).thenExecute(() -> {
            check("live", game("#state") == 2);
            noFight(false);
            carrier = t1.getInventory().getItem(7).is(McvFog.C4.get()) ? t1 : t2;
            check("exactly one C4", count(t1, "mcvfog:c4") + count(t2, "mcvfog:c4") == 1);
            check("no C4 for CT, no shop item", count(ct1, "mcvfog:c4") == 0 && !McvFog.isShopItem(ct1.getInventory().getItem(7)));
            LOG.info("SLOTS carrier {}", slots(carrier));
            // drop and pick up by the other T
            carrier.getInventory().selected = 7;
            carrier.drop(true);
            check("C4 dropped", count(carrier, "mcvfog:c4") == 0 && level.getEntities(net.minecraft.world.entity.EntityType.ITEM, e -> e.getItem().is(McvFog.C4.get())).size() == 1);
            for (ItemEntity e : level.getEntities(net.minecraft.world.entity.EntityType.ITEM, e -> true)) {
                e.setNoPickUpDelay();
                e.playerTouch(ct1);
                check("CT cannot take the C4", !e.isRemoved());
                carrier = carrier == t1 ? t2 : t1;
                e.playerTouch(carrier);
                check("T takes the C4", e.isRemoved() && count(carrier, "mcvfog:c4") == 1);
            }
            to(carrier, 300.5, 373.5);
            carrier.getInventory().selected = 7;
            Bomb.use(carrier, true);
        }).thenIdle(10).thenExecute(() -> {
            check("no planting outside a site", game("#planting") == 0);
            to(carrier, 224.5, 192.5);
        }).thenIdle(40).thenExecute(() -> {
            check("planting about half: " + Bomb.planting(), Bomb.planting() > 0.4 && Bomb.planting() < 0.6);
            Bomb.use(carrier, false);
        }).thenIdle(2).thenExecute(() -> {
            check("release stops planting", game("#planting") == 0 && Bomb.planting() == 0);
            set("#timer", 30);
            Bomb.use(carrier, true);
        }).thenIdle(50).thenExecute(() -> {
            check("time up while planting: waits at 0", game("#state") == 2 && game("#timer") == 0 && game("#planting") == 1);
            carrier.removeAllEffects();
            carrier.invulnerableTime = 0;
            carrier.hurt(level.damageSources().generic(), 1);
        }).thenIdle(3).thenExecute(() -> {
            check("hit while planting after time up: CT win", game("#state") == 4 && game("#won") == 1 && Loot.score("mcv.score", "CT") == 1);
            Bomb.use(carrier, false);
            nextLive();
        }).thenIdle(4).thenExecute(() -> {
            check("round 2 buy phase", game("#state") == 1 && game("#round") == 2);
            set("#timer", 1);
        }).thenIdle(4).thenExecute(() -> {
            carrier = count(t1, "mcvfog:c4") == 1 ? t1 : t2;
            to(carrier, 415.5, 190.5);
            carrier.getInventory().selected = 7;
            set("#timer", 40);
            Bomb.use(carrier, true);
        }).thenIdle(86).thenExecute(() -> {
            check("planted at B after time up", game("#state") == 3 && game("#site") == 2);
            Bomb.use(carrier, false);
            check("one bomb entity", level.getEntities(net.minecraft.world.entity.EntityType.ITEM_DISPLAY, e -> e.getTags().contains("mcv.bomb")).size() == 1);
            kill(t1); kill(t2);
        }).thenIdle(5).thenExecute(() -> {
            check("all T dead: round goes on", game("#state") == 3);
            to(ct1, 416.5, 191.8);
            ct1.lookAt(EntityAnchorArgument.Anchor.EYES, new net.minecraft.world.phys.Vec3(415.5, 75.2, 190.5));
            ct1.getInventory().selected = 0;
            Bomb.use(ct1, true);
        }).thenIdle(10).thenExecute(() -> {
            check("no defuse without the kit in the hand", Bomb.defused == 0);
            check("free kit in slot 8", Kit.has(ct1.getInventory().getItem(7), "mcv_kit") && !Kit.has(ct1.getInventory().getItem(7), "mcv_better"));
            ct1.getInventory().selected = 7;
        }).thenIdle(60).thenExecute(() -> {
            check("defuse under half: " + Bomb.defused, Bomb.defused > 0.3 && Bomb.defused < 0.5);
            Bomb.use(ct1, false);
        }).thenIdle(2).thenExecute(() -> {
            check("release before half: 0", Bomb.defused == 0);
            Bomb.use(ct1, true);
        }).thenIdle(90).thenExecute(() -> {
            Bomb.use(ct1, false);
        }).thenIdle(2).thenExecute(() -> {
            check("release after half: saved", Bomb.defused == 0.5);
            ct1.addTag("mcv.kit");
            Bomb.use(ct1, true);
        }).thenIdle(54).thenExecute(() -> {
            check("defused with kit", game("#state") == 4 && game("#won") == 1 && Loot.score("mcv.score", "CT") == 2);
            Bomb.use(ct1, false);
            LOG.info("SLOTS kit owner {}", slots(ct1));
            check("better kit in slot 8", Kit.has(ct1.getInventory().getItem(7), "mcv_better"));
            respawn();
            nextLive();
        }).thenIdle(4).thenExecute(() -> {
            check("dead T back with fresh gear", t1.isAlive() && t1.getTags().contains("mcv.alive") && Kit.isGun(t1.getInventory().getItem(1)));
            set("#timer", 1);
        }).thenIdle(4).thenExecute(() -> {
            carrier = count(t1, "mcvfog:c4") == 1 ? t1 : t2;
            to(carrier, 300.5, 300.5);
            runAs(carrier, "function mcv:test/c4");
            check("test/c4 goes to site A", carrier.distanceToSqr(224.5, carrier.getY(), 192.5) < 25 && count(carrier, "mcvfog:c4") == 1);
            runAs(carrier, "mcvfog bomb plant");
            to(ct1, 226.5, 192.5);
        }).thenIdle(3).thenExecute(() -> {
            check("test plant", game("#state") == 3 && game("#site") == 1);
            set("#timer", 2);
        }).thenIdle(20).thenExecute(() -> {
            check("time over: bomb still there, nobody wins, frozen", game("#state") == 3 && game("#timer") < 0 && ct1.isAlive() && McvFog.frozen(ct1)
                    && level.getEntities(net.minecraft.world.entity.EntityType.ITEM_DISPLAY, e -> e.getTags().contains("mcv.bomb")).size() == 1);
            ct1.hurt(level.damageSources().generic(), 1000);
            Bomb.defuse(ct1);
            check("no defuse and no other death now", game("#state") == 3 && ct1.isAlive());
            run("mcvfog admin pause");
        }).thenIdle(3).thenExecute(() -> {
            int t = game("#timer");
            run("mcvfog admin resume");
            check("pause stops the cinematic clock", t == game("#timer") && t > -Cinematic.BLAST);
        }).thenIdle(30).thenExecute(() -> {
            check("blast: CT near it dead, round not over yet", game("#state") == 3 && !ct1.isAlive());
        }).thenIdle(75).thenExecute(() -> {
            check("after the cinematic nobody is frozen", !McvFog.frozen(t1) && !McvFog.frozen(t2) && !McvFog.frozen(ct2));
            check("explosion: T win", game("#state") == 4 && game("#won") == 2 && Loot.score("mcv.score", "T") == 1);
            check("explosion: reason", server.getCommandStorage().get(net.minecraft.resources.ResourceLocation.parse("mcv:game")).getString("why").equals("Bomb exploded"));
            check("explosion kills near CT", !ct1.isAlive() || !ct1.getTags().contains("mcv.alive"));
            respawn();
            nextLive();
        }).thenIdle(4).thenExecute(() -> {
            run("scoreboard players set Ct_One mcv.perk_health 5");
            run("mcvfog perks apply Ct_One");
            check("health perk", ct1.getMaxHealth() == 25);
            runAs(t1, "function mcv:test/halftime");
            runAs(t1, "function mcv:test/round_win_t");
        }).thenIdle(3).thenExecute(() -> set("#timer", 1)).thenIdle(4).thenExecute(() -> {
            check("halftime: sides swapped, next buy phase, perks gone", game("#half") == 2 && game("#state") == 1
                    && ct1.getTeam().getName().equals("mcv.t") && ct1.getMaxHealth() == 20);
            runAs(t1, "function mcv:test/overtime");
        }).thenIdle(4).thenExecute(() -> {
            check("overtime with $5000", game("#ot") == 1 && game("#half") == 3 && game("#state") == 1 && Loot.score("mcv.cash", "Ct_One") == 5000);
            runAs(t1, "function mcv:test/round_win_ct");
        }).thenIdle(3).thenExecute(() -> set("#timer", 1)).thenIdle(4).thenExecute(() -> {
            check("13:12 in overtime goes on", game("#state") == 1 && game("#ot") == 1);
            LOG.info("SCORE {} : {}", Loot.score("mcv.score", "CT"), Loot.score("mcv.score", "T"));
            // the leaders swapped sides, and so did the points
            runAs(t1, Loot.score("mcv.score", "CT") > Loot.score("mcv.score", "T") ? "function mcv:test/round_win_ct" : "function mcv:test/round_win_t");
        }).thenIdle(3).thenExecute(() -> set("#timer", 1)).thenIdle(4).thenExecute(() -> {
            check("14:12 ends the match", game("#state") == 5 && game("#mode") == 1);
            set("#timer", 1);
        }).thenIdle(4).thenExecute(() -> {
            check("back in the lobby", game("#mode") == 0 && ct1.getInventory().isEmpty());
            check("no C4 left", level.getEntities(net.minecraft.world.entity.EntityType.ITEM_DISPLAY, e -> e.getTags().contains("mcv.bomb")).isEmpty());
            ct1.getInventory().setItem(3, new ItemStack(Blocks.DIRT));
            runAs(ct1, "function mcv:test/shop");
        }).thenIdle(3).thenExecute(() -> {
            LOG.info("SLOTS shop test {}", slots(ct1));
            check("shop test gives the shop item", McvFog.isShopItem(ct1.getInventory().getItem(7)));
            runAs(ct1, "function mcv:test/shop");
        }).thenIdle(3).thenExecute(() -> {
            check("shop test off: old inventory back", ct1.getInventory().getItem(3).is(Blocks.DIRT.asItem()) && ct1.getInventory().getItem(7).isEmpty());
            DummyTest.start(ct1);
        }).thenIdle(40).thenExecute(() -> {
            DummyTest.end(ct1);
        });
        FlowTest.add(s);
        s.thenExecute(() -> {
            LOG.info("CHECKS done, failed: {}", failed);
            if (failed > 0) h.fail(failed + " checks failed, see CHECK FAIL in the log");
        }).thenSucceed();
    }

    private RoundTest() {}
}
