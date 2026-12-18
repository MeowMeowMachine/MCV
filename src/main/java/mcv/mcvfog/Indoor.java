package mcv.mcvfog;

import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.util.Mth;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.level.ClipContext;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.levelgen.Heightmap;
import net.minecraft.world.phys.HitResult;
import net.minecraft.world.phys.Vec3;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.neoforge.event.tick.ServerTickEvent;
import net.neoforged.neoforge.network.PacketDistributor;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * While a weather scene runs: who is inside a building (tag mcv.inside, also told to the client)? A roof over the eye, no
 * open sky within a few steps through the air (so under eaves, balconies and beside a wall is outside), and only few of 20 rays reach
 * open sky (so an arcade is outside, a room with windows is inside). Garlands, flags, lamps and barriers are no roof.
 * The fog is the same inside and outside, the client keeps it out of the room (Room). The tag decides about shake and particles.
 * It also leaves with a relog (mcv:weather/fog/join) and when the scene ends.
 */
@EventBusSubscriber(modid = McvFog.MODID)
public final class Indoor {
    private static final String TAG = "mcv.inside";
    private static final int RANGE = 24, EVERY = 10;
    /** Open rays of 20: up to IN = inside, from OUT on = outside, between = as before (no flicker in doorways). */
    private static final int IN = 3, OUT = 5;
    /** Steps through the air to open sky that still count as outside; one less for somebody who is inside already. */
    private static final int NEAR = 4;
    private static final Vec3[] RAYS = new Vec3[20];
    static {
        int n = 0;
        for (int[] ring : new int[][]{{12, 0}, {5, 30}, {3, 60}}) // rays, degrees up
            for (int i = 0; i < ring[0]; i++) RAYS[n++] = Vec3.directionFromRotation(-ring[1], 360F * i / ring[0] + 7);
    }

    @SubscribeEvent
    public static void onTick(ServerTickEvent.Post e) {
        boolean scene = Loot.score("mcv.fx", "$scene") >= 1;
        for (ServerPlayer p : e.getServer().getPlayerList().getPlayers()) {
            boolean was = p.getTags().contains(TAG);
            if (!scene) {
                if (was) set(p, false); // nothing to keep out of the room
            } else if ((e.getServer().getTickCount() + p.getId()) % EVERY == 0 && inside(p.getCamera(), was) != was) set(p, !was);
        }
    }

    private static void set(ServerPlayer p, boolean inside) {
        if (inside) p.addTag(TAG); else p.removeTag(TAG);
        PacketDistributor.sendToPlayer(p, new McvFog.Inside(inside));
    }

    private static boolean inside(Entity camera, boolean was) {
        ServerLevel level = (ServerLevel) camera.level();
        Vec3 eye = camera.getEyePosition();
        int x = Mth.floor(eye.x), z = Mth.floor(eye.z);
        if (!level.hasChunksAt(x - RANGE - 1, z - RANGE - 1, x + RANGE + 1, z + RANGE + 1)) return was; // a ray would load them
        Map<Long, Integer> roofs = new HashMap<>();
        BlockPos start = BlockPos.containing(eye);
        if (near(level, start, was ? NEAR - 1 : NEAR, roofs)) return false;
        int open = 0;
        for (Vec3 ray : RAYS) {
            Vec3 end = eye.add(ray.scale(RANGE));
            var hit = level.clip(new ClipContext(eye, end, ClipContext.Block.COLLIDER, ClipContext.Fluid.NONE, camera));
            // a hit is on the face of the block: step back into the air in front of it
            Vec3 at = hit.getType() == HitResult.Type.MISS ? end : hit.getLocation().subtract(ray.scale(0.4));
            if (open(level, BlockPos.containing(at), roofs) && ++open >= OUT) return false;
        }
        return open <= IN || was;
    }

    /** Goes from block to block through the air: is there open sky within this many steps? Walls and closed windows stop it. */
    private static boolean near(ServerLevel level, BlockPos start, int steps, Map<Long, Integer> roofs) {
        Set<BlockPos> seen = new HashSet<>(Set.of(start));
        List<BlockPos> edge = List.of(start);
        for (int i = 0; ; i++) {
            List<BlockPos> next = new ArrayList<>();
            for (BlockPos at : edge) {
                if (open(level, at, roofs)) return true;
                if (i < steps) for (Direction d : Direction.values()) {
                    BlockPos to = at.relative(d);
                    if (!seen.contains(to) && level.getBlockState(to).getCollisionShape(level, to).isEmpty()) {
                        seen.add(to);
                        next.add(to);
                    }
                }
            }
            if (next.isEmpty()) return false;
            edge = next;
        }
    }

    /** No roof above. roofs: height of the highest roof of each column, looked up once per check. */
    private static boolean open(ServerLevel level, BlockPos at, Map<Long, Integer> roofs) {
        return at.getY() > roofs.computeIfAbsent(BlockPos.asLong(at.getX(), 0, at.getZ()), k -> {
            var p = new BlockPos.MutableBlockPos(at.getX(), level.getHeight(Heightmap.Types.MOTION_BLOCKING, at.getX(), at.getZ()) - 1, at.getZ());
            while (p.getY() >= level.getMinBuildHeight() && !roof(level, p)) p.move(Direction.DOWN);
            return p.getY();
        });
    }

    /** Covers the whole block seen from above: full blocks, stairs, slabs, glass, leaves. */
    private static boolean roof(ServerLevel level, BlockPos at) {
        BlockState s = level.getBlockState(at);
        if (s.isAir() || s.is(Blocks.BARRIER)) return false;
        var shape = s.getCollisionShape(level, at);
        if (shape.isEmpty()) return false;
        var box = shape.bounds();
        return box.getXsize() > 0.9 && box.getZsize() > 0.9;
    }

    private Indoor() {}
}
