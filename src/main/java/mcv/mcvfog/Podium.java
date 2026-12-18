package mcv.mcvfog;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;

/**
 * Points rule of the hall of fame, without Minecraft so it can be checked alone: java -ea Podium.java
 * In every category the five best get 5, 4, 3, 2, 1 points; equal values share the place (1, 1, 3, ...). A value of 0 earns nothing.
 * Deaths are not a category (fewer deaths would reward who barely played); K/D covers them. Order: points, then more first places,
 * then more wins, then the name.
 */
public final class Podium {
    static final String[] CATEGORIES = {"Kills", "Headshots", "K/D", "Wins", "Play time"};
    static final int WINS = 3;

    /** One ranked player. best: the category that gave the most points, place: the place in it. */
    record Row(String name, int points, int firsts, int best, int place) {}

    /** values: per player one number per category, higher is better. Players who must not rank are left out by the caller. */
    static List<Row> rank(Map<String, double[]> values) {
        List<String> names = new ArrayList<>(values.keySet());
        int n = names.size();
        int[] points = new int[n], firsts = new int[n], best = new int[n], place = new int[n], bestPts = new int[n];
        for (int c = 0; c < CATEGORIES.length; c++) {
            for (int i = 0; i < n; i++) {
                double v = values.get(names.get(i))[c];
                if (v <= 0) continue;
                int p = 1;
                for (double[] o : values.values()) if (o[c] > v) p++;
                if (p > 5) continue;
                points[i] += 6 - p;
                if (p == 1) firsts[i]++;
                if (6 - p > bestPts[i]) { bestPts[i] = 6 - p; best[i] = c; place[i] = p; }
            }
        }
        List<Row> out = new ArrayList<>();
        for (int i = 0; i < n; i++) if (points[i] > 0) out.add(new Row(names.get(i), points[i], firsts[i], best[i], place[i]));
        out.sort(Comparator.comparingInt((Row r) -> -r.points()).thenComparingInt(r -> -r.firsts())
                .thenComparingDouble(r -> -values.get(r.name())[WINS]).thenComparing(Row::name));
        return out;
    }

    /** Self-check of the rule. */
    public static void main(String[] args) {
        // Worked example: A best almost everywhere, B most wins, C tied with A on headshots, no K/D (under 10 kills)
        Map<String, double[]> m = new java.util.LinkedHashMap<>();
        m.put("A", new double[]{40, 12, 2.0, 3, 5000});
        m.put("B", new double[]{30, 8, 1.5, 6, 4000});
        m.put("C", new double[]{20, 12, 0, 1, 3000});
        List<Row> r = rank(m);
        // A: 5 + 5 (tied first) + 5 + 4 + 5 = 24; B: 4 + 3 + 4 + 5 + 4 = 20; C: 3 + 5 + 0 + 3 + 3 = 14
        assert r.get(0).equals(new Row("A", 24, 4, 0, 1)) : r;
        assert r.get(1).equals(new Row("B", 20, 1, 3, 1)) : r;
        assert r.get(2).equals(new Row("C", 14, 1, 1, 1)) : r;
        // Fewer than five players, one with nothing: no points, not listed
        m.put("D", new double[]{0, 0, 0, 0, 0});
        assert rank(m).size() == 3 : rank(m);
        // Only the five best score: the sixth gets nothing
        Map<String, double[]> six = new java.util.LinkedHashMap<>();
        for (int i = 1; i <= 6; i++) six.put("P" + i, new double[]{i, 0, 0, 0, 0});
        List<Row> s = rank(six);
        assert s.size() == 5 && s.get(0).name().equals("P6") && s.get(0).points() == 5 && s.get(4).points() == 1 : s;
        // Same points and first places: more wins first
        Map<String, double[]> t = new java.util.LinkedHashMap<>();
        t.put("X", new double[]{10, 0, 0, 1, 0}); // kills 1st (5) + wins 2nd (4) = 9
        t.put("Y", new double[]{9, 0, 0, 2, 0});  // kills 2nd (4) + wins 1st (5) = 9, more wins
        assert rank(t).get(0).name().equals("Y") : rank(t);
        // Tied value shares the place: X kills 1st (5) + wins tied 1st (5) = 10, Y 4 + 5 = 9
        t.put("X", new double[]{10, 0, 0, 2, 0});
        assert rank(t).get(0).name().equals("X") && rank(t).get(0).points() == 10 && rank(t).get(1).points() == 9 : rank(t);
        // Everything equal: the name decides, both keep their points
        Map<String, double[]> u = new java.util.LinkedHashMap<>();
        u.put("Zed", new double[]{5, 0, 0, 0, 0});
        u.put("Amy", new double[]{5, 0, 0, 0, 0});
        assert rank(u).get(0).name().equals("Amy") && rank(u).get(1).points() == 5 : rank(u);
        System.out.println("Podium self-check passed: " + r);
    }

    private Podium() {}
}
