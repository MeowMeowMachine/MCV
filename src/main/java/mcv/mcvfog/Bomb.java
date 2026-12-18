package mcv.mcvfog;

import net.minecraft.ChatFormatting;
import net.minecraft.core.particles.DustParticleOptions;
import net.minecraft.network.chat.Component;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.ClipContext;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.HitResult;
import net.minecraft.world.phys.Vec3;
import net.neoforged.bus.api.EventPriority;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.neoforge.event.entity.living.LivingDamageEvent;
import net.neoforged.neoforge.event.entity.living.LivingDropsEvent;
import net.neoforged.neoforge.event.entity.player.PlayerEvent;
import net.neoforged.neoforge.event.server.ServerStoppedEvent;
import net.neoforged.neoforge.event.tick.ServerTickEvent;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;

/**
 * C4: who carries it, planting and defusing by holding right click, beeps. Win rules and messages are in the datapack
 * (mode/defuse, bomb/). The client only says "use key is down", everything else is checked here.
 */
@EventBusSubscriber(modid = McvFog.MODID)
public final class Bomb {
    /** Players with the use key down; BLOCKED ones were hit while planting and must let go first. */
    private static final Set<UUID> USE = new HashSet<>(), BLOCKED = new HashSet<>();

    private static UUID planter, defuser;
    private static Vec3 plantAt;
    private static int plantTicks, untilBeep, defuseTicks;
    static Entity bomb;
    /** 0 to 1. From 0.5 on it never falls below 0.5 again. */
    static double defused;
    /** Ticks left of the bossbar flash that belongs to the last beep. */
    static int flash;

    static double planting() { return planter == null ? 0 : (double) plantTicks / Math.max(1, score("#plant_time", 80)); }

    private static int score(String holder, int missing) { return Loot.score("mcv.game", holder, missing); }

    static void use(ServerPlayer p, boolean down) {
        if (down) {
            USE.add(p.getUUID());
            if (p.getMainHandItem().is(McvFog.C4.get()) && mayCarry(p) && Maps.site(p) == 0)
                p.displayClientMessage(Component.literal("You can only plant on bomb site A or B").withStyle(ChatFormatting.RED), false); // chat: the action bar shows the money
            if (p.getMainHandItem().is(McvFog.C4.get()) && mayCarry(p) && Ultimate.locked(Maps.site(p)))
                p.displayClientMessage(Component.literal("Site " + (Maps.site(p) == 2 ? "B" : "A") + " is locked down. Plant at the other site").withStyle(ChatFormatting.RED), false);
            if (score("#state", 0) == 3 && !Cinematic.over() && bomb != null && atBomb(p) && !Kit.has(p.getMainHandItem(), "mcv_kit"))
                p.displayClientMessage(Component.literal("Take the Defuse Kit in your hand to defuse").withStyle(ChatFormatting.RED), false);
        } else {
            USE.remove(p.getUUID());
            BLOCKED.remove(p.getUUID());
        }
    }

    private static boolean active(ServerPlayer p, String team) {
        return p.isAlive() && !p.isSpectator() && p.getTags().contains("mcv.alive") && p.getTeam() != null && p.getTeam().getName().equals(team);
    }

    static boolean mayCarry(ServerPlayer p) { return active(p, "mcv.t") && score("#state", 0) == 2; }

    static boolean isDefusing(Entity p) { return defuser != null && defuser.equals(p.getUUID()); }

    // ---------------------------------------------------------------- tick

    @SubscribeEvent(priority = EventPriority.HIGH) // before Kit and Hud
    public static void onTick(ServerTickEvent.Post e) {
        if (flash > 0) flash--;
        if (!Loot.matchRunning() || Admin.paused()) return;
        MinecraftServer server = e.getServer();
        if (score("#state", 0) == 2) tickPlant(server);
        else planter = null;
        Loot.setScore("mcv.game", "#planting", planter == null ? 0 : 1);
        if (score("#state", 0) == 3) tickPlanted(server);
        else {
            defuser = null;
            defused = 0;
        }
    }

    private static void tickPlant(MinecraftServer server) {
        ServerPlayer p = planter == null ? null : server.getPlayerList().getPlayer(planter);
        if (p == null || !canPlant(p) || p.position().distanceToSqr(plantAt) > 0.1) {
            boolean over = planter != null && score("#timer", 0) <= 0; // time is up: no second try
            planter = null;
            if (over) return;
            for (ServerPlayer q : server.getPlayerList().getPlayers()) {
                if (!canPlant(q)) continue;
                planter = q.getUUID();
                plantAt = q.position();
                plantTicks = 0;
                Ultimate.sound(q.serverLevel(), q.position(), "plant_key", 0.8F, "mcv.t");
                return;
            }
            return;
        }
        if (++plantTicks % 16 == 0) Ultimate.sound(p.serverLevel(), p.position(), "plant_key", 0.8F, "mcv.t");
        if (plantTicks >= score("#plant_time", 80)) plant(p);
    }

    private static boolean canPlant(ServerPlayer p) {
        return USE.contains(p.getUUID()) && !BLOCKED.contains(p.getUUID()) && active(p, "mcv.t") && p.onGround()
                && p.getMainHandItem().is(McvFog.C4.get()) && Maps.site(p) > 0 && !Ultimate.locked(Maps.site(p));
    }

    /** Bomb is down here. The datapack sets the state, the timer and the display entity. Also the test command. */
    static void plant(ServerPlayer p) {
        planter = null;
        Loot.setScore("mcv.game", "#site", Math.max(1, Maps.site(p)));
        reset(p.server);
        McvFog.function(p, "bomb/planted");
        Ultimate.bonus(p);
        Gold.earn(p, Gold.PLANT);
    }

    private static void tickPlanted(MinecraftServer server) {
        if (bomb == null || bomb.isRemoved())
            bomb = entities(server).stream().filter(e -> e.getTags().contains("mcv.bomb")).findFirst().orElse(null);
        if (Cinematic.over()) { // time is up: no defusing, the beeps come from CinematicClient
            defuser = null;
            defused = 0;
            return;
        }
        if (bomb == null) return;
        ServerLevel level = (ServerLevel) bomb.level();
        // Beep and bossbar flash are one event. The pause gets shorter: 1 s at the start, 3 ticks at the end.
        if (--untilBeep <= 0) {
            double left = Math.clamp((double) score("#timer", 0) / Math.max(1, score("#bomb_time", 900)), 0, 1);
            untilBeep = 3 + (int) Math.round(17 * left);
            flash = Math.max(2, untilBeep / 3);
            Ultimate.sound(level, bomb.position(), "bomb_beep", 10, null); // 160 blocks: the whole map hears where the bomb is
            level.sendParticles(DustParticleOptions.REDSTONE, bomb.getX(), bomb.getY() + 0.35, bomb.getZ(), 4, 0.05, 0.05, 0.05, 0);
        }
        ServerPlayer p = defuser == null ? null : server.getPlayerList().getPlayer(defuser);
        if (p == null || !canDefuse(p)) {
            defuser = null;
            defused = defused >= 0.5 ? 0.5 : 0;
            for (ServerPlayer q : server.getPlayerList().getPlayers()) {
                if (!canDefuse(q)) continue;
                defuser = q.getUUID();
                defuseTicks = 0;
                defuseBeep(level);
                return;
            }
            return;
        }
        ++defuseTicks; // one tone when the defusing starts (above), none while it runs
        defused += 1.0 / Math.max(1, p.getTags().contains("mcv.kit") ? score("#defuse_kit", 100) : score("#defuse_time", 140));
        if (defused >= 1) defuse(p);
    }

    /** Loud, heard by everybody near the site: somebody is defusing. */
    private static void defuseBeep(ServerLevel level) {
        Ultimate.sound(level, bomb.position(), "defuse_beep", 2.5F, "mcv.ct");
    }

    private static boolean canDefuse(ServerPlayer p) { return USE.contains(p.getUUID()) && Kit.has(p.getMainHandItem(), "mcv_kit") && atBomb(p); }

    /** A living CT near the bomb who looks at it. */
    private static boolean atBomb(ServerPlayer p) {
        if (!active(p, "mcv.ct") || p.level() != bomb.level() || p.distanceToSqr(bomb) > 9) return false;
        Vec3 eye = p.getEyePosition(), at = bomb.position().add(0, 0.2, 0);
        AABB box = AABB.ofSize(at, 1, 0.9, 1);
        return box.clip(eye, eye.add(p.getLookAngle().scale(4))).isPresent()
                && p.level().clip(new ClipContext(eye, at, ClipContext.Block.COLLIDER, ClipContext.Fluid.NONE, p)).getType() == HitResult.Type.MISS;
    }

    static void defuse(ServerPlayer p) {
        if (score("#state", 0) != 3 || Cinematic.over()) return;
        defuser = null;
        defused = 0;
        McvFog.function(p, "bomb/defused");
        Ultimate.bonus(p);
        Gold.earn(p, Gold.DEFUSE);
    }

    // ---------------------------------------------------------------- carrying

    static void give(MinecraftServer server) {
        List<ServerPlayer> t = server.getPlayerList().getPlayers().stream().filter(p -> active(p, "mcv.t") && !Afk.is(p)).toList();
        if (t.isEmpty()) return;
        reset(server);
        ServerPlayer p = t.get(server.overworld().random.nextInt(t.size()));
        p.getInventory().setItem(Kit.MULTI, new ItemStack(McvFog.C4.get()));
        McvFog.function(p, "bomb/given");
    }

    /** Every C4 is gone: carried, on the ground and planted. */
    static void reset(MinecraftServer server) {
        planter = defuser = null;
        bomb = null;
        defused = 0;
        flash = untilBeep = 0;
        for (ServerPlayer p : server.getPlayerList().getPlayers()) take(p);
        for (Entity e : entities(server))
            if (e.getTags().contains("mcv.bomb") || e instanceof ItemEntity i && i.getItem().is(McvFog.C4.get())) e.discard();
    }

    private static List<Entity> entities(MinecraftServer server) {
        List<Entity> out = new ArrayList<>();
        for (ServerLevel l : server.getAllLevels()) l.getAllEntities().forEach(out::add);
        return out;
    }

    private static void take(ServerPlayer p) {
        p.getInventory().clearOrCountMatchingItems(s -> s.is(McvFog.C4.get()), -1, p.inventoryMenu.getCraftSlots());
    }

    /** Q, death or leaving: the C4 lies on the ground until a T picks it up. */
    static void throwC4(ServerPlayer p) {
        take(p);
        ItemEntity e = Kit.throwItem(p, new ItemStack(McvFog.C4.get()));
        e.setInvulnerable(true);
        e.setUnlimitedLifetime();
        McvFog.function(p, "bomb/dropped");
    }

    /** Before Loot (LOW) removes what may not be looted and the corpse takes the rest. */
    @SubscribeEvent
    public static void onDrops(LivingDropsEvent e) {
        if (e.getEntity() instanceof ServerPlayer p && e.getDrops().removeIf(d -> d.getItem().is(McvFog.C4.get()))
                && Loot.matchRunning() && score("#state", 0) == 2) throwC4(p);
    }

    @SubscribeEvent
    public static void onLeave(PlayerEvent.PlayerLoggedOutEvent e) {
        if (e.getEntity() instanceof ServerPlayer p) leave(p);
    }

    /** Logout or /lobby leave: the C4 stays in the match. */
    static void leave(ServerPlayer p) {
        use(p, false);
        if (Loot.matchRunning() && score("#state", 0) == 2 && p.getInventory().contains(s -> s.is(McvFog.C4.get()))) throwC4(p);
    }

    /** A hit stops planting. The key must be pressed again. */
    @SubscribeEvent
    public static void onHurt(LivingDamageEvent.Post e) {
        if (planter == null || e.getNewDamage() <= 0 || !e.getEntity().getUUID().equals(planter)) return;
        BLOCKED.add(planter);
        planter = null;
        if (e.getEntity() instanceof ServerPlayer p) p.displayClientMessage(Component.literal("Planting interrupted"), false);
    }

    @SubscribeEvent
    public static void onStop(ServerStoppedEvent e) {
        USE.clear();
        BLOCKED.clear();
        planter = defuser = null;
        bomb = null;
    }

    private Bomb() {}
}
