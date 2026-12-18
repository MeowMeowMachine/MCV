package mcv.mcvfog;

import io.netty.buffer.ByteBuf;
import io.netty.buffer.Unpooled;
import mcv.mcvfog.Killcam.Frame;
import mcv.mcvfog.Killcam.Shot;
import mcv.mcvfog.Killcam.Tape;

import java.util.ArrayList;
import java.util.List;

/** Killcam without a game: recorder, tape, size, smoothing, where a tape begins, when it ends. Plain main, needs only the class path of the mod. */
public final class KillcamCheck {
    public static void main(String[] args) {
        // the ring keeps the last LENGTH ticks, gaps stay gaps
        Killcam.Ring<Integer> ring = new Killcam.Ring<>();
        check(ring.get(0) == null && ring.get(50) == null, "an empty ring is empty");
        for (int t = 0; t < 1234; t++) if (t != 1200) ring.put(t, t);
        for (int t = 1134; t < 1234; t++) check(t == 1200 ? ring.get(t) == null : ring.get(t) == t, "tick " + t);
        check(ring.get(1133) == null, "older than the ring");
        check(ring.get(1234) == null, "not written yet");

        // between two ticks, the short way round
        check(near(Killcam.between(frame(0, 170), frame(2, -170), 0.5F).x(), 1), "middle of the way");
        check(near(Math.abs(Killcam.between(frame(0, 170), frame(2, -170), 0.5F).yaw()), 180), "turns over 180, not over 0");

        // uneven moves become even, the place stays
        Frame[] walk = new Frame[40];
        for (int i = 0; i < walk.length; i++) walk[i] = frame(i / 2 * 0.6, 0); // 0 and 0.6 in turns
        Frame[] even = Killcam.smooth(walk);
        for (int i = 2; i < 39; i++) {
            check(near(even[i].x() - even[i - 1].x(), 0.3), "step " + i + ": " + (even[i].x() - even[i - 1].x()));
            check(Math.abs(even[i].x() - walk[i].x()) < 0.31, "stays near");
        }

        // where the tape begins
        check(Killcam.start(line(100), 100) == 0, "everything");
        check(Killcam.start(line(100), 46) == 54, "modes with respawn");
        Frame[] f = line(100);
        f[30] = null;
        check(Killcam.start(f, 100) == 31, "after a gap");
        f = line(100);
        for (int i = 60; i < 100; i++) f[i] = frame(500 + i, 0);
        check(Killcam.start(f, 100) == 60, "after a teleport");
        f = line(100);
        f[70] = new Frame(70 * 0.2, 0, 0, 0, 0, 1.6F, 0, Killcam.DEAD, 0, 0);
        check(Killcam.start(f, 100) == 71, "after his own death");
        f = line(100);
        for (int i = 90; i < 100; i++) f[i] = null;
        check(Killcam.start(f, 100) == 0 && f[99] == f[89], "died just before: the end is filled");
        for (int i = 70; i < 100; i++) f[i] = null;
        check(Killcam.start(f, 100) == -1, "dead for long");
        check(Killcam.start(new Frame[100], 100) == -1, "never there");
        f = new Frame[100];
        for (int i = 85; i < 100; i++) f[i] = frame(i, 0);
        check(Killcam.start(f, 100) == -1, "too short");

        // there and back, the biggest tape
        Frame[][] all = new Frame[Killcam.TRACKS][Killcam.LENGTH];
        for (int t = 0; t < all.length; t++) for (int i = 0; i < Killcam.LENGTH; i++)
            all[t][i] = t > 0 && i % 7 == 0 ? null : new Frame(-1234.56 + t * 9 + i * 0.28, 71.3, 890.1 - i * 0.1, i * 7.3F - 180, t * 5 - 40, 1.27F, t == 2 ? 5 : 0, t == 1 && i == 99 ? Killcam.DEAD : Killcam.SPRINT, 0.5F, 119);
        List<Shot> shots = new ArrayList<>();
        for (int i = 0; i < Killcam.SHOTS; i++) shots.add(new Shot(i % 100, i % 16, 180 - i * 0.9F, i % 90, i % 2 == 0));
        ByteBuf b = Unpooled.buffer();
        Tape.CODEC.encode(b, new Tape(Killcam.LENGTH, all, shots));
        int size = b.readableBytes();
        check(size < 32_000, "biggest tape: " + size + " bytes");
        Tape back = Tape.CODEC.decode(b);
        check(b.readableBytes() == 0 && back.length() == Killcam.LENGTH && back.frames().length == Killcam.TRACKS && back.shots().size() == Killcam.SHOTS, "whole tape is read");
        for (int t = 0; t < all.length; t++) for (int i = 0; i < Killcam.LENGTH; i++) {
            Frame x = all[t][i], y = back.frames()[t][i];
            check((x == null) == (y == null), "gap " + t + "/" + i);
            if (x == null) continue;
            check(x.pos().distanceTo(y.pos()) < 0.02 && turned(x.yaw(), y.yaw()) < 0.01 && Math.abs(x.pitch() - y.pitch()) < 0.01 && Math.abs(x.eye() - y.eye()) < 0.006
                    && x.pose() == y.pose() && x.flags() == y.flags() && near(x.aim(), y.aim()) && x.item() == y.item(), "frame " + t + "/" + i + ": " + x + " " + y);
        }
        for (int i = 0; i < shots.size(); i++) {
            Shot x = shots.get(i), y = back.shots().get(i);
            check(x.tick() == y.tick() && x.track() == y.track() && x.silent() == y.silent() && turned(x.yaw(), y.yaw()) < 0.01 && Math.abs(x.pitch() - y.pitch()) < 0.01, "shot " + i);
        }

        // when it ends
        for (int s = 0; s <= 5; s++) check(Killcam.ended(true, s, true, false, false) == (s != 2 && s != 3), "state " + s);
        check(Killcam.ended(false, 2, true, false, false), "match over");
        check(Killcam.ended(true, 2, false, false, false), "new round");
        check(Killcam.ended(true, 2, true, true, false), "plays again");
        check(Killcam.ended(true, 3, true, false, true), "cinematic");
        check(Killcam.DELAY + Killcam.SHORT + Killcam.SHORT_TAIL < 60, "over before the respawn (mcv.resp 60)");

        System.out.println("KillcamCheck ok, biggest tape " + size + " bytes");
    }

    private static Frame frame(double x, float yaw) { return new Frame(x, 64, 0, yaw, 0, 1.62F, 0, 0, 0, 0); }

    private static Frame[] line(int n) {
        Frame[] f = new Frame[n];
        for (int i = 0; i < n; i++) f[i] = frame(i * 0.2, 0);
        return f;
    }

    private static float turned(float a, float b) { return Math.abs(net.minecraft.util.Mth.wrapDegrees(a - b)); }

    private static boolean near(double a, double b) { return Math.abs(a - b) < 0.001; }

    private static void check(boolean ok, String what) { if (!ok) throw new AssertionError(what); }

    private KillcamCheck() {}
}
