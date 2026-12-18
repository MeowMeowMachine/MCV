package mcv.mcvfog;

import com.mojang.brigadier.builder.LiteralArgumentBuilder;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.commands.Commands;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.network.chat.Component;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.network.ServerGamePacketListenerImpl;
import net.minecraft.world.entity.EquipmentSlot;
import net.minecraft.world.item.ItemStack;
import net.neoforged.neoforge.network.PacketDistributor;
import net.neoforged.neoforge.network.registration.PayloadRegistrar;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/**
 * Bar at the top of the screen in all modes with teams: clock, scores and one square per player. This class collects the numbers
 * and sends them to everybody who plays or watches, only when something on the screen changes (the clock: once a second).
 * Drawing and texts: TopBarClient. Called by Hud once per tick.
 */
public final class TopBar {
    /** Squares per side. */
    static final int MOST = 12;
    /** Armor points of the best vest in the shop: a full white bar. The free vest has 0. */
    static final int FULL = 8;

    static final int OVERTIME = 1, MATCH_POINT = 2, PAUSED = 4, UP = 8, RESPAWN = 16, PLANTING = 32, FLASH = 64;

    /** One square. here false: the player left the match, or with alive: he is away and his body stands there (Afk). */
    record Slot(UUID id, boolean here, boolean alive, int armor) {}

    /**
     * state: #state of the datapack, 0 = no bar. side: team of the receiver, 1 CT, 2 T, 0 watches. flags: see above.
     * timer: ticks left, with UP ticks since the start. info: round (state 1), bomb site (3) or winner (4).
     * carrier: place in the T list, -1 = nobody or the receiver may not know it.
     */
    record Bar(int state, int side, int flags, int timer, int ct, int t, int info, int carrier, List<Slot> cts, List<Slot> ts) implements CustomPacketPayload {
        static final Bar OFF = new Bar(0, 0, 0, 0, 0, 0, 0, -1, List.of(), List.of());
        static final Type<Bar> TYPE = new Type<>(ResourceLocation.fromNamespaceAndPath(McvFog.MODID, "top_bar")); // not McvFog.id: TopBarCheck runs without the game
        static final StreamCodec<FriendlyByteBuf, Bar> CODEC = StreamCodec.of(
                (b, v) -> {
                    b.writeByte(v.state).writeByte(v.side).writeByte(v.flags);
                    b.writeVarInt(v.timer).writeVarInt(v.ct).writeVarInt(v.t).writeVarInt(v.info).writeByte(v.carrier);
                    b.writeCollection(v.cts, TopBar::write);
                    b.writeCollection(v.ts, TopBar::write);
                },
                b -> new Bar(b.readByte(), b.readByte(), b.readByte(), b.readVarInt(), b.readVarInt(), b.readVarInt(), b.readVarInt(), b.readByte(),
                        b.readList(TopBar::read), b.readList(TopBar::read)));

        @Override public Type<Bar> type() { return TYPE; }

        boolean has(int flag) { return (flags & flag) != 0; }

        /** The clock rounded up to seconds, as it is shown: two bars with the same key look the same. */
        Bar key() { return new Bar(state, side, flags, seconds(timer), ct, t, info, carrier, cts, ts); }
    }

    static int seconds(int ticks) { return Math.floorDiv(ticks + 19, 20); }

    private static void write(FriendlyByteBuf b, Slot s) {
        b.writeUUID(s.id);
        b.writeByte((s.here ? 1 : 0) | (s.alive ? 2 : 0) | s.armor << 2);
    }

    private static Slot read(FriendlyByteBuf b) {
        UUID id = b.readUUID();
        int bits = b.readByte();
        return new Slot(id, (bits & 1) != 0, (bits & 2) != 0, bits >> 2);
    }

    // ---------------------------------------------------------------- who is in the match

    private static final Map<UUID, Integer> ROSTER = new LinkedHashMap<>(); // side of everybody who was in this match, so squares keep their place
    private static final Map<ServerGamePacketListenerImpl, Bar> SENT = new HashMap<>(); // per connection: a relog starts with nothing
    static final Set<UUID> TESTS = new HashSet<>();
    private static int match, swaps;

    private static int score(String holder) { return Loot.score("mcv.game", holder); }

    private static int side(ServerPlayer p) {
        String team = p.getTeam() == null ? "" : p.getTeam().getName();
        return team.equals("mcv.ct") ? 1 : team.equals("mcv.t") ? 2 : 0;
    }

    private static boolean plays(ServerPlayer p) { return p.getTags().contains("mcv.player") && side(p) > 0; }

    /** on: a match with teams runs and the bar is not hidden. */
    static void tick(MinecraftServer server, boolean on) {
        List<ServerPlayer> online = server.getPlayerList().getPlayers();
        SENT.keySet().removeIf(c -> online.stream().noneMatch(p -> p.connection == c));
        TESTS.removeIf(id -> server.getPlayerList().getPlayer(id) == null);
        if (on) roster(online);
        Bar all = on ? bar(server) : Bar.OFF;
        int carrier = on ? carrier(server, all.ts()) : -1;
        for (ServerPlayer p : online) {
            Bar b = TESTS.contains(p.getUUID()) ? test(p.getUUID(), server.getTickCount()) : on && Kills.sees(p) ? view(all, carrier, p) : Bar.OFF;
            if (b.key().equals(SENT.getOrDefault(p.connection, Bar.OFF).key())) continue;
            SENT.put(p.connection, b);
            PacketDistributor.sendToPlayer(p, b);
        }
    }

    private static void roster(List<ServerPlayer> online) {
        if (match != score("#match")) {
            ROSTER.clear();
            match = score("#match");
            swaps = score("#swaps");
        }
        // sides swap: who is away gets his new team only when he comes back (round/missed_swap)
        if (swaps != score("#swaps")) {
            if ((swaps - score("#swaps")) % 2 != 0) ROSTER.replaceAll((id, side) -> 3 - side);
            swaps = score("#swaps");
        }
        for (ServerPlayer p : online) if (plays(p)) ROSTER.put(p.getUUID(), side(p));
    }

    private static List<Slot> slots(MinecraftServer server, int side) {
        List<Slot> out = new ArrayList<>();
        ROSTER.forEach((id, s) -> {
            if (s != side) return;
            ServerPlayer p = server.getPlayerList().getPlayer(id);
            boolean here = p != null && plays(p), alive = here && p.isAlive() && p.getTags().contains("mcv.alive");
            out.add(new Slot(id, here && !(alive && Afk.is(p)), alive, alive ? armor(p) : 0));
        });
        if (out.size() <= MOST) return out;
        out.sort(Comparator.comparing(s -> !s.here() && !s.alive())); // who left goes first
        return List.copyOf(out.subList(0, MOST));
    }

    /** A worn out vest (ZeroContact leaves one point of durability) protects from nothing, see Ballistics. */
    private static int armor(ServerPlayer p) {
        ItemStack vest = p.getItemBySlot(EquipmentSlot.CHEST);
        return vest.isDamageableItem() && vest.getMaxDamage() - vest.getDamageValue() <= 1 ? 0 : Math.clamp(p.getArmorValue(), 0, FULL);
    }

    private static Bar bar(MinecraftServer server) {
        int state = score("#state"), ct = Loot.score("mcv.score", "CT"), t = Loot.score("mcv.score", "T"), timer = score("#timer");
        boolean overtime = score("#ot") == 1, respawn = score("#respawn") == 1, up = Hud.up();
        int flags = (overtime ? OVERTIME : !respawn && Math.max(ct, t) >= Loot.score("mcv.game", "#win_rounds", 13) - 1 ? MATCH_POINT : 0)
                | (Admin.paused() ? PAUSED : 0) | (up ? UP : 0) | (respawn ? RESPAWN : 0)
                | (score("#planting") == 1 && state == 2 && timer <= 0 ? PLANTING : 0) // CT may know it only when the time is over, as in the bossbar
                | (state == 3 && Bomb.flash > 0 ? FLASH : 0);
        int info = state == 1 ? score("#round") : state == 3 ? score("#site") : state == 4 ? score("#won") : 0;
        return new Bar(state, 0, flags, up ? score("#round_time") - timer - 19 : timer, ct, t, info, -1, slots(server, 1), slots(server, 2));
    }

    private static int carrier(MinecraftServer server, List<Slot> ts) {
        for (int i = 0; i < ts.size(); i++) {
            ServerPlayer p = ts.get(i).alive() ? server.getPlayerList().getPlayer(ts.get(i).id()) : null;
            if (p != null && p.getInventory().contains(s -> s.is(McvFog.C4.get()))) return i;
        }
        return -1;
    }

    /** What this player gets. Only here the carrier comes in. */
    private static Bar view(Bar b, int carrier, ServerPlayer p) {
        boolean player = p.getTags().contains("mcv.player");
        boolean back = Loot.score("mcv.left", p.getScoreboardName()) > 0; // left this match and may rejoin
        return new Bar(b.state, player ? side(p) : 0, b.flags, b.timer, b.ct, b.t, b.info, mayKnow(player, side(p), back) ? carrier : -1, b.cts, b.ts);
    }

    /** T players, and who watches without being in the match. Not a CT who left, spies and comes back. */
    static boolean mayKnow(boolean player, int side, boolean back) { return player ? side == 2 : !back; }

    static void clear() {
        ROSTER.clear();
        SENT.clear();
        TESTS.clear();
        match = swaps = 0;
    }

    // ---------------------------------------------------------------- wiring, test

    static void register(PayloadRegistrar r) {
        r.playToClient(Bar.TYPE, Bar.CODEC, (p, ctx) -> ctx.enqueueWork(() -> TopBarClient.set(p)));
    }

    /** topbar test: 12 and 12 squares with the own face, also without a match. Again: off. */
    static LiteralArgumentBuilder<CommandSourceStack> command() {
        return Commands.literal("topbar").then(Commands.literal("test").executes(ctx -> {
            UUID id = ctx.getSource().getPlayerOrException().getUUID();
            boolean on = TESTS.add(id);
            if (!on) TESTS.remove(id);
            ctx.getSource().sendSuccess(() -> Component.literal("Top bar test: " + (on ? "on" : "off")), false);
            return 1;
        }));
    }

    /** Buy phase, round, bomb, round end: 6 s each. Seen as T, so the carrier is on the left. */
    static Bar test(UUID id, int now) {
        int state = now / 120 % 4 + 1, left = 120 - now % 120;
        List<Slot> cts = new ArrayList<>(), ts = new ArrayList<>();
        for (int i = 0; i < MOST; i++) {
            boolean dead = i == 2 || i == 7, gone = i == MOST - 1;
            cts.add(new Slot(id, !gone && i != 3, !gone && !dead, gone || dead ? 0 : i % (FULL + 1)));
            ts.add(new Slot(id, true, i != 5, i == 5 ? 0 : FULL - i % (FULL + 1)));
        }
        return new Bar(state, 2, (state == 2 ? MATCH_POINT : 0) | (state == 3 && now % 20 < 6 ? FLASH : 0), state == 2 ? left + 340 : left, 11, 12,
                state == 1 ? 24 : state == 4 ? 2 : 1, state == 2 ? 3 : -1, cts, ts);
    }

    private TopBar() {}
}
