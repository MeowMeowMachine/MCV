package mcv.mcvfog;

import java.util.ArrayDeque;
import java.util.Arrays;

/**
 * Damage per second of one player on the dummies of the shooting range. No Minecraft classes, so it can be checked alone:
 * java mods/mcvfog/src/main/java/mcv/mcvfog/DummyMeter.java
 *
 * DPS = damage of the last seconds / time those shots need. Every shot counts with its own pause behind it, so one shot of
 * a bolt gun shows what the gun does when it keeps shooting, and no burst can show more than the fire rate allows.
 */
final class DummyMeter {
    /** Seconds that count. */
    private static final double WINDOW = 3;
    /** Seconds without a hit, on top of the pause of the gun, after which a new burst starts. */
    private static final double PAUSE = 1;
    /** Health of a player in a match (20 + Perk.HEARTS). */
    static final float HEALTH = 30;
    /** Free, Scout, Patrol, Assault, Juggernaut. What the armor is worth against guns, also in tools/guns/overrides.py and page.html. */
    static final float[] LIFE = {1, 1.53F, 2.07F, 2.6F, 3.4F};
    /**
     * LIFE against shotgun pellets (user 2026-12-19: shotguns much stronger, a full shell up close kills up to Patrol, Assault in 2, Juggernaut
     * in 3). Heavy plates stop pellets better, so a strong shell does not kill everybody. Same numbers in tools/guns/overrides.py PELLET_ARMOR.
     */
    static final float[] PELLET_LIFE = {1, 1.53F, 2.07F, 3.0F, 5.0F};
    /**
     * What the armor is worth against sniper hits (user 2026-12-20: armor matters step by step; SVD Scout 1 head + 2 body, Patrol 1 head + 3 body,
     * MRAD/AWP Assault 1 head + 2 body, Juggernaut 5 body, .50 Juggernaut 3 body or head + body). No TOUGH, no FREE. tools/guns/dps_table.SNIPER_LIFE
     */
    static final float[] SNIPER_LIFE = {1, 2.8F, 3.3F, 3.8F, 4.6F};
    /** Budget snipers (tier 2, SSG69 and M700): their old hits, 3 body or 2 heads or head + body up to Assault, about 6 body against Juggernaut. */
    static final float[] SNIPER_LIFE_BUDGET = {1, 1, 1, 1, 2.2F};
    /**
     * User 2026-12-18: the armor (0 free, 1 Scout, 2 Patrol, 3 Assault, 4 Juggernaut) from which a sniper of this tier no longer kills with
     * one hit. Tier 1 never does; 3 = Patrol, 5 = Assault, 6 = Juggernaut (the four shop armors in the order of the sniper tiers).
     */
    static int sniperArmor(int tier) { return tier <= 1 ? 0 : tier <= 3 ? 2 : tier <= 5 ? 3 : 4; }

    /**
     * Damage of one sniper hit: divided by SNIPER_LIFE of the armor, and never one kill through armor of the sniper's own tier or better.
     * @param damage gun damage, times the head multiplier for a head hit; @param level armor 0-4 of the part that was hit
     */
    static float sniper(float damage, int tier, int level, float health) {
        float d = damage / (tier <= 2 ? SNIPER_LIFE_BUDGET : SNIPER_LIFE)[level];
        return level >= sniperArmor(tier) ? Math.min(d, Ballistics.SNIPER_CAP * health) : d;
    }

    private record Shot(double at, float damage, boolean head) {}

    private final ArrayDeque<Shot> shots = new ArrayDeque<>();
    private String gun = "";
    private double interval, arrived;

    /**
     * @param gun      gun and fire mode: another one starts from zero
     * @param interval seconds from shot to shot, 0 = not a gun
     * @param fired    when the bullet left the gun, in seconds. Not the hit, so the distance does not matter
     * @param now      when it hit
     * @param together pellets and blasts: added to the shot they belong to
     */
    void hit(String gun, double interval, double fired, double now, float damage, boolean together) { hit(gun, interval, fired, now, damage, together, false); }

    /** @param head a head hit; a shot is a head shot if one of its pellets was */
    void hit(String gun, double interval, double fired, double now, float damage, boolean together, boolean head) {
        Shot last = shots.peekLast();
        if (last != null && (!gun.equals(this.gun) || fired - last.at > interval + PAUSE)) {
            shots.clear();
            last = null;
        }
        if (last != null && together && (fired == last.at || now == arrived)) {
            shots.removeLast();
            shots.add(new Shot(last.at, last.damage + damage, last.head || head));
        } else shots.add(new Shot(fired, damage, head));
        while (shots.peekLast().at - shots.peekFirst().at > WINDOW) shots.removeFirst();
        this.gun = gun;
        this.interval = interval;
        arrived = now;
    }

    /** Damage of the last shot, all pellets together. */
    float last() { return shots.isEmpty() ? 0 : shots.peekLast().damage; }

    /** 0 = unknown (no gun). */
    double dps() {
        if (shots.isEmpty() || interval <= 0) return 0;
        double sum = 0;
        for (Shot s : shots) sum += s.damage;
        return sum / seconds();
    }

    /** The time dps() divides by: the shots that count (at most the last WINDOW seconds), each with its pause behind it. */
    double seconds() { return Math.max(shots.peekLast().at - shots.peekFirst().at + interval, shots.size() * interval); }

    /** Shots that count in dps(). */
    int shots() { return shots.size(); }

    /** Of those, the head shots. */
    int heads() { return (int) shots.stream().filter(Shot::head).count(); }

    /** User: for armor-piercing ammo the armor (0 = free or none, 4 = Juggernaut) counts one level lower, but no armor counts as level 1. */
    static int armor(int level, boolean ap) { return !ap ? level : level == 0 ? 1 : level - 1; }

    /** Part that every armor lets through, also the free one (Ballistics.FREE). Not for snipers. */
    static final float FREE = 0.95F;

    /** hits() for the damage of the gun (the distance table, times the head multiplier for a head hit). */
    static int[] kills(float gunDamage, boolean head, int sniperTier, boolean ap) {
        return hits(sniperTier > 0 ? gunDamage : gunDamage * FREE, head, sniperTier, ap);
    }

    /** Hits like this one until a player is dead, for the free armor and the four of the shop. Rules: Ballistics.Damage. */
    static int[] hits(float damage, boolean head, int sniperTier, boolean ap) {
        int[] out = new int[LIFE.length];
        for (int i = 0; i < out.length; i++) {
            float d = damage / (LIFE[armor(i, ap)] * Ballistics.TOUGH);
            if (sniperTier > 0) d = sniper(damage, sniperTier, i, HEALTH);
            out[i] = (int) Math.ceil(HEALTH / d - 1e-4);
        }
        return out;
    }

    // ---------------------------------------------------------------- self check

    private static void check(String what, double is, double want, double tolerance) {
        System.out.printf("%-58s %8.2f  expected %8.2f%n", what, is, want);
        if (Math.abs(is - want) > tolerance) throw new AssertionError(what);
    }

    /** Shots at the times of the game: whole ticks. */
    private static DummyMeter burst(DummyMeter m, String gun, double start, int n, double interval, double between, float damage) {
        for (int i = 0; i < n; i++) {
            double at = Math.floor((start + i * between) * 20) / 20;
            m.hit(gun, interval, at, at + 0.1, damage, false);
        }
        return m;
    }

    public static void main(String[] args) {
        double ak = 60 / 650.0, p90 = 60 / 850.0, m95 = 0.397 + 1.43;
        check(".50, one shot: sustained, not 112", burst(new DummyMeter(), "m95", 0, 1, m95, m95, 112.5F).dps(), 112.5 / m95, 0.1);
        check(".50, four shots", burst(new DummyMeter(), "m95", 0, 4, m95, m95, 112.5F).dps(), 112.5 / m95, 2);
        check("AK, one shot", burst(new DummyMeter(), "ak", 0, 1, ak, ak, 6.175F).dps(), 66.9, 0.1);
        check("AK, 3 shots", burst(new DummyMeter(), "ak", 0, 3, ak, ak, 6.175F).dps(), 66.9, 3);
        check("AK, whole magazine", burst(new DummyMeter(), "ak", 0, 30, ak, ak, 6.175F).dps(), 66.9, 1.5);
        check("P90, whole magazine", burst(new DummyMeter(), "p90", 0, 50, p90, p90, 5.035F).dps(), 71.3, 1.5);
        check("1200 rpm, two bullets in one tick", burst(new DummyMeter(), "v", 0, 2, 0.05, 0.01, 4.37F).dps(), 87.4, 0.1);
        DummyMeter h = burst(new DummyMeter(), "ak", 0, 4, ak, ak, 6.175F);
        h.hit("ak", ak, 4 * ak, 4 * ak + 0.1, 14.2F, false, true);
        check("AK, 4 body and 1 head: heads", h.heads(), 1, 0);
        check("AK, 4 body and 1 head: shots", h.shots(), 5, 0);
        check("AK, 5 shots: seconds", h.seconds(), 5 * ak, 1e-9);
        check("AK, every second shot misses", burst(new DummyMeter(), "ak", 0, 15, ak, ak * 2, 6.175F).dps(), 33.4, 2);
        check("AK tapped twice a second", burst(new DummyMeter(), "ak", 0, 8, ak, 0.5, 6.175F).dps(), 7 * 6.175 / (3 + ak), 0.1);
        DummyMeter m = burst(new DummyMeter(), "m95", 0, 3, m95, m95, 112.5F);
        check("other gun right after the .50", burst(m, "ak", 4, 10, ak, ak, 6.175F).dps(), 66.9, 2);
        check("same gun after 5 s pause", burst(m, "ak", 10, 10, ak, ak, 6.175F).dps(), 66.9, 2);
        m = new DummyMeter();
        for (int shot = 0; shot < 3; shot++) for (int pellet = 0; pellet < 8; pellet++) m.hit("m1014", 0.3, shot * 0.3, shot * 0.3 + 0.05 * (pellet % 2 + 1), 4.334F, true);
        check("shotgun, damage of one shell", m.last(), 34.67, 0.1);
        check("shotgun, DPS", m.dps(), 34.67 / 0.3, 0.5);
        for (long time = 1_234_560; time < 1_234_660; time++) { // pellets that land 1 tick apart, at real game times
            m = new DummyMeter();
            m.hit("m1014", 0.3, (time - 2) / 20.0, time / 20.0, 17, true);
            m.hit("m1014", 0.3, (time + 1 - 3) / 20.0, (time + 1) / 20.0, 17, true);
            if (m.last() != 34) throw new AssertionError("pellets split at " + time);
        }
        m = new DummyMeter();
        m.hit("knife", 0, 1, 1, 7, false);
        check("no gun: no DPS", m.dps(), 0, 0);
        // snipers (user 2026-12-20, SNIPER_LIFE): SVD 23.1 head x2.0, MRAD 28.8 head x2.6, .50 66 head x2.0, SSG69 12.65
        String[] kills = {Arrays.toString(hits(6.175F, false, 0, false)), Arrays.toString(hits(23.1F, false, 3, false)), Arrays.toString(hits(46.2F, true, 3, false)),
                Arrays.toString(hits(6.175F, false, 0, true)), Arrays.toString(hits(28.8F, false, 5, false)), Arrays.toString(hits(74.88F, true, 5, false)),
                Arrays.toString(hits(66F, false, 6, false)), Arrays.toString(hits(132F, true, 6, false)), Arrays.toString(hits(12.65F, false, 2, false))};
        String[] want = {"[7, 10, 13, 16, 21]", "[2, 4, 5, 5, 6]", "[1, 2, 3, 3, 3]", "[10, 7, 10, 13, 16]", "[2, 3, 4, 4, 5]", "[1, 2, 2, 2, 2]",
                "[1, 2, 2, 2, 3]", "[1, 1, 1, 1, 2]", "[3, 3, 3, 3, 6]"};
        float[] ap = {LIFE[1], LIFE[0], LIFE[1], LIFE[2], LIFE[3]};
        for (int i = 0; i < LIFE.length; i++) {
            check("armor " + i + ", normal ammo", LIFE[armor(i, false)], LIFE[i], 0);
            check("armor " + i + ", armor-piercing", LIFE[armor(i, true)], ap[i], 0);
        }
        for (int i = 0; i < want.length; i++) if (!kills[i].equals(want[i])) throw new AssertionError(kills[i] + " instead of " + want[i]);
        if (!Arrays.toString(kills(6.5F, false, 0, false)).equals(want[0])) throw new AssertionError("kills: AK, gun damage 6.5");
        System.out.println("OK");
    }
}
