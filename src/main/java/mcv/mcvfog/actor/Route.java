package mcv.mcvfog.actor;

import net.minecraft.util.Mth;
import net.minecraft.world.phys.Vec3;

import java.util.ArrayList;
import java.util.List;
import java.util.function.DoubleFunction;

/** Movement of an actor or vehicle: server side, one step per tick. at: place for 0..1, heading: yaw for 0..1 or NaN (keep the yaw). */
record Route(DoubleFunction<Vec3> at, DoubleFunction<Float> heading, int ticks, double length) {

    /**
     * Smooth curve through all points at even speed. easeIn: starts from standing, easeOut: comes to a stop.
     * half: the heading is taken between this many blocks before and behind, so a long vehicle turns smoothly.
     */
    static Route curve(List<Vec3> points, int ticks, boolean easeIn, boolean easeOut, double half) {
        List<Vec3> p = new ArrayList<>();
        for (Vec3 v : points) if (p.isEmpty() || p.getLast().distanceToSqr(v) > 1.0E-4) p.add(v);
        if (p.size() < 2) {
            Vec3 only = points.getLast();
            return new Route(u -> only, u -> Float.NaN, Math.max(1, ticks), 0);
        }
        // dense samples of the spline with their distance from the start: even speed, whatever the gaps between the points are
        int n = 24;
        Vec3[] s = new Vec3[(p.size() - 1) * n + 1];
        double[] way = new double[s.length];
        for (int i = 0; i < s.length; i++) {
            int k = Math.min(i / n, p.size() - 2);
            s[i] = spline(p, k, i / (double) n - k);
            if (i > 0) way[i] = way[i - 1] + s[i].distanceTo(s[i - 1]);
        }
        double all = way[way.length - 1];
        DoubleFunction<Vec3> place = d -> along(s, way, d);
        DoubleFunction<Double> dist = u -> all * (easeIn && easeOut ? u * u * (3 - 2 * u) : easeIn ? u * u : easeOut ? u * (2 - u) : u);
        return new Route(u -> place.apply(dist.apply(u)), u -> {
            double d = dist.apply(u);
            return yaw(place.apply(d + half).subtract(place.apply(d - half)));
        }, Math.max(1, ticks), all);
    }

    /** Ticks of a jump; in time with the animation jump_down: the feet leave at tick 5 and touch the ground at tick 11. */
    static final int JUMP = 11;
    /** Ticks from the start of a jump until somebody runs on: the knees have taken the landing. */
    static final int LANDED = 16;

    static Route jump(Vec3 from, Vec3 to) {
        float yaw = yaw(to.subtract(from));
        double hop = from.y > to.y + 0.3 ? 0.7 : 1.6; // less when it goes down anyway
        return new Route(u -> {
            double air = Mth.clamp((u * JUMP - 5) / 6, 0, 1); // the feet stand still until they leave the edge
            return new Vec3(Mth.lerp(air, from.x, to.x), Mth.lerp(air * air, from.y, to.y) + hop * air * (1 - air), Mth.lerp(air, from.z, to.z));
        }, u -> u * JUMP < 5 ? yaw : Float.NaN, JUMP, from.distanceTo(to));
    }

    static float yaw(Vec3 d) {
        return d.horizontalDistanceSqr() < 1.0E-8 ? Float.NaN : (float) (Mth.atan2(d.z, d.x) * Mth.RAD_TO_DEG) - 90;
    }

    /** ponytail: uniform Catmull-Rom, it overshoots at very uneven gaps. Put the points at similar distances, or make it centripetal. */
    private static Vec3 spline(List<Vec3> p, int k, double t) {
        Vec3 b = p.get(k), c = p.get(k + 1);
        Vec3 a = k > 0 ? p.get(k - 1) : b.scale(2).subtract(c), d = k + 2 < p.size() ? p.get(k + 2) : c.scale(2).subtract(b);
        return new Vec3(spline(t, a.x, b.x, c.x, d.x), spline(t, a.y, b.y, c.y, d.y), spline(t, a.z, b.z, c.z, d.z));
    }

    private static double spline(double t, double a, double b, double c, double d) {
        return 0.5 * (2 * b + (c - a) * t + (2 * a - 5 * b + 4 * c - d) * t * t + (3 * b - a - 3 * c + d) * t * t * t);
    }

    /** Place at a distance from the start; before the start and behind the end it goes on straight. */
    private static Vec3 along(Vec3[] s, double[] way, double d) {
        int last = s.length - 1;
        if (d <= 0) return s[0].add(s[1].subtract(s[0]).normalize().scale(d));
        if (d >= way[last]) return s[last].add(s[last].subtract(s[last - 1]).normalize().scale(d - way[last]));
        int i = 1;
        while (way[i] < d) i++;
        return s[i - 1].lerp(s[i], (d - way[i - 1]) / Math.max(1.0E-9, way[i] - way[i - 1]));
    }
}
