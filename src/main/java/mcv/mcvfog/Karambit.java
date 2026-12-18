package mcv.mcvfog;

import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.ItemStack;
import net.neoforged.bus.api.EventPriority;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.neoforge.common.damagesource.DamageContainer;
import net.neoforged.neoforge.event.entity.living.LivingDamageEvent;
import net.neoforged.neoforge.event.entity.living.LivingIncomingDamageEvent;

import java.util.Map;
import java.util.Set;
import java.util.WeakHashMap;

/**
 * Karambit (LR Tactical melee "lrtactical:karambit"): true damage as a share of the full life of the victim, armor,
 * Protection, Resistance and Ballistics.TOUGH do not count. Left click 33 % (three hits), right click 50 % (two hits),
 * right click from behind 1000 (always kills, Juggernaut too). Same for players, test dummies and AFK doubles.
 * KarambitMixin tells which click LR Tactical is handling; the swing times stay those of its index (left 9, right 20 ticks).
 */
@EventBusSubscriber(modid = McvFog.MODID)
public final class Karambit {
    /** Knives that follow the rule. The T dagger keeps the normal LR Tactical damage. */
    private static final Set<String> KNIVES = Set.of("lrtactical:karambit");

    /** Player and click of the LR Tactical attack running now (server thread), null outside one. */
    private static Player swinger;
    private static boolean right;

    private static final Map<LivingEntity, Float> PENDING = new WeakHashMap<>();
    private static final Map<LivingEntity, Long> STABBED = new WeakHashMap<>();

    /** Called by KarambitMixin at the start and the end of MeleeItem.attack: who swings, with which click. */
    public static void swing(Player p, ItemStack held, boolean rightClick, boolean start) {
        if (p.level().isClientSide) return; // single player: the client thread must not touch the state of the server
        swinger = start && KNIVES.contains(Kit.data(held).getString("MeleeWeaponId")) ? p : null;
        right = rightClick;
        if (!start) PENDING.clear(); // a hit that never reached LivingDamageEvent.Pre must not raise a later one
    }

    /** True if the victim died of a backstab this tick: kill feed "stabbed ... in the back". */
    static boolean stabbed(LivingEntity victim) {
        Long t = STABBED.get(victim);
        return t != null && t == victim.level().getGameTime();
    }

    @SubscribeEvent(priority = EventPriority.LOWEST)
    static void onIncoming(LivingIncomingDamageEvent e) {
        Player p = swinger;
        if (p == null || e.getSource().getEntity() != p || e.getSource().getDirectEntity() != p) return;
        LivingEntity v = e.getEntity();
        boolean back = right && p.distanceTo(v) <= Rule.REACH && Rule.behind(v.getX(), v.getZ(), v.yBodyRot, p.getX(), p.getZ());
        float amount = Rule.damage(right, back, v.getMaxHealth());
        if (back) STABBED.put(v, v.level().getGameTime());
        e.setAmount(amount);
        e.addReductionModifier(DamageContainer.Reduction.ARMOR, (c, r) -> 0);
        e.addReductionModifier(DamageContainer.Reduction.ENCHANTMENTS, (c, r) -> 0);
        e.addReductionModifier(DamageContainer.Reduction.MOB_EFFECTS, (c, r) -> 0);
        v.invulnerableTime = 0; // every swing counts, also the second left click after 9 ticks
        PENDING.put(v, amount);
    }

    /** Armor mods may still lower it after the reductions: back to the full amount (minus what absorption hearts took). */
    @SubscribeEvent(priority = EventPriority.LOWEST)
    static void onDamage(LivingDamageEvent.Pre e) {
        Float amount = PENDING.remove(e.getEntity());
        if (amount != null) e.setNewDamage(Math.max(e.getNewDamage(), amount - e.getContainer().getReduction(DamageContainer.Reduction.ABSORPTION)));
    }

    /** The numbers, without Minecraft: java -cp build/classes/java/main mcv.mcvfog.Karambit$Rule */
    static final class Rule {
        static final float LEFT = 1F / 3, RIGHT = 0.5F, BACKSTAB = 1000;
        /** Width of the rear arc in degrees, centred on the back of the body. */
        static final double REAR = 120;
        /** Feet to feet; LR Tactical itself reaches 3.5 blocks from the eyes. */
        static final double REACH = 4;

        static float damage(boolean right, boolean back, float maxHealth) {
            if (right && back) return BACKSTAB;
            return (right ? RIGHT : LEFT) * maxHealth + 0.01F; // a hair more: 2 x 50 % and 3 x 33 % always reach 0
        }

        /** Attacker at (ax, az) inside the rear arc of a body at (vx, vz) that faces yaw (Minecraft degrees). */
        static boolean behind(double vx, double vz, float yaw, double ax, double az) {
            double dx = ax - vx, dz = az - vz, len = Math.sqrt(dx * dx + dz * dz);
            if (len < 1e-6) return false;
            double r = Math.toRadians(yaw), fx = -Math.sin(r), fz = Math.cos(r); // facing of the body
            return (dx * fx + dz * fz) / len <= Math.cos(Math.toRadians(180 - REAR / 2)) + 1e-9;
        }

        public static void main(String[] args) {
            float life = 30;
            check(3 * damage(false, false, life) >= life && 2 * damage(false, false, life) < life, "left: three hits kill, two do not");
            check(3 * damage(false, true, life) >= life && 2 * damage(false, true, life) < life, "left from behind: same as front");
            check(2 * damage(true, false, life) >= life && damage(true, false, life) < life, "right front: two hits kill, one does not");
            check(damage(true, true, life) >= 1000, "backstab kills at once");
            for (float l : new float[]{20, 30, 40, 66}) check(2 * damage(true, false, l) >= l && 3 * damage(false, false, l) >= l && 2 * damage(false, false, l) < l, "shares hold at life " + l);
            // body at 0,0 facing south (yaw 0 = +z): attacker south = in front, north = behind
            check(!behind(0, 0, 0, 0, 2), "in front");
            check(behind(0, 0, 0, 0, -2), "straight behind");
            check(!behind(0, 0, 0, 2, 0) && !behind(0, 0, 0, -2, 0), "at the side (90 degrees) is not behind");
            for (int deg = 0; deg <= 180; deg++) { // attacker at deg from the facing, both sides of the body
                double a = Math.toRadians(deg);
                boolean b = behind(0, 0, 0, -Math.sin(a) * 2, Math.cos(a) * 2) && behind(0, 0, 0, Math.sin(a) * 2, Math.cos(a) * 2);
                check(b == deg >= 120, "arc at " + deg + " degrees");
            }
            check(behind(5, 5, 90, 7, 5), "yaw 90 faces -x: attacker at +x is behind");
            check(behind(0, 0, -270, 2, 0) == behind(0, 0, 90, 2, 0), "yaw wraps");
            System.out.println("Karambit rule ok: left " + LEFT + ", right " + RIGHT + ", backstab " + BACKSTAB + ", rear arc " + REAR + " degrees, reach " + REACH);
        }

        private static void check(boolean ok, String what) {
            if (!ok) throw new AssertionError(what);
        }
    }

    private Karambit() {}
}
