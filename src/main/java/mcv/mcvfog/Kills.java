package mcv.mcvfog;

import net.minecraft.ChatFormatting;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.component.CustomData;
import net.minecraft.world.entity.AreaEffectCloud;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.core.component.DataComponents;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.MutableComponent;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.tags.DamageTypeTags;
import net.minecraft.world.damagesource.DamageSource;
import net.minecraft.world.damagesource.DamageTypes;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.projectile.ItemSupplier;
import net.minecraft.world.item.ItemStack;
import net.neoforged.bus.api.EventPriority;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.ModList;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.neoforge.event.entity.living.LivingDamageEvent;
import net.neoforged.neoforge.event.entity.living.LivingDeathEvent;
import net.neoforged.neoforge.event.entity.player.PlayerEvent;
import net.neoforged.neoforge.event.server.ServerStoppedEvent;
import net.neoforged.neoforge.event.tick.ServerTickEvent;
import net.neoforged.neoforge.network.PacketDistributor;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/** Who killed whom: kill feed for everybody in the match, a message in the chat (text: round/death_msg of the datapack), kills / deaths / assists in the player list. */
@EventBusSubscriber(modid = McvFog.MODID)
public final class Kills {
    private static Entity lastHit;
    private static boolean lastHead;
    private static long lastTick;
    private static final Map<UUID, ArrayDeque<String>> GUNS = new HashMap<>(); // per player, one entry per kill that is not paid yet
    private static final List<Runnable> MESSAGES = new ArrayList<>();

    /** Every bullet that hits (Ballistics), right before its damage. */
    static void hit(Entity victim, boolean head) {
        lastHit = victim;
        lastHead = head;
        lastTick = victim.level().getGameTime();
    }

    // ---------------------------------------------------------------- molotov: it only sets on fire, vanilla does not know who threw it

    private record Burn(UUID owner, int tick) {}

    private static final Map<UUID, Burn> BURNS = new HashMap<>();

    /** Fire damage of a player. From the flames of an enemy: the kill belongs to the thrower. Of a teammate: true = no damage. */
    static boolean fire(ServerPlayer victim) {
        int now = victim.server.getTickCount();
        ServerPlayer owner = null;
        for (AreaEffectCloud c : victim.level().getEntitiesOfClass(AreaEffectCloud.class, victim.getBoundingBox().inflate(0.5)))
            if (c.getOwner() instanceof ServerPlayer p && (owner == null || !mate(victim, p))) owner = p;
        ServerPlayer old = burner(victim); // out of the flames, still burning
        if (owner == null || old != null && mate(victim, owner) && !mate(victim, old)) owner = old; // flames of a teammate do not put out those of an enemy
        if (owner == null) return false;
        BURNS.put(victim.getUUID(), new Burn(owner.getUUID(), now));
        if (mate(victim, owner)) return true;
        if (owner != victim) victim.setLastHurtByMob(owner);
        return false;
    }

    private static ServerPlayer burner(ServerPlayer victim) {
        Burn b = BURNS.get(victim.getUUID());
        return b == null || victim.server.getTickCount() - b.tick() > 40 ? null : victim.server.getPlayerList().getPlayer(b.owner());
    }

    /** Team mates of CT or T. The free-for-all team is no team. Friendly fire itself: score FriendlyFire mcv.config, McvFog.onDamage. */
    static boolean sameTeam(Player a, Player b) {
        return a != b && a.getTeam() != null && a.isAlliedTo(b) && !a.getTeam().getName().equals("mcv.ffa");
    }

    private static boolean mate(ServerPlayer victim, ServerPlayer p) {
        return sameTeam(p, victim);
    }

    private static ServerPlayer killer(ServerPlayer victim, DamageSource source) {
        var by = source.getEntity() == null && source.is(DamageTypeTags.IS_FIRE) ? burner(victim) : source.getEntity();
        return by instanceof ServerPlayer p && p != victim ? p : null;
    }

    // ---------------------------------------------------------------- assists

    private static final float ASSIST = 0.25F; // part of the full health an assist needs
    private static final Map<UUID, Map<UUID, Float>> HURT = new HashMap<>(); // victim: damage of each enemy since the victim had full health

    @SubscribeEvent
    public static void onHurt(LivingDamageEvent.Post e) {
        if (e.getNewDamage() <= 0 || !(e.getEntity() instanceof ServerPlayer victim) || !Loot.matchRunning()) return;
        ServerPlayer by = killer(victim, e.getSource());
        if (by != null && !mate(victim, by)) HURT.computeIfAbsent(victim.getUUID(), u -> new HashMap<>()).merge(by.getUUID(), e.getNewDamage(), Float::sum);
    }

    /** The enemy with the most damage except this one, null = nobody did that much. */
    private static ServerPlayer helper(ServerPlayer victim, ServerPlayer except, float least) {
        ServerPlayer best = null;
        for (var h : HURT.getOrDefault(victim.getUUID(), Map.of()).entrySet()) {
            ServerPlayer p = victim.server.getPlayerList().getPlayer(h.getKey());
            if (p == null || p == except || h.getValue() < least || mate(victim, p)) continue;
            least = h.getValue();
            best = p;
        }
        return best;
    }

    static McvFog.Kill kill(ServerPlayer victim, DamageSource source) {
        ServerPlayer killer = killer(victim, source);
        boolean head = killer != null && lastHit == victim && lastHead && lastTick == victim.level().getGameTime();
        return new McvFog.Kill(killer == null ? Component.empty() : name(killer), weapon(source, killer), head, name(victim), false);
    }

    private static ItemStack weapon(DamageSource source, ServerPlayer killer) {
        if (source.getDirectEntity() instanceof ItemSupplier thrown) return thrown.getItem().copyWithCount(1);
        if (ModList.get().isLoaded("lrtactical") && Grenades.item(source.getDirectEntity()) instanceof ItemStack s) return s;
        if (killer != null && source.getEntity() == null) return molotov();
        if (source.getDirectEntity() != null && ModList.get().isLoaded("tacz") && Bullets.gun(source.getDirectEntity()) instanceof ItemStack s) return s;
        if (killer != null) {
            ItemStack held = killer.getMainHandItem();
            CompoundTag d = Kit.data(held);
            boolean filler = Kit.isPane(held) || d.contains("mcv_ammo") || d.contains("mcv_shop") || d.contains("mcv_kit");
            return filler ? ItemStack.EMPTY : held.copyWithCount(1);
        }
        return source.is(DamageTypeTags.IS_EXPLOSION) ? McvFog.C4.toStack() : ItemStack.EMPTY;
    }

    private static MutableComponent name(ServerPlayer p) {
        var color = p.getTeam() == null ? ChatFormatting.WHITE : p.getTeam().getColor();
        return Component.literal(p.getScoreboardName()).withStyle(color);
    }

    static boolean sees(ServerPlayer p) { return p.getTags().contains("mcv.player") || p.getTags().contains("mcv.watching"); }

    @SubscribeEvent(priority = EventPriority.LOWEST)
    public static void onDeath(LivingDeathEvent e) {
        if (!(e.getEntity() instanceof ServerPlayer victim) || !Loot.matchRunning() || !victim.getTags().contains("mcv.player")) return;
        McvFog.Kill k = kill(victim, e.getSource());
        ServerPlayer by = killer(victim, e.getSource());
        CompoundTag text = message(victim, e.getSource(), k);
        ServerPlayer credit = by != null ? null : helper(victim, null, 0); // fall, bomb, zone, own grenade: the kill of who hurt the victim most
        ServerPlayer assist = helper(victim, by != null ? by : credit, victim.getMaxHealth() * ASSIST);
        HURT.remove(victim.getUUID());
        if (credit != null) {
            victim.setLastHurtByPlayer(credit);
            text.putString("credit", json(victim, name(credit)));
            k = new McvFog.Kill(name(credit), k.weapon(), false, k.victim(), false);
        }
        if (assist != null) {
            Loot.setScore("mcv.assists", assist.getScoreboardName(), Loot.score("mcv.assists", assist.getScoreboardName()) + 1);
            assist.sendSystemMessage(Component.literal("Assist: ").withStyle(ChatFormatting.GREEN).append(k.victim()));
            k = new McvFog.Kill(k.killer().copy().append(Component.literal(" + ").withStyle(ChatFormatting.GRAY)).append(name(assist)), k.weapon(), k.head(), k.victim(), false);
        }
        if (by != null) victim.setLastHurtByPlayer(by); // molotov: else an earlier shooter gets the kill and the money
        // vanilla counts the kill for the last attacker, also when the victim then falls or the like: no gun in that case
        Stats.death(victim);
        if (victim.getKillCredit() instanceof ServerPlayer p && p != victim && !mate(victim, p)) {
            Stats.kill(p, p == by && k.head());
            Gold.earn(p, Gold.KILL + (p == by && k.head() ? Gold.HEAD : 0));
        }
        if (victim.getKillCredit() instanceof ServerPlayer p && p != victim)
            GUNS.computeIfAbsent(p.getUUID(), u -> new ArrayDeque<>()).add(p == by ? Kit.data(k.weapon()).getString("GunId") : "");
        for (ServerPlayer to : victim.server.getPlayerList().getPlayers())
            if (sees(to)) PacketDistributor.sendToPlayer(to, new McvFog.Kill(k.killer(), k.weapon(), k.head(), k.victim(), to == victim || to == by || to == credit || to == assist));
        // a running function (bomb) would only start this one at its end, with the storage of the last victim: wait for the end of the tick
        MESSAGES.add(() -> {
            victim.server.getCommandStorage().set(McvFog.KILL, text);
            McvFog.function(victim, "round/death_msg");
        });
    }

    /** Gun of the oldest unpaid kill into the storage mcv:tmp k.gun (econ/kill). */
    static void killGun(ServerPlayer p) {
        ArrayDeque<String> guns = GUNS.get(p.getUUID());
        String gun = guns == null ? null : guns.poll();
        if (gun == null || gun.isEmpty()) return;
        ResourceLocation tmp = ResourceLocation.fromNamespaceAndPath("mcv", "tmp");
        CompoundTag all = p.server.getCommandStorage().get(tmp), k = all.getCompound("k");
        k.putString("gun", gun);
        all.put("k", k);
        p.server.getCommandStorage().set(tmp, all);
    }

    /** What happened, for round/death_msg of the datapack: all texts are there. */
    static CompoundTag message(ServerPlayer victim, DamageSource source, McvFog.Kill k) {
        ServerPlayer killer = killer(victim, source);
        boolean blast = source.is(DamageTypeTags.IS_EXPLOSION), direct = source.getDirectEntity() == killer;
        boolean thrown = !direct && source.getDirectEntity() != null && !Kit.isGun(k.weapon());
        boolean shot = lastHit == victim && lastTick == victim.level().getGameTime();
        String what = killer != null ? source.getEntity() == null ? "burn" : blast || thrown ? "grenade" : k.head() ? "head" : shot || !direct ? "gun" : Karambit.stabbed(victim) ? "backstab" : "melee"
                : (blast || thrown) && source.getEntity() == victim ? "self"
                : blast ? "bomb"
                : source.is(DamageTypes.OUTSIDE_BORDER) ? victim.level().getWorldBorder().isWithinBounds(victim.blockPosition()) ? "time" : "zone"
                : source.is(DamageTypeTags.IS_FALL) ? "fall"
                : source.is(DamageTypeTags.IS_FIRE) ? "fire" : "other";
        CompoundTag t = new CompoundTag();
        t.putString("case", what);
        t.putString("killer", json(victim, k.killer()));
        t.putString("victim", json(victim, k.victim()));
        t.putString("weapon", json(victim, k.weapon().isEmpty() ? Component.literal("bare hands") : Component.empty().append(weaponName(k.weapon())).withStyle(ChatFormatting.WHITE)));
        t.putInt("dist", killer == null ? 0 : Math.round(killer.distanceTo(victim)));
        t.putInt("hp", killer == null || !killer.isAlive() || !killer.getTags().contains("mcv.alive") ? -1 : (int) Math.ceil(killer.getHealth() / killer.getMaxHealth() * 100));
        return t;
    }

    /** The server only knows "gun" and "throwable": take the real name. */
    private static Component weaponName(ItemStack weapon) {
        String grenade = Kit.data(weapon).getString("ThrowableId");
        return !grenade.isEmpty() ? Component.translatable("item." + grenade.replace(':', '.')) : ModList.get().isLoaded("tacz") ? Shop.name(weapon) : weapon.getHoverName();
    }

    private static String json(ServerPlayer p, Component c) { return Component.Serializer.toJson(c, p.registryAccess()); }

    @SubscribeEvent
    public static void onListName(PlayerEvent.TabListNameFormat e) {
        if (!(e.getEntity() instanceof ServerPlayer p) || !Loot.matchRunning() || !p.getTags().contains("mcv.player")) return;
        e.setDisplayName(p.getDisplayName().copy().append(Component.literal("   " + Loot.score("mcv.frags", p.getScoreboardName())
                + " / " + Loot.score("mcv.died", p.getScoreboardName()) + " / " + Loot.score("mcv.assists", p.getScoreboardName())).withStyle(ChatFormatting.GRAY)));
    }

    /** Death messages, and the player list: it only sends something when a name changed. */
    @SubscribeEvent
    public static void onTick(ServerTickEvent.Post e) {
        for (Runnable r : List.copyOf(MESSAGES)) r.run();
        MESSAGES.clear();
        if (!Loot.matchRunning()) {
            GUNS.clear();
            HURT.clear();
        }
        // healed (new round, respawn, kill in the gun game): old hits do not count any more
        if (!HURT.isEmpty()) for (ServerPlayer p : e.getServer().getPlayerList().getPlayers()) if (p.getHealth() >= p.getMaxHealth()) HURT.remove(p.getUUID());
        if (e.getServer().getTickCount() % 10 == 0) e.getServer().getPlayerList().getPlayers().forEach(ServerPlayer::refreshTabListName);
    }

    /** Singleplayer: nothing of the old world in the next one. */
    @SubscribeEvent
    public static void onStop(ServerStoppedEvent e) {
        BURNS.clear();
        GUNS.clear();
        HURT.clear();
        MESSAGES.clear();
        lastHit = null;
    }

    private static ItemStack molotov() {
        ItemStack s = new ItemStack(BuiltInRegistries.ITEM.get(ResourceLocation.parse("lrtactical:throwable")));
        CompoundTag d = new CompoundTag();
        d.putString("ThrowableId", "lrtactical:molotov");
        s.set(DataComponents.CUSTOM_DATA, CustomData.of(d));
        return s;
    }

    /** Own class: only loaded when TaCZ is installed. The gun of the bullet: the shooter may hold another one by now. */
    private static final class Bullets {
        static ItemStack gun(Entity e) {
            return e instanceof com.tacz.guns.entity.EntityKineticBullet b && b.getGunId() != null ? Shop.gunStack(e.getServer(), b.getGunId().toString()) : null;
        }
    }

    /** Own class: only loaded when LR Tactical is installed. */
    private static final class Grenades {
        static ItemStack item(Entity e) {
            return e instanceof me.xjqsh.lrtactical.entity.ThrowableItemEntity g ? g.getItem().copyWithCount(1) : null;
        }
    }

    private Kills() {}
}
