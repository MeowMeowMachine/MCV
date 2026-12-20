package mcv.mcvfog;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

import java.io.FileReader;
import java.io.Reader;
import java.util.Arrays;
import java.util.Map;
import java.util.TreeMap;

/**
 * /mcv tune in the game (TuneEdit on the loaded pack file) and the regenerated pack (tools/guns/overrides.py with
 * tools/guns/tuned.py) give the same gun: same values, same distance table, same fire modes, same hits to kill.
 * Plain main, needs Gson and the class folders of the mod. Run by: python tools/guns/tuned.py --check
 */
public final class TuneCheck {
    private static int bad;

    public static void main(String[] args) throws Exception {
        JsonArray cases;
        try (Reader in = new FileReader(args[0])) { cases = JsonParser.parseReader(in).getAsJsonArray(); }
        for (JsonElement e : cases) {
            JsonObject c = e.getAsJsonObject(), tune = c.getAsJsonObject("tune"), gen = c.getAsJsonObject("gen");
            String gun = c.get("gun").getAsString();
            JsonObject live = c.getAsJsonObject("base").deepCopy();
            Map<String, Double> t = new TreeMap<>();
            tune.entrySet().forEach(x -> t.put(x.getKey(), x.getValue().getAsDouble()));
            double f = c.get("factor").getAsDouble();
            int tier = c.get("tier").getAsInt();
            JsonArray presets = c.getAsJsonArray("presets");
            check("preset table size", (double) presets.size(), (double) TuneEdit.PRESETS.length, 0);
            for (int i = 0; i < presets.size(); i++) for (int j = 0; j < 2; j++)
                check("preset " + (i + 1) + "." + j + " java = python", TuneEdit.PRESETS[i][j], presets.get(i).getAsJsonArray().get(j).getAsDouble(), 0);
            double[] p = TuneEdit.PRESETS[tier - 1];
            TuneEdit.apply(live, t, f * p[0], f * p[1]);
            presets(gun, c.getAsJsonObject("base"));
            for (String key : t.keySet()) if (key.contains("@")) {
                check(gun + " " + key, TuneEdit.get(live, key), TuneEdit.get(gen, key), 0.0101);
                check(gun + " " + key + " = tuned", TuneEdit.get(live, key), t.get(key), 0.0101);
            }
            JsonObject ra = live.getAsJsonObject("recoil"), rb = gen.getAsJsonObject("recoil");
            if (ra != null) for (String axis : new String[]{"pitch", "yaw"}) if (ra.has(axis)) {
                JsonArray fa = ra.getAsJsonArray(axis), fb = rb.getAsJsonArray(axis), f0 = c.getAsJsonObject("base").getAsJsonObject("recoil").getAsJsonArray(axis);
                for (int i = 0; i < fa.size(); i++) {
                    double[] want = new double[2]; // both ends scaled, then ordered as TuneEdit.apply does
                    for (int j = 0; j < 2; j++) want[j] = f0.get(i).getAsJsonObject().getAsJsonArray("value").get(j).getAsDouble() * t.getOrDefault(axis + (j == 0 ? "_min" : "_max"), 1.0) * f * p[axis.equals("pitch") ? 0 : 1];
                    Arrays.sort(want);
                    for (int j = 0; j < 2; j++) {
                        double a = fa.get(i).getAsJsonObject().getAsJsonArray("value").get(j).getAsDouble();
                        check(gun + " " + axis + " frame " + i + "." + j, a, fb.get(i).getAsJsonObject().getAsJsonArray("value").get(j).getAsDouble(), 0.0015);
                        check(gun + " " + axis + " frame " + i + "." + j + " = tuned", a, want[j], 0.0015);
                    }
                }
            }
            for (TuneEdit.Knob k : TuneEdit.KNOBS) {
                if (!TuneEdit.inFile(k.key()) || TuneEdit.factor(k.key())) continue;
                Double a = TuneEdit.get(live, k.key()), b = TuneEdit.get(gen, k.key());
                check(gun + " " + k.key(), a, b, k.key().equals("damage") ? 1e-9 : k.key().equals("falloff") ? 0.002 : 0.0015);
                if (tune.has(k.key())) check(gun + " " + k.key() + " = tuned", a, tune.get(k.key()).getAsDouble(), k.key().equals("falloff") ? 0.002 : 0.0015);
            }
            JsonArray ta = table(live), tb = table(gen);
            check(gun + " table size", (double) ta.size(), (double) tb.size(), 0);
            for (int i = 0; i < Math.min(ta.size(), tb.size()); i++)
                check(gun + " table " + i, ta.get(i).getAsJsonObject().get("damage").getAsDouble(), tb.get(i).getAsJsonObject().get("damage").getAsDouble(), 0.0101);
            JsonObject ma = live.getAsJsonObject("fire_mode_adjust"), mb = gen.getAsJsonObject("fire_mode_adjust");
            if (ma != null) for (var m : ma.entrySet()) for (String key : new String[]{"damage", "rpm"}) {
                JsonObject x = m.getValue().getAsJsonObject(), y = mb.getAsJsonObject(m.getKey());
                if (x.has(key)) check(gun + " " + m.getKey() + " " + key, x.get(key).getAsDouble(), y.get(key).getAsDouble(), 0.0101);
            }
            int sniper = c.get("sniper").getAsInt();
            for (boolean head : new boolean[]{false, true}) for (boolean ap : new boolean[]{false, true}) {
                String x = Arrays.toString(hits(live, head, sniper, ap)), y = Arrays.toString(hits(gen, head, sniper, ap));
                System.out.printf("%-48s %s  pack %s%n", gun + (head ? " head" : " body") + (ap ? " AP" : "") + " hits to kill", x, y);
                if (!x.equals(y)) bad++;
            }
        }
        if (bad > 0) throw new AssertionError(bad + " differences");
        System.out.println("OK");
    }

    /** Presets are absolute: 1 -> 3 -> 2 is the shipped file; tier 1 has no sideways kick; each tier scales min and max of every frame. */
    private static void presets(String gun, JsonObject base) {
        JsonObject now = base;
        for (int tier : new int[]{1, 3, 2}) {
            now = base.deepCopy(); // what Tune does: every sync starts from the shipped file
            TuneEdit.apply(now, Map.of(), TuneEdit.PRESETS[tier - 1][0], TuneEdit.PRESETS[tier - 1][1]);
        }
        boolean same = now.equals(base);
        System.out.printf("%-48s %s%n", gun + " preset 1 -> 3 -> 2 = shipped", same);
        if (!same) bad++;
        JsonObject r0 = base.getAsJsonObject("recoil");
        if (r0 == null) return;
        for (int tier = 1; tier <= TuneEdit.PRESETS.length; tier++) {
            JsonObject d = base.deepCopy();
            TuneEdit.apply(d, Map.of(), TuneEdit.PRESETS[tier - 1][0], TuneEdit.PRESETS[tier - 1][1]);
            for (String axis : new String[]{"pitch", "yaw"}) if (r0.has(axis)) {
                JsonArray a = d.getAsJsonObject("recoil").getAsJsonArray(axis), b = r0.getAsJsonArray(axis);
                for (int i = 0; i < a.size(); i++) for (int j = 0; j < 2; j++) {
                    double is = a.get(i).getAsJsonObject().getAsJsonArray("value").get(j).getAsDouble();
                    double want = TuneEdit.round(b.get(i).getAsJsonObject().getAsJsonArray("value").get(j).getAsDouble() * TuneEdit.PRESETS[tier - 1][axis.equals("pitch") ? 0 : 1], 3);
                    if (Math.abs(is - want) > 1e-9 || tier == 1 && axis.equals("yaw") && is != 0) {
                        System.out.printf("%s preset %d %s frame %d.%d: %s, want %s  <-- differs%n", gun, tier, axis, i, j, is, want);
                        bad++;
                    }
                }
            }
        }
    }

    private static int[] hits(JsonObject d, boolean head, int sniper, boolean ap) {
        float dmg = (float) (TuneEdit.get(d, "damage") * (head ? TuneEdit.get(d, "head") : 1));
        return DummyMeter.kills(dmg, head, sniper, ap);
    }

    private static JsonArray table(JsonObject d) {
        JsonObject x = d.getAsJsonObject("bullet").getAsJsonObject("extra_damage");
        return x != null && x.has("damage_adjust") ? x.getAsJsonArray("damage_adjust") : new JsonArray();
    }

    private static void check(String what, Double is, Double want, double tolerance) {
        boolean ok = is == null ? want == null : want != null && Math.abs(is - want) <= tolerance;
        if (is != null || want != null) System.out.printf("%-48s %10s  pack %10s%s%n", what, is, want, ok ? "" : "  <-- differs");
        if (!ok) bad++;
    }

    private TuneCheck() {}
}
