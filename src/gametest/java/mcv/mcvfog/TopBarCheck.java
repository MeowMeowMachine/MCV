package mcv.mcvfog;

import io.netty.buffer.Unpooled;
import net.minecraft.network.FriendlyByteBuf;

import java.util.UUID;

/** Top bar without a game: sizes, packet, clock, who may know the carrier. Plain main, needs only the class path of the mod. */
public final class TopBarCheck {
    public static void main(String[] args) {
        // width of the window, gui scale
        for (int[] w : new int[][]{{1280, 3}, {1280, 2}, {1280, 1}, {1366, 3}, {1600, 3}, {1920, 4}, {1920, 3}, {1920, 2}, {2560, 5}, {2560, 4}, {3840, 8}, {854, 2}})
            for (int n : new int[]{1, 5, 8, 12}) {
                var l = TopBarClient.Layout.of(w[0], w[1], n);
                int edge = l.at(n - 1) + l.square();
                System.out.println(w[0] + " scale " + w[1] + " x" + n + ": " + l + " edge " + edge + " of " + w[0] / 2 + " height " + l.height());
                check(edge <= w[0] / 2 && l.face() % 8 == 0 && (l.face() > 8 || w[1] == 1), "fits, sharp");
            }
        for (int now = 0; now < 480; now += 60) {
            var b = TopBar.test(UUID.randomUUID(), now);
            var buf = new FriendlyByteBuf(Unpooled.buffer());
            TopBar.Bar.CODEC.encode(buf, b);
            int size = buf.readableBytes();
            check(TopBar.Bar.CODEC.decode(buf).equals(b) && buf.readableBytes() == 0, "packet, " + size + " bytes");
        }
        var blast = new TopBar.Bar(3, 1, 127, -45, 0, 0, 1, -1, java.util.List.of(), java.util.List.of());
        var buf = new FriendlyByteBuf(Unpooled.buffer());
        TopBar.Bar.CODEC.encode(buf, blast);
        check(TopBar.Bar.CODEC.decode(buf).equals(blast), "negative time, all flags");

        for (int t = 0; t < 1300; t++) { // what is shown never leaves the second of the server
            var down = new TopBar.Bar(2, 1, 0, t, 0, 0, 0, -1, java.util.List.of(), java.util.List.of());
            var up = new TopBar.Bar(2, 1, TopBar.UP, t, 0, 0, 0, -1, java.util.List.of(), java.util.List.of());
            for (int gone = 0; gone <= 20; gone++)
                if (!TopBarClient.clock(TopBarClient.time(down, gone)).equals(TopBarClient.clock(t)) || !TopBarClient.clock(TopBarClient.time(up, gone)).equals(TopBarClient.clock(t))
                        || t > 0 && TopBarClient.time(down, gone) <= 0) throw new AssertionError("clock " + t + " " + gone);
        }
        check(TopBarClient.clock(1300).equals("1:05") && TopBarClient.clock(1).equals("0:01") && TopBarClient.clock(0).equals("0:00"), "clock");

        check(TopBar.mayKnow(true, 2, false) && TopBar.mayKnow(false, 0, false), "T and watchers know the carrier");
        check(!TopBar.mayKnow(true, 1, false) && !TopBar.mayKnow(true, 0, false) && !TopBar.mayKnow(false, 0, true), "CT, no team, left player do not");
    }

    private static void check(boolean ok, String what) {
        if (!ok) throw new AssertionError(what);
        System.out.println("ok " + what);
    }

    private TopBarCheck() {}
}
