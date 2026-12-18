package mcv.mcvfog;

import io.netty.buffer.ByteBuf;
import net.minecraft.network.codec.ByteBufCodecs;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.server.level.ServerPlayer;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.neoforge.event.entity.player.PlayerEvent;
import net.neoforged.neoforge.event.server.ServerStoppedEvent;
import net.neoforged.neoforge.network.PacketDistributor;
import net.neoforged.neoforge.network.registration.PayloadRegistrar;
import net.neoforged.neoforge.server.ServerLifecycleHooks;

import java.util.Collection;
import java.util.HashSet;
import java.util.Set;
import java.util.UUID;

/**
 * "Press F to skip (2/4)": the vote of everybody who watches a cinematic. One vote at a time. 80 % of the viewers, rounded up, end it.
 * A press cannot be taken back. Key and text: SkipClient.
 */
@EventBusSubscriber(modid = McvFog.MODID)
public final class Skip {
    private static final Set<UUID> VIEWERS = new HashSet<>(), VOTED = new HashSet<>();
    private static String id = "";
    private static Runnable onSkip; // null: no vote

    /** needed 0: the vote is over. voted: the receiver has pressed. click: somebody just pressed. */
    record State(String id, int votes, int needed, boolean voted, boolean click) implements CustomPacketPayload {
        static final State OFF = new State("", 0, 0, false, false);
        static final Type<State> TYPE = new Type<>(McvFog.id("skip_state"));
        static final StreamCodec<ByteBuf, State> CODEC = StreamCodec.composite(ByteBufCodecs.STRING_UTF8, State::id, ByteBufCodecs.VAR_INT, State::votes,
                ByteBufCodecs.VAR_INT, State::needed, ByteBufCodecs.BOOL, State::voted, ByteBufCodecs.BOOL, State::click, State::new);
        @Override public Type<State> type() { return TYPE; }
    }

    /** Client to server. id: which cinematic, a late press does not count for the next one. */
    record Vote(String id) implements CustomPacketPayload {
        static final Type<Vote> TYPE = new Type<>(McvFog.id("skip_vote"));
        static final StreamCodec<ByteBuf, Vote> CODEC = ByteBufCodecs.stringUtf8(64).map(Vote::new, Vote::id);
        @Override public Type<Vote> type() { return TYPE; }
    }

    static void register(PayloadRegistrar r) {
        r.playToServer(Vote.TYPE, Vote.CODEC, (p, ctx) -> ctx.enqueueWork(() -> vote((ServerPlayer) ctx.player(), p.id())));
        r.playToClient(State.TYPE, State.CODEC, (p, ctx) -> ctx.enqueueWork(() -> SkipClient.set(p)));
    }

    /** A running vote ends without skipping. onSkip runs once, after this vote is cleared. No viewers: no vote. */
    static void start(String name, Collection<ServerPlayer> viewers, Runnable then) {
        stop();
        if (viewers.isEmpty()) return;
        id = name;
        onSkip = then;
        for (ServerPlayer p : viewers) if (!Afk.is(p)) VIEWERS.add(p.getUUID());
        update(false);
    }

    /** The cinematic is over: the text goes away. */
    static void stop() {
        for (UUID u : VIEWERS) send(u, State.OFF);
        VIEWERS.clear();
        VOTED.clear();
        onSkip = null;
    }

    static boolean running() { return onSkip != null; }

    /** Somebody joins the cinematic while it runs, also after a relog: an old press still counts. */
    static void add(ServerPlayer p) { if (running() && !Afk.is(p) && VIEWERS.add(p.getUUID())) update(false); }

    /** Left the match, but is still online. */
    static void remove(ServerPlayer p) {
        if (!VIEWERS.remove(p.getUUID())) return;
        send(p.getUUID(), State.OFF);
        update(false);
    }

    /** 80 %, rounded up. */
    static int needed(int viewers) { return (viewers * 4 + 4) / 5; }

    private static void vote(ServerPlayer p, String name) {
        if (running() && name.equals(id) && VIEWERS.contains(p.getUUID()) && VOTED.add(p.getUUID())) update(true);
    }

    private static void update(boolean click) {
        if (VIEWERS.isEmpty()) {
            stop();
            return;
        }
        int votes = (int) VIEWERS.stream().filter(VOTED::contains).count(), needed = needed(VIEWERS.size());
        for (UUID u : VIEWERS) send(u, new State(id, votes, needed, VOTED.contains(u), click));
        if (votes < needed) return;
        Runnable then = onSkip;
        stop();
        then.run();
    }

    private static void send(UUID to, State state) {
        var server = ServerLifecycleHooks.getCurrentServer();
        ServerPlayer p = server == null ? null : server.getPlayerList().getPlayer(to);
        if (p != null) PacketDistributor.sendToPlayer(p, state);
    }

    @SubscribeEvent
    public static void onLeave(PlayerEvent.PlayerLoggedOutEvent e) { if (VIEWERS.remove(e.getEntity().getUUID())) update(false); }

    @SubscribeEvent
    public static void onStop(ServerStoppedEvent e) {
        VIEWERS.clear();
        VOTED.clear();
        onSkip = null;
    }

    private Skip() {}
}
