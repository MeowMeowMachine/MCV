package mcv.mcvfog;

/** Plain main: the curves of the ultimate effects and the place of the ultimate meter on the screen. No game needed. */
public final class UltimateFxCheck {
    private static int failed;

    private static void check(boolean ok, String what) {
        if (!ok) {
            failed++;
            System.out.println("FAIL " + what);
        }
    }

    private static boolean apart(int[] a, int[] b) { return a[2] <= b[0] || b[2] <= a[0] || a[3] <= b[1] || b[3] <= a[1]; }

    public static void main(String[] args) {
        // the shutter: starts up, ends down, never above its start or below the floor, one small jump back
        check(UltimateFxWorld.drop(0) == 0 && UltimateFxWorld.drop(1) == 1, "drop ends");
        float last = 0, low = 1;
        for (int i = 0; i <= 1000; i++) {
            float d = UltimateFxWorld.drop(i / 1000F);
            check(d >= 0 && d <= 1, "drop in range at " + i);
            if (i <= 800) check(d >= last, "drop falls until the ground at " + i);
            else low = Math.min(low, d);
            last = d;
        }
        check(low < 0.99F && low > 0.94F, "drop jumps back 1 to 6 %: " + low);

        // the flash of a blast: full inside it, gone at 2.5 radii, never rising with the distance
        check(UltimateFx.near(0, 6) == 1 && UltimateFx.near(6, 6) == 1 && UltimateFx.near(15, 6) == 0 && UltimateFx.near(40, 6) == 0, "near ends");
        for (int d = 0; d < 200; d++) check(UltimateFx.near(d / 10.0, 6) >= UltimateFx.near((d + 1) / 10.0, 6), "near falls at " + d);

        // the light on a head: two streaks, opposite, soft
        float pi = (float) Math.PI;
        check(UltimateHud.beam(0, pi, 0.62F) == 1 && Math.abs(UltimateHud.beam(pi, pi, 0.62F) - 1) < 1e-4 && UltimateHud.beam(pi / 2, pi, 0.62F) == 0, "beam: two opposite");
        check(Math.abs(UltimateHud.beam(0.3F, pi, 0.62F) - UltimateHud.beam(-0.3F + 7 * pi, pi, 0.62F)) < 1e-3, "beam: even and periodic");
        for (int i = 0; i < 62; i++) check(UltimateHud.beam(i / 100F, pi, 0.62F) >= UltimateHud.beam((i + 1) / 100F, pi, 0.62F), "beam falls at " + i);

        // the meter against everything else on the screen, GUI pixels. 1920x1080 and 2560x1440 at GUI scale 2, 3, 4.
        int text = 81; // "Artillery Strike", the widest: 81. "HOLD  3 LEFT" bold: 78. A wider text is left out by UltimateHud when it would reach the hotbar.
        for (int[] s : new int[][] {{960, 540}, {640, 360}, {480, 270}, {1280, 720}, {853, 480}}) {
            int w = s[0], h = s[1];
            int[] meter = UltimateHud.box(w, h, text);
            String[] names = {"TaCZ ammo", "kill feed (6 lines)", "top bar", "hotbar, hearts, armor", "off hand, attack bar", "cast bar", "money (action bar)", "chat", "minimap (Xaero, top left)"};
            int[][] others = {{w - 117, h - 46, w, h - 20}, {w - 300, 56, w, 56 + 6 * 19}, {0, 0, w, 64}, {w / 2 - 91, h - 59, w / 2 + 91, h}, {w / 2 - 91 - 29, h - 23, w / 2 + 91 + 29, h},
                    {w / 2 - 60, h * 64 / 100 - 2, w / 2 + 60, h * 64 / 100 + 20}, {w / 2 - 70, h - 72, w / 2 + 70, h - 56}, {0, h - 40 - 180, 2 + 328, h - 40}, {0, 0, 150, 150}};
            StringBuilder line = new StringBuilder(w + "x" + h + ": meter x " + meter[0] + ".." + meter[2] + " y " + meter[1] + ".." + meter[3]);
            for (int i = 0; i < others.length; i++) {
                check(apart(meter, others[i]), w + "x" + h + " meter hits " + names[i]);
                int gap = Math.max(Math.max(others[i][0] - meter[2], meter[0] - others[i][2]), Math.max(others[i][1] - meter[3], meter[1] - others[i][3]));
                line.append(", ").append(names[i]).append(' ').append(gap);
            }
            check(meter[0] >= 0 && meter[1] >= 0 && meter[2] <= w && meter[3] <= h, "meter on the screen");
            System.out.println(line + "  (free pixels to each)");
        }
        System.out.println(failed == 0 ? "UltimateFxCheck: all fine" : "UltimateFxCheck: " + failed + " FAILED");
        if (failed > 0) System.exit(1);
    }
}
