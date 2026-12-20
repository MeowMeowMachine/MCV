package mcv.mcvfog;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonPrimitive;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

/**
 * The values of a TaCZ gun data file that /mcv tune changes, read and written on the json. No Minecraft classes.
 * tools/guns/tuned.py makes the same edits for the gun pack; TuneCheck compares both.
 *
 * Every value is absolute, so the same value on the same file gives the same file: damage = first value of the distance
 * table (the table and the damage of the fire modes scale with it), spread_hip = inaccuracy "stand" (all keys but "aim"
 * scale), spread_ads = "aim", falloff = damage at the longest range / damage up close (the loss at every range scales).
 * The recoil keys are factors on the pack file instead: TaCZ draws each kick between the two values of a key frame,
 * pitch_min scales the first value of every pitch frame, pitch_max the second, yaw_min and yaw_max the same for yaw.
 * "damage@auto", "head@auto", "rpm@auto": the value in that fire mode; the file keeps the difference to the base value
 * in fire_mode_adjust, as TaCZ adds it (DamageModifier, GunData.getRoundsPerMinute).
 */
final class TuneEdit {
    /** price and kill are in the shop catalog, not in the gun file. */
    record Knob(String key, String name, String icon, double step, double big, double min, double max) {}

    static final Knob[] KNOBS = {
            new Knob("damage", "Damage", "minecraft:iron_sword", 0.1, 1, 0.5, 300),
            new Knob("head", "Headshot multiplier", "minecraft:skeleton_skull", 0.1, 0.5, 1, 5),
            new Knob("rpm", "Fire rate (rpm)", "minecraft:clock", 10, 100, 10, 1200),
            new Knob("pitch_min", "Recoil up, low end (factor)", "minecraft:piston", 0.05, 0.25, 0, 10),
            new Knob("pitch_max", "Recoil up, high end (factor)", "minecraft:sticky_piston", 0.05, 0.25, 0, 10),
            new Knob("yaw_min", "Recoil sideways, left end (factor)", "minecraft:oak_trapdoor", 0.05, 0.25, 0, 10),
            new Knob("yaw_max", "Recoil sideways, right end (factor)", "minecraft:spruce_trapdoor", 0.05, 0.25, 0, 10),
            new Knob("spread_hip", "Spread from the hip", "minecraft:gunpowder", 0.1, 1, 0, 30),
            new Knob("spread_ads", "Spread aiming", "minecraft:spyglass", 0.01, 0.1, 0, 10),
            new Knob("mag", "Magazine", "minecraft:chest", 1, 10, 1, 500),
            new Knob("pellets", "Pellets per shot", "minecraft:melon_seeds", 1, 4, 1, 64),
            new Knob("falloff", "Damage left at the longest range", "minecraft:arrow", 0.05, 0.2, 0.05, 1),
            new Knob("bolt", "Bolt or pump time (s)", "minecraft:lever", 0.05, 0.25, 0.05, 5),
            new Knob("price", "Price", "minecraft:gold_ingot", 50, 500, 0, 20000),
            new Knob("kill", "Kill reward", "minecraft:emerald", 25, 250, 0, 5000)};

    /** Keys with a value per fire mode, and their name in fire_mode_adjust. */
    static final Map<String, String> MODE_KEYS = Map.of("damage", "damage", "head", "head_shot_multiplier", "rpm", "rpm");

    static Knob knob(String key) {
        String base = key.contains("@") ? key.substring(0, key.indexOf('@')) : key;
        for (Knob k : KNOBS) if (k.key.equals(base)) return k;
        return null;
    }

    /**
     * Recoil presets for all guns, tier 1 to 5: {vertical, horizontal} factor on the shipped gun data. Tier 2 = as shipped.
     * Also in tools/guns/tuned.py (TuneCheck compares both).
     */
    static final double[][] PRESETS = {{0.5, 0}, {1, 1}, {1.25, 1.05}, {1.5, 1.10}, {1.75, 1.15}};
    static final int TIER = 2;
    /** Names of the presets as recoil levels (RecoilLevel, MCV Settings), low to high. */
    static final String[] LEVELS = {"Low", "Standard", "High", "Very high", "Extreme"};
    /** Recoil of each Tune preset on the pack recoil, both axes; preset TIER = the pack. Rises with the preset number. */
    static final double[] LADDER = {0.6, 1, 1.3, 1.6, 2.0};

    static boolean factor(String key) { return key.startsWith("pitch_") || key.startsWith("yaw_"); }

    /** Fire modes of the gun, as in the file: "semi", "auto", "burst". */
    static List<String> modes(JsonObject d) {
        List<String> out = new ArrayList<>();
        if (d.has("fire_mode")) for (JsonElement m : d.getAsJsonArray("fire_mode")) out.add(m.getAsString());
        return out;
    }

    /** The key of a knob in a fire mode: its own key if the mode has no adjustment in the file. */
    static String inMode(JsonObject d, String key, String mode) {
        JsonObject adjust = d.getAsJsonObject("fire_mode_adjust");
        return MODE_KEYS.containsKey(key) && adjust != null && adjust.has(mode) ? key + "@" + mode : key;
    }

    static boolean inFile(String key) { return !key.equals("price") && !key.equals("kill"); }

    /** Value in the file, null = this gun does not have it (no distance table, no pump script, no recoil). */
    static Double get(JsonObject d, String key) {
        if (key.contains("@")) {
            String base = key.substring(0, key.indexOf('@'));
            JsonObject adjust = d.getAsJsonObject("fire_mode_adjust"), m = adjust == null ? null : adjust.getAsJsonObject(key.substring(key.indexOf('@') + 1));
            Double v = get(d, base);
            return v == null ? null : m != null && m.has(MODE_KEYS.get(base)) ? v + m.get(MODE_KEYS.get(base)).getAsDouble() : v;
        }
        if (factor(key)) return kick(d, key) != null ? 1.0 : null;
        JsonObject b = d.getAsJsonObject("bullet");
        JsonArray table = table(d);
        JsonObject inacc = d.getAsJsonObject("inaccuracy");
        return switch (key) {
            case "damage" -> table.isEmpty() ? (b != null && b.has("damage") ? b.get("damage").getAsDouble() : null) : table.get(0).getAsJsonObject().get("damage").getAsDouble();
            case "head" -> extra(d).has("head_shot_multiplier") ? extra(d).get("head_shot_multiplier").getAsDouble() : 1.0;
            case "rpm" -> d.has("rpm") ? d.get("rpm").getAsDouble() : null;
            case "spread_hip" -> inacc != null && inacc.has("stand") && inacc.get("stand").getAsDouble() > 0 ? inacc.get("stand").getAsDouble() : null;
            case "spread_ads" -> inacc != null && inacc.has("aim") ? inacc.get("aim").getAsDouble() : null;
            case "mag" -> d.has("ammo_amount") ? d.get("ammo_amount").getAsDouble() : null;
            case "pellets" -> b.has("bullet_amount") ? b.get("bullet_amount").getAsDouble() : 1.0;
            case "falloff" -> table.size() < 2 ? null : table.get(table.size() - 1).getAsJsonObject().get("damage").getAsDouble() / get(d, "damage");
            case "bolt" -> boltParams(d) != null && boltParams(d).has("bolt_time") ? boltParams(d).get("bolt_time").getAsDouble() : null;
            default -> null;
        };
    }

    /** Sets one value; the file must have it (get != null). Not the recoil factors: apply. */
    static void set(JsonObject d, String key, double v) {
        if (key.contains("@")) {
            String base = key.substring(0, key.indexOf('@')), mode = key.substring(key.indexOf('@') + 1);
            JsonObject adjust = d.getAsJsonObject("fire_mode_adjust");
            if (adjust == null) d.add("fire_mode_adjust", adjust = new JsonObject());
            if (!adjust.has(mode)) adjust.add(mode, new JsonObject());
            double delta = v - get(d, base);
            adjust.getAsJsonObject(mode).addProperty(MODE_KEYS.get(base), base.equals("rpm") ? Math.round(delta) : round(delta, base.equals("head") ? 3 : 2));
            return;
        }
        JsonObject b = d.getAsJsonObject("bullet");
        JsonArray table = table(d);
        switch (key) {
            case "damage" -> { // as tools/guns/overrides.py override(): the table by its first value, the fire modes by the same factor
                double f = v / get(d, "damage");
                b.addProperty("damage", v);
                for (JsonElement a : table) scale(a.getAsJsonObject(), "damage", f, 2);
                JsonObject modes = d.getAsJsonObject("fire_mode_adjust");
                if (modes != null) for (var m : modes.entrySet()) if (m.getValue().getAsJsonObject().has("damage")) scale(m.getValue().getAsJsonObject(), "damage", f, 2);
            }
            case "head" -> {
                if (!b.has("extra_damage")) b.add("extra_damage", new JsonObject());
                extra(d).addProperty("head_shot_multiplier", v);
            }
            case "rpm" -> d.addProperty("rpm", Math.round(v));
            case "spread_hip" -> {
                JsonObject inacc = d.getAsJsonObject("inaccuracy");
                double f = v / get(d, "spread_hip");
                for (var e : inacc.entrySet()) if (!e.getKey().equals("aim")) e.setValue(new JsonPrimitive(round(e.getValue().getAsDouble() * f, 3)));
            }
            case "spread_ads" -> d.getAsJsonObject("inaccuracy").addProperty("aim", round(v, 3));
            case "mag" -> d.addProperty("ammo_amount", Math.round(v));
            case "pellets" -> b.addProperty("bullet_amount", Math.round(v));
            case "falloff" -> {
                double first = get(d, "damage"), now = get(d, "falloff");
                for (int i = 1; i < table.size(); i++) {
                    JsonObject a = table.get(i).getAsJsonObject();
                    double lost = first - a.get("damage").getAsDouble();
                    // no falloff yet: every range after the first loses the same
                    a.addProperty("damage", round(first - (now >= 1 ? first * (1 - v) : lost * (1 - v) / (1 - now)), 2));
                }
            }
            case "bolt" -> boltParams(d).addProperty("bolt_time", round(v, 3));
            default -> throw new IllegalArgumentException(key);
        }
    }

    /**
     * All tuned values of one gun on (a copy of) its pack file: the base values, then the fire modes, then the recoil.
     * recoil: factor on top of the gun's own factors, for all guns or a class (/mcv tune recoil).
     */
    static void apply(JsonObject d, Map<String, Double> tune, double recoil) { apply(d, tune, recoil, recoil); }

    /** pitch, yaw: factors on all key frames of that axis, on top of the gun's own (all guns, class, preset). */
    static void apply(JsonObject d, Map<String, Double> tune, double pitch, double yaw) {
        for (Knob k : KNOBS) if (inFile(k.key) && !factor(k.key) && tune.containsKey(k.key) && get(d, k.key) != null) set(d, k.key, tune.get(k.key));
        new TreeMap<>(tune).forEach((key, v) -> { if (key.contains("@") && get(d, key) != null) set(d, key, v); });
        JsonObject r = d.getAsJsonObject("recoil");
        if (r != null) for (String axis : new String[]{"pitch", "yaw"}) {
            double f = axis.equals("pitch") ? pitch : yaw;
            double lo = tune.getOrDefault(axis + "_min", 1.0) * f, hi = tune.getOrDefault(axis + "_max", 1.0) * f;
            if ((lo != 1 || hi != 1) && r.has(axis)) for (JsonElement frame : r.getAsJsonArray(axis)) {
                JsonArray values = frame.getAsJsonObject().getAsJsonArray("value");
                if (values.size() == 2) {
                    // ordered: TaCZ refuses low > high, and a frame with equal ends ([7.2, 7.2]) or below zero ([-1.667, -1.667])
                    // flips with any low factor other than the high one (tuned.py sorts the same)
                    double a = round(values.get(0).getAsDouble() * lo, 3), b = round(values.get(1).getAsDouble() * hi, 3);
                    values.set(0, new JsonPrimitive(Math.min(a, b)));
                    values.set(1, new JsonPrimitive(Math.max(a, b)));
                }
            }
        }
    }

    /**
     * TaCZ refuses a gun whose recoil frame has the low end above the high end (CommonGunIndex.checkRecoil:
     * "Recoil value's left must be less than right"). apply keeps the ends ordered; this is the guard before TaCZ sees
     * a file. Returns what is wrong, null = TaCZ takes the file.
     */
    static String badRecoil(JsonObject d) {
        JsonObject r = d.getAsJsonObject("recoil");
        if (r != null) for (String axis : new String[]{"pitch", "yaw"}) if (r.has(axis)) {
            JsonArray frames = r.getAsJsonArray(axis);
            for (int i = 0; i < frames.size(); i++) {
                JsonArray v = frames.get(i).getAsJsonObject().getAsJsonArray("value");
                if (v.size() == 2 && v.get(0).getAsDouble() > v.get(1).getAsDouble())
                    return (axis.equals("pitch") ? "Recoil up" : "Recoil sideways") + ": the low end would pass the high end (" + show(v.get(0).getAsDouble()) + " > " + show(v.get(1).getAsDouble()) + ")";
            }
        }
        return null;
    }

    /** The first kick of the axis of a recoil key, "1.25 to 1.35", null = none. */
    static String kick(JsonObject d, String key) {
        JsonObject r = d.getAsJsonObject("recoil");
        JsonArray frames = r == null ? null : r.getAsJsonArray(key.substring(0, key.indexOf('_')));
        if (frames == null || frames.isEmpty()) return null;
        JsonArray v = frames.get(0).getAsJsonObject().getAsJsonArray("value");
        return v.size() == 2 && (v.get(0).getAsDouble() != 0 || v.get(1).getAsDouble() != 0) ? show(v.get(0).getAsDouble()) + " to " + show(v.get(1).getAsDouble()) : null;
    }

    /** Seconds from shot to shot with the trigger held in a fire mode, without pump or bolt time. */
    static double gap(JsonObject d, String mode) {
        if (mode.equals("burst")) {
            JsonObject b = d.getAsJsonObject("burst_data");
            double min = b != null && b.has("min_interval") ? b.get("min_interval").getAsDouble() : 1;
            int count = b != null && b.has("count") ? b.get("count").getAsInt() : 3;
            return min / Math.max(1, count);
        }
        double rpm = get(d, inMode(d, "rpm", mode));
        return 60 / (rpm <= 0 ? 300 : rpm);
    }

    /** Steps up (+1) or down (-1), big = shift; clamped, no float dust. */
    static double step(Knob k, double v, int dir, boolean big) {
        double s = big ? k.big : k.step;
        return round(Math.max(k.min, Math.min(k.max, Math.round(v / s) * s + dir * s)), 3);
    }

    private static JsonObject extra(JsonObject d) {
        JsonObject b = d.getAsJsonObject("bullet");
        return b.has("extra_damage") ? b.getAsJsonObject("extra_damage") : new JsonObject();
    }

    private static JsonArray table(JsonObject d) {
        JsonObject x = extra(d);
        return x.has("damage_adjust") ? x.getAsJsonArray("damage_adjust") : new JsonArray();
    }

    /** script_param of a pump or bolt gun whose script reads bolt_time, else null. */
    private static JsonObject boltParams(JsonObject d) {
        JsonObject p = d.getAsJsonObject("script_param");
        return d.has("bolt") && d.get("bolt").getAsString().equals("manual_action") && p != null && p.has("bolt_feed_time") ? p : null;
    }

    private static void scale(JsonObject o, String key, double f, int places) {
        o.addProperty(key, round(o.get(key).getAsDouble() * f, places));
    }

    /** Like Python's round(x, places): the exact binary value, ties to even. */
    static double round(double x, int places) { return new BigDecimal(x).setScale(places, RoundingMode.HALF_EVEN).doubleValue(); }

    /** 6.5 -> "6.5", 600.0 -> "600". */
    static String show(double v) { return new BigDecimal(round(v, 3)).setScale(3, RoundingMode.HALF_EVEN).stripTrailingZeros().toPlainString(); }

    private TuneEdit() {}
}
