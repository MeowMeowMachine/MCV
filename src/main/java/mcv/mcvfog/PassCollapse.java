package mcv.mcvfog;

import com.mojang.brigadier.arguments.StringArgumentType;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.commands.Commands;
import net.minecraft.commands.SharedSuggestionProvider;
import net.minecraft.core.BlockPos;
import net.minecraft.core.particles.BlockParticleOption;
import net.minecraft.core.particles.ParticleTypes;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.NbtUtils;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.sounds.SoundEvent;
import net.minecraft.sounds.SoundEvents;
import net.minecraft.sounds.SoundSource;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.item.FallingBlockEntity;
import net.minecraft.world.level.ClipContext;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.HitResult;
import net.minecraft.world.phys.Vec3;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.neoforge.event.RegisterCommandsEvent;
import net.neoforged.neoforge.event.server.ServerStoppingEvent;
import net.neoforged.neoforge.event.tick.ServerTickEvent;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.function.ToDoubleFunction;
import java.util.stream.IntStream;

/**
 * A film block group of map 2 (ambush.bin) collapses into falling blocks, wave by wave, from the hit point outward and top-down.
 * <p>
 * The group's cells hold the pre state (put in by the film, or here if not yet). Cells that are solid before and empty after ("leaving",
 * the scar) break open in waves ordered by distance from the hit and height; exposed ones fly off as falling blocks, pushed along the
 * slide direction (towards the cells that fill) or away from the hit when nothing fills (bridge). Cells that are empty before and solid
 * after ("arriving", the fan) fill bottom-up from the near side; the surface ones get a falling block thrown on a ballistic arc from a
 * broken scar cell, timed to land as the cell fills. Falling blocks never place themselves (CancelDrop) and never drop items.
 * At most CAP live falling blocks; the rest of the cells change at once without one (inside the pile, out of view).
 * At the end every cell of the group is put back to the placed map (PassFilm.undo): the world equals the post state exactly.
 * Deterministic (seeded by the group name). Stops by itself when the film's cells are restored under it (skip, clear, state).
 */
@EventBusSubscriber(modid = McvFog.MODID)
public final class PassCollapse {
    /** Most falling blocks alive at once, over all collapses. */
    static final int CAP = 400;
    private static final double G = 0.04, DRAG = 0.98;
    private static final SoundEvent GRAVEL = SoundEvent.createVariableRangeEvent(McvFog.id("pass_gravel"));

    private static final Map<String, Run> RUNS = new LinkedHashMap<>();

    /** Collapses the group. hit: WORLD position of the blast; ticks: until the world holds the post state (60..200 reads well). */
    public static void start(ServerLevel level, String group, Vec3 hit, int ticks) {
        stop(group);
        var a = PassFilm.ambush();
        List<long[]> cells = a.groups().get(group);
        if (cells == null || cells.isEmpty() || level == null || !PassFilm.placed(level.getServer())) {
            com.mojang.logging.LogUtils.getLogger().warn("mcvfog: PassCollapse: no group {} (or map 2 not placed)", group);
            return;
        }
        RUNS.put(group, new Run(level, group, hit, Math.max(20, ticks), cells, a.palette()));
    }

    /** True while the group's collapse runs (cameras wait on this). */
    public static boolean running(String group) { return RUNS.containsKey(group); }

    /** Ends a collapse at once in the post state (skip). */
    public static void stop(String group) {
        Run r = RUNS.remove(group);
        if (r != null) r.finish();
    }

    /** Ends every collapse at once in the post state. */
    public static void stopAll() {
        for (String g : new ArrayList<>(RUNS.keySet())) stop(g);
    }

    @SubscribeEvent
    public static void onTick(ServerTickEvent.Post e) {
        if (RUNS.isEmpty()) return;
        int live = 0;
        for (Run r : RUNS.values()) live += r.prune();
        for (var it = RUNS.values().iterator(); it.hasNext(); ) {
            Run r = it.next();
            int before = r.live.size();
            if (r.tick(CAP - live)) {
                live += r.live.size() - before;
                continue;
            }
            it.remove();
            r.finish();
        }
    }

    @SubscribeEvent
    public static void onStopping(ServerStoppingEvent e) {
        stopAll();
    }

    // ---------------------------------------------------------------- one collapse

    private static final class Run {
        final ServerLevel level;
        final Vec3 hit;
        final int end;
        final Random rnd;
        final long[] all;                      // world cells of the group
        final long[] leave;                    // world cells, by release tick
        final int[] leaveAt;
        final BlockState[] leavePre;
        final long[] arrive;                   // world cells, by fill tick
        final int[] arriveAt;
        final BlockState[] arrivePost;
        final int[] launchAt;                  // tick a falling block is thrown at the arriving cell, -1 none
        final Integer[] launches;              // arriving indexes by launch tick
        final Vec3 dir;                        // horizontal slide direction (unit), or null: away from the hit
        final double pLoose;
        final long sentinel;                   // a cell that stays changed until the end: restored under us = broken off
        final List<FallingBlockEntity> live = new ArrayList<>();
        int t, li, ai, ni;

        Run(ServerLevel level, String group, Vec3 hit, int ticks, List<long[]> cells, List<BlockState> palette) {
            this.level = level;
            this.hit = hit;
            this.end = ticks;
            this.rnd = new Random(group.hashCode() * 31L + 7);
            List<Long> lv = new ArrayList<>(), ar = new ArrayList<>();
            List<BlockState> lvPre = new ArrayList<>(), arPost = new ArrayList<>();
            all = new long[cells.size()];
            int n = 0;
            for (long[] c : cells) {
                BlockPos l = BlockPos.of(c[0]);
                BlockPos w = BlockPos.containing(PassFilm.at(l.getX(), l.getY(), l.getZ()));
                long cell = w.asLong();
                all[n++] = cell;
                BlockState pre = palette.get((int) c[1]);
                if (!PassFilm.changed(cell)) PassFilm.set(w, pre);  // the film did not put the pre state in: now (remembers the post state)
                BlockState post = PassFilm.kept(cell);
                if (post == null) post = level.getBlockState(w);
                if (!pre.isAir() && post.isAir()) { lv.add(cell); lvPre.add(pre); }
                else if (!post.isAir() && post != pre) { ar.add(cell); arPost.add(post); }
            }
            Vec3 cl = centre(lv), ca = centre(ar);
            Vec3 d = cl != null && ca != null ? new Vec3(ca.x - cl.x, 0, ca.z - cl.z) : null;
            dir = d != null && d.lengthSqr() > 4 ? d.normalize() : null;

            // leaving: from the hit outward, top-down; a column segment goes nearly at once
            int span = (int) (end * 0.6);
            Integer[] lo = order(lv, c -> horiz(c) - c.getY() * 0.35 + rnd.nextDouble() * 1.5);
            leave = new long[lo.length];
            leaveAt = new int[lo.length];
            leavePre = new BlockState[lo.length];
            for (int i = 0; i < lo.length; i++) {
                leave[i] = lv.get(lo[i]);
                leavePre[i] = lvPre.get(lo[i]);
                leaveAt[i] = 1 + (int) ((long) i * span / Math.max(1, lo.length));
            }
            // arriving: bottom-up from the near side, between 15 % and 95 % of the time
            int y0 = ar.stream().mapToInt(BlockPos::getY).min().orElse(0);
            Integer[] ao = order(ar, c -> horiz(c) * 0.6 + (c.getY() - y0) * 1.2 + rnd.nextDouble() * 2);
            arrive = new long[ao.length];
            arriveAt = new int[ao.length];
            arrivePost = new BlockState[ao.length];
            launchAt = new int[ao.length];
            int a0 = (int) (end * 0.15), a1 = (int) (end * 0.95);
            for (int i = 0; i < ao.length; i++) {
                arrive[i] = ar.get(ao[i]);
                arrivePost[i] = arPost.get(ao[i]);
                arriveAt[i] = a0 + (int) ((long) i * (a1 - a0) / Math.max(1, ao.length));
                launchAt[i] = -1;
                if (!surface(BlockPos.of(arrive[i]))) continue;     // inside the pile: fills unseen
                Vec3 to = Vec3.atCenterOf(BlockPos.of(arrive[i]));
                int f = (int) Math.clamp(to.distanceTo(cl != null ? cl : hit) * 0.6, 10, 28);
                launchAt[i] = Math.max(1, arriveAt[i] - f);
            }
            launches = IntStream.range(0, launchAt.length).filter(i -> launchAt[i] >= 0).boxed()
                    .sorted(Comparator.comparingInt(i -> launchAt[i])).toArray(Integer[]::new);
            // loose falling blocks from the scar: about 500..900 over the whole collapse
            pLoose = Math.min(1.0, (ar.isEmpty() ? 900.0 : 500.0) / Math.max(1, lv.size()));
            sentinel = leave.length > 0 ? leave[leave.length - 1] : arrive.length > 0 ? arrive[arrive.length - 1] : all[0];
        }

        private double horiz(BlockPos c) {
            double dx = c.getX() + .5 - hit.x, dz = c.getZ() + .5 - hit.z;
            return Math.sqrt(dx * dx + dz * dz);
        }

        private static Integer[] order(List<Long> cells, ToDoubleFunction<BlockPos> key) {
            double[] k = new double[cells.size()];
            for (int i = 0; i < k.length; i++) k[i] = key.applyAsDouble(BlockPos.of(cells.get(i)));
            Integer[] o = new Integer[k.length];
            for (int i = 0; i < o.length; i++) o[i] = i;
            Arrays.sort(o, Comparator.comparingDouble(i -> k[i]));
            return o;
        }

        private static Vec3 centre(List<Long> cells) {
            if (cells.isEmpty()) return null;
            double x = 0, y = 0, z = 0;
            for (long c : cells) {
                x += BlockPos.getX(c) + .5;
                y += BlockPos.getY(c) + .5;
                z += BlockPos.getZ(c) + .5;
            }
            return new Vec3(x / cells.size(), y / cells.size(), z / cells.size());
        }

        /** The arriving cell is seen in the post state: air above it in the placed map. */
        private boolean surface(BlockPos p) {
            long up = p.above().asLong();
            BlockState s = PassFilm.changed(up) ? PassFilm.kept(up) : level.getBlockState(p.above());
            return s == null || s.isAir();
        }

        int prune() {
            live.removeIf(FallingBlockEntity::isRemoved);
            return live.size();
        }

        /** One tick; false when done or broken off. room: how many falling blocks may still start. */
        boolean tick(int room) {
            if (!PassFilm.changed(sentinel) && t < end * 0.9) return false; // restored under us (skip, clear, state)
            t++;
            if (t >= end) return false;
            // leaving cells break open
            Vec3 front = null;
            while (li < leave.length && leaveAt[li] <= t) {
                BlockPos p = BlockPos.of(leave[li]);
                BlockState pre = leavePre[li];
                PassFilm.set(p, Blocks.AIR.defaultBlockState());
                Vec3 c = Vec3.atCenterOf(p);
                if (room > 0 && rnd.nextDouble() < pLoose && open(p)) {
                    Vec3 v;
                    if (dir != null) v = dir.scale(0.15 + rnd.nextDouble() * 0.15).add(0, 0.05 + rnd.nextDouble() * 0.1, 0);
                    else {
                        Vec3 away = new Vec3(c.x - hit.x, 0, c.z - hit.z);
                        away = away.lengthSqr() < 1e-4 ? new Vec3(rnd.nextDouble() - .5, 0, rnd.nextDouble() - .5).normalize() : away.normalize();
                        v = away.scale(0.03 + rnd.nextDouble() * 0.09).add(0, rnd.nextDouble() * 0.05, 0);
                    }
                    if (spawn(new Vec3(c.x, p.getY(), c.z), pre, v)) room--;
                }
                if (rnd.nextInt(8) == 0) PassFilm.fx(new BlockParticleOption(ParticleTypes.BLOCK, pre), c, 6, 0.5, 0.05);
                front = c;
                li++;
            }
            // falling blocks thrown at the cells that fill
            while (ni < launches.length && launchAt[launches[ni]] <= t) {
                int i = launches[ni++];
                int n = arriveAt[i] - t;
                if (room <= 0 || n < 4) continue;
                BlockPos to = BlockPos.of(arrive[i]);
                Vec3 from = source();
                if (spawn(from, arrivePost[i], aim(from, new Vec3(to.getX() + .5, to.getY(), to.getZ() + .5), n))) room--;
            }
            // arriving cells fill (to the placed map)
            List<Long> fill = new ArrayList<>();
            while (ai < arrive.length && arriveAt[ai] <= t) {
                fill.add(arrive[ai]);
                if (rnd.nextInt(12) == 0) PassFilm.fx(ParticleTypes.POOF, Vec3.atCenterOf(BlockPos.of(arrive[ai])).add(0, 0.6, 0), 3, 0.6, 0.02);
                ai++;
            }
            if (!fill.isEmpty()) PassFilm.undo(fill);
            // dust and smoke at the leading edge, rumble of the rock
            if (front != null && t % 2 == 0) {
                PassFilm.fx(ParticleTypes.CAMPFIRE_COSY_SMOKE, front, 3, 1.5, 0.02);
                PassFilm.fx(ParticleTypes.CLOUD, front, 4, 1.2, 0.04);
            }
            if (!fill.isEmpty() && t % 3 == 0) PassFilm.fx(ParticleTypes.CAMPFIRE_COSY_SMOKE, Vec3.atCenterOf(BlockPos.of(fill.get(fill.size() - 1))), 2, 1.5, 0.02);
            if (t % 8 == 1 && (front != null || !fill.isEmpty())) {
                Vec3 at = front != null ? front : Vec3.atCenterOf(BlockPos.of(fill.get(0)));
                if (PassFilm.on()) PassFilm.sound("pass_gravel", at);
                else level.playSound(null, at.x, at.y, at.z, GRAVEL, SoundSource.BLOCKS, 4F, 0.9F + rnd.nextFloat() * 0.2F);
            }
            return true;
        }

        /** A broken scar cell near the leading edge (already air), or near the hit. */
        private Vec3 source() {
            if (li > 0) {
                BlockPos p = BlockPos.of(leave[Math.max(0, li - 1 - rnd.nextInt(Math.min(li, 60)))]);
                if (level.getBlockState(p).isAir()) return new Vec3(p.getX() + .5, p.getY(), p.getZ() + .5);
            }
            Vec3 h = hit.add((rnd.nextDouble() - .5) * 4, 0.5 + rnd.nextDouble() * 2, (rnd.nextDouble() - .5) * 4);
            return level.getBlockState(BlockPos.containing(h)).isAir() ? h : hit.add(0, 1.5, 0);
        }

        /** Room to fly: the cell above, or the one down the slide (below for a bridge), is empty. */
        private boolean open(BlockPos p) {
            if (level.getBlockState(p.above()).isAir()) return true;
            if (dir == null) return level.getBlockState(p.below()).isAir();
            BlockPos side = Math.abs(dir.x) > Math.abs(dir.z) ? p.offset((int) Math.signum(dir.x), 0, 0) : p.offset(0, 0, (int) Math.signum(dir.z));
            return level.getBlockState(side).isAir();
        }

        private boolean spawn(Vec3 at, BlockState s, Vec3 v) {
            FallingBlockEntity f = EntityType.FALLING_BLOCK.create(level);
            if (f == null) return false;
            CompoundTag tag = new CompoundTag();
            tag.put("BlockState", NbtUtils.writeBlockState(s));
            tag.putInt("Time", 1);
            tag.putBoolean("DropItem", false);
            tag.putBoolean("CancelDrop", true);              // lands: gone, never placed
            f.load(tag);
            f.dropItem = false;
            f.disableDrop();
            f.setPos(at);
            f.setDeltaMovement(v);
            f.setStartPos(BlockPos.containing(at));
            if (!level.addFreshEntity(f)) return false;
            live.add(f);
            return true;
        }

        void finish() {
            for (FallingBlockEntity f : live) f.discard();
            live.clear();
            List<Long> cells = new ArrayList<>(all.length);
            for (long c : all) cells.add(c);
            PassFilm.undo(cells);                             // the placed map, exactly (cells already back are skipped)
        }
    }

    /** Start speed so a falling block (gravity 0.04 before the move, drag 0.98 after) goes from -> to in n ticks. */
    static Vec3 aim(Vec3 from, Vec3 to, int n) {
        double a = 0, gy = 0, v = 1, vy = 0;                  // a: distance per unit start speed; gy: drop of a zero start speed
        for (int k = 0; k < n; k++) {
            vy -= G;
            a += v;
            gy += vy;
            v *= DRAG;
            vy *= DRAG;
        }
        return new Vec3((to.x - from.x) / a, (to.y - from.y - gy) / a, (to.z - from.z) / a);
    }

    // ---------------------------------------------------------------- test: /mcv cinematic pass_intro collapse <group> test

    @SubscribeEvent
    public static void onCommands(RegisterCommandsEvent e) {
        e.getDispatcher().register(Commands.literal("mcv").then(Commands.literal("cinematic").requires(s -> s.hasPermission(2))
                .then(Commands.literal("pass_intro").then(Commands.literal("collapse")
                        .then(Commands.argument("group", StringArgumentType.word())
                                .suggests((c, b) -> SharedSuggestionProvider.suggest(PassFilm.ambush().groups().keySet(), b))
                                .then(Commands.literal("test").executes(c -> test(c.getSource(), StringArgumentType.getString(c, "group")))))))));
    }

    /** Puts the group's pre state in, then collapses it from the looked-at point (or its top) over 5 s. Ends in the placed map. */
    private static int test(CommandSourceStack s, String group) {
        ServerPlayer p = s.getPlayer();
        if (PassFilm.on() || Loot.matchRunning() || !PassFilm.placed(s.getServer())) return PassFilm.refuse(s);
        var a = PassFilm.ambush();
        List<long[]> cells = a.groups().get(group);
        if (cells == null) {
            s.sendFailure(Component.literal("No such group. Groups: " + String.join(", ", a.groups().keySet())));
            return 0;
        }
        if (running(group)) {
            s.sendFailure(Component.literal("Still collapsing"));
            return 0;
        }
        ServerLevel level = PassFilm.level;
        Vec3 top = null;
        for (long[] c : cells) {                                 // the pre state now; the highest solid pre cell is the default hit
            BlockPos l = BlockPos.of(c[0]);
            BlockPos w = BlockPos.containing(PassFilm.at(l.getX(), l.getY(), l.getZ()));
            BlockState pre = a.palette().get((int) c[1]);
            PassFilm.set(w, pre);
            if (!pre.isAir() && (top == null || w.getY() + 1 > top.y)) top = new Vec3(w.getX() + .5, w.getY() + 1, w.getZ() + .5);
        }
        Vec3 hit = top != null ? top : PassFilm.at(0, 0, 0);
        if (p != null && top != null) {                          // the looked-at block near the group is the hit
            BlockHitResult r = level.clip(new ClipContext(p.getEyePosition(), p.getEyePosition().add(p.getLookAngle().scale(400)),
                    ClipContext.Block.COLLIDER, ClipContext.Fluid.NONE, p));
            if (r.getType() == HitResult.Type.BLOCK && r.getLocation().distanceTo(top) < 60) hit = r.getLocation();
        }
        Vec3 at = hit;
        PassFilm.fx(ParticleTypes.EXPLOSION_EMITTER, at, 1, 0, 0);
        level.playSound(null, at.x, at.y, at.z, SoundEvents.GENERIC_EXPLODE.value(), SoundSource.BLOCKS, 8F, 0.8F);
        start(level, group, at, 100);
        s.sendSuccess(() -> Component.literal("Collapse " + group + " from " + (int) at.x + " " + (int) at.y + " " + (int) at.z + ", 5 s"), false);
        return 1;
    }

    private PassCollapse() {}
}
