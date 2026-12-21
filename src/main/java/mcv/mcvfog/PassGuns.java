package mcv.mcvfog;

import mcv.mcvfog.actor.Stage;
import mcv.mcvfog.actor.Vehicle;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.phys.Vec3;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.neoforge.event.tick.ServerTickEvent;

import java.util.ArrayList;
import java.util.List;

/**
 * Film rounds of map 2: our own bullet model (Vehicle.Type.BULLET, pass_bullet: a brass case with a copper tip and a short glowing tracer,
 * tools/mcbuild/actors/projectiles.py). It points along its flight and moves in a straight line from -> to, one step a tick; the clients
 * glide between the steps (no cut, however fast). It is a stage entity: Stage.clear() (film end, skip) takes it too.
 */
@EventBusSubscriber(modid = McvFog.MODID)
public final class PassGuns {
    private record Round(Vehicle v, Vec3 from, Vec3 to, int ticks, int[] t) {}
    private static final List<Round> FLYING = new ArrayList<>();

    /** One flying round with a tracer, our own model, from -> to (WORLD coordinates) over the given ticks (at least 1), then gone. */
    public static void round(ServerLevel level, Vec3 from, Vec3 to, int ticks) {
        if (level == null || from.distanceToSqr(to) < 0.01) return;
        float yaw = PassFilm.yaw(from, to), pitch = (float) -Math.toDegrees(Math.atan2(to.y - from.y, Math.hypot(to.x - from.x, to.z - from.z)));
        Vehicle v = Stage.spawnVehicle(Vehicle.Type.BULLET, level, from, yaw);
        v.put(from, yaw, pitch);
        FLYING.add(new Round(v, from, to, Math.max(1, ticks), new int[]{0}));
    }

    @SubscribeEvent
    public static void onTick(ServerTickEvent.Post e) {
        if (FLYING.isEmpty()) return;
        FLYING.removeIf(r -> {
            if (r.v.isRemoved()) return true;
            int t = ++r.t[0];
            if (t > r.ticks) {
                r.v.discard();
                return true;
            }
            r.v.put(r.from.lerp(r.to, t / (double) r.ticks), r.v.getYRot(), r.v.getXRot());
            return false;
        });
    }

    private PassGuns() {}
}
