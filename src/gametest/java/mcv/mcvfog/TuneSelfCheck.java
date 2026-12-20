package mcv.mcvfog;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;

/**
 * The /mcv tune bug of 2026-12-19: one recoil step on a gun whose frames have equal ends ([7.2, 7.2], MRAD) or lie
 * below zero ([-1.667, -1.667]) put the low end above the high end, TaCZ refused the gun ("Recoil value's left must be
 * less than right") and every later sync failed. Every single step on every recoil knob of every given gun must give a
 * file TaCZ takes. Plain main, needs Gson and the mod's class folder. Arguments: gun data files of the pack.
 */
public final class TuneSelfCheck {
    public static void main(String[] args) throws Exception {
        int steps = 0;
        for (String a : args) {
            JsonObject base = JsonParser.parseString(Files.readString(Path.of(a))).getAsJsonObject();
            check(a + ": pack file is valid", TuneEdit.badRecoil(base) == null);
            for (TuneEdit.Knob k : TuneEdit.KNOBS) if (TuneEdit.inFile(k.key())) TuneEdit.get(base, k.key()); // must not throw: the server reads every knob of every gun at start (minigun has no ammo_amount)
            check(a + ": standard preset (nothing tuned, x1) leaves the pack file as it is", tuned(base, Map.of()).equals(base));
            for (String key : new String[]{"pitch_min", "pitch_max", "yaw_min", "yaw_max"}) for (double v : new double[]{0, 0.95, 1.05, 1.5, 3}) {
                String bad = TuneEdit.badRecoil(tuned(base, Map.of(key, v)));
                if (bad != null) check(a + " " + key + " " + v + ": " + bad, false);
                steps++;
            }
        }
        check(steps + " single recoil steps all taken", true);
        JsonObject flipped = JsonParser.parseString("{\"recoil\":{\"pitch\":[{\"time\":0,\"value\":[2,1]}]}}").getAsJsonObject();
        check("a flipped frame is caught before TaCZ", TuneEdit.badRecoil(flipped) != null);
        check("every level has a name", TuneEdit.LEVELS.length == TuneEdit.PRESETS.length);
        check("standard level is the pack", TuneEdit.PRESETS[TuneEdit.TIER - 1][0] == 1 && TuneEdit.PRESETS[TuneEdit.TIER - 1][1] == 1);
        for (int i = 1; i < TuneEdit.PRESETS.length; i++)
            check("level " + (i + 1) + " not below level " + i, TuneEdit.PRESETS[i][0] >= TuneEdit.PRESETS[i - 1][0] && TuneEdit.PRESETS[i][1] >= TuneEdit.PRESETS[i - 1][1]);
        check("preset ladder: standard is the pack", TuneEdit.LADDER[TuneEdit.TIER - 1] == 1 && TuneEdit.LADDER.length == TuneEdit.LEVELS.length);
        for (int i = 1; i < TuneEdit.LADDER.length; i++) check("preset " + (i + 1) + " recoil above preset " + i, TuneEdit.LADDER[i] > TuneEdit.LADDER[i - 1]);
        System.out.println("OK");
    }

    private static JsonObject tuned(JsonObject base, Map<String, Double> t) {
        JsonObject d = base.deepCopy();
        TuneEdit.apply(d, t, 1);
        return d;
    }

    private static void check(String what, boolean ok) {
        if (!ok) throw new AssertionError(what);
        System.out.println("ok   " + what);
    }

    private TuneSelfCheck() {}
}
