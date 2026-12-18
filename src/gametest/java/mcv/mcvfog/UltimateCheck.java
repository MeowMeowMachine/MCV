package mcv.mcvfog;

import io.netty.buffer.Unpooled;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.network.codec.StreamCodec;

import java.util.Arrays;
import java.util.List;
import java.util.UUID;

/** Ultimates without a game: accuracy, packets, map screen, head marks. Plain main, needs only the class path of the mod. */
public final class UltimateCheck {
    /** args: map files with bomb sites, the bounds are printed. */
    public static void main(String[] args) throws Exception {
        check(Ultimate.scatter(0) == 0 && Ultimate.scatter(30) == 0 && Ultimate.scatter(90) == 5 && Ultimate.scatter(150) == 10 && Ultimate.scatter(900) == 10, "accuracy");

        check(same(Ultimate.Cast.CODEC, new Ultimate.Cast(Ultimate.STRIKE, -1234, 5678)), "packet cast");
        check(Ultimate.part(3, 6) == 50 && Ultimate.part(9, 6) == 100 && Ultimate.part(0, 9) == 0 && java.util.Arrays.equals(Ultimate.COSTS, new int[]{7, 9, 7, 9, 6}), "charge under the heads, costs");
        check(same(Ultimate.State.CODEC, new Ultimate.State(true, 5, 3, 7, true, 2, 3, List.of(UUID.randomUUID()), 17,
                List.of(new Ultimate.Head(UUID.randomUUID(), 5 + 8 * Ultimate.HEAD_ACTIVE, 100), new Ultimate.Head(UUID.randomUUID(), 2, 44)))), "packet state");
        check(same(Ultimate.Fx.CODEC, new Ultimate.Fx(Ultimate.LOCKDOWN, Ultimate.FX_END, Ultimate.FX_VICTIM, -3.5, 64, 7.5, 9, 2)), "packet fx");
        for (int kind = 1; kind <= Ultimate.KEYS.length; kind++) for (int mode = 1; mode <= 3; mode++)
            check(Ultimate.headKind(kind + 8 * mode) == kind && Ultimate.headMode(kind + 8 * mode) == mode, "head mark " + kind + " " + mode);
        var marks = new java.util.ArrayList<Integer>();
        for (int step = 0; step < Ultimate.KEYS.length + 3; step++) marks.add(Ultimate.testMark(step));
        check(marks.equals(List.of(9, 10, 11, 12, 13, 1 + 16, 1 + 24, 0)), "hud test: ready in every colour, casting, active, off " + marks);
        check(Ultimate.COLORS.length == Ultimate.KEYS.length && Ultimate.LORE[0][1].startsWith("16 shells") && Ultimate.LORE[0][1].contains(Ultimate.RADIUS + " blocks") && Ultimate.LORE[0][0].contains(" 3 seconds later"), "colours, artillery text");
        check(same(Ultimate.Pose3.CODEC, new Ultimate.Pose3(4711, 2, 40)) && same(Ultimate.Freeze.CODEC, new Ultimate.Freeze(20, 60, true)), "packets pose, freeze");
        check(Ultimate.KEYS.length == Ultimate.NAMES.length && Ultimate.KEYS.length == Ultimate.COLORS.length && Ultimate.KEYS.length == Ultimate.ICONS.length && Ultimate.KEYS.length == Ultimate.COSTS.length && Ultimate.KEYS.length == Ultimate.LORE.length, "every ultimate is complete");
        var at = new net.minecraft.world.phys.Vec3(5, 64, 5);
        check(!Ultimate.moved(at, at.add(0.1, 0, 0.1)) && Ultimate.moved(at, at.add(0.4, 0, 0)) && Ultimate.moved(at, at.add(0, 0.42, 0)), "step and jump count, trembling does not");
        check(same(Ultimate.Falling.CODEC, new Ultimate.Falling(-1.5, 70, 2.25, 30)), "packet falling");
        check(same(Ultimate.Mates.CODEC, new Ultimate.Mates(List.of(new Ultimate.Mate("a", -1.5F, 2), new Ultimate.Mate("b", 3, 4)))), "packet mates");
        var plan = trip(Ultimate.Plan.CODEC, new Ultimate.Plan(1, -300, 5, 100, 400, new int[]{-5, 6, 8, 7, -8, 9}));
        check(plan.kind() == 1 && plan.x0() == -300 && plan.z0() == 5 && plan.x1() == 100 && plan.z1() == 400 && Arrays.equals(plan.sites(), new int[]{-5, 6, 8, 7, -8, 9}), "packet plan");
        byte[] colors = new byte[1000 * 1000];
        colors[999_999] = -3;
        var picture = trip(Ultimate.Picture.CODEC, new Ultimate.Picture(-7, 8, 1000, 1000, colors));
        check(picture.x0() == -7 && picture.z0() == 8 && picture.w() == 1000 && Arrays.equals(picture.colors(), colors), "packet picture, biggest map");

        // every block that can be clicked comes back as itself; the map and its buttons fit
        for (int[] s : new int[][]{{320, 240}, {427, 240}, {640, 360}, {960, 540}, {1920, 1080}})
            for (int[] a : new int[][]{{91, 93, 521, 496}, {-600, -40, 400, 60}, {-10, -900, 40, 100}}) {
                var v = UltimateMap.View.of(a[0], a[1], a[2], a[3], s[0], s[1]);
                if (v.left() < 10 || v.left() + v.width() > s[0] - 10 || v.top() < 24 || v.top() + v.height() > s[1] - 40) throw new AssertionError("fits " + v);
                for (int x = a[0]; x < a[2]; x++) if (v.x(v.sx(x + 0.5)) != x || !v.has(v.sx(x + 0.5), v.top())) throw new AssertionError("x " + x + " " + v);
                for (int z = a[1]; z < a[3]; z++) if (v.z(v.sy(z + 0.5)) != z || !v.has(v.left(), v.sy(z + 0.5))) throw new AssertionError("z " + z + " " + v);
            }
        check(true, "map screen");

        for (String file : args) {
            var map = com.google.gson.JsonParser.parseString(java.nio.file.Files.readString(java.nio.file.Path.of(file))).getAsJsonObject();
            int[] b = Ultimate.bounds(map);
            check(b != null && b[0] < b[2] && b[1] < b[3], "bounds " + Arrays.toString(b) + " of " + file);
            for (var site : map.getAsJsonObject("sites").asMap().values()) {
                int x = site.getAsJsonArray().get(0).getAsInt(), z = site.getAsJsonArray().get(2).getAsInt();
                check(x > b[0] && x < b[2] && z > b[1] && z < b[3], "site inside");
            }
        }
        // pick phase: the rule of UltimatePick
        check(UltimatePick.allowed(List.of(), 5, 1) && UltimatePick.allowed(List.of(1), 5, 1), "pick: 2 the same are fine");
        check(!UltimatePick.allowed(List.of(1, 1), 5, 1) && UltimatePick.allowed(List.of(1, 1), 5, 2) && !UltimatePick.allowed(List.of(), 5, 0) && !UltimatePick.allowed(List.of(), 5, 6), "pick: the 3rd is refused");
        check(UltimatePick.allowed(List.of(2, 1), 5, 1), "pick: a change frees the old one (A and B on 1, A goes to 2: C gets 1)");
        var rng = new java.util.Random(7);
        for (int i = 0; i < 200; i++) if (UltimatePick.random(List.of(1, 2, 3, 4), 5, rng) != 5 || UltimatePick.random(List.of(1, 1, 2, 3, 4, 5), 8, rng) == 1) throw new AssertionError("random");
        check(UltimatePick.random(List.of(1, 1, 2, 2, 3, 3, 4, 4, 5, 5), 10, rng) >= 1, "pick: random prefers what nobody holds, never a full one, all full still gives one");
        check(UltimatePick.cap(1) == 2 && UltimatePick.cap(10) == 2 && UltimatePick.cap(11) == 3 && UltimatePick.cap(15) == 3 && UltimatePick.cap(16) == 4 && UltimatePick.cap(11) * 5 >= 11, "pick: cap grows from 11 players");
        check(Ultimate.shown(Ultimate.LOCKDOWN, true) == Ultimate.SABOTAGE && Ultimate.shown(Ultimate.LOCKDOWN, false) == Ultimate.LOCKDOWN && Ultimate.shown(Ultimate.SABOTAGE, true) == Ultimate.SABOTAGE
                && Ultimate.shown(Ultimate.EE1D, true) == Ultimate.EE1D, "pick: attackers' Lockdown is a Sabotage");
        check(same(UltimatePick.Board.CODEC, new UltimatePick.Board(10, 3, true, 2, List.of(7, 9, 7, 9, 6), List.of(List.of("a", "b"), List.of(), List.of("Mate1"), List.of(), List.of())))
                && same(UltimatePick.Board.CODEC, UltimatePick.Board.SHUT) && same(Ultimate.Cast.CODEC, new Ultimate.Cast(Ultimate.PICK, 5, 0)), "packets pick board, pick");
        check(Ultimate.bounds(null) == null && Ultimate.bounds(new com.google.gson.JsonObject()) == null, "no map, no sites");
    }

    private static <T> T trip(StreamCodec<? super FriendlyByteBuf, T> codec, T v) {
        var buf = new FriendlyByteBuf(Unpooled.buffer());
        codec.encode(buf, v);
        T out = codec.decode(buf);
        if (buf.readableBytes() != 0) throw new AssertionError("bytes left: " + v.getClass());
        return out;
    }

    private static <T> boolean same(StreamCodec<? super FriendlyByteBuf, T> codec, T v) { return trip(codec, v).equals(v); }

    private static void check(boolean ok, String what) {
        if (!ok) throw new AssertionError(what);
        System.out.println("ok " + what);
    }

    private UltimateCheck() {}
}
