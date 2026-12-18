package mcv.mcvfog;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.mojang.brigadier.arguments.IntegerArgumentType;
import com.mojang.brigadier.arguments.StringArgumentType;
import com.mojang.brigadier.builder.LiteralArgumentBuilder;
import com.mojang.brigadier.context.CommandContext;
import com.mojang.brigadier.exceptions.CommandSyntaxException;
import mcv.mcvfog.actor.Actor;
import mcv.mcvfog.actor.Stage;
import net.minecraft.ChatFormatting;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.commands.Commands;
import net.minecraft.commands.SharedSuggestionProvider;
import net.minecraft.core.BlockPos;
import net.minecraft.core.component.DataComponents;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.ComponentSerialization;
import net.minecraft.network.chat.MutableComponent;
import net.minecraft.network.codec.ByteBufCodecs;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.network.protocol.game.ClientboundGameEventPacket;
import net.minecraft.network.protocol.game.ClientboundStopSoundPacket;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.level.TicketType;
import net.minecraft.server.network.ServerGamePacketListenerImpl;
import net.minecraft.sounds.SoundSource;
import net.minecraft.tags.BlockTags;
import net.minecraft.util.Mth;
import net.minecraft.world.damagesource.DamageSource;
import net.minecraft.world.damagesource.DamageTypes;
import net.minecraft.world.scores.Team;
import net.minecraft.world.effect.MobEffectInstance;
import net.minecraft.world.effect.MobEffects;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.Pose;
import net.minecraft.world.entity.projectile.Snowball;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.BlockGetter;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.ClipContext;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.IronBarsBlock;
import net.minecraft.world.level.block.TransparentBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.level.levelgen.Heightmap;
import net.minecraft.world.level.material.MapColor;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.HitResult;
import net.minecraft.world.phys.Vec3;
import net.minecraft.world.phys.shapes.CollisionContext;
import net.minecraft.world.phys.shapes.Shapes;
import net.minecraft.world.phys.shapes.VoxelShape;
import net.minecraft.world.scores.criteria.ObjectiveCriteria;
import net.neoforged.bus.api.EventPriority;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.neoforge.common.Tags;
import net.neoforged.neoforge.event.entity.living.LivingDamageEvent;
import net.neoforged.neoforge.event.entity.living.LivingDeathEvent;
import net.neoforged.neoforge.event.server.ServerStartedEvent;
import net.neoforged.neoforge.event.server.ServerStoppedEvent;
import net.neoforged.neoforge.event.tick.ServerTickEvent;
import net.neoforged.neoforge.network.PacketDistributor;
import net.neoforged.neoforge.network.registration.PayloadRegistrar;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.Deque;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

/**
 * Ultimates of Bomb Defuse, charged like in Valorant: one point per kill, points stay over rounds and death, using it costs all of them.
 * Every player picks one at the start of the match (UltimatePick). Key, texts and map: UltimateClient, UltimateMap. Names and numbers: docs/plan_ultimates/INTERFACE.md.
 * Scores: mcv.ult (choice 1..5, 0 = none yet, see choice()), mcv.ult_pts; #ult_lock mcv.game (locked site of this round). Both stay with a relog.
 */
@EventBusSubscriber(modid = McvFog.MODID)
public final class Ultimate {
    static final int ARTILLERY = 1, REVIVE = 2, SABOTAGE = 3, LOCKDOWN = 4, EE1D = 5;
    /** Only a pose: the player who was brought back. */
    static final int REVIVED = 6;
    /** Index = id - 1. */
    static final String[] KEYS = {"artillery", "revive", "sabotage", "lockdown", "ee1d"}, NAMES = {"Artillery Strike", "Revive", "Sabotage", "Lockdown", "EE1D"},
            ICONS = {"minecraft:fire_charge", "minecraft:totem_of_undying", "minecraft:redstone_torch", "minecraft:iron_bars", "minecraft:prismarine_crystals"};
    static final int[] COSTS = {7, 9, 7, 9, 6};
    /** Artillery orange, Revive sky blue, Sabotage purple, Lockdown yellow, EE1D silver: colour-blind safe. ACTIVE: an ultimate that runs now. */
    static final int[] COLORS = {0xE69F00, 0x56B4E9, 0xCC79A7, 0xF0E442, 0xDDDDDD};
    static final int ACTIVE = 0x3DDC84;

    // Numbers to tune. Ticks and blocks.
    /** Artillery: cast + WARNING = 3 s from FIRE to the first shell (the user). */
    private static final int[] CAST = {20, 40, 20, 20, 20};
    static final int RADIUS = 17; // the user: 30 % smaller than 24
    private static final int SHELLS = 16, WARNING = 40, BARRAGE = 80, WHISTLE = 30, BLAST = 6;
    /** DIRECT: closer than this to a shell is always deadly. MOST: damage right outside of it, falls to 0 at BLAST. Full health is 30. */
    private static final float DIRECT = 2, MOST = 36;
    private static final int JAM = 400;

    static final String[][] LORE = {
            {"Pick a spot on the map. " + (CAST[0] + WARNING) / 20 + " seconds later", SHELLS + " shells hit a circle of " + RADIUS + " blocks.", "Hits your own team too.", "A roof protects, glass does not.", "Far away it is less accurate."},
            {"Brings the nearest dead teammate back", "with half health. Stand still for 2 seconds.", "Weapons come back if nobody took them."},
            {"For " + JAM / 20 + " seconds the enemies lose their HUD:", "no timer, top bar, minimap, kill feed", "and no news of the bomb."},
            {"Defenders: pick bomb site A or B on the map.", "Nobody can plant there this round.", "Attackers: works as Sabotage."},
            {"Press the key in the buy phase to arm it.", "Then 3 times in this round: hold the key", "for 1 second. Enemies who move in the next", "3 seconds are slow and seen through walls."}};
    /** Cast time of each ultimate. STILL: moving cancels it. Damage cancels every cast except the hold of EE1D. */
    private static final Set<Integer> STILL = Set.of(ARTILLERY, REVIVE);
    /** EE1D: uses per round, warning, time to stand still, how long who moved is slow and seen. TOLERANCE: blocks. */
    private static final int USES = 3, ALARM = 40, FREEZE = 60, SLOW = 200, SLOW_LEVEL = 2;
    private static final double TOLERANCE = 0.3;
    private static final int CT = 0x55FFFF, T = 0xFFAA00, RED = 0xFF5555, GREEN = 0x55FF55;

    /** Most blocks the real centre of a strike is off, for this distance between caller and target. The map shows it too. */
    static double scatter(double distance) { return Mth.clamp((distance - 30) / 120, 0, 1) * 10; }

    // ---------------------------------------------------------------- payloads (ids without McvFog.id: UltimateCheck runs without the game)

    private static <P extends CustomPacketPayload> CustomPacketPayload.Type<P> type(String id) {
        return new CustomPacketPayload.Type<>(ResourceLocation.fromNamespaceAndPath(McvFog.MODID, id));
    }

    static final int PRESS = 0, STRIKE = 1, LOCK = 2, CLOSE = 3, RELEASE = 4, PICK = 5;

    /** Client to server. PRESS: the key. STRIKE: target x z. LOCK: x = site 1 or 2. CLOSE: the map was closed. RELEASE: the key was let go. PICK: x = ultimate in the pick phase. */
    record Cast(int what, int x, int z) implements CustomPacketPayload {
        static final Type<Cast> TYPE = Ultimate.type("ult_cast");
        static final StreamCodec<FriendlyByteBuf, Cast> CODEC = StreamCodec.of(
                (b, v) -> b.writeByte(v.what).writeInt(v.x).writeInt(v.z), b -> new Cast(b.readByte(), b.readInt(), b.readInt()));
        @Override public Type<Cast> type() { return TYPE; }
    }

    /** A mark on a head of the top bar. mark: kind + 8 * mode (0 charging, HEAD_READY, HEAD_CASTING, HEAD_ACTIVE). part: points in % of the cost. */
    record Head(UUID id, int mark, int part) {}

    /** Charge in %: 0..100. */
    static int part(int points, int cost) { return Mth.clamp(points * 100 / Math.max(1, cost), 0, 100); }

    static final int HEAD_READY = 1, HEAD_CASTING = 2, HEAD_ACTIVE = 3;

    static int headKind(int mark) { return mark & 7; }

    static int headMode(int mark) { return mark >> 3; }

    /** on: show the own ultimate. jam: the HUD of the receiver is down (enemy Sabotage). lock: locked site, 0 none.
     * uses: EE1D is armed, so often it can still be used. marked: seen through walls by the receiver.
     * down: seconds left of the Sabotage of the receiver's team on the enemy. heads: marks on the heads of the top bar. */
    record State(boolean on, int id, int points, int cost, boolean jam, int lock, int uses, List<UUID> marked, int down, List<Head> heads) implements CustomPacketPayload {
        static final State OFF = new State(false, ARTILLERY, 0, 1, false, 0, 0, List.of(), 0, List.of());
        static final Type<State> TYPE = Ultimate.type("ult_state");
        static final StreamCodec<FriendlyByteBuf, State> CODEC = StreamCodec.of(
                (b, v) -> {
                    b.writeBoolean(v.on).writeByte(v.id);
                    b.writeVarInt(v.points).writeVarInt(v.cost).writeBoolean(v.jam).writeByte(v.lock).writeByte(v.uses);
                    b.writeCollection(v.marked, (o, u) -> o.writeUUID(u));
                    b.writeVarInt(v.down);
                    b.writeCollection(v.heads, (o, h) -> o.writeUUID(h.id).writeByte(h.mark).writeByte(h.part));
                },
                b -> new State(b.readBoolean(), b.readByte(), b.readVarInt(), b.readVarInt(), b.readBoolean(), b.readByte(), b.readByte(), b.readList(o -> o.readUUID()),
                        b.readVarInt(), b.readList(o -> new Head(o.readUUID(), o.readByte(), o.readByte()))));
        @Override public Type<State> type() { return TYPE; }
    }

    /** A line on the screen. own: only for the receiver, above the hotbar, replaces the last one. bar: it fills during the ticks. ticks 0: remove. */
    record Note(Component text, int ticks, boolean own, boolean bar) implements CustomPacketPayload {
        static final Type<Note> TYPE = Ultimate.type("ult_note");
        static final StreamCodec<RegistryFriendlyByteBuf, Note> CODEC = StreamCodec.composite(ComponentSerialization.TRUSTED_STREAM_CODEC, Note::text,
                ByteBufCodecs.VAR_INT, Note::ticks, ByteBufCodecs.BOOL, Note::own, ByteBufCodecs.BOOL, Note::bar, Note::new);
        @Override public Type<Note> type() { return TYPE; }
    }

    /** Opens the map. kind: ARTILLERY, LOCKDOWN, or 0 = close it. x0 z0 (with) to x1 z1 (without): playable area. sites: x, z, half width of A, then of B. */
    record Plan(int kind, int x0, int z0, int x1, int z1, int[] sites) implements CustomPacketPayload {
        static final Plan SHUT = new Plan(0, 0, 0, 1, 1, new int[0]);
        static final Type<Plan> TYPE = Ultimate.type("ult_plan");
        static final StreamCodec<FriendlyByteBuf, Plan> CODEC = StreamCodec.of(
                (b, v) -> {
                    b.writeByte(v.kind).writeInt(v.x0).writeInt(v.z0).writeInt(v.x1).writeInt(v.z1);
                    b.writeVarIntArray(v.sites);
                },
                b -> new Plan(b.readByte(), b.readInt(), b.readInt(), b.readInt(), b.readInt(), b.readVarIntArray()));
        @Override public Type<Plan> type() { return TYPE; }
    }

    /** The area from above, one packed map color per block (0 = not known yet), rows from north to south. */
    record Picture(int x0, int z0, int w, int h, byte[] colors) implements CustomPacketPayload {
        static final Type<Picture> TYPE = Ultimate.type("ult_picture");
        static final StreamCodec<FriendlyByteBuf, Picture> CODEC = StreamCodec.of(
                (b, v) -> {
                    b.writeInt(v.x0).writeInt(v.z0).writeVarInt(v.w).writeVarInt(v.h);
                    b.writeByteArray(v.colors);
                },
                b -> new Picture(b.readInt(), b.readInt(), b.readVarInt(), b.readVarInt(), b.readByteArray()));
        @Override public Type<Picture> type() { return TYPE; }
    }

    record Mate(String name, float x, float z) {}

    /** Living teammates while the map is open: far ones are unknown to the client. */
    record Mates(List<Mate> all) implements CustomPacketPayload {
        static final Type<Mates> TYPE = Ultimate.type("ult_mates");
        static final StreamCodec<FriendlyByteBuf, Mates> CODEC = StreamCodec.of(
                (b, v) -> b.writeCollection(v.all, (o, m) -> o.writeUtf(m.name).writeFloat(m.x).writeFloat(m.z)),
                b -> new Mates(b.readList(o -> new Mate(o.readUtf(), o.readFloat(), o.readFloat()))));
        @Override public Type<Mates> type() { return TYPE; }
    }

    /** A player starts a cast: pose and things in the hands. ticks 0: stopped. */
    record Pose3(int entity, int kind, int ticks) implements CustomPacketPayload {
        static final Type<Pose3> TYPE = Ultimate.type("ult_pose");
        static final StreamCodec<FriendlyByteBuf, Pose3> CODEC = StreamCodec.of(
                (b, v) -> b.writeVarInt(v.entity).writeByte(v.kind).writeByte(v.ticks), b -> new Pose3(b.readVarInt(), b.readByte(), b.readByte()));
        @Override public Type<Pose3> type() { return TYPE; }
    }

    /** EE1D was triggered: ticks of warning, then ticks to stand still. Both 0: called off. safe: the receiver may move. */
    record Freeze(int warning, int still, boolean safe) implements CustomPacketPayload {
        static final Type<Freeze> TYPE = Ultimate.type("ult_freeze");
        static final StreamCodec<FriendlyByteBuf, Freeze> CODEC = StreamCodec.of(
                (b, v) -> b.writeByte(v.warning).writeByte(v.still).writeBoolean(v.safe), b -> new Freeze(b.readByte(), b.readByte(), b.readBoolean()));
        @Override public Type<Freeze> type() { return TYPE; }
    }

    /** A shell that hits x y z in this many ticks. */
    /**
     * One moment of the show of an ultimate, drawn and heard by UltimateFx. kind: ARTILLERY..EE1D. phase: FX_START, FX_HIT, FX_END.
     * x y z: where. a, b: see docs/plan_ultimates/INTERFACE.md. role: FX_OWN caster, FX_MATE his team, FX_ENEMY the other team, FX_TEST.
     */
    record Fx(int kind, int phase, int role, double x, double y, double z, int a, int b) implements CustomPacketPayload {
        static final Type<Fx> TYPE = Ultimate.type("ult_fx");
        static final StreamCodec<FriendlyByteBuf, Fx> CODEC = StreamCodec.of(
                (o, v) -> o.writeByte(v.kind).writeByte(v.phase).writeByte(v.role).writeDouble(v.x).writeDouble(v.y).writeDouble(v.z).writeVarInt(v.a).writeVarInt(v.b),
                o -> new Fx(o.readByte(), o.readByte(), o.readByte(), o.readDouble(), o.readDouble(), o.readDouble(), o.readVarInt(), o.readVarInt()));
        @Override public Type<Fx> type() { return TYPE; }
    }

    /** FX_VICTIM: a test, seen as the enemy would see it. */
    static final int FX_START = 1, FX_HIT = 2, FX_END = 3, FX_OWN = 0, FX_MATE = 1, FX_ENEMY = 2, FX_TEST = 3, FX_VICTIM = 4;

    /** To everybody who sees the match (a test: only the tester), each with his role. */
    static void fx(ServerPlayer by, boolean test, int kind, int phase, double x, double y, double z, int a, int b) {
        fx(by.server, by.getUUID(), team(by), test ? FX_TEST : 0, kind, phase, x, y, z, a, q -> b);
    }

    /** The caller may have left meanwhile. test: 0 real, else the role of the tester (FX_TEST, FX_VICTIM). b: per receiver. */
    private static void fx(MinecraftServer server, UUID caller, String team, int test, int kind, int phase, double x, double y, double z, int a, java.util.function.ToIntFunction<ServerPlayer> b) {
        if (!wired) return;
        for (ServerPlayer q : server.getPlayerList().getPlayers()) {
            boolean own = q.getUUID().equals(caller);
            if (test != 0 ? !own : !Kills.sees(q) && !own) continue;
            // watchers and, for EE1D, dead enemies are not the ones it is meant for
            boolean enemy = !team(q).isEmpty() && !team(q).equals(team) && (kind != EE1D || alive(q));
            int role = test != 0 ? test : own ? FX_OWN : enemy ? FX_ENEMY : FX_MATE;
            PacketDistributor.sendToPlayer(q, new Fx(kind, phase, role, x, y, z, a, b.applyAsInt(q)));
        }
    }

    private static int role(boolean test, boolean victim) { return !test ? 0 : victim ? FX_VICTIM : FX_TEST; }

    record Falling(double x, double y, double z, int ticks) implements CustomPacketPayload {
        static final Type<Falling> TYPE = Ultimate.type("ult_falling");
        static final StreamCodec<FriendlyByteBuf, Falling> CODEC = StreamCodec.of(
                (b, v) -> b.writeDouble(v.x).writeDouble(v.y).writeDouble(v.z).writeByte(v.ticks), b -> new Falling(b.readDouble(), b.readDouble(), b.readDouble(), b.readByte()));
        @Override public Type<Falling> type() { return TYPE; }
    }

    /** Without its payloads everything here stays off. */
    private static boolean wired;

    static void register(PayloadRegistrar r) {
        wired = true;
        r.playToServer(Cast.TYPE, Cast.CODEC, (p, ctx) -> ctx.enqueueWork(() -> cast((ServerPlayer) ctx.player(), p)));
        r.playToClient(State.TYPE, State.CODEC, (p, ctx) -> ctx.enqueueWork(() -> UltimateClient.set(p)));
        r.playToClient(Note.TYPE, Note.CODEC, (p, ctx) -> ctx.enqueueWork(() -> UltimateClient.note(p)));
        r.playToClient(Plan.TYPE, Plan.CODEC, (p, ctx) -> ctx.enqueueWork(() -> UltimateMap.open(p)));
        r.playToClient(Picture.TYPE, Picture.CODEC, (p, ctx) -> ctx.enqueueWork(() -> UltimateMap.picture(p)));
        r.playToClient(Pose3.TYPE, Pose3.CODEC, (p, ctx) -> ctx.enqueueWork(() -> UltimatePose.set(p)));
        r.playToClient(Freeze.TYPE, Freeze.CODEC, (p, ctx) -> ctx.enqueueWork(() -> UltimateClient.freeze(p)));
        r.playToClient(Fx.TYPE, Fx.CODEC, (p, ctx) -> ctx.enqueueWork(() -> UltimateFx.play(p)));
        r.playToClient(Falling.TYPE, Falling.CODEC, (p, ctx) -> ctx.enqueueWork(() -> UltimateShell.add(p)));
        r.playToClient(Mates.TYPE, Mates.CODEC, (p, ctx) -> ctx.enqueueWork(() -> UltimateMap.mates(p.all())));
        r.playToClient(UltimatePick.Board.TYPE, UltimatePick.Board.CODEC, (p, ctx) -> ctx.enqueueWork(() -> UltimatePickScreen.board(p)));
    }

    // ---------------------------------------------------------------- scores

    private static int game(String what) { return Loot.score("mcv.game", what); }

    static boolean on() { return wired && Loot.score("mcv.config", "Ultimates", 1) == 1; }

    static void on(boolean on) { Loot.setScore("mcv.config", "Ultimates", on ? 1 : 0); }

    static int cost(int id) { return Math.max(1, Loot.score("mcv.config", "Ult_" + KEYS[id - 1], COSTS[id - 1])); }

    static void cost(int id, int points) { Loot.setScore("mcv.config", "Ult_" + KEYS[id - 1], Mth.clamp(points, 1, 20)); }

    /** Always 1..5. No pick yet (0): in a match drawn now by the rule of UltimatePick and kept; during the pick phase and outside a match Artillery, not kept. */
    static int choice(ServerPlayer p) {
        int id = Loot.score("mcv.ult", p.getScoreboardName());
        if (id >= 1 && id <= KEYS.length) return id;
        if (!Loot.matchRunning() || !p.getTags().contains("mcv.player") || UltimatePick.open()) return ARTILLERY;
        id = UltimatePick.draw(p);
        Loot.setScore("mcv.ult", p.getScoreboardName(), id);
        return id;
    }

    static int points(ServerPlayer p) { return Math.min(cost(choice(p)), Loot.score("mcv.ult_pts", p.getScoreboardName())); }

    private static void points(ServerPlayer p, int n) { Loot.setScore("mcv.ult_pts", p.getScoreboardName(), n); }

    private static boolean ready(ServerPlayer p) { return points(p) >= cost(choice(p)); }

    /** Only Bomb Defuse: the other modes have no rounds to save for, or no sites. */
    private static boolean counts() { return on() && Loot.matchRunning() && game("#bomb") == 1; }

    private static boolean live() { return counts() && (game("#state") == 2 || game("#state") == 3) && !Cinematic.over(); }

    private static boolean alive(ServerPlayer p) { return p.isAlive() && !p.isSpectator() && p.getTags().contains("mcv.player") && p.getTags().contains("mcv.alive"); }

    private static String team(ServerPlayer p) { return p.getTeam() == null ? "" : p.getTeam().getName(); }

    private static String other(String team) { return team.equals("mcv.ct") ? "mcv.t" : "mcv.ct"; }

    private static int color(String team) { return team.equals("mcv.t") ? T : CT; }

    // ---------------------------------------------------------------- state

    private static final Map<UUID, Integer> FRAGS = new HashMap<>();
    private static final Map<ServerGamePacketListenerImpl, State> SENT = new HashMap<>(); // per connection: a relog starts with nothing
    /** Used a test command: key and points also work without a match, with harmless effects. */
    private static final Set<UUID> TESTERS = new HashSet<>();
    /** Own clock: stands still while the match is paused. */
    private static int clock;
    private static int told;

    @SubscribeEvent
    public static void onTick(ServerTickEvent.Post e) {
        MinecraftServer server = e.getServer();
        points(server);
        bake(server);
        if (!live()) {
            STRIKES.removeIf(s -> !s.test && s.end());
            CASTS.removeIf(c -> !c.test && c.stop());
            if (scan != null && !scan.test) endScan(server);
            MARKED.keySet().removeIf(id -> {
                ServerPlayer p = server.getPlayerList().getPlayer(id);
                if (p != null && Loot.matchRunning()) p.removeEffect(MobEffects.MOVEMENT_SLOWDOWN);
                return Loot.matchRunning();
            });
            JAMMED.keySet().removeIf(t -> unjam(server, t));
            if (game("#ult_lock") != 0) Loot.setScore("mcv.game", "#ult_lock", 0);
        }
        if (!Admin.paused()) {
            clock++;
            for (Strike s : List.copyOf(STRIKES)) if (strike(s)) STRIKES.remove(s);
            CASTS.removeIf(Ultimate::tickCast);
            MARKED.values().removeIf(until -> clock >= until);
            if (scan != null) tickScan(server);
            JAMMED.entrySet().removeIf(j -> clock >= j.getValue() && unjam(server, j.getKey()));
            testJam(server);
            if (clock % 10 == 0) dummies();
        } else { // the clients do not stop their countdown
            CASTS.removeIf(c -> !c.test && c.stop());
            STRIKES.removeIf(s -> !s.test && s.end() && refund(server, s));
            if (scan != null && !scan.test) {
                ARMED.computeIfPresent(scan.caller, (id, a) -> new Armed(a.round, a.left + 1));
                endScan(server);
            }
        }
        maps(server);
        for (ServerPlayer p : server.getPlayerList().getPlayers()) {
            if (jammed(p)) p.addTag("mcv.jammed"); // for bomb/planted of the datapack
            else if (p.getTags().contains("mcv.jammed")) p.removeTag("mcv.jammed");
        }
        if (server.getTickCount() % 2 == 0) send(server);
    }

    /** A kill is what the datapack pays for (mcv.frags), so there is one rule for both. */
    private static void points(MinecraftServer server) {
        if (!Loot.matchRunning()) return;
        if (game("#match") != game("#ult_match")) {
            Loot.setScore("mcv.game", "#ult_match", game("#match"));
            var board = server.getScoreboard();
            var all = board.getObjective("mcv.ult_pts");
            if (all != null) board.listPlayerScores(all).stream().map(s -> s.owner()).toList().forEach(n -> Loot.setScore("mcv.ult_pts", n, 0));
            FRAGS.clear();
            DEAD.clear();
            ARMED.clear();
        }
        for (ServerPlayer p : server.getPlayerList().getPlayers()) {
            if (!p.getTags().contains("mcv.player")) continue;
            int now = Loot.score("mcv.frags", p.getScoreboardName());
            Integer old = FRAGS.put(p.getUUID(), now);
            if (old == null || now <= old || !counts() || ready(p)) continue;
            points(p, Math.min(cost(choice(p)), points(p) + now - old));
            if (ready(p)) nowReady(p);
        }
        if (told == game("#match") || game("#state") != 1 || !counts() || UltimatePick.open()) return;
        told = game("#match");
        for (ServerPlayer p : server.getPlayerList().getPlayers()) if (p.getTags().contains("mcv.player"))
            Lobby.tell(p, Lobby.text("Your ultimate: " + NAMES[choice(p) - 1], ChatFormatting.YELLOW)
                    .append(Lobby.text(". It needs " + cost(choice(p)) + " kills. Key: ", ChatFormatting.GRAY)).append(Component.keybind("key.mcvfog.ultimate").withStyle(ChatFormatting.AQUA)));
    }

    private static void send(MinecraftServer server) {
        if (!wired) return;
        List<ServerPlayer> online = server.getPlayerList().getPlayers();
        SENT.keySet().removeIf(c -> online.stream().noneMatch(p -> p.connection == c));
        LOCK_SHOWN.keySet().removeIf(c -> online.stream().noneMatch(p -> p.connection == c));
        TESTERS.removeIf(id -> server.getPlayerList().getPlayer(id) == null);
        boolean counts = counts() && !UltimatePick.open(); // picking: nothing to show yet
        Map<ServerPlayer, Integer> marks = new HashMap<>();
        if (counts) for (ServerPlayer q : online) if (alive(q) || active(q) > 0) {
            int mark = active(q) > 0 ? active(q) + 8 * HEAD_ACTIVE : casting(q) ? CASTS.stream().filter(c -> c.p == q).findFirst().get().kind + 8 * HEAD_CASTING
                    : ready(q) || uses(q) > 0 ? effect(q) + 8 * HEAD_READY : effect(q); // mode 0: still charging
            marks.put(q, mark);
        }
        for (ServerPlayer p : online) {
            boolean player = p.getTags().contains("mcv.player");
            // who only watches sees both teams, but not somebody who left the match and may come back (as in TopBar)
            boolean all = !player && Loot.score("mcv.left", p.getScoreboardName()) == 0;
            List<Head> heads = TEST_HUD.containsKey(p.getUUID()) ? testHud(p) : !Kills.sees(p) || jammed(p) ? List.of() : marks.entrySet().stream()
                    .filter(m -> headMode(m.getValue()) == HEAD_ACTIVE || all || player && m.getKey().getTeam() == p.getTeam())
                    .map(m -> new Head(m.getKey().getUUID(), m.getValue(), headMode(m.getValue()) > 0 ? 100 : part(points(m.getKey()), cost(choice(m.getKey()))))).sorted(Comparator.comparing(Head::id)).toList();
            boolean show = counts && player || test(p);
            List<UUID> seen = MARKED.keySet().stream().filter(id -> {
                ServerPlayer q = server.getPlayerList().getPlayer(id);
                return q != null && (test(p) ? q == p : Kills.sees(p) && alive(q) && (all || player && q.getTeam() != p.getTeam()));
            }).sorted().toList();
            int lock = Kills.sees(p) ? game("#ult_lock") : clock < testLockUntil && test(p) ? testLock : 0;
            Integer until = TEST_DOWN.get(p.getUUID()), enemy = JAMMED.get(other(team(p)));
            int down = until != null ? until - clock : player && enemy != null && !jammed(p) ? enemy - clock : 0;
            State s = new State(show, show ? choice(p) : ARTILLERY, show ? points(p) : 0, show ? cost(choice(p)) : 1, jammed(p), lock, show ? uses(p) : 0, seen,
                    Math.max(0, (down + 19) / 20), heads);
            lockFx(p, lock);
            if (s.equals(SENT.getOrDefault(p.connection, State.OFF))) continue;
            SENT.put(p.connection, s);
            PacketDistributor.sendToPlayer(p, s);
        }
    }

    /** Kind of the ultimate of this player that runs right now, 0 none. */
    private static int active(ServerPlayer q) {
        UUID id = q.getUUID();
        if (STRIKES.stream().anyMatch(s -> !s.test && s.caller.equals(id))) return ARTILLERY;
        if (JAMMED.keySet().stream().anyMatch(t -> id.equals(JAMMER.get(t)))) return SABOTAGE;
        if (game("#ult_lock") > 0 && id.equals(locker)) return LOCKDOWN;
        if (scan != null && !scan.test && scan.caller.equals(id)) return EE1D;
        return 0;
    }

    /** Lockdown start and end for this receiver, also after a join or relog: what the connection has seen is kept per connection. */
    private static void lockFx(ServerPlayer p, int lock) {
        int old = LOCK_SHOWN.getOrDefault(p.connection, 0);
        if (old == lock) return;
        Area a = area(p.server);
        LOCK_SHOWN.put(p.connection, lock);
        if (a == null || !wired) return;
        boolean test = !Kills.sees(p);
        UUID by = test ? p.getUUID() : locker;
        int role = test ? (testLockVictim ? FX_VICTIM : FX_TEST) : p.getUUID().equals(by) ? FX_OWN : team(p).equals(lockTeam) ? FX_MATE : FX_ENEMY;
        for (int site : new int[]{old, lock}) if (site > 0 && a.sites.length >= site * 3) {
            int i = site * 3 - 3;
            PacketDistributor.sendToPlayer(p, new Fx(LOCKDOWN, site == old ? FX_END : FX_START, role, a.sites[i] + 0.5, a.heights[site - 1], a.sites[i + 1] + 0.5, site != old && clock - lockSince > 10 ? -a.sites[i + 2] : a.sites[i + 2], site));
        }
    }

    private static final Map<ServerGamePacketListenerImpl, Integer> LOCK_SHOWN = new HashMap<>();

    private static boolean test(ServerPlayer p) { return !Loot.matchRunning() && TESTERS.contains(p.getUUID()); }

    private static MutableComponent text(String s, int color) { return Component.literal(s).withStyle(st -> st.withColor(color).withBold(true)); }

    private static void own(ServerPlayer p, String s, int color) { PacketDistributor.sendToPlayer(p, new Note(text(s, color), 50, true, false)); }

    /** To everybody in the match, or only to this tester. */
    private static void announce(ServerPlayer by, boolean test, String s, int color) {
        for (ServerPlayer p : by.server.getPlayerList().getPlayers()) if (test ? p == by : Kills.sees(p)) PacketDistributor.sendToPlayer(p, new Note(text(s, color), 80, false, false));
    }

    /** Everybody in the match hears it, wherever they are. */
    private static void deny(ServerPlayer p, String why) {
        own(p, why, RED);
        p.playNotifySound(McvFog.sound("ult_denied"), SoundSource.MASTER, 1, 1);
    }

    /** The recording is longer than what it belongs to. */
    private static void hush(MinecraftServer server, String name) {
        for (ServerPlayer p : server.getPlayerList().getPlayers()) p.connection.send(new ClientboundStopSoundPacket(McvFog.id(name), SoundSource.MASTER));
    }

    private static void cue(ServerPlayer by, boolean test, String name) {
        for (ServerPlayer p : by.server.getPlayerList().getPlayers()) if (test ? p == by : Kills.sees(p)) p.playNotifySound(McvFog.sound(name), SoundSource.MASTER, 1, 1);
    }

    private static void nowReady(ServerPlayer p) {
        own(p, NAMES[choice(p) - 1].toUpperCase(java.util.Locale.ROOT) + " READY", GREEN);
        p.playNotifySound(McvFog.sound("ult_ready"), SoundSource.MASTER, 1, 1);
    }

    // ---------------------------------------------------------------- using it

    /** What the key does for this player: Lockdown makes no sense for attackers, theirs is a Sabotage. Sides swap, so no choice is bound to one. */
    private static int effect(ServerPlayer p) { return shown(choice(p), team(p).equals("mcv.t")); }

    /** What an ultimate does for this side. */
    static int shown(int id, boolean t) { return id == LOCKDOWN && t ? SABOTAGE : id; }

    /** Why not now, null = go. */
    private static String refuse(ServerPlayer p) {
        if (choice(p) != EE1D || test(p)) return refuseNow(p);
        if (uses(p) > 0) { // armed: the rest is as for the others, but it costs nothing any more
            if (!live() || !alive(p) || Admin.paused() || Intro.on() || McvFog.frozen(p)) return game("#state") == 1 ? NAMES[EE1D - 1] + " is armed. Hold the key after the buy phase" : "Not now";
            return scan != null ? "Already running" : null;
        }
        if (!counts() || !alive(p) || Admin.paused() || Intro.on()) return refuseNow(p);
        if (!ready(p)) return NAMES[EE1D - 1] + ": " + points(p) + " / " + cost(EE1D) + " points";
        return game("#state") == 1 ? null : NAMES[EE1D - 1] + " can only be armed in the buy phase";
    }

    private static String refuseNow(ServerPlayer p) {
        boolean test = test(p);
        int state = game("#state");
        if (!test) {
            if (!on()) return "Ultimates are switched off";
            if (!Loot.matchRunning() || !p.getTags().contains("mcv.player")) return "";
            if (game("#bomb") != 1) return "No ultimates in this mode";
            if (!alive(p)) return "Not while you are dead";
            if (state == 1) return "Wait for the end of the buy phase";
            if (!live() || Admin.paused() || Intro.on() || McvFog.frozen(p)) return "Not now";
        }
        if (!ready(p)) return NAMES[choice(p) - 1] + ": " + points(p) + " / " + cost(choice(p)) + " points";
        if (test) return effect(p) == EE1D && scan != null ? "Already running" : null;
        if (effect(p) == SABOTAGE && JAMMED.containsKey(other(team(p)))) return "The enemy is already sabotaged";
        if (effect(p) == LOCKDOWN && state == 3) return "The bomb is already planted";
        if (effect(p) == LOCKDOWN && game("#ult_lock") > 0) return "Site " + site(game("#ult_lock")) + " is already locked down";
        if (effect(p) == REVIVE && nearestDead(p) == null) return "Nobody of your team is dead";
        return null;
    }

    private static String site(int n) { return n == 2 ? "B" : "A"; }

    private static void cast(ServerPlayer p, Cast c) {
        if (c.what == PICK) {
            UltimatePick.pick(p, c.x);
            return;
        }
        Integer open = AIMING.get(p.getUUID());
        if (c.what == CLOSE) {
            AIMING.remove(p.getUUID());
            return;
        }
        if (c.what == RELEASE) {
            CASTS.removeIf(x -> x.p == p && x.kind == EE1D && x.stop());
            return;
        }
        if (casting(p)) return;
        if (c.what == PRESS) {
            String no = refuse(p);
            if (no != null) {
                if (!no.isEmpty()) deny(p, no);
                return;
            }
            switch (effect(p)) {
                case ARTILLERY, LOCKDOWN -> openMap(p, effect(p));
                case EE1D -> {
                    if (test(p) || uses(p) > 0) begin(p, EE1D, test(p), false, 0, 0);
                    else arm(p);
                }
                default -> begin(p, effect(p), test(p), false, 0, 0);
            }
            return;
        }
        // only an answer to a map the server has opened
        Area a = area(p.server);
        if (open == null || a == null) return;
        boolean look = open < 0; // /mcv ultimate map: costs nothing, hurts nobody
        String no = look ? null : refuse(p);
        if (no != null || c.what == STRIKE && (Math.abs(open) != ARTILLERY || !a.has(c.x, c.z)) || c.what == LOCK && (Math.abs(open) != LOCKDOWN || c.x < 1 || c.x > 2)) {
            if (no != null && !no.isEmpty()) deny(p, no);
            return;
        }
        AIMING.remove(p.getUUID());
        boolean test = look || test(p);
        if (c.what == STRIKE) begin(p, ARTILLERY, test, look, c.x, c.z);
        else if (c.what == LOCK) begin(p, LOCKDOWN, test, look, c.x, 0);
    }

    // ---------------------------------------------------------------- casting

    /** Between the key (or the click on the map) and the effect. Points are only spent at the end. */
    private static final class Casting {
        final ServerPlayer p;
        final int kind, x, z, start = clock;
        final boolean test, free; // free: from a command, costs no points
        boolean victim; // test of a revive: a dummy brings the tester back
        ServerPlayer target; // revive, null: test
        Actor dummy;
        Vec3 at;

        Casting(ServerPlayer p, int kind, boolean test, boolean free, int x, int z) {
            this.p = p;
            this.kind = kind;
            this.test = test;
            this.free = free;
            this.x = x;
            this.z = z;
            at = p.position();
        }

        /** Always true: for removeIf. */
        boolean stop() {
            if (kind == REVIVE) {
                Vec3 by = victim ? dummy.position() : p.position();
                fx(p.server, p.getUUID(), team(p), role(test, victim), REVIVE, FX_END, by.x, by.y, by.z, victim ? dummy.getId() : p.getId(), q -> 0);
            }
            if (dummy != null) dummy.discard();
            pose(p, kind, 0);
            own(p, kind == EE1D ? "Hold the key for 1 second" : NAMES[kind - 1] + " interrupted", RED);
            return true;
        }
    }

    private static final List<Casting> CASTS = new ArrayList<>();

    /** No shooting meanwhile (Ballistics). The client knows its own casts. */
    static boolean casting(Entity e) {
        return e.level().isClientSide ? UltimatePose.casting(e) : CASTS.stream().anyMatch(c -> c.p == e);
    }

    private static void pose(ServerPlayer p, int kind, int ticks) {
        for (ServerPlayer q : p.server.getPlayerList().getPlayers()) if (q.level() == p.level()) PacketDistributor.sendToPlayer(q, new Pose3(p.getId(), kind, ticks));
    }

    private static void begin(ServerPlayer p, int kind, boolean test, boolean free, int x, int z) { begin(p, kind, test, free, x, z, false); }

    /** victim: only a revive, the tester is the one brought back by a dummy. */
    private static void begin(ServerPlayer p, int kind, boolean test, boolean free, int x, int z, boolean victim) {
        if (casting(p)) return;
        Casting c = new Casting(p, kind, test, free, x, z);
        c.victim = victim;
        String what = NAMES[kind - 1].toUpperCase(java.util.Locale.ROOT);
        if (kind == REVIVE) {
            if (test) c.dummy = Stage.spawnActor(p, p.position().add(Vec3.directionFromRotation(0, p.getYRot()).scale(victim ? 1.2 : 3)), p.getYRot() + 180).play("kneel_aim");
            else if ((c.target = nearestDead(p)) == null) return;
            what += " " + (test ? "TEST DUMMY" : c.target.getScoreboardName());
            Vec3 by = victim ? c.dummy.position() : p.position();
            // the charge whine (ult_cast_revive) is started by UltimatePose so its peak meets the shock
            fx(p.server, p.getUUID(), team(p), role(test, victim), REVIVE, FX_START, by.x, by.y, by.z, victim ? c.dummy.getId() : p.getId(), q -> CAST[REVIVE - 1]);
        }
        CASTS.add(c);
        cue(p, test, "ult_alarm"); // the user: everybody must hear that an ultimate starts
        if (victim) {
            own(p, "A teammate brings you back", COLORS[kind - 1]);
            return;
        }
        pose(p, kind, CAST[kind - 1]);
        PacketDistributor.sendToPlayer(p, new Note(text(what, COLORS[kind - 1]), CAST[kind - 1], true, true));
    }

    /** One tick of a cast. True: over. */
    private static boolean tickCast(Casting c) {
        ServerPlayer p = c.p;
        int age = clock - c.start;
        if (age <= 5) c.at = p.position(); // who runs may stop first
        boolean ok = p.server.getPlayerList().getPlayer(p.getUUID()) == p && !Afk.is(p) && p.isAlive() && (c.victim || !STILL.contains(c.kind) || p.position().distanceToSqr(c.at) < 0.1);
        if (ok && !c.test) ok = c.kind == REVIVE ? live() && alive(p) && ready(p) && dead(c.target) && !c.target.hasDisconnected() : refuse(p) == null;
        if (!ok) return c.stop();
        if (age < CAST[c.kind - 1]) return false;
        switch (c.kind) {
            case ARTILLERY -> callStrike(p, c.x + 0.5, c.z + 0.5, c.test);
            case REVIVE -> shock(c);
            case SABOTAGE -> sabotage(p, c.test);
            case LOCKDOWN -> lockdown(p, c.x, c.test);
            default -> startScan(p, c.test);
        }
        if (c.kind == EE1D && !c.test) ARMED.computeIfPresent(p.getUUID(), (id, a) -> new Armed(a.round, a.left - 1));
        else if (!c.free) points(p, 0);
        if (!c.test && !c.free && c.kind != EE1D) Gold.earn(p, Gold.ULT); // EE1D: once in arm()
        return true;
    }

    @SubscribeEvent
    public static void onHurt(LivingDamageEvent.Post e) {
        if (e.getNewDamage() <= 0) return;
        CASTS.removeIf(c -> c.p == e.getEntity() && c.kind != EE1D && c.stop());
        pushed(e.getEntity());
    }

    // ---------------------------------------------------------------- 1 artillery

    private record Shell(double x, double z, int at) {}

    private static final class Strike {
        final UUID caller;
        final String team;
        final ServerLevel level;
        final double x, z;
        final int start = clock;
        final boolean test;
        final int role; // of the tester, 0 real
        final List<Shell> shells = new ArrayList<>();
        double ground;

        Strike(ServerPlayer p, double x, double z, boolean test, boolean victim) {
            caller = p.getUUID();
            team = Ultimate.team(p);
            level = p.serverLevel();
            this.x = x;
            this.z = z;
            this.test = test;
            role = role(test, victim);
        }

        void fx(int phase, double x, double y, double z, int a, int b) { Ultimate.fx(level.getServer(), caller, team, role, ARTILLERY, phase, x, y, z, a, q -> b); }

        /** Always true: for removeIf. */
        boolean end() {
            fx(FX_END, x, ground, z, 0, 0);
            return true;
        }
    }

    /** A strike called off by a pause before its first shell costs nothing. Always true: for removeIf. */
    private static boolean refund(MinecraftServer server, Strike s) {
        ServerPlayer p = server.getPlayerList().getPlayer(s.caller);
        if (p != null && clock - s.start < WARNING) points(p, cost(choice(p)));
        return true;
    }

    private static final List<Strike> STRIKES = new ArrayList<>();
    private static final TicketType<String> STRIKE_TICKET = TicketType.create("mcvfog_strike", Comparator.<String>naturalOrder(), WARNING + BARRAGE + 60);

    private static void callStrike(ServerPlayer p, double x, double z, boolean test) { callStrike(p, x, z, test, false); }

    /** victim: a test, the shells come down around the tester, exactly where he stands. */
    private static void callStrike(ServerPlayer p, double x, double z, boolean test, boolean victim) {
        var rng = p.getRandom();
        double off = victim ? 0 : scatter(Math.hypot(x - p.getX(), z - p.getZ())) * Math.sqrt(rng.nextDouble()), dir = rng.nextDouble() * Math.PI * 2;
        Strike s = new Strike(p, x + off * Math.cos(dir), z + off * Math.sin(dir), test, victim);
        for (int i = 0; i < SHELLS; i++) {
            double r = RADIUS * Math.sqrt(rng.nextDouble()), a = rng.nextDouble() * Math.PI * 2;
            s.shells.add(new Shell(s.x + r * Math.cos(a), s.z + r * Math.sin(a), WARNING + i * BARRAGE / SHELLS + (i == 0 ? 0 : rng.nextInt(BARRAGE / SHELLS)))); // the first one exactly on time
        }
        // the target may be far from every player
        s.level.getChunkSource().addRegionTicket(STRIKE_TICKET, new ChunkPos(BlockPos.containing(s.x, 0, s.z)), 2, "strike");
        s.ground = roof(s.level, s.x, s.z);
        STRIKES.add(s);
        announce(p, test, "ARTILLERY INBOUND", victim ? color(other(s.team)) : color(s.team));
        cue(p, test, "ult_artillery");
        s.fx(FX_START, s.x, s.ground, s.z, RADIUS, s.shells.stream().mapToInt(Shell::at).min().orElse(WARNING));
    }

    /** No cover: glass and panes (bomb site B has a glass roof), iron bars, leaves, barriers. */
    private static boolean soft(BlockState s) {
        return s.getBlock() instanceof TransparentBlock || s.getBlock() instanceof IronBarsBlock || s.is(Tags.Blocks.GLASS_BLOCKS) || s.is(Tags.Blocks.GLASS_PANES)
                || s.is(BlockTags.LEAVES) || s.is(Blocks.BARRIER);
    }

    /** What a shell or its blast hits first on this way. */
    private static BlockHitResult ray(ServerLevel level, Vec3 from, Vec3 to) {
        return level.clip(new ClipContext(from, to, ClipContext.Block.COLLIDER, ClipContext.Fluid.NONE, CollisionContext.empty()) {
            @Override public VoxelShape getBlockShape(BlockState s, BlockGetter at, BlockPos pos) { return soft(s) ? Shapes.empty() : super.getBlockShape(s, at, pos); }
        });
    }

    /** Top of the first real solid block from the sky. */
    private static double roof(ServerLevel level, double x, double z) {
        int low = level.getMinBuildHeight();
        BlockHitResult hit = ray(level, new Vec3(x, level.getHeight(Heightmap.Types.MOTION_BLOCKING, Mth.floor(x), Mth.floor(z)) + 1, z), new Vec3(x, low, z));
        return hit.getType() == HitResult.Type.MISS ? low : hit.getLocation().y;
    }

    /** One tick of a strike. True: over. Flare, smoke and ring are drawn by the clients (Fx). */
    private static boolean strike(Strike s) {
        int age = clock - s.start;
        for (Shell h : s.shells) {
            int left = h.at - age;
            if (left == WHISTLE) {
                Falling f = new Falling(h.x, roof(s.level, h.x, h.z), h.z, left);
                for (ServerPlayer p : s.level.players()) if (s.role == 0 || p.getUUID().equals(s.caller)) PacketDistributor.sendToPlayer(p, f);
            }
            if (left == 0) impact(s, h);
        }
        return age > WARNING + BARRAGE && s.end();
    }

    private static void impact(Strike s, Shell h) {
        Vec3 at = new Vec3(h.x, roof(s.level, h.x, h.z) + 0.5, h.z);
        s.level.playSound(null, at.x, at.y, at.z, McvFog.sound("ult_impact"), SoundSource.MASTER, 8, 1);
        s.fx(FX_HIT, at.x, at.y - 0.5, at.z, BLAST, 0);
        for (ServerPlayer p : List.copyOf(s.level.players())) {
            double far = p.position().distanceTo(at);
            if (far < 70) PacketDistributor.sendToPlayer(p, new McvFog.Shake((float) (6 * (1 - far / 70)), 16, false));
            if (s.test ? !p.getUUID().equals(s.caller) : !alive(p)) continue;
            float damage = damage(s.level, at, p);
            if (damage <= 0) continue;
            if (s.test) p.sendSystemMessage(Component.literal("Shell hits you: " + (damage > 999 ? "deadly" : Math.round(damage) + " damage before armor") + " (test, no harm)").withStyle(ChatFormatting.GRAY));
            else {
                p.invulnerableTime = 0; // else the next shell within half a second does nothing
                p.hurt(source(s, p), damage);
            }
        }
    }

    /** Falls off with the distance. A wall or a roof between keeps everything away, glass does not. */
    private static float damage(ServerLevel level, Vec3 at, ServerPlayer p) {
        double d = Math.sqrt(p.getBoundingBox().distanceToSqr(at));
        if (d >= BLAST) return 0;
        boolean seen = false;
        for (Vec3 to : new Vec3[]{p.getEyePosition(), p.position().add(0, p.getBbHeight() / 2, 0), p.position().add(0, 0.2, 0)})
            seen |= ray(level, at, to).getType() == HitResult.Type.MISS;
        return !seen ? 0 : d <= DIRECT ? 1000 : (float) (MOST * (BLAST - d) / (BLAST - DIRECT));
    }

    /**
     * An enemy: the kill of the caller. Own team and the caller: the game refuses damage with a teammate behind it, so nobody is named,
     * and not as an explosion, else the chat says it was the bomb and the difficulty changes the damage. The thrown item is what the kill feed shows.
     */
    private static DamageSource source(Strike s, ServerPlayer victim) {
        ItemStack icon = new ItemStack(Items.FIRE_CHARGE);
        icon.set(DataComponents.CUSTOM_NAME, Component.literal(NAMES[0]).withStyle(st -> st.withItalic(false)));
        Snowball shell = new Snowball(s.level, victim.getX(), victim.getY() + 2, victim.getZ());
        shell.setItem(icon);
        ServerPlayer caller = s.level.getServer().getPlayerList().getPlayer(s.caller);
        // the names of the parameters of source(...) are swapped in the mappings: first the thrown thing, then who did it
        return s.level.damageSources().source(DamageTypes.THROWN, shell, caller == null || team(victim).equals(s.team) ? null : caller);
    }

    // ---------------------------------------------------------------- 2 revive

    private record Dead(int round, Vec3 at) {}

    private static final Map<UUID, Dead> DEAD = new HashMap<>();

    @SubscribeEvent(priority = EventPriority.LOWEST)
    public static void onDeath(LivingDeathEvent e) {
        if (e.getEntity() instanceof ServerPlayer p && Loot.matchRunning() && p.getTags().contains("mcv.player")) DEAD.put(p.getUUID(), new Dead(game("#round"), p.position()));
    }

    private static boolean dead(ServerPlayer p) {
        Dead d = DEAD.get(p.getUUID());
        return d != null && d.round == game("#round") && p.isAlive() && p.getTags().contains("mcv.player") && !p.getTags().contains("mcv.alive");
    }

    private static ServerPlayer nearestDead(ServerPlayer p) {
        return p.server.getPlayerList().getPlayers().stream().filter(q -> q != p && q.getTeam() == p.getTeam() && dead(q))
                .filter(q -> CASTS.stream().noneMatch(c -> c.target == q))
                .min(Comparator.comparingDouble(q -> DEAD.get(q.getUUID()).at.distanceToSqr(p.position()))).orElse(null);
    }

    private static void shock(Casting c) {
        ServerPlayer p = c.p;
        Vec3 at = c.victim ? p.position() : c.test ? c.dummy.position() : revive(c.target, p), by = c.victim ? c.dummy.position() : p.position();
        ServerLevel level = p.serverLevel();
        level.playSound(null, by.x, by.y, by.z, McvFog.sound("ult_defib_shock"), SoundSource.MASTER, 2, 1);
        if (at.distanceToSqr(by) > 400) level.playSound(null, at.x, at.y, at.z, McvFog.sound("ult_defib_shock"), SoundSource.MASTER, 2, 1);
        Entity back = c.victim ? p : c.test ? c.dummy : c.target;
        fx(p.server, p.getUUID(), team(p), role(c.test, c.victim), REVIVE, FX_HIT, at.x, at.y, at.z, back.getId(), q -> 0);
        cue(p, c.test, "ult_revive_bell");
        announce(p, c.test, (c.victim ? "YOU ARE" : (c.test ? "TEST DUMMY" : c.target.getScoreboardName()) + " IS") + " BACK", color(team(p)));
        if (c.test) {
            c.dummy.play("salute");
            TEST_DUMMIES.put(c.dummy, clock + 60);
        }
        if (!c.test || c.victim) pose(c.victim ? p : c.target, REVIVED, 20);
    }

    private static final Map<Actor, Integer> TEST_DUMMIES = new HashMap<>();

    /** Spawns like at a round start (free kit), takes the guns out of the own corpse, stands at the place of the death. */
    private static Vec3 revive(ServerPlayer t, ServerPlayer by) {
        Vec3 died = DEAD.remove(t.getUUID()).at, at = floor(t, died);
        if (at == null) at = by.position();
        McvFog.function(t, "round/spawn_player");
        takeBack(t, died);
        t.teleportTo(t.server.overworld(), at.x, at.y, at.z, by.getYRot(), 0);
        t.removeEffect(MobEffects.HEAL); // of spawn_player, works only in the next tick
        t.setHealth(t.getMaxHealth() / 2);
        return at;
    }

    /** Ground at most 4 blocks below with room to stand, null = none. */
    private static Vec3 floor(ServerPlayer t, Vec3 v) {
        ServerLevel level = t.server.overworld();
        BlockHitResult hit = level.clip(new ClipContext(v.add(0, 0.5, 0), v.add(0, -4, 0), ClipContext.Block.COLLIDER, ClipContext.Fluid.ANY, CollisionContext.empty()));
        if (hit.getType() == HitResult.Type.MISS || hit.isInside() || !level.getFluidState(hit.getBlockPos()).isEmpty()) return null;
        Vec3 at = hit.getLocation();
        return level.noCollision(t.getDimensions(Pose.STANDING).makeBoundingBox(at).deflate(0.01)) ? at : null;
    }

    /** What nobody has looted yet goes back into its slot, then the corpse is gone (the rest of it falls to the ground). By name: the Corpse mod is optional. */
    private static void takeBack(ServerPlayer t, Vec3 died) {
        for (Entity c : t.server.overworld().getEntities((Entity) null, net.minecraft.world.phys.AABB.ofSize(died, 24, 160, 24),
                q -> BuiltInRegistries.ENTITY_TYPE.getKey(q.getType()).toString().equals("corpse:corpse"))) try {
            if (!(c.getClass().getMethod("getCorpseUUID").invoke(c) instanceof Optional<?> id) || !id.equals(Optional.of(t.getUUID()))) continue;
            Object death = c.getClass().getMethod("getDeath").invoke(c);
            for (String list : List.of("getMainInventory", "getOffHandInventory", "getAdditionalItems")) {
                @SuppressWarnings("unchecked") List<ItemStack> items = (List<ItemStack>) death.getClass().getMethod(list).invoke(death);
                for (int i = 0; i < items.size(); i++) {
                    ItemStack s = items.get(i);
                    int slot = s.isEmpty() || !Loot.lootable(s) ? -1 : Kit.slotFor(t, s);
                    if (slot < 0) continue;
                    t.getInventory().setItem(slot, s.copy());
                    items.set(i, ItemStack.EMPTY);
                }
            }
            c.discard();
        } catch (ReflectiveOperationException e) {
            com.mojang.logging.LogUtils.getLogger().warn("mcvfog: unknown version of the Corpse mod, revived without the old guns", e);
        }
        for (int i = 0; i < 9; i++) if (Kit.isGun(t.getInventory().getItem(i))) { // the main gun comes first
            Kit.hold(t, i);
            break;
        }
    }

    // ---------------------------------------------------------------- 3 sabotage

    /** Team whose HUD is down, until this clock. JAMMER: who did it to that team. */
    private static final Map<String, Integer> JAMMED = new HashMap<>();
    private static final Map<String, UUID> JAMMER = new HashMap<>();
    /** Test as the victim: 5 s normal, then jammed. */
    private static final Map<UUID, Integer> TEST_JAM = new HashMap<>();
    /** Test as the caster: the countdown runs until this clock. */
    private static final Map<UUID, Integer> TEST_DOWN = new HashMap<>();
    private static final int TEST_NORMAL = 100;

    /** Under an enemy Sabotage now: no HUD (UltimateClient). */
    static boolean jammed(ServerPlayer p) {
        Integer test = TEST_JAM.get(p.getUUID());
        return test != null ? clock - test >= TEST_NORMAL : p.getTags().contains("mcv.player") && JAMMED.containsKey(team(p));
    }

    private static void sabotage(ServerPlayer p, boolean test) {
        if (test) {
            TEST_DOWN.put(p.getUUID(), clock + JAM);
            fx(p.server, p.getUUID(), team(p), FX_TEST, SABOTAGE, FX_START, p.getX(), p.getY(), p.getZ(), JAM, q -> 0);
            announce(p, true, "ENEMY SYSTEMS DOWN", COLORS[SABOTAGE - 1]);
            cue(p, true, "ult_sabotage");
            return;
        }
        String enemy = other(team(p));
        JAMMED.put(enemy, clock + JAM);
        JAMMER.put(enemy, p.getUUID());
        fx(p.server, p.getUUID(), team(p), 0, SABOTAGE, FX_START, p.getX(), p.getY(), p.getZ(), JAM, q -> jammed(q) ? 1 : 0);
        for (ServerPlayer q : p.server.getPlayerList().getPlayers()) if (Kills.sees(q) && !jammed(q))
            PacketDistributor.sendToPlayer(q, new Note(text("ENEMY SYSTEMS DOWN", color(team(p))), 60, false, false));
        cue(p, false, "ult_sabotage");
    }

    /** End of the Sabotage on this team. Always true: for removeIf. */
    private static boolean unjam(MinecraftServer server, String team) {
        UUID by = JAMMER.remove(team);
        fx(server, by, other(team), 0, SABOTAGE, FX_END, 0, 0, 0, 0, q -> team(q).equals(team) && q.getTags().contains("mcv.player") ? 1 : 0);
        return true;
    }

    private static void testJam(MinecraftServer server) {
        TEST_DOWN.entrySet().removeIf(t -> {
            ServerPlayer p = server.getPlayerList().getPlayer(t.getKey());
            if (p != null && clock < t.getValue() && !Loot.matchRunning()) return false;
            if (p != null) fx(server, p.getUUID(), team(p), FX_TEST, SABOTAGE, FX_END, 0, 0, 0, 0, q -> 0);
            return true;
        });
        TEST_JAM.entrySet().removeIf(t -> {
            ServerPlayer p = server.getPlayerList().getPlayer(t.getKey());
            int age = clock - t.getValue();
            if (p == null || age > TEST_NORMAL + JAM || Loot.matchRunning()) {
                TopBar.TESTS.remove(t.getKey());
                if (p != null) {
                    own(p, "Sabotage test is over", GREEN);
                    fx(server, p.getUUID(), team(p), FX_VICTIM, SABOTAGE, FX_END, 0, 0, 0, 0, q -> 1);
                }
                return true;
            }
            if (age == 1) own(p, "5 seconds normal, then your HUD dies", GREEN);
            if (age == TEST_NORMAL) {
                fx(server, p.getUUID(), team(p), FX_VICTIM, SABOTAGE, FX_START, p.getX(), p.getY(), p.getZ(), JAM, q -> 1);
                cue(p, true, "ult_sabotage");
            }
            return false;
        });
    }

    /** Sounds of the bomb (Bomb), heard by everybody as they are. by: team that makes it, null the bomb itself. */
    static void sound(ServerLevel level, Vec3 at, String name, float volume, String by) {
        level.playSound(null, at.x, at.y, at.z, McvFog.sound(name), SoundSource.MASTER, volume, 1);
    }

    // ---------------------------------------------------------------- 4 lockdown

    private static int testLock, testLockUntil;
    private static boolean testLockVictim;
    /** Who locked the site of this round. Shutters: lockFx. */
    private static UUID locker;
    private static String lockTeam = "";
    /** When the shutters came down: a later start is only a resend (negative half width). */
    private static int lockSince;

    /** Asked by Bomb: no planting at this site (1 A, 2 B). */
    static boolean locked(int site) { return site > 0 && game("#ult_lock") == site; }

    private static void lockdown(ServerPlayer p, int site, boolean test) { lockdown(p, site, test, false); }

    private static void lockdown(ServerPlayer p, int site, boolean test, boolean victim) {
        lockSince = clock;
        if (test) {
            testLock = site;
            testLockUntil = clock + 300;
            testLockVictim = victim;
        } else {
            locker = p.getUUID();
            lockTeam = team(p);
            Loot.setScore("mcv.game", "#ult_lock", site);
        }
        announce(p, test, "SITE " + site(site) + " LOCKED DOWN", victim ? color(other(team(p))) : color(team(p)));
        cue(p, test, "ult_lockdown");
    }

    /** Removes the dummies of the revive test. */
    private static void dummies() {
        TEST_DUMMIES.entrySet().removeIf(d -> {
            if (clock < d.getValue()) return false;
            d.getKey().discard();
            return true;
        });
    }

    // ---------------------------------------------------------------- 5 EE1D: do not move

    private record Armed(int round, int left) {}

    private static final Map<UUID, Armed> ARMED = new HashMap<>();
    /** Seen through walls by the other team, until this clock. */
    private static final Map<UUID, Integer> MARKED = new HashMap<>();

    /** Where somebody has to stay. free: pushed, until this clock. air: falls or flies, counts again from the landing on. */
    private static final class Watch {
        Vec3 at;
        int free, slide; // slide: just landed, only counts if it leaves the ground
        boolean air, caught;
    }

    private static final class Scan {
        final UUID caller;
        final String team;
        final boolean test, victim;
        final int start = clock;
        final Map<UUID, Watch> watched = new HashMap<>();
        final Vec3 at;

        Scan(ServerPlayer p, boolean test, boolean victim) {
            caller = p.getUUID();
            team = Ultimate.team(p);
            this.test = test;
            this.victim = victim;
            at = p.position();
        }

        /** The living enemies. A test: the tester, if he plays the victim. */
        boolean hits(ServerPlayer p) {
            return test ? victim && p.getUUID().equals(caller) : alive(p) && !Ultimate.team(p).equals(team);
        }

        void fx(MinecraftServer server, int phase, Vec3 v, int a, int b) { Ultimate.fx(server, caller, team, role(test, victim), EE1D, phase, v.x, v.y, v.z, a, q -> b); }
    }

    private static Scan scan;

    private static int uses(ServerPlayer p) {
        Armed a = ARMED.get(p.getUUID());
        return a == null || a.round != game("#round") || !counts() || game("#state") > 3 ? 0 : a.left;
    }

    /** In the buy phase: costs all points, lasts for this round. */
    private static void arm(ServerPlayer p) {
        points(p, 0);
        Gold.earn(p, Gold.ULT);
        ARMED.put(p.getUUID(), new Armed(game("#round"), USES));
        own(p, NAMES[EE1D - 1] + " ARMED: hold the key for 1 second, " + USES + " times this round", GREEN);
        p.playNotifySound(McvFog.sound("ult_ready"), SoundSource.MASTER, 1, 1);
    }

    private static void startScan(ServerPlayer p, boolean test) { startScan(p, test, false); }

    /** The start tone is played by the clients (Fx). */
    private static void startScan(ServerPlayer p, boolean test, boolean victim) {
        scan = new Scan(p, test, victim);
        if (!test) collision(p.server, Team.CollisionRule.NEVER); // nobody can push others out of their place
        scan.fx(p.server, FX_START, scan.at, ALARM, FREEZE);
        for (ServerPlayer q : p.server.getPlayerList().getPlayers()) if (test ? q == p : Kills.sees(q)) {
            boolean hit = scan.hits(q);
            PacketDistributor.sendToPlayer(q, new Note(text(hit ? NAMES[EE1D - 1] + ": DON'T MOVE" : NAMES[EE1D - 1] + ": ENEMIES MUST STAND STILL", hit ? RED : COLORS[EE1D - 1]), 80, false, false));
            if (hit) Lobby.tell(q, Lobby.text((victim ? "An enemy" : p.getScoreboardName()) + " used " + NAMES[EE1D - 1] + ". Stand still for " + FREEZE / 20 + " seconds!", ChatFormatting.RED));
            PacketDistributor.sendToPlayer(q, new Freeze(ALARM, FREEZE, !hit));
        }
    }

    private static void collision(MinecraftServer server, Team.CollisionRule rule) {
        for (String name : List.of("mcv.ct", "mcv.t")) {
            var team = server.getScoreboard().getPlayerTeam(name);
            if (team == null) continue;
            if (rule != null) RULES.putIfAbsent(name, team.getCollisionRule());
            Team.CollisionRule to = rule != null ? rule : RULES.remove(name);
            if (to != null) team.setCollisionRule(to);
        }
    }

    /** What collision() has to put back. */
    private static final Map<String, Team.CollisionRule> RULES = new HashMap<>();

    private static void endScan(MinecraftServer server) {
        collision(server, null);
        boolean early = clock - scan.start < ALARM + FREEZE;
        if (early) for (ServerPlayer p : server.getPlayerList().getPlayers()) PacketDistributor.sendToPlayer(p, new Freeze(0, 0, true));
        scan.fx(server, FX_END, scan.at, 0, 0);
        scan = null;
    }

    private static void tickScan(MinecraftServer server) {
        int age = clock - scan.start;
        if (age < ALARM) return;
        if (age >= ALARM + FREEZE) {
            endScan(server);
            return;
        }
        boolean caught = false;
        for (ServerPlayer p : server.getPlayerList().getPlayers()) {
            if (!scan.hits(p)) {
                scan.watched.remove(p.getUUID());
                continue;
            }
            Watch w = scan.watched.get(p.getUUID());
            if (w == null) {
                scan.watched.put(p.getUUID(), w = new Watch());
                w.free = clock + 3 + Math.min(p.connection.latency() / 50, 6); // the last steps are still on their way to the server
                if (age > ALARM) { // brought back meanwhile
                    w.free += 20;
                    PacketDistributor.sendToPlayer(p, new Freeze(0, ALARM + FREEZE - age, false));
                }
            }
            if (w.caught) continue; // once is enough
            boolean floats = p.onClimbable() || p.isInWater();
            if (clock <= w.free || w.air || clock <= w.slide && p.onGround()) {
                boolean air = !p.onGround() && !floats && (w.air || w.at == null || clock <= w.free);
                if (w.air && !air) w.slide = clock + 4;
                w.air = air;
                w.at = p.position();
                continue;
            }
            if (floats && p.getY() < w.at.y) w.at = new Vec3(w.at.x, p.getY(), w.at.z); // sinks or slides down
            if (!moved(w.at, p.position())) continue;
            w.caught = true;
            caught = true;
            punish(p);
            scan.fx(server, FX_HIT, p.position(), p.getId(), 0);
        }
        if (caught) for (ServerPlayer q : server.getPlayerList().getPlayers()) if (scan.test ? scan.hits(q) : Kills.sees(q)) q.playNotifySound(McvFog.sound("ult_ee1d_fail"), SoundSource.MASTER, 1, 1);
    }

    /** Any step or jump, not the trembling of standing on an edge. */
    static boolean moved(Vec3 from, Vec3 to) { return from.distanceToSqr(to) > TOLERANCE * TOLERANCE; }

    private static void punish(ServerPlayer p) {
        MARKED.put(p.getUUID(), clock + SLOW);
        p.addEffect(new MobEffectInstance(MobEffects.MOVEMENT_SLOWDOWN, SLOW, SLOW_LEVEL - 1));
        p.connection.send(new ClientboundGameEventPacket(ClientboundGameEventPacket.GUARDIAN_ELDER_EFFECT, 0)); // the ghost on the screen, its sound is ult_ee1d_fail
        own(p, "YOU MOVED: slow and seen by the enemy", RED);
    }

    /** Damage pushes: where it ends counts from then on. */
    private static void pushed(Entity e) {
        Watch w = scan == null ? null : scan.watched.get(e.getUUID());
        if (w != null) w.free = Math.max(w.free, clock + 10);
    }

    // ---------------------------------------------------------------- map

    /** Playable area, x1 and z1 not included. sites: x, z, half width of A, then of B. heights: their ground. */
    private record Area(String key, int x0, int z0, int x1, int z1, int[] sites, int[] heights) {
        boolean has(int x, int z) { return x >= x0 && x < x1 && z >= z0 && z < z1; }
    }

    private static final int MARGIN = 40;

    /**
     * Of the current map, outside of a match also of the first placed one. "play_area" [x0, z0, x1, z1] of the map file (offsets), else
     * everything within MARGIN blocks around the spawns and sites. Null: no map.
     */
    private static Area area(MinecraftServer server) {
        String key = server.getCommandStorage().get(Maps.GAME).getString("map");
        JsonObject map = Maps.map(server, key);
        if (!Loot.matchRunning() && (bounds(map) == null || Maps.origin(server, key) == null)) for (JsonObject m : Maps.all(server))
            if (bounds(m) != null && Maps.origin(server, m.get("key").getAsString()) != null) {
                map = m;
                key = m.get("key").getAsString();
                break;
            }
        BlockPos o = Maps.origin(server, key);
        int[] b = bounds(map);
        if (b == null || o == null) return null;
        int[] sites = new int[6], heights = new int[2];
        for (int i = 0; i < 2; i++) {
            JsonArray s = map.getAsJsonObject("sites").getAsJsonArray(i == 0 ? "a" : "b");
            if (s == null) continue;
            sites[i * 3] = o.getX() + s.get(0).getAsInt();
            heights[i] = o.getY() + s.get(1).getAsInt();
            sites[i * 3 + 1] = o.getZ() + s.get(2).getAsInt();
            sites[i * 3 + 2] = s.get(3).getAsInt();
        }
        // ponytail: one byte per block in one packet (1 MiB at most), so a side ends at 1000. Two blocks per pixel if a map gets bigger
        return new Area(key, o.getX() + b[0], o.getZ() + b[1], o.getX() + Math.min(b[2], b[0] + 1000), o.getZ() + Math.min(b[3], b[1] + 1000), sites, heights);
    }

    /** x0, z0, x1, z1 of a map file. Null: not a map with bomb sites. */
    static int[] bounds(JsonObject map) {
        if (map == null || !map.has("sites") || !map.has("spawns")) return null;
        if (map.has("play_area")) {
            JsonArray a = map.getAsJsonArray("play_area");
            return new int[]{a.get(0).getAsInt(), a.get(1).getAsInt(), a.get(2).getAsInt(), a.get(3).getAsInt()};
        }
        int[] b = {Integer.MAX_VALUE, Integer.MAX_VALUE, Integer.MIN_VALUE, Integer.MIN_VALUE};
        for (JsonElement s : map.getAsJsonObject("sites").asMap().values()) around(b, s.getAsJsonArray());
        for (JsonElement team : map.getAsJsonObject("spawns").asMap().values()) for (JsonElement s : team.getAsJsonArray()) around(b, s.getAsJsonArray());
        if (b[0] > b[2]) return null;
        if (map.has("size")) {
            JsonArray size = map.getAsJsonArray("size");
            b = new int[]{Math.max(0, b[0]), Math.max(0, b[1]), Math.min(size.get(0).getAsInt(), b[2]), Math.min(size.get(2).getAsInt(), b[3])};
        }
        return b;
    }

    private static void around(int[] b, JsonArray at) {
        int x = at.get(0).getAsInt(), z = at.get(2).getAsInt();
        b[0] = Math.min(b[0], x - MARGIN);
        b[1] = Math.min(b[1], z - MARGIN);
        b[2] = Math.max(b[2], x + MARGIN);
        b[3] = Math.max(b[3], z + MARGIN);
    }

    /** Who has the map open: the ultimate, negative = only looks (/mcv ultimate map). */
    private static final Map<UUID, Integer> AIMING = new HashMap<>();
    /** Version of the picture each connection has. */
    private static final Map<ServerGamePacketListenerImpl, Integer> HAS = new HashMap<>();

    private static void openMap(ServerPlayer p, int kind) {
        Area a = area(p.server);
        if (a == null || p.level() != p.server.overworld()) {
            own(p, "No map is placed here", RED);
            return;
        }
        if (shot == null || !same(shot.area, a)) shot = new Shot(a); // test without a match
        AIMING.put(p.getUUID(), kind);
        picture(p);
        PacketDistributor.sendToPlayer(p, new Plan(Math.abs(kind), a.x0, a.z0, a.x1, a.z1, a.sites));
    }

    private static boolean same(Area a, Area b) { return a.key.equals(b.key) && a.x0 == b.x0 && a.z0 == b.z0 && a.x1 == b.x1 && a.z1 == b.z1; }

    private static void picture(ServerPlayer p) {
        if (Integer.valueOf(shot.version).equals(HAS.put(p.connection, shot.version))) return;
        PacketDistributor.sendToPlayer(p, new Picture(shot.area.x0, shot.area.z0, shot.w, shot.h, shot.colors.clone())); // in singleplayer the client gets this very array
    }

    private static void maps(MinecraftServer server) {
        if (server.getTickCount() % 5 != 0 || AIMING.isEmpty()) return;
        HAS.keySet().removeIf(c -> server.getPlayerList().getPlayer(c.player.getUUID()) == null || c.player.connection != c);
        AIMING.entrySet().removeIf(a -> {
            ServerPlayer p = server.getPlayerList().getPlayer(a.getKey());
            if (p == null) return true;
            if (a.getValue() > 0 && refuse(p) != null) { // died, round over, somebody else was faster
                PacketDistributor.sendToPlayer(p, Plan.SHUT);
                return true;
            }
            if (shot != null) picture(p);
            PacketDistributor.sendToPlayer(p, new Mates(server.getPlayerList().getPlayers().stream().filter(q -> q != p && p.getTeam() != null && q.getTeam() == p.getTeam() && alive(q))
                    .map(q -> new Mate(q.getScoreboardName(), (float) q.getX(), (float) q.getZ())).toList()));
            return false;
        });
    }

    /** The picture of the area, taken from the real chunks at the start of every match: the host may have built since. */
    private static final class Shot {
        final Area area;
        final int w, h;
        final byte[] colors;
        final int[] heights;
        final Deque<ChunkPos> todo = new ArrayDeque<>();
        final Map<ChunkPos, Integer> waiting = new HashMap<>(); // asked for in this tick
        int version = ++versions;

        Shot(Area a) {
            area = a;
            w = a.x1 - a.x0;
            h = a.z1 - a.z0;
            colors = new byte[w * h];
            heights = new int[w * h];
            for (int x = a.x0 >> 4; x <= a.x1 - 1 >> 4; x++) for (int z = a.z0 >> 4; z <= a.z1 - 1 >> 4; z++) todo.add(new ChunkPos(x, z));
        }
    }

    private static int versions, shotMatch;
    private static Shot shot;
    private static final TicketType<ChunkPos> SHOT_TICKET = TicketType.create("mcvfog_shot", Comparator.comparingLong(ChunkPos::toLong), 100);

    /** At most 3 chunks per tick, loaded in the background: about 15 s for the Duomo map, the first buy phase has 90. */
    private static void bake(MinecraftServer server) {
        if (counts() && shotMatch != game("#match")) {
            shotMatch = game("#match");
            Area a = area(server);
            shot = a == null ? null : new Shot(a);
        }
        if (shot == null || shot.todo.isEmpty() && shot.waiting.isEmpty()) return;
        var chunks = server.overworld().getChunkSource();
        int now = server.getTickCount();
        while (shot.waiting.size() < 12 && !shot.todo.isEmpty()) shot.waiting.put(shot.todo.poll(), now - 100);
        int done = 0;
        for (Iterator<Map.Entry<ChunkPos, Integer>> i = shot.waiting.entrySet().iterator(); i.hasNext() && done < 3; ) {
            var e = i.next();
            LevelChunk c = chunks.getChunkNow(e.getKey().x, e.getKey().z);
            if (c != null) {
                paint(shot, c);
                i.remove();
                done++;
            } else if (now - e.getValue() >= 100) {
                chunks.addRegionTicket(SHOT_TICKET, e.getKey(), 0, e.getKey());
                e.setValue(now);
            }
        }
        if (shot.todo.isEmpty() && shot.waiting.isEmpty()) {
            shade(shot);
            shot.version = ++versions;
        }
    }

    private static void paint(Shot s, LevelChunk c) {
        var at = new BlockPos.MutableBlockPos();
        for (int x = Math.max(s.area.x0, c.getPos().getMinBlockX()); x <= Math.min(s.area.x1 - 1, c.getPos().getMaxBlockX()); x++)
            for (int z = Math.max(s.area.z0, c.getPos().getMinBlockZ()); z <= Math.min(s.area.z1 - 1, c.getPos().getMaxBlockZ()); z++) {
                MapColor color = MapColor.NONE;
                at.set(x, c.getHeight(Heightmap.Types.WORLD_SURFACE, x, z), z);
                for (; at.getY() >= c.getMinBuildHeight(); at.move(0, -1, 0)) if ((color = c.getBlockState(at).getMapColor(c, at)) != MapColor.NONE) break;
                int i = (z - s.area.z0) * s.w + x - s.area.x0;
                s.heights[i] = at.getY();
                s.colors[i] = color.getPackedId(MapColor.Brightness.NORMAL);
            }
    }

    /** Like on a vanilla map: higher than the block in the north = light, lower = dark. */
    private static void shade(Shot s) {
        for (int i = s.w; i < s.colors.length; i++) {
            int d = s.heights[i] - s.heights[i - s.w], id = s.colors[i] & 0xFC;
            if (id != 0 && d != 0) s.colors[i] = (byte) (id | (d > 0 ? 2 : 0));
        }
    }

    // ---------------------------------------------------------------- commands, start and stop

    private interface Act { void run(ServerPlayer p); }

    private static int run(CommandContext<CommandSourceStack> ctx, Act act) throws CommandSyntaxException {
        ServerPlayer p = ctx.getSource().getPlayerOrException();
        TESTERS.add(p.getUUID());
        act.run(p);
        return 1;
    }

    /** Like Valorant: one point for planting, one for defusing (Bomb), one for every player at each round start (Maps.round). */
    static void bonus(ServerPlayer p) {
        // a new match whose points are not reset yet (round/start of round 1): the point would be lost, and the pick of the last match named
        if (on() && p.getTags().contains("mcv.player") && game("#match") == game("#ult_match") && !ready(p)) give(p, 1);
    }

    static void round(MinecraftServer server) { server.getPlayerList().getPlayers().forEach(Ultimate::bonus); }

    private static void give(ServerPlayer p, int n) {
        points(p, Math.min(cost(choice(p)), points(p) + n));
        own(p, NAMES[choice(p) - 1] + ": " + points(p) + " / " + cost(choice(p)) + " points", GREEN);
        if (ready(p)) nowReady(p);
    }

    /** Settings menu, Players page. */
    static void fill(ServerPlayer p) { give(p, 20); }

    /** /mcv ultimate ..., permission 2. Everything works alone and without a match. */
    static LiteralArgumentBuilder<CommandSourceStack> command() {
        var select = Commands.literal("select");
        var cost = Commands.literal("cost");
        for (int i = 1; i <= KEYS.length; i++) {
            int id = i;
            select.then(Commands.literal(KEYS[i - 1]).executes(ctx -> run(ctx, p -> {
                Loot.setScore("mcv.ult", p.getScoreboardName(), id); // on purpose also during a match
                own(p, "Ultimate: " + NAMES[id - 1], GREEN);
            })));
            cost.then(Commands.literal(KEYS[i - 1]).then(Commands.argument("points", IntegerArgumentType.integer(1, 20)).executes(ctx -> run(ctx, p -> {
                cost(id, IntegerArgumentType.getInteger(ctx, "points"));
                own(p, NAMES[id - 1] + " costs " + cost(id), GREEN);
            }))));
        }
        return Commands.literal("ultimate").requires(s -> s.hasPermission(2))
                .then(Commands.literal("give").executes(ctx -> run(ctx, p -> give(p, 20)))
                        .then(Commands.argument("points", IntegerArgumentType.integer(1, 20)).executes(ctx -> run(ctx, p -> give(p, IntegerArgumentType.getInteger(ctx, "points"))))))
                .then(select).then(cost)
                .then(Commands.literal("on").executes(ctx -> run(ctx, p -> { on(true); own(p, "Ultimates: on", GREEN); })))
                .then(Commands.literal("off").executes(ctx -> run(ctx, p -> { on(false); own(p, "Ultimates: off", RED); })))
                .then(Commands.literal("ready").executes(ctx -> run(ctx, p -> give(p, 20))))
                .then(Commands.literal("map").executes(ctx -> run(ctx, p -> openMap(p, -ARTILLERY))))
                .then(Commands.literal("pick").then(Commands.literal("start").executes(ctx -> UltimatePick.start(ctx.getSource().getServer())))) // round/start
                .then(Commands.literal("test").then(Commands.argument("what", StringArgumentType.word()).suggests((c, b) -> SharedSuggestionProvider.suggest(TESTS, b))
                        .executes(ctx -> run(ctx, p -> test(p, StringArgumentType.getString(ctx, "what"), false)))
                        .then(Commands.literal("victim").executes(ctx -> run(ctx, p -> test(p, StringArgumentType.getString(ctx, "what"), true))))));
    }

    private static final List<String> TESTS = java.util.stream.Stream.concat(Arrays.stream(KEYS), java.util.stream.Stream.of("hud", "pick")).toList();

    /** Like the real cast, as the caster or as the victim (an enemy of the caster). */
    private static void test(ServerPlayer p, String what, boolean victim) {
        if (Loot.matchRunning()) {
            own(p, "A match is running: use give and the key", RED);
            return;
        }
        if (casting(p)) return;
        if (victim && !what.equals("revive")) cue(p, true, "ult_alarm"); // revive victim: begin plays it
        switch (what) {
            case "artillery" -> {
                if (victim) callStrike(p, p.getX(), p.getZ(), true, true);
                else openMap(p, -ARTILLERY); // the same map as the real cast, costs nothing
            }
            case "revive" -> begin(p, REVIVE, true, true, 0, 0, victim);
            case "sabotage" -> {
                if (!victim) begin(p, SABOTAGE, true, true, 0, 0);
                else if (!TEST_JAM.containsKey(p.getUUID())) {
                    TEST_JAM.put(p.getUUID(), clock);
                    TopBar.TESTS.add(p.getUUID()); // a top bar to lose
                }
            }
            case "ee1d" -> {
                if (scan != null) own(p, "Already running", RED);
                else if (victim) startScan(p, true, true);
                else begin(p, EE1D, true, true, 0, 0);
            }
            case "lockdown" -> {
                Area a = area(p.server);
                if (a == null) own(p, "No map is placed here", RED);
                else if (!victim) openMap(p, -LOCKDOWN);
                else lockdown(p, nearest(a, p.position()), true, true);
            }
            case "pick" -> UltimatePick.test(p);
            case "hud" -> {
                TEST_HUD.put(p.getUUID(), clock);
                TopBar.TESTS.add(p.getUUID());
                own(p, "Head marks: ready in each colour, casting, active", GREEN);
            }
            default -> own(p, String.join(", ", TESTS), RED);
        }
    }

    /** Site 1 A or 2 B nearer to this place. */
    private static int nearest(Area a, Vec3 v) {
        return Math.hypot(a.sites[3] - v.x, a.sites[4] - v.z) < Math.hypot(a.sites[0] - v.x, a.sites[1] - v.z) && a.sites[5] > 0 ? 2 : 1;
    }

    /** Test of the head marks of the top bar: since this clock. Every fake head of the top bar test has the id of the tester. */
    private static final Map<UUID, Integer> TEST_HUD = new HashMap<>();
    private static final int HUD_STEP = 60;

    /** Ready in each colour, then casting, active, off. */
    static int testMark(int step) {
        return step < KEYS.length ? step + 1 + 8 * HEAD_READY : step == KEYS.length ? ARTILLERY + 8 * HEAD_CASTING : step == KEYS.length + 1 ? ARTILLERY + 8 * HEAD_ACTIVE : 0;
    }

    private static List<Head> testHud(ServerPlayer p) {
        int step = (clock - TEST_HUD.get(p.getUUID())) / HUD_STEP;
        if (step > KEYS.length + 2) {
            TEST_HUD.remove(p.getUUID());
            TopBar.TESTS.remove(p.getUUID());
            return List.of();
        }
        int mark = testMark(step);
        return mark == 0 ? List.of() : List.of(new Head(p.getUUID(), mark, 100));
    }

    /** Own objectives: load.mcfunction needs no line. */
    @SubscribeEvent
    public static void onStart(ServerStartedEvent e) {
        var board = e.getServer().getScoreboard();
        for (String name : new String[]{"mcv.ult", "mcv.ult_pts"})
            if (board.getObjective(name) == null) board.addObjective(name, ObjectiveCriteria.DUMMY, Component.literal(name), ObjectiveCriteria.RenderType.INTEGER, false, null);
    }

    /** Before the world is saved. */
    @SubscribeEvent
    public static void onStopping(net.neoforged.neoforge.event.server.ServerStoppingEvent e) { collision(e.getServer(), null); }

    @SubscribeEvent
    public static void onStop(ServerStoppedEvent e) {
        STRIKES.clear();
        CASTS.clear();
        ARMED.clear();
        MARKED.clear();
        scan = null;
        JAMMED.clear();
        JAMMER.clear();
        TEST_JAM.clear();
        TEST_DOWN.clear();
        TEST_HUD.clear();
        LOCK_SHOWN.clear();
        locker = null;
        TEST_DUMMIES.clear();
        TESTERS.clear();
        AIMING.clear();
        FRAGS.clear();
        DEAD.clear();
        SENT.clear();
        HAS.clear();
        shot = null;
        told = shotMatch = testLock = testLockUntil = clock = 0;
    }

    private Ultimate() {}
}
