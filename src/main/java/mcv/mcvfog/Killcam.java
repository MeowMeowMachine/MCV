package mcv.mcvfog;

import io.netty.buffer.ByteBuf;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.commands.Commands;
import net.minecraft.commands.arguments.EntityArgument;
import net.minecraft.core.UUIDUtil;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.VarInt;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.ComponentSerialization;
import net.minecraft.network.codec.ByteBufCodecs;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.util.Mth;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EquipmentSlot;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.portal.DimensionTransition;
import net.minecraft.world.phys.Vec3;
import net.neoforged.bus.api.EventPriority;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.ModList;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.neoforge.event.RegisterCommandsEvent;
import net.neoforged.neoforge.event.entity.EntityJoinLevelEvent;
import net.neoforged.neoforge.event.entity.living.LivingDeathEvent;
import net.neoforged.neoforge.event.entity.player.PlayerRespawnPositionEvent;
import net.neoforged.neoforge.event.server.ServerStoppedEvent;
import net.neoforged.neoforge.event.tick.ServerTickEvent;
import net.neoforged.neoforge.network.PacketDistributor;
import net.neoforged.neoforge.network.registration.PayloadRegistrar;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * Killcam: who dies in a match sees the last 5 s again through the eyes of the killer.
 *
 * 1. The server keeps the last 100 ticks of every living player (Ring of Moment: place, view, pose, aim, held item) and every bullet fired.
 * 2. A kill cuts a Tape out of it: the killer, the victim and up to 14 others who were in view distance of the killer. One payload, about 2 KB per player.
 * 3. It is sent DELAY ticks after the death, so a death that ends the round never starts one.
 * 4. The client (KillcamClient) plays the tape alone: camera at the eye of the killer, client-only doubles for everybody else, the shots with the sounds
 *    of the guns. The live players, bodies and bullets are hidden meanwhile. Blocks are as they are now, not as they were.
 * 5. Death, respawn, spectator and Revive go on underneath, nothing waits for the killcam. Only the new body stands at the place of the death at once
 *    (onPlace): from the spawn of the world the client would lose the blocks here. Modes with respawn get the last SHORT ticks, over before the respawn.
 * 6. The server only says stop: round over, new round, match over, the victim plays again, a cinematic begins (see ended). Skip (F) is up to the client, it only tells the server that it is done.
 * 7. None for: no killer (fall, bomb, zone), own grenade, an AFK double as killer (nobody looks through its eyes), Artillery Strike (its caller looks
 *    at a map), a killer who was himself dead for more than a second. Grenade and molotov: the last 5 s of the thrower.
 * 8. Off: score Killcam mcv.config = 0. Test: /mcv killcam test [player]. Check without a game: KillcamCheck.
 */
@EventBusSubscriber(modid = McvFog.MODID)
public final class Killcam {
    // Values to tune. Times in ticks.
    static final int LENGTH = 100, SHORT = 46, LEAST = 20;          // whole tape, in modes with respawn, shorter than this: no killcam
    static final int TAIL = 10, SHORT_TAIL = 6;                     // after the death: the victim falls
    static final int DELAY = 3;                                     // from the death to the start
    static final int TRACKS = 16, SHOTS = 400, ITEMS = 120, BODIES = 200;         // most players, bullets and different items of a tape
    private static final double JUMP = 8;                           // further in one tick: teleported, the tape begins after it

    // ---------------------------------------------------------------- tape

    static final int SPRINT = 1, SWING = 2, DEAD = 4;

    /** One tick of one player. pose: number of net.minecraft.world.entity.Pose, aim: 0 to 1, item: place in the list of items. */
    record Frame(double x, double y, double z, float yaw, float pitch, float eye, int pose, int flags, float aim, int item) {
        boolean is(int flag) { return (flags & flag) != 0; }
        Vec3 pos() { return new Vec3(x, y, z); }
        Frame item(int i) { return new Frame(x, y, z, yaw, pitch, eye, pose, flags, aim, i); }
    }

    /** A bullet: tick and track it belongs to, direction. It starts at the eye of the track. */
    record Shot(int tick, int track, float yaw, float pitch, boolean silent) {}

    /** frames[track][tick], null = not there. Track 0 is the killer, 1 the victim. */
    record Tape(int length, Frame[][] frames, List<Shot> shots) {
        private static final double GRID = 64; // steps per block, a short reaches 512 blocks around the killer

        static final StreamCodec<ByteBuf, Tape> CODEC = StreamCodec.of(Tape::write, Tape::read);

        private static void write(ByteBuf b, Tape t) {
            b.writeByte(t.length);
            b.writeByte(t.frames.length);
            Frame base = t.frames[0][t.length - 1];
            b.writeDouble(base.x).writeDouble(base.y).writeDouble(base.z);
            for (Frame[] track : t.frames) for (Frame f : track) {
                b.writeByte(f == null ? 255 : f.pose);
                if (f == null) continue;
                b.writeByte(f.flags);
                b.writeShort(near(f.x - base.x)).writeShort(near(f.y - base.y)).writeShort(near(f.z - base.z));
                b.writeShort(turn(f.yaw)).writeShort(turn(f.pitch));
                b.writeByte(Math.round(f.eye * 100)).writeByte(Math.round(f.aim * 100)).writeByte(f.item);
            }
            b.writeShort(t.shots.size());
            for (Shot s : t.shots) b.writeByte(s.tick).writeByte(s.track | (s.silent ? 128 : 0)).writeShort(turn(s.yaw)).writeShort(turn(s.pitch));
        }

        private static Tape read(ByteBuf b) {
            int length = b.readUnsignedByte(), n = b.readUnsignedByte();
            double x = b.readDouble(), y = b.readDouble(), z = b.readDouble();
            Frame[][] frames = new Frame[n][length];
            for (Frame[] track : frames) for (int i = 0; i < length; i++) {
                int pose = b.readUnsignedByte();
                if (pose == 255) continue;
                int flags = b.readUnsignedByte();
                track[i] = new Frame(x + b.readShort() / GRID, y + b.readShort() / GRID, z + b.readShort() / GRID, angle(b.readShort()), angle(b.readShort()),
                        b.readUnsignedByte() / 100F, pose, flags, b.readUnsignedByte() / 100F, b.readUnsignedByte());
            }
            List<Shot> shots = new ArrayList<>();
            for (int i = b.readUnsignedShort(); i > 0; i--) {
                int tick = b.readUnsignedByte(), track = b.readUnsignedByte();
                shots.add(new Shot(tick, track & 127, angle(b.readShort()), angle(b.readShort()), track > 127));
            }
            return new Tape(length, frames, shots);
        }

        private static int near(double d) { return Mth.clamp((int) Math.round(d * GRID), Short.MIN_VALUE, Short.MAX_VALUE); }
        private static int turn(float degrees) { return Math.round(Mth.wrapDegrees(degrees) / 360 * 65536); } // 180 becomes -180
        private static float angle(short s) { return s * 360F / 65536; }
    }

    /** Between two ticks. */
    static Frame between(Frame a, Frame b, float t) {
        return new Frame(Mth.lerp(t, a.x, b.x), Mth.lerp(t, a.y, b.y), Mth.lerp(t, a.z, b.z), Mth.rotLerp(t, a.yaw, b.yaw), Mth.lerp(t, a.pitch, b.pitch),
                Mth.lerp(t, a.eye, b.eye), b.pose, b.flags, Mth.lerp(t, a.aim, b.aim), b.item);
    }

    /** The server gets the moves of a player unevenly (none in one tick, two in the next): the camera would stutter. Crouching slides like in the game. */
    static Frame[] smooth(Frame[] in) {
        Frame[] out = new Frame[in.length];
        float eye = in[0].eye;
        for (int i = 0; i < in.length; i++) {
            Frame a = in[Math.max(0, i - 1)], b = in[i], c = in[Math.min(in.length - 1, i + 1)], mid = between(a, c, 0.5F), m = between(b, mid, 0.5F);
            eye += (b.eye - eye) * 0.5F;
            out[i] = new Frame(m.x, m.y, m.z, m.yaw, m.pitch, eye, b.pose, b.flags, b.aim, b.item);
        }
        return out;
    }

    /** First tick the killer can be shown without a break, -1: not enough of him. Fills the end when he died right before his victim. */
    static int start(Frame[] killer, int longest) {
        int n = killer.length, last = n - 1;
        while (last >= 0 && killer[last] == null) last--;
        if (last < 0 || n - 1 - last > 20) return -1;
        for (int i = last + 1; i < n; i++) killer[i] = killer[last];
        int first = last;
        while (first > 0 && n - first < longest && killer[first - 1] != null && !killer[first - 1].is(DEAD)
                && killer[first - 1].pos().distanceToSqr(killer[first].pos()) < JUMP * JUMP) first--;
        return n - first < LEAST ? -1 : first;
    }

    // ---------------------------------------------------------------- recorder

    /** The last LENGTH ticks, older ones are overwritten. */
    static final class Ring<T> {
        private final Object[] values = new Object[LENGTH];
        private final int[] ticks = new int[LENGTH];

        void put(int tick, T value) {
            values[Math.floorMod(tick, LENGTH)] = value;
            ticks[Math.floorMod(tick, LENGTH)] = tick;
        }

        /** null: nothing was written in that tick, or it is too long ago. */
        @SuppressWarnings("unchecked")
        T get(int tick) {
            int i = Math.floorMod(tick, LENGTH);
            return ticks[i] == tick ? (T) values[i] : null;
        }
    }

    private record Moment(Frame frame, ItemStack held, int slot) {}

    private record Bullet(int tick, UUID by, float yaw, float pitch, boolean silent) {}

    private static final Map<UUID, Ring<Moment>> RINGS = new HashMap<>();
    private static final ArrayDeque<Bullet> BULLETS = new ArrayDeque<>();

    private static boolean enabled() { return Loot.score("mcv.config", "Killcam", 1) == 1; }

    private static void record(ServerPlayer p, boolean dead) {
        int now = p.server.getTickCount(), slot = p.getInventory().selected;
        Ring<Moment> ring = RINGS.computeIfAbsent(p.getUUID(), u -> new Ring<>());
        Moment old = ring.get(now - 1);
        ItemStack held = p.getMainHandItem();
        // a gun changes with every shot (ammunition): the same gun in the same slot is kept, not copied
        boolean same = old != null && old.slot == slot && ItemStack.isSameItem(old.held, held) && (old.held.isEmpty() || gun(old.held).equals(gun(held)));
        int flags = (p.isSprinting() ? SPRINT : 0) | (p.swinging && p.swingTime <= 0 ? SWING : 0) | (dead ? DEAD : 0);
        ring.put(now, new Moment(new Frame(p.getX(), p.getY(), p.getZ(), p.getYRot(), p.getXRot(), p.getEyeHeight(), p.getPose().ordinal(), flags,
                ModList.get().isLoaded("tacz") ? Guns.aim(p) : 0, 0), same ? old.held : held.copy(), slot));
    }

    /** What a gun is, with attachments, without what changes while shooting. */
    private static CompoundTag gun(ItemStack s) {
        CompoundTag d = Kit.data(s).copy();
        for (String k : List.of("GunCurrentAmmoCount", "HasBulletInBarrel", "HeatAmount", "OverHeated", "DummyAmmo", "GunLevelExp")) d.remove(k);
        return d;
    }

    @SubscribeEvent
    public static void onBullet(EntityJoinLevelEvent e) {
        if (!e.getLevel().isClientSide && ModList.get().isLoaded("tacz") && Guns.bullet(e.getEntity()) instanceof Bullet b) BULLETS.add(b);
    }

    /** Cuts the tape. killer and victim may be the same player (test). null: not enough of the killer. */
    private static Replay cut(ServerPlayer killer, ServerPlayer victim, int longest, int tail, Component name, ItemStack weapon, int dist, int hp) {
        int now = killer.server.getTickCount();
        Frame[] eyes = frames(killer.getUUID(), now);
        int first = start(eyes, longest);
        if (first < 0) return null;
        List<ServerPlayer> who = new ArrayList<>(List.of(killer, victim));
        double view = Math.pow(killer.server.getPlayerList().getViewDistance() * 16, 2);
        Map<ServerPlayer, Double> near = new HashMap<>();
        for (ServerPlayer p : killer.server.getPlayerList().getPlayers()) {
            if (p == killer || p == victim || p.level() != victim.level()) continue;
            Frame[] f = frames(p.getUUID(), now);
            double least = Double.MAX_VALUE;
            for (int i = first; i < LENGTH; i++) if (f[i] != null) least = Math.min(least, f[i].pos().distanceToSqr(eyes[i].pos()));
            if (least < view) near.put(p, least);
        }
        near.keySet().stream().sorted(Comparator.comparing(near::get)).limit(TRACKS - 2).forEach(who::add);

        List<ItemStack> items = new ArrayList<>();
        List<Actor> actors = new ArrayList<>();
        Frame[][] frames = new Frame[who.size()][LENGTH - first];
        for (int t = 0; t < who.size(); t++) {
            ServerPlayer p = who.get(t);
            Ring<Moment> ring = RINGS.get(p.getUUID());
            for (int i = first; i < LENGTH; i++) {
                Moment m = ring == null ? null : ring.get(now - LENGTH + 1 + i);
                if (m == null) frames[t][i - first] = t == 0 ? frames[t][i - first - 1] : null; // the killer has no gaps, see start
                else frames[t][i - first] = m.frame.item(index(items, m.held));
            }
            List<ItemStack> armor = new ArrayList<>();
            for (EquipmentSlot s : ARMOR) armor.add(p.getItemBySlot(s).copy());
            actors.add(new Actor(p.getUUID(), p.getScoreboardName(), armor));
        }
        List<Shot> shots = new ArrayList<>();
        for (Bullet b : BULLETS) {
            int tick = b.tick - (now - LENGTH + 1) - first;
            for (int t = 0; t < who.size() && tick >= 0 && shots.size() < SHOTS; t++)
                if (who.get(t).getUUID().equals(b.by) && frames[t][tick] != null) {
                    shots.add(new Shot(tick, t, b.yaw, b.pitch, b.silent));
                    break;
                }
        }
        // bodies that lay there before: the client does not know how old they are
        List<Integer> bodies = new ArrayList<>();
        for (Entity e : victim.serverLevel().getAllEntities()) if (corpse(e) && e.tickCount > LENGTH - first && bodies.size() < BODIES) bodies.add(e.getId());
        return new Replay(name, weapon, dist, hp, tail, actors, items, bodies, new Tape(LENGTH - first, frames, shots));
    }

    static boolean corpse(Entity e) { return BuiltInRegistries.ENTITY_TYPE.getKey(e.getType()).getNamespace().equals("corpse"); }

    static final EquipmentSlot[] ARMOR = {EquipmentSlot.HEAD, EquipmentSlot.CHEST, EquipmentSlot.LEGS, EquipmentSlot.FEET};

    private static Frame[] frames(UUID id, int now) {
        Frame[] f = new Frame[LENGTH];
        Ring<Moment> ring = RINGS.get(id);
        for (int i = 0; ring != null && i < LENGTH; i++) if (ring.get(now - LENGTH + 1 + i) instanceof Moment m) f[i] = m.frame;
        return f;
    }

    /** Same copy, same place. Full: the first one. */
    private static int index(List<ItemStack> items, ItemStack s) {
        for (int i = items.size() - 1; i >= 0; i--) if (items.get(i) == s) return i;
        if (items.size() >= ITEMS) return 0;
        items.add(s);
        return items.size() - 1;
    }

    // ---------------------------------------------------------------- payload

    record Actor(UUID id, String name, List<ItemStack> armor) {
        static final StreamCodec<RegistryFriendlyByteBuf, Actor> CODEC = StreamCodec.composite(UUIDUtil.STREAM_CODEC, Actor::id,
                ByteBufCodecs.STRING_UTF8, Actor::name, ItemStack.OPTIONAL_STREAM_CODEC.apply(ByteBufCodecs.list(4)), Actor::armor, Actor::new);
    }

    /** name: killer with the color of the team. hp: percent left, -1 = dead. bodies: ids of the corpses that are older than the tape. tape null: stop. */
    record Replay(Component name, ItemStack weapon, int dist, int hp, int tail, List<Actor> actors, List<ItemStack> items, List<Integer> bodies, Tape tape) implements CustomPacketPayload {
        static final Replay STOP = new Replay(Component.empty(), ItemStack.EMPTY, 0, 0, 0, List.of(), List.of(), List.of(), null);
        static final Type<Replay> TYPE = new Type<>(McvFog.id("killcam"));
        private static final StreamCodec<RegistryFriendlyByteBuf, List<ItemStack>> STACKS = ItemStack.OPTIONAL_STREAM_CODEC.apply(ByteBufCodecs.list(ITEMS));
        private static final StreamCodec<ByteBuf, List<Integer>> IDS = ByteBufCodecs.VAR_INT.apply(ByteBufCodecs.list(BODIES));
        private static final StreamCodec<RegistryFriendlyByteBuf, List<Actor>> ACTORS = Actor.CODEC.apply(ByteBufCodecs.list(TRACKS));
        static final StreamCodec<RegistryFriendlyByteBuf, Replay> CODEC = StreamCodec.of((b, r) -> {
            b.writeBoolean(r.tape != null);
            if (r.tape == null) return;
            ComponentSerialization.TRUSTED_STREAM_CODEC.encode(b, r.name);
            ItemStack.OPTIONAL_STREAM_CODEC.encode(b, r.weapon);
            VarInt.write(b, r.dist);
            b.writeByte(r.hp);
            b.writeByte(r.tail);
            ACTORS.encode(b, r.actors);
            STACKS.encode(b, r.items);
            IDS.encode(b, r.bodies);
            Tape.CODEC.encode(b, r.tape);
        }, b -> !b.readBoolean() ? STOP : new Replay(ComponentSerialization.TRUSTED_STREAM_CODEC.decode(b), ItemStack.OPTIONAL_STREAM_CODEC.decode(b), VarInt.read(b),
                b.readByte(), b.readByte(), ACTORS.decode(b), STACKS.decode(b), IDS.decode(b), Tape.CODEC.decode(b)));

        @Override public Type<Replay> type() { return TYPE; }
    }

    /** To the server: skipped or over. */
    record Done() implements CustomPacketPayload {
        static final Done INSTANCE = new Done();
        static final Type<Done> TYPE = new Type<>(McvFog.id("killcam_done"));
        static final StreamCodec<ByteBuf, Done> CODEC = StreamCodec.unit(INSTANCE);

        @Override public Type<Done> type() { return TYPE; }
    }

    private static boolean wired; // false: McvFog does not register the payload, nothing can be sent

    static void register(PayloadRegistrar r) {
        r.playToClient(Replay.TYPE, Replay.CODEC, (p, ctx) -> ctx.enqueueWork(() -> KillcamClient.play(p)));
        r.playToServer(Done.TYPE, Done.CODEC, (p, ctx) -> ctx.enqueueWork(() -> SESSIONS.computeIfPresent(ctx.player().getUUID(), (id, s) -> s.sent ? null : s)));
        wired = true;
    }

    // ---------------------------------------------------------------- death and end

    private static final class Session {
        final Replay replay;
        final int death, round;
        final boolean test;
        boolean sent;

        Session(Replay replay, int death, boolean test) {
            this.replay = replay;
            this.death = death;
            this.test = test;
            round = Loot.score("mcv.game", "#round");
        }
    }

    private static final Map<UUID, Session> SESSIONS = new HashMap<>();

    /** The killcam of a victim must not start or go on. back: the victim plays again. film: intro or bomb cinematic. state as in the datapack, 2 live, 3 bomb planted. */
    static boolean ended(boolean match, int state, boolean sameRound, boolean back, boolean film) {
        return !match || state != 2 && state != 3 || !sameRound || back || film;
    }

    /** This dead player watches the killcam, or is about to. For Spectate: the next camera can wait. */
    static boolean runs(ServerPlayer p) { return SESSIONS.get(p.getUUID()) instanceof Session s && !s.test; }

    /** The new body starts where the old one lies, not at the spawn of the world: else the client throws away the blocks of this place in the middle of the replay. */
    @SubscribeEvent
    public static void onPlace(PlayerRespawnPositionEvent e) {
        if (e.getEntity() instanceof ServerPlayer p && runs(p) && p.getY() > p.level().getMinBuildHeight())
            e.setDimensionTransition(new DimensionTransition(p.serverLevel(), p.position(), Vec3.ZERO, p.getYRot(), p.getXRot(), DimensionTransition.DO_NOTHING));
    }

    private static boolean film() { return Intro.on() || PassFilm.on() || Cinematic.over() || Cinematic.testing(); }

    /** Lowest: a death that did not happen (AFK test, totem) is cancelled before. The payload of the kill feed is not needed, only what is in it. */
    @SubscribeEvent(priority = EventPriority.LOWEST)
    public static void onDeath(LivingDeathEvent e) {
        if (!(e.getEntity() instanceof ServerPlayer victim) || !enabled()) return;
        for (ServerPlayer p : victim.server.getPlayerList().getPlayers()) if (p != victim && p.isAlive() && !p.isSpectator()) record(p, false); // this tick is not recorded yet
        record(victim, true);
        SESSIONS.remove(victim.getUUID());
        if (!wired || !Loot.matchRunning() || !victim.getTags().contains("mcv.player") || Afk.is(victim)) return;
        McvFog.Kill k = Kills.kill(victim, e.getSource());
        ServerPlayer killer = k.killer().getString().isEmpty() ? null : victim.server.getPlayerList().getPlayerByName(k.killer().getString());
        if (killer == null || killer == victim || killer.level() != victim.level() || Afk.is(killer)) return;
        if (k.weapon().is(Items.FIRE_CHARGE)) return; // Artillery Strike
        boolean respawn = Loot.score("mcv.game", "#respawn") == 1;
        CompoundTag text = Kills.message(victim, e.getSource(), k);
        Replay r = cut(killer, victim, respawn ? SHORT : LENGTH, respawn ? SHORT_TAIL : TAIL, k.killer(), k.weapon(), text.getInt("dist"), text.getInt("hp"));
        if (r != null) SESSIONS.put(victim.getUUID(), new Session(r, victim.server.getTickCount(), false));
    }

    /** High: before the camera of the bomb (Cinematic) starts in the same tick. */
    @SubscribeEvent(priority = EventPriority.HIGH)
    public static void onTick(ServerTickEvent.Post e) {
        MinecraftServer server = e.getServer();
        int now = server.getTickCount();
        while (!BULLETS.isEmpty() && BULLETS.peek().tick <= now - LENGTH) BULLETS.poll();
        if (enabled()) {
            for (ServerPlayer p : server.getPlayerList().getPlayers()) if (p.isAlive() && !p.isSpectator()) record(p, false);
        } else {
            RINGS.clear();
        }
        if (now % 200 == 0) RINGS.keySet().removeIf(id -> server.getPlayerList().getPlayer(id) == null);
        SESSIONS.entrySet().removeIf(s -> step(server.getPlayerList().getPlayer(s.getKey()), s.getValue(), now));
    }

    /** True: done. */
    private static boolean step(ServerPlayer p, Session s, int now) {
        int age = now - s.death;
        if (p == null) return true;
        if (age < DELAY && !s.test) return false; // the round ends and the tag mcv.alive goes one tick after the death
        boolean end = s.test ? film() : ended(Loot.matchRunning(), Loot.score("mcv.game", "#state"), s.round == Loot.score("mcv.game", "#round"),
                p.isAlive() && p.getTags().contains("mcv.alive"), film());
        if (end) {
            if (s.sent) PacketDistributor.sendToPlayer(p, Replay.STOP);
            return true;
        }
        if (!s.sent) PacketDistributor.sendToPlayer(p, s.replay);
        s.sent = true;
        return age > DELAY + s.replay.tape.length + s.replay.tail + 20; // the client is done by itself, a slow one gets a second more
    }

    /** Singleplayer: nothing of the old world in the next one. */
    @SubscribeEvent
    public static void onStop(ServerStoppedEvent e) {
        RINGS.clear();
        BULLETS.clear();
        SESSIONS.clear();
    }

    // ---------------------------------------------------------------- commands

    @SubscribeEvent
    public static void onCommands(RegisterCommandsEvent e) { // merged into the /mcv of McvFog
        e.getDispatcher().register(Commands.literal("mcv").then(Commands.literal("killcam").requires(s -> s.hasPermission(2))
                .then(Commands.literal("on").executes(ctx -> turn(ctx.getSource(), 1)))
                .then(Commands.literal("off").executes(ctx -> turn(ctx.getSource(), 0)))
                .then(Commands.literal("test").executes(ctx -> test(ctx.getSource(), ctx.getSource().getPlayerOrException()))
                        .then(Commands.argument("player", EntityArgument.player()).executes(ctx -> test(ctx.getSource(), EntityArgument.getPlayer(ctx, "player")))))));
    }

    private static int turn(CommandSourceStack src, int on) {
        Loot.setScore("mcv.config", "Killcam", on);
        src.sendSuccess(() -> Component.literal("Killcam: " + (on == 1 ? "on" : "off")), true);
        return 1;
    }

    /** The last 5 s of somebody, or the own ones, for who runs the command. */
    private static int test(CommandSourceStack src, ServerPlayer of) throws com.mojang.brigadier.exceptions.CommandSyntaxException {
        ServerPlayer me = src.getPlayerOrException();
        String no = !wired ? "The killcam payload is not registered" : !enabled() ? "The killcam is off" : film() ? "Not now" : of.level() != me.level() ? "Another world" : null;
        Replay r = no != null ? null : cut(of, me, LENGTH, TAIL, of.getDisplayName(), of.getMainHandItem().copy(), Math.round(of.distanceTo(me)),
                (int) Math.ceil(of.getHealth() / of.getMaxHealth() * 100));
        if (r == null) {
            src.sendFailure(Component.literal(no != null ? no : "Not enough recorded: alive and no teleport for a second"));
            return 0;
        }
        SESSIONS.put(me.getUUID(), new Session(r, me.server.getTickCount(), true));
        return 1;
    }

    /** Own class: only loaded when TaCZ is installed. */
    private static final class Guns {
        static float aim(ServerPlayer p) { return com.tacz.guns.api.entity.IGunOperator.fromLivingEntity(p).getSynAimingProgress(); }

        static Bullet bullet(Entity e) {
            if (!(e instanceof com.tacz.guns.entity.EntityKineticBullet b) || !(b.getOwner() instanceof ServerPlayer p)) return null;
            Vec3 v = b.getDeltaMovement();
            if (v.lengthSqr() < 0.01) return null;
            var gun = com.tacz.guns.api.item.IGun.getIGunOrNull(p.getMainHandItem());
            boolean silent = gun != null && gun.getAttachmentId(p.getMainHandItem(), com.tacz.guns.api.item.attachment.AttachmentType.MUZZLE).getPath().contains("silencer");
            return new Bullet(p.server.getTickCount(), p.getUUID(), (float) (Mth.atan2(v.z, v.x) * Mth.RAD_TO_DEG) - 90,
                    (float) (-Mth.atan2(v.y, v.horizontalDistance()) * Mth.RAD_TO_DEG), silent);
        }
    }

    private Killcam() {}
}
