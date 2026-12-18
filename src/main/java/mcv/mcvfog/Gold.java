package mcv.mcvfog;

import com.mojang.brigadier.arguments.IntegerArgumentType;
import com.mojang.brigadier.builder.LiteralArgumentBuilder;
import com.mojang.brigadier.context.CommandContext;
import com.mojang.brigadier.exceptions.CommandSyntaxException;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.commands.Commands;
import net.minecraft.commands.arguments.EntityArgument;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.network.chat.Component;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.scores.criteria.ObjectiveCriteria;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.neoforge.event.RegisterCommandsEvent;
import net.neoforged.neoforge.event.entity.player.PlayerEvent;
import net.neoforged.neoforge.event.server.ServerStoppedEvent;
import net.neoforged.neoforge.event.tick.ServerTickEvent;
import net.neoforged.neoforge.network.PacketDistributor;
import net.neoforged.neoforge.network.event.RegisterPayloadHandlersEvent;

import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.function.IntBinaryOperator;

/**
 * Gold: a currency that stays across rounds and matches, apart from the round money of the buy phase. Kept in the score
 * mcv.gold (per player name, saved with the world). New players start with START. Earned in matches only (kill, headshot,
 * plant, defuse, ultimate); /mcv gold give|set|take for admins. The client sees it only in the lobby (GoldHud, top right).
 */
@EventBusSubscriber(modid = McvFog.MODID)
public final class Gold {
    static final String OBJECTIVE = "mcv.gold";
    static final int START = 100, KILL = 5, HEAD = 10, PLANT = 10, DEFUSE = 15, ULT = 5;

    /** amount: the Gold of the player. show: draw the counter (in the lobby, or /mcv gold test). */
    record Sync(int amount, boolean show) implements CustomPacketPayload {
        static final Type<Sync> TYPE = new Type<>(ResourceLocation.fromNamespaceAndPath(McvFog.MODID, "gold"));
        static final StreamCodec<FriendlyByteBuf, Sync> CODEC = StreamCodec.of(
                (b, s) -> { b.writeVarInt(s.amount); b.writeBoolean(s.show); },
                b -> new Sync(b.readVarInt(), b.readBoolean()));

        @Override public Type<Sync> type() { return TYPE; }
    }

    /** Own registrar, so McvFog needs no line. GoldHud only inside the lambda: never loaded on a dedicated server. */
    @EventBusSubscriber(modid = McvFog.MODID, bus = EventBusSubscriber.Bus.MOD)
    public static final class Setup {
        @SubscribeEvent
        public static void payloads(RegisterPayloadHandlersEvent e) {
            e.registrar("1").playToClient(Sync.TYPE, Sync.CODEC, (p, ctx) -> ctx.enqueueWork(() -> GoldHud.set(p.amount(), p.show())));
        }
    }

    private static final Map<UUID, Sync> SENT = new HashMap<>();
    private static final Set<UUID> TESTERS = new HashSet<>();

    /** load.mcfunction is not ours: the objective is made here when it is missing. */
    private static void objective(MinecraftServer server) {
        var board = server.getScoreboard();
        if (board.getObjective(OBJECTIVE) == null)
            board.addObjective(OBJECTIVE, ObjectiveCriteria.DUMMY, Component.literal("Gold"), ObjectiveCriteria.RenderType.INTEGER, true, null);
    }

    /** No score yet: a new player, START. */
    static int get(ServerPlayer p) {
        objective(p.server);
        return Loot.score(OBJECTIVE, p.getScoreboardName(), START);
    }

    static void set(ServerPlayer p, int amount) {
        objective(p.server);
        Loot.setScore(OBJECTIVE, p.getScoreboardName(), Math.max(0, amount));
    }

    /** Gold for something done in a match. Test commands (/mcv bomb plant, ...) and players outside the match get none. */
    static void earn(ServerPlayer p, int n) {
        if (Loot.matchRunning() && p.getTags().contains("mcv.player")) set(p, get(p) + n);
    }

    /** First login ever: the start Gold is written. */
    @SubscribeEvent
    public static void onLogin(PlayerEvent.PlayerLoggedInEvent e) {
        if (e.getEntity() instanceof ServerPlayer p) set(p, get(p));
    }

    /** Sends the counter when the Gold or the place (lobby or not) changed: hooks, commands and /scoreboard all show. */
    @SubscribeEvent
    public static void onTick(ServerTickEvent.Post e) {
        if (e.getServer().getTickCount() % 10 != 0) return;
        for (ServerPlayer p : e.getServer().getPlayerList().getPlayers()) {
            Sync s = new Sync(get(p), TESTERS.contains(p.getUUID()) || p.getTags().contains("mcv.in_lobby"));
            if (!s.equals(SENT.put(p.getUUID(), s))) PacketDistributor.sendToPlayer(p, s);
        }
    }

    @SubscribeEvent
    public static void onLogout(PlayerEvent.PlayerLoggedOutEvent e) { SENT.remove(e.getEntity().getUUID()); }

    @SubscribeEvent
    public static void onStop(ServerStoppedEvent e) {
        SENT.clear();
        TESTERS.clear();
    }

    // ---------------------------------------------------------------- /mcv gold give|set|take <targets> <amount>, /mcv gold test

    @SubscribeEvent
    public static void onCommands(RegisterCommandsEvent e) { // merged into the /mcv of McvFog
        e.getDispatcher().register(Commands.literal("mcv").then(Commands.literal("gold").requires(s -> s.hasPermission(2))
                .then(change("give", (old, n) -> old + n))
                .then(change("set", (old, n) -> n))
                .then(change("take", (old, n) -> old - n))
                .then(Commands.literal("test").executes(ctx -> {
                    ServerPlayer p = ctx.getSource().getPlayerOrException();
                    boolean on = TESTERS.add(p.getUUID());
                    if (!on) TESTERS.remove(p.getUUID());
                    ctx.getSource().sendSuccess(() -> Component.literal("Gold counter " + (on ? "always shown" : "lobby only") + ": " + get(p)), false);
                    return 1;
                }))));
    }

    private static LiteralArgumentBuilder<CommandSourceStack> change(String name, IntBinaryOperator how) {
        return Commands.literal(name).then(Commands.argument("targets", EntityArgument.players())
                .then(Commands.argument("amount", IntegerArgumentType.integer(0)).executes(ctx -> change(ctx, how))));
    }

    private static int change(CommandContext<CommandSourceStack> ctx, IntBinaryOperator how) throws CommandSyntaxException {
        int n = IntegerArgumentType.getInteger(ctx, "amount"), count = 0;
        for (ServerPlayer p : EntityArgument.getPlayers(ctx, "targets")) {
            set(p, how.applyAsInt(get(p), n));
            String line = p.getScoreboardName() + ": " + get(p) + " Gold";
            ctx.getSource().sendSuccess(() -> Component.literal(line), true);
            count++;
        }
        return count;
    }

    private Gold() {}
}
