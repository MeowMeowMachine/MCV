package mcv.mcvfog;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.mojang.authlib.GameProfile;
import com.mojang.authlib.properties.Property;
import com.mojang.brigadier.context.CommandContext;
import mcv.mcvfog.actor.Actor;
import mcv.mcvfog.actor.Stage;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.commands.Commands;
import net.minecraft.core.BlockPos;
import net.minecraft.network.chat.Component;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.EquipmentSlot;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.neoforge.event.RegisterCommandsEvent;
import net.neoforged.neoforge.event.server.ServerStoppingEvent;
import net.neoforged.neoforge.event.tick.ServerTickEvent;

import java.util.ArrayList;
import java.util.List;

/**
 * Dead bodies of map 2 that stay in the map: from the intro film through all rounds of the match, gone at clearAll (match end, reset, state pre/post).
 * A body is an actor (actor/Actor: no collision, not pickable, cannot be hurt) lying on its back, animation "dead"; fromActor lets a film actor fall
 * with "fall_dead" (0.4 s, hits the ground at 0.3 s). Stage.keep takes it out of the film, so Stage.clear() at the film end leaves it.
 * Actors are never saved: when the chunk unloads the body goes, and comes back here when the chunk ticks again.
 * The feet stay where the body falls, the head lies about 1.7 blocks behind (against the yaw). Never on a plant area: lay() returns null there,
 * fromActor() lets him fall but does not keep him.
 */
@EventBusSubscriber(modid = McvFog.MODID)
public final class PassBodies {
    /** Most bodies at once, the oldest goes (the intro leaves 22). */
    static final int CAP = 40;
    /** Blocks between a body and the edge of a plant area, and the head behind the feet. */
    private static final double MARGIN = 1.5, LENGTH = 1.7;
    private static final List<EquipmentSlot> GEAR = List.of(EquipmentSlot.HEAD, EquipmentSlot.CHEST, EquipmentSlot.LEGS, EquipmentSlot.FEET, EquipmentSlot.MAINHAND);

    private static final class Body {
        Actor actor;
        final GameProfile who;
        final Vec3 at;
        final float yaw;
        final List<ItemStack> gear = new ArrayList<>();

        Body(Actor a) {
            actor = a;
            who = a.profile();
            at = a.position();
            yaw = a.getYRot();
            for (EquipmentSlot s : GEAR) gear.add(a.getItemBySlot(s).copy());
        }
    }

    private static final List<Body> BODIES = new ArrayList<>();
    private static int made;

    /**
     * A body lying at this place (feet; the ground under it is found), facing yaw. skin: value of the "textures" property (as PassFilm.npc), empty = Steve.
     * held: in the right hand, may be empty. A body already lying within 0.75 blocks: that one (skip, pause and restarts call it again). Null on a plant area.
     */
    public static Actor lay(ServerLevel l, Vec3 at, float yaw, String skin, ItemStack held) {
        Vec3 spot = flat(l, at, yaw);
        if (onSite(l, spot, yaw)) return null;
        for (Body b : BODIES) if (b.at.distanceToSqr(spot) < 0.75 * 0.75) return b.actor;
        GameProfile who = PassFilm.steve(100 + made++ % 50);
        if (skin != null && !skin.isEmpty()) who.getProperties().put("textures", new Property("textures", skin));
        Actor a = Stage.keep(Stage.spawnActor(l, who, spot, yaw)).hold(held == null ? ItemStack.EMPTY : held);
        a.play("dead");
        add(new Body(a));
        return a;
    }

    /** A living film actor dies where it stands: the same entity falls hard (fall_dead) and lies still, and stays after the film. */
    public static Actor fromActor(Actor a) {
        if (a == null || a.isRemoved()) return a;
        for (Body b : BODIES) if (b.actor == a) return a;
        // in a vehicle: dies at his seat height (inside the wreck); else on the ground under him. Never moved sideways on camera.
        Vec3 spot = a.isPassenger() ? a.position() : flat((ServerLevel) a.level(), a.position(), a.getYRot());
        a.put(spot, a.getYRot()).lookStraight().calm(); // ends the way, gets off a vehicle, no head turn
        a.play("fall_dead>dead");
        if (onSite((ServerLevel) a.level(), spot, a.getYRot())) return a; // falls, but Stage.clear() takes him at the film end: no body on a plant area
        Stage.keep(a);
        add(new Body(a));
        return a;
    }

    /** Match end, reset, state pre/post: all bodies go. */
    public static void clearAll(MinecraftServer s) {
        for (Body b : BODIES) b.actor.discard();
        BODIES.clear();
    }

    private static void add(Body b) {
        if (BODIES.size() >= CAP) BODIES.removeFirst().actor.discard();
        BODIES.add(b);
    }

    /** Back again where the chunk ticks, after it was unloaded (or the body was killed by a command). */
    @SubscribeEvent
    public static void onTick(ServerTickEvent.Post e) {
        if (BODIES.isEmpty() || e.getServer().getTickCount() % 20 != 3) return;
        for (Body b : BODIES) {
            if (b.who == null || !b.actor.isRemoved() || !(b.actor.level() instanceof ServerLevel l) || !l.isPositionEntityTicking(BlockPos.containing(b.at))) continue;
            Actor a = Stage.keep(Stage.spawnActor(l, b.who, b.at, b.yaw));
            for (int i = 0; i < GEAR.size(); i++) a.setItemSlot(GEAR.get(i), b.gear.get(i).copy());
            a.hold(b.gear.get(GEAR.size() - 1)).play("dead");
            b.actor = a;
        }
    }

    @SubscribeEvent
    public static void onStopping(ServerStoppingEvent e) { clearAll(e.getServer()); }

    // ---------------------------------------------------------------- where it lies

    /** The body (feet to head) lies on a plant area of map 2 or within MARGIN of it. */
    static boolean onSite(ServerLevel l, Vec3 feet, float yaw) {
        Vec3 head = feet.add(Vec3.directionFromRotation(0, yaw).scale(-LENGTH));
        for (AABB site : sites(l.getServer())) {
            AABB box = site.inflate(MARGIN, 0, MARGIN);
            if (box.contains(feet) || box.contains(head) || box.contains(feet.lerp(head, 0.5))) return true;
        }
        return false;
    }

    /** Feet place of a body lying with its head LENGTH behind: the highest ground under feet, middle and head, so no part sinks in. */
    private static Vec3 flat(ServerLevel l, Vec3 at, float yaw) {
        Vec3 feet = ground(l, at), back = Vec3.directionFromRotation(0, yaw).scale(-LENGTH);
        double y = feet.y;
        for (double f : new double[]{0.5, 0.9}) {
            Vec3 q = ground(l, new Vec3(at.x + back.x * f, feet.y, at.z + back.z * f));
            if (q.y > y && q.y - feet.y < 1.01) y = q.y;     // a step up under the body: lie on it; a wall: ignore
        }
        return new Vec3(feet.x, y, feet.z);
    }

    /** First solid block from half a block up to 6 down, no barriers (the caps over the stump), else where it is. */
    private static Vec3 ground(ServerLevel l, Vec3 at) {
        BlockPos.MutableBlockPos q = new BlockPos.MutableBlockPos();
        for (int y = (int) Math.floor(at.y + 0.5); y >= Math.floor(at.y) - 6; y--) {
            q.set(Math.floor(at.x), y, Math.floor(at.z));
            BlockState s = l.getBlockState(q);
            if (s.is(Blocks.BARRIER)) continue;
            var shape = s.getCollisionShape(l, q);
            if (!shape.isEmpty()) return new Vec3(at.x, y + shape.max(net.minecraft.core.Direction.Axis.Y), at.z);
        }
        return at;
    }

    /** Plant areas of map 2 in world coordinates, with a window of 3 down and 5 up (B has the deck over it). Empty when the map is not placed. */
    static List<AABB> sites(MinecraftServer server) {
        List<AABB> out = new ArrayList<>();
        JsonObject map = Maps.map(server, PassFilm.KEY);
        BlockPos o = Maps.origin(server, PassFilm.KEY);
        if (map == null || o == null || !map.has("sites")) return out;
        for (var site : map.getAsJsonObject("sites").entrySet()) {
            JsonArray a = site.getValue().getAsJsonArray();
            int y = o.getY() + a.get(1).getAsInt();
            int x0, z0, x1, z1;
            if (a.size() >= 8) {
                x0 = a.get(4).getAsInt(); z0 = a.get(5).getAsInt(); x1 = a.get(6).getAsInt(); z1 = a.get(7).getAsInt();
            } else {
                int r = a.get(3).getAsInt();
                x0 = a.get(0).getAsInt() - r; z0 = a.get(2).getAsInt() - r; x1 = a.get(0).getAsInt() + r; z1 = a.get(2).getAsInt() + r;
            }
            out.add(new AABB(o.getX() + x0, y - 3, o.getZ() + z0, o.getX() + x1 + 1, y + 5, o.getZ() + z1 + 1));
        }
        return out;
    }

    // ---------------------------------------------------------------- test: /mcv cinematic pass_intro bodies test | clear

    @SubscribeEvent
    public static void onCommands(RegisterCommandsEvent e) {
        e.getDispatcher().register(Commands.literal("mcv").then(Commands.literal("cinematic").requires(s -> s.hasPermission(2))
                .then(Commands.literal("pass_intro").then(Commands.literal("bodies").requires(s -> s.hasPermission(2))
                        .then(Commands.literal("test").executes(PassBodies::test))
                        .then(Commands.literal("clear").executes(c -> {
                            clearAll(c.getSource().getServer());
                            c.getSource().sendSuccess(() -> Component.literal("Bodies: all gone"), false);
                            return 1;
                        }))))));
    }

    /** 5 blocks ahead: a body with your skin and item lies there; 3 blocks to the right a double of you stands, then falls dead after 1.5 s. */
    private static int test(CommandContext<CommandSourceStack> c) {
        ServerPlayer p = c.getSource().getPlayer();
        if (p == null) return 0;
        float yaw = p.getYRot();
        Vec3 ahead = Vec3.directionFromRotation(0, yaw), right = Vec3.directionFromRotation(0, yaw + 90);
        var tex = p.getGameProfile().getProperties().get("textures").stream().findFirst().map(Property::value).orElse("");
        lay(p.serverLevel(), p.position().add(ahead.scale(5)), yaw + 180, tex, p.getMainHandItem());
        Actor stand = Stage.spawnActor(p, p.position().add(ahead.scale(5)).add(right.scale(3)), yaw + 180);
        Stage.later(30, () -> fromActor(stand));
        c.getSource().sendSuccess(() -> Component.literal("Bodies: one lies ahead, the one on the right falls in 1.5 s. Walk through them; they stay until: bodies clear"), false);
        return 1;
    }

    private PassBodies() {}
}
