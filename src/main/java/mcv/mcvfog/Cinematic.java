package mcv.mcvfog;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.mojang.brigadier.builder.LiteralArgumentBuilder;
import io.netty.buffer.ByteBuf;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.commands.Commands;
import mcv.mcvfog.mixin.ChunkMapAccess;
import net.minecraft.core.BlockPos;
import net.minecraft.core.particles.ParticleTypes;
import net.minecraft.network.chat.Component;
import net.minecraft.network.codec.ByteBufCodecs;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.network.protocol.game.ClientboundExplodePacket;
import net.minecraft.network.protocol.game.ClientboundForgetLevelChunkPacket;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ChunkTrackingView;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.level.TicketType;
import net.minecraft.sounds.SoundEvents;
import net.minecraft.tags.DamageTypeTags;
import net.minecraft.util.Mth;
import net.minecraft.world.damagesource.DamageSource;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.ClipContext;
import net.minecraft.world.level.Explosion;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.HitResult;
import net.minecraft.world.phys.Vec3;
import net.minecraft.world.phys.shapes.CollisionContext;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.neoforge.event.entity.player.PlayerEvent;
import net.neoforged.neoforge.event.server.ServerStoppedEvent;
import net.neoforged.neoforge.event.tick.ServerTickEvent;
import net.neoforged.neoforge.network.PacketDistributor;
import org.joml.Vector3f;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/**
 * The bomb timer is over: every camera flies to a spot in the air that sees the bomb, the bomb explodes, T wins.
 * State 3 stays, #timer runs on below 0 (mode/defuse/bomb_tick: blast and win). Everything here follows that clock, so a pause,
 * a stopped match or a restart needs no own rules. The bodies stay where they are, frozen. Camera, shake and sound: CinematicClient.
 * Skipped (Skip): the cameras go back at once, the clock jumps to the blast, one tick later to the win. Nothing of the datapack is left out.
 */
@EventBusSubscriber(modid = McvFog.MODID)
public final class Cinematic {
    /** Ticks after timer 0. The same numbers are in mode/defuse/bomb_tick. */
    static final int BLAST = 40, END = 110;
    /** Distance and height of the camera, best first. */
    private static final int[][] SPOTS = {{17, 11}, {15, 13}, {14, 9}, {11, 8}, {8, 6}, {5, 4}, {3, 3}};

    private static final Set<UUID> RIDERS = new HashSet<>();
    private static ServerLevel level;
    private static Vec3 bomb, spot;
    private static boolean on, skipped;
    private static ServerPlayer tester;     // /mcv cinematic bomb: the ride of one player without a match
    private static int testAge, waited = -1; // waited: ticks until the client has the chunks of a far site, -1: the ride runs

    /** blast, end: ticks from now (blast below 0: it was already). The same bomb again with blast 0: it explodes now.
     * end 0: the camera goes back at once; with blast 1 the explosion is still to come and only heard.
     * end -1: no ride, the client makes room for chunks up to "blast" chunks away. */
    record Ride(Vector3f bomb, Vector3f spot, int blast, int end) implements CustomPacketPayload {
        static final Type<Ride> TYPE = new Type<>(McvFog.id("ride"));
        static final StreamCodec<ByteBuf, Ride> CODEC = StreamCodec.composite(ByteBufCodecs.VECTOR3F, Ride::bomb, ByteBufCodecs.VECTOR3F, Ride::spot,
                ByteBufCodecs.VAR_INT, Ride::blast, ByteBufCodecs.VAR_INT, Ride::end, Ride::new);
        @Override public Type<Ride> type() { return TYPE; }
    }

    private static int age() { return tester != null ? testAge : -Loot.score("mcv.game", "#timer"); }

    /** The bomb is planted and its time is over: nobody can defuse or win any more. */
    static boolean over() { return Loot.matchRunning() && Loot.score("mcv.game", "#state") == 3 && Loot.score("mcv.game", "#timer") <= 0; }

    /** Only the bomb hurts now. */
    static boolean shields(ServerPlayer p, DamageSource source) {
        return on && RIDERS.contains(p.getUUID()) && !source.is(DamageTypeTags.BYPASSES_INVULNERABILITY)
                && !(source.is(DamageTypeTags.IS_EXPLOSION) && age() >= BLAST);
    }

    @SubscribeEvent
    public static void onTick(ServerTickEvent.Post e) { // after Bomb, before Hud
        film(e.getServer());
        watch(e.getServer()); // last: the cameras are back before the chunks go
    }

    private static void film(MinecraftServer server) {
        if (tester != null) tickTest();
        if (waited >= 0) return;
        if (!over() && tester == null) {
            bomb = null;
            skipped = false;
        } else if (bomb == null && Bomb.bomb != null && !Bomb.bomb.isRemoved()) {
            level = (ServerLevel) Bomb.bomb.level();
            bomb = Bomb.bomb.position();
            spot = spot();
        }
        boolean empty = tester == null && Loot.score("mcv.game", "#empty") > 0; // only watchers left: the clock stands still
        if (bomb == null || empty || Admin.paused() || age() >= END) {
            if (on) stop(server);
            return;
        }
        on = true;
        if (skipped) {
            if (age() < BLAST - 1) clock(BLAST - 1);
            else if (age() >= BLAST) clock(END - 1); // the dead of the blast are counted at the start of the next tick, before the win
        }
        for (ServerPlayer p : server.getPlayerList().getPlayers()) {
            if (!viewer(p) || p.level() != level) {
                if (RIDERS.remove(p.getUUID())) { // left the match
                    Skip.remove(p);
                    back(p);
                }
                continue;
            }
            boolean fresh = RIDERS.add(p.getUUID());
            if (fresh) Skip.add(p);
            if (!skipped && (fresh || age() == BLAST)) PacketDistributor.sendToPlayer(p, new Ride(bomb.toVector3f(), spot.toVector3f(), BLAST - age(), END - age()));
            if (tester == null && age() == BLAST && p.position().distanceToSqr(bomb) >= 64 * 64) boom(p); // the game tells only bodies near the bomb
            if (!p.isAlive()) p.deathTime = Math.min(p.deathTime, 10); // the client respawns after the ride; a removed body gets no particles
            else if (!p.isSpectator() && !McvFog.frozen(p)) Admin.freeze(p);
        }
        if (!skipped && !Skip.running()) Skip.start("bomb", riders(server), Cinematic::skip);
    }

    private static List<ServerPlayer> riders(MinecraftServer server) {
        return server.getPlayerList().getPlayers().stream().filter(p -> RIDERS.contains(p.getUUID())).toList();
    }

    /** Only the cameras: everybody stays frozen until the win, as without a skip. */
    private static void skip() {
        skipped = true;
        for (ServerPlayer p : riders(level.getServer())) PacketDistributor.sendToPlayer(p, new Ride(new Vector3f(), new Vector3f(), age() < BLAST ? 1 : 0, 0));
    }

    private static void clock(int age) { Loot.setScore("mcv.game", "#timer", -age); }

    private static void stop(MinecraftServer server) {
        on = false;
        Skip.stop();
        riders(server).forEach(Cinematic::back);
        RIDERS.clear();
    }

    private static void back(ServerPlayer p) {
        PacketDistributor.sendToPlayer(p, new Ride(new Vector3f(), new Vector3f(), 0, 0));
        // after a test: the host froze everybody, or a gun game has begun
        boolean stay = Admin.paused() || Loot.score("mcv.game", "#freeze") == 1 || Loot.score("mcv.game", "#state") == 1 && Loot.score("mcv.game", "#ladder") == 1;
        if (!stay) Admin.unfreeze(p);
    }

    /** In the air with a free view of the bomb. In a small room: above the bomb, below the ceiling. */
    private static Vec3 spot() {
        Vec3 to = bomb.add(0, 0.6, 0);
        for (int[] s : SPOTS) for (int i = 0; i < 16; i++) {
            Vec3 at = bomb.add(Math.cos(i * Math.PI / 8) * s[0], s[1], Math.sin(i * Math.PI / 8) * s[0]);
            if (level.isLoaded(BlockPos.containing(at)) && level.noCollision(AABB.ofSize(at, 1.5, 1.5, 1.5)) && view(at, to).getType() == HitResult.Type.MISS) return at;
        }
        return to.lerp(view(to, to.add(0.5, 10, 0.5)).getLocation(), 0.8);
    }

    private static BlockHitResult view(Vec3 from, Vec3 to) {
        return level.clip(new ClipContext(from, to, ClipContext.Block.VISUAL, ClipContext.Fluid.NONE, CollisionContext.empty()));
    }

    // ---------------------------------------------------------------- chunks around the bomb

    /** Chunks around the bomb that everybody gets from the plant on, ring by ring: all at once is a hitch for the host. GROW: ticks per ring. */
    private static final int AROUND = 8, GROW = 10;
    /** Chunks from the body for which the client makes room. A bomb further away: the camera stops on the way (CinematicClient). */
    private static final int ROOMY = 48;
    private static final TicketType<String> SIGHT = TicketType.create("mcvfog_bomb", Comparator.<String>naturalOrder());

    private static ServerLevel siteLevel;
    private static ChunkPos site;                                   // null: no bomb
    private static int siteAge;
    private static final Set<ChunkPos> CHUNKS = new HashSet<>();    // the rings so far
    private static final Map<UUID, Seen> SEEN = new HashMap<>();

    /** The chunks of one player, good until the body enters another chunk or a ring is added. */
    private record Seen(ChunkPos body, int distance, int count, Intro.Sight sight) {}

    private static void watch(MinecraftServer server) {
        Entity c4 = Bomb.bomb;
        boolean match = Loot.matchRunning() && Loot.score("mcv.game", "#state") == 3;
        ChunkPos now = tester != null ? new ChunkPos(BlockPos.containing(bomb)) : !match ? null : c4 != null && !c4.isRemoved() ? c4.chunkPosition() : site;
        if (site != null && !site.equals(now)) {
            ServerLevel old = siteLevel;
            site = null;
            for (ServerPlayer p : old.players()) {
                if (!p.isAlive() && p.getChunkTrackingView() instanceof Intro.Sight) { // the game does not tell the dead which chunks go: they would stay in the picture
                    var stay = ChunkTrackingView.of(p.chunkPosition(), p.server.getPlayerList().getViewDistance());
                    for (ChunkPos c : CHUNKS) if (!stay.contains(c)) p.connection.send(new ClientboundForgetLevelChunkPacket(c));
                }
                chunks(p);
            }
            for (ChunkPos c : CHUNKS) old.getChunkSource().removeRegionTicket(SIGHT, c, 1, "bomb");
            CHUNKS.clear();
            SEEN.clear();
            siteAge = 0;
        }
        if (now == null) return;
        if (site == null) {
            site = now;
            siteLevel = tester != null ? level : (ServerLevel) c4.level();
        }
        if (siteAge <= AROUND * GROW && siteAge++ % GROW == 0) {
            int ring = (siteAge - 1) / GROW;
            ChunkPos.rangeClosed(site, ring).filter(c -> c.distanceSquared(site) <= ring * (ring + 1)).filter(CHUNKS::add)
                    .forEach(c -> siteLevel.getChunkSource().addRegionTicket(SIGHT, c, 1, "bomb")); // 1: loaded and ready to be sent
        }
        for (ServerPlayer p : siteLevel.players()) chunks(p); // the game asks only when the body enters another chunk
    }

    private static void chunks(ServerPlayer p) { ((ChunkMapAccess) p.serverLevel().getChunkSource().chunkMap).mcvfog$update(p); }

    private static boolean viewer(ServerPlayer p) { return tester != null ? p == tester : Kills.sees(p); }

    /** For ChunkSightMixin: the chunks around the body and those around the bomb. Null: only those around the body, as always. */
    public static Intro.Sight sight(ServerPlayer p, ServerLevel in) {
        ChunkPos body = p.chunkPosition();
        if (site == null || in != siteLevel || !viewer(p) || body.getChessboardDistance(site) > ROOMY - AROUND) return null;
        int distance = Mth.clamp(p.requestedViewDistance(), 2, p.server.getPlayerList().getViewDistance());
        Seen s = SEEN.get(p.getUUID());
        if (s == null || !s.body.equals(body) || s.distance != distance || s.count != CHUNKS.size()) {
            Set<ChunkPos> all = new HashSet<>(CHUNKS);
            ChunkTrackingView.of(body, distance).forEach(all::add);
            SEEN.put(p.getUUID(), s = new Seen(body, distance, CHUNKS.size(), new Intro.Sight(body, all)));
        }
        return s.sight;
    }

    /** For ChunkSightMixin: before the first chunk far away. */
    public static void room(ServerPlayer p) { PacketDistributor.sendToPlayer(p, new Ride(new Vector3f(), new Vector3f(), ROOMY, -1)); }

    /** This client has got all chunks around the bomb. */
    private static boolean sees(ServerPlayer p) {
        return site != null && siteAge > AROUND * GROW && CHUNKS.stream().allMatch(c -> p.getChunkTrackingView().contains(c)
                && level.getChunkSource().chunkMap.getChunkToSend(c.toLong()) != null && !p.connection.chunkSender.isPending(c.toLong()));
    }

    // ---------------------------------------------------------------- test

    private static final int LOAD = 300;                            // longest wait of a test for the chunks
    /** The C4 on the ground as in bomb/planted. Also the one that a far client draws itself. */
    static final String C4 = "item:{id:\"mcvfog:c4\",count:1},item_display:\"ground\",transformation:{left_rotation:[0f,0f,0f,1f],right_rotation:[0f,0f,0f,1f],scale:[1.2f,1.2f,1.2f],translation:[0f,0.22f,0f]}";

    /** Keeps a bomb site loaded for the wait, the ride and the 15 s of smoke after it, then runs out by itself. */
    private static final TicketType<String> TICKET = TicketType.create("mcvfog_cinetest", Comparator.<String>naturalOrder(), 750);

    /** /mcv cinematic bomb [a|b]: the ride of the caller, the bomb at the caller's feet or at a site of the placed map. The body stays where it is. */
    static LiteralArgumentBuilder<CommandSourceStack> command() {
        var bomb = Commands.literal("bomb").executes(ctx -> test(ctx.getSource(), null));
        for (String site : List.of("a", "b")) bomb.then(Commands.literal(site).executes(ctx -> test(ctx.getSource(), site)));
        return bomb;
    }

    private static int test(CommandSourceStack source, String site) throws com.mojang.brigadier.exceptions.CommandSyntaxException {
        ServerPlayer p = source.getPlayerOrException();
        String no = null;
        if (busy(p)) no = "Not now: a match or a test is running, or you are dead";
        else if (site == null) test(p);
        else if (p.level() != p.server.overworld()) no = "The map is in the overworld, go there first";
        else {
            Vec3 at = site(p.server, site);
            if (at == null) no = "No placed map has a bomb site " + site.toUpperCase();
            else test(p, at);
        }
        if (no == null) return 1;
        source.sendFailure(Component.literal(no));
        return 0;
    }

    /** Ground next to the middle of the site (that may be a statue), its chunks loaded. The current map, else the first placed one. Null: none. */
    private static Vec3 site(MinecraftServer server, String site) {
        List<JsonObject> maps = new ArrayList<>(Maps.all(server));
        JsonObject current = Maps.map(server, server.getCommandStorage().get(Maps.GAME).getString("map"));
        if (current != null) maps.addFirst(current);
        for (JsonObject map : maps) {
            BlockPos o = Maps.origin(server, map.get("key").getAsString());
            if (o == null || !map.has("sites") || !map.getAsJsonObject("sites").has(site)) continue;
            JsonArray a = map.getAsJsonObject("sites").getAsJsonArray(site);
            BlockPos middle = o.offset(a.get(0).getAsInt(), a.get(1).getAsInt(), a.get(2).getAsInt());
            ServerLevel world = server.overworld();
            ChunkPos c = new ChunkPos(middle);
            world.getChunkSource().addRegionTicket(TICKET, c, 3, "bomb");
            ChunkPos.rangeClosed(c, 2).forEach(n -> world.getChunk(n.x, n.z)); // now, the spot of the camera is searched at once
            return BlockPos.findClosestMatch(middle, a.get(3).getAsInt(), 3, at -> {
                AABB body = AABB.ofSize(at.getBottomCenter().add(0, 0.95, 0), 0.6, 1.8, 0.6);
                return world.noCollision(body) && !world.noCollision(body.move(0, -0.2, 0));
            }).orElse(middle).getBottomCenter();
        }
        return null;
    }

    private static boolean busy(ServerPlayer p) { return Loot.matchRunning() || tester != null || Intro.on() || PassFilm.on() || !p.isAlive(); }

    /** The ride with the bomb at the feet of this player, with the skip vote. Nobody is hurt, no match needed. False: a match or a test runs. */
    static boolean test(ServerPlayer p) { return test(p, p.position()); }

    private static boolean test(ServerPlayer p, Vec3 at) {
        if (busy(p)) return false;
        level = p.serverLevel();
        bomb = at;
        spot = spot();
        skipped = false;
        testAge = -1;
        tester = p;
        waited = p.position().distanceToSqr(at) > 48 * 48 ? 0 : -1;
        if (waited == 0) p.displayClientMessage(Component.literal("Loading the bomb site..."), true);
        command("summon minecraft:item_display ~ ~ ~ {Tags:[\"mcv.cinetest\"]," + C4 + "}");
        return true;
    }

    static boolean testing() { return tester != null; }

    private static void tickTest() {
        if (waited >= 0 && (++waited > LOAD || sees(tester))) waited = -1;
        boolean end = (waited >= 0 ? testAge : ++testAge) >= END || skipped || Loot.matchRunning() || tester.isRemoved() || tester.level() != level;
        if (end || testAge == BLAST) command("kill @e[type=item_display,tag=mcv.cinetest]");
        if (end) {
            tester = null;
            bomb = null;
            skipped = false;
            waited = -1;
        } else if (testAge == BLAST) {
            // Only the picture of c4/explode: its creepers would hurt everything around. Age 12: the aftermath without its two more creepers.
            boom(tester);
            command("particle minecraft:flash ~ ~2 ~ 0 0 0 0 4 force");
            command("particle explosiveenhancement:fireball ~ ~2 ~ 40 0 0 1 0 force");
            command("particle explosiveenhancement:blastwave ~ ~0.5 ~ 80 0 0 1 0 force");
            command("summon minecraft:marker ~ ~ ~ {Tags:[\"mcv.c4fx\",\"mcv.cinetest\"]}");
            command("scoreboard players set @e[type=marker,tag=mcv.cinetest] mcv.c4age 12");
        }
    }

    /** The picture of an explosion (Explosive Enhancement draws it), without damage. */
    private static void boom(ServerPlayer p) {
        p.connection.send(new ClientboundExplodePacket(bomb.x, bomb.y, bomb.z, 8, List.of(), null, Explosion.BlockInteraction.KEEP,
                ParticleTypes.EXPLOSION, ParticleTypes.EXPLOSION_EMITTER, SoundEvents.GENERIC_EXPLODE));
    }

    private static void command(String line) {
        var server = level.getServer();
        server.getCommands().performPrefixedCommand(server.createCommandSourceStack().withLevel(level).withPosition(bomb).withSuppressedOutput(), line);
    }

    /** Who comes back during the ride gets it again. */
    @SubscribeEvent
    public static void onLeave(PlayerEvent.PlayerLoggedOutEvent e) { RIDERS.remove(e.getEntity().getUUID()); }

    @SubscribeEvent
    public static void onStop(ServerStoppedEvent e) {
        on = skipped = false;
        RIDERS.clear();
        tester = null;
        bomb = null;
        waited = -1;
        level = siteLevel = null;
        site = null;
        siteAge = 0;
        CHUNKS.clear();
        SEEN.clear();
    }

    private Cinematic() {}
}
