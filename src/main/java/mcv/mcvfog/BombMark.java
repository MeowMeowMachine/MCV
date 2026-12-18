package mcv.mcvfog;

import io.netty.buffer.ByteBuf;
import net.minecraft.commands.Commands;
import net.minecraft.core.BlockPos;
import net.minecraft.network.chat.Component;
import net.minecraft.network.codec.ByteBufCodecs;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.network.protocol.game.ClientboundSetEntityDataPacket;
import net.minecraft.network.syncher.EntityDataSerializers;
import net.minecraft.network.syncher.SynchedEntityData;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.ClipContext;
import net.minecraft.world.level.entity.EntityTypeTest;
import net.minecraft.world.phys.HitResult;
import net.minecraft.world.phys.Vec3;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.ModList;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.neoforge.event.RegisterCommandsEvent;
import net.neoforged.neoforge.event.entity.player.PlayerEvent;
import net.neoforged.neoforge.event.server.ServerStoppingEvent;
import net.neoforged.neoforge.event.tick.ServerTickEvent;
import net.neoforged.neoforge.network.PacketDistributor;
import net.neoforged.neoforge.network.registration.PayloadRegistrar;

import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

/**
 * The dropped C4 on the ground: gold outline for T (through walls), for CT only while they can see it.
 * T also get a "Bomb" waypoint on Xaero's minimap and world map. The server entity never glows: the flag is sent per player.
 */
@EventBusSubscriber(modid = McvFog.MODID)
public final class BombMark {
    private static final Set<UUID> LIT = new HashSet<>(); // players whose client shows the outline now
    private static final Map<UUID, BlockPos> MARKED = new HashMap<>(); // waypoint position each client has now
    private static final Map<UUID, String> TEST = new HashMap<>(); // /mcv bomb mark test: caller -> team
    private static ItemEntity current, testItem;

    /** Server to client: waypoint at pos, or none. */
    record Mark(Optional<BlockPos> pos) implements CustomPacketPayload {
        static final Type<Mark> TYPE = new Type<>(McvFog.id("bomb_mark"));
        static final StreamCodec<ByteBuf, Mark> CODEC = ByteBufCodecs.optional(BlockPos.STREAM_CODEC).map(Mark::new, Mark::pos);
        @Override public Type<Mark> type() { return TYPE; }
    }

    static void register(PayloadRegistrar r) {
        r.playToClient(Mark.TYPE, Mark.CODEC, (p, ctx) -> ctx.enqueueWork(() -> {
            if (ModList.get().isLoaded("xaerominimap")) Xaero.set(p.pos().orElse(null));
        }));
    }

    /** T always, CT only with a free line of sight. */
    static boolean glow(String team, boolean sees) { return "mcv.t".equals(team) || "mcv.ct".equals(team) && sees; }

    static void selfCheck() {
        if (!glow("mcv.t", false) || !glow("mcv.ct", true) || glow("mcv.ct", false) || glow(null, true) || glow("mcv.ffa", true))
            throw new IllegalStateException("BombMark.glow");
    }

    private static String team(ServerPlayer p) {
        String t = TEST.get(p.getUUID());
        if (t != null) return t;
        return p.getTags().contains("mcv.player") && p.getTeam() != null ? p.getTeam().getName() : null;
    }

    private static boolean sees(ServerPlayer p, ItemEntity e) {
        Vec3 eye = p.getEyePosition(), at = e.position().add(0, 0.25, 0);
        return p.level().clip(new ClipContext(eye, at, ClipContext.Block.COLLIDER, ClipContext.Fluid.NONE, p)).getType() == HitResult.Type.MISS;
    }

    private static ItemEntity find(MinecraftServer server) {
        if (testItem != null && !testItem.isRemoved()) return testItem;
        if (!Loot.matchRunning()) return null;
        for (ServerLevel l : server.getAllLevels()) {
            List<? extends ItemEntity> c4 = l.getEntities(EntityTypeTest.forClass(ItemEntity.class), i -> i.getItem().is(McvFog.C4.get()));
            if (!c4.isEmpty()) return c4.get(0);
        }
        return null;
    }

    @SubscribeEvent
    public static void onTick(ServerTickEvent.Post e) {
        MinecraftServer server = e.getServer();
        if (server.getTickCount() % 5 != 0) return;
        ItemEntity item = find(server);
        if (item != current) {
            if (current != null) server.getScoreboard().removePlayerFromTeam(current.getStringUUID());
            LIT.clear(); // a new entity id: no client shows an outline on it yet
            current = item;
            var t = server.getScoreboard().getPlayerTeam("mcv.t");
            if (item != null && t != null) server.getScoreboard().addPlayerToTeam(item.getStringUUID(), t); // outline colour = team colour (gold)
        }
        for (ServerPlayer p : server.getPlayerList().getPlayers()) {
            String team = item == null || p.level() != item.level() ? null : team(p);
            boolean on = team != null && glow(team, "mcv.ct".equals(team) && sees(p, item));
            if (on != LIT.contains(p.getUUID())) {
                if (on) LIT.add(p.getUUID()); else LIT.remove(p.getUUID());
                p.connection.send(new ClientboundSetEntityDataPacket(item.getId(), List.of(flags(item, on))));
            }
            BlockPos want = "mcv.t".equals(team) ? item.blockPosition() : null;
            if (!Objects.equals(want, MARKED.get(p.getUUID()))) {
                if (want == null) MARKED.remove(p.getUUID()); else MARKED.put(p.getUUID(), want);
                PacketDistributor.sendToPlayer(p, new Mark(Optional.ofNullable(want)));
            }
        }
    }

    /** Shared flags (data id 0) of the item with the glowing bit (0x40) set or cleared. */
    private static SynchedEntityData.DataValue<Byte> flags(ItemEntity item, boolean glow) {
        byte b = 0;
        var all = item.getEntityData().getNonDefaultValues();
        if (all != null) for (var v : all) if (v.id() == 0 && v.value() instanceof Byte x) b = x;
        return new SynchedEntityData.DataValue<>(0, EntityDataSerializers.BYTE, (byte) (glow ? b | 0x40 : b & ~0x40));
    }

    /** The spawn data has the real (not glowing) flags: send ours again at the next check. */
    @SubscribeEvent
    public static void onTrack(PlayerEvent.StartTracking e) {
        if (e.getTarget() == current) LIT.remove(e.getEntity().getUUID());
    }

    @SubscribeEvent
    public static void onLeave(PlayerEvent.PlayerLoggedOutEvent e) {
        LIT.remove(e.getEntity().getUUID());
        MARKED.remove(e.getEntity().getUUID());
        TEST.remove(e.getEntity().getUUID());
    }

    @SubscribeEvent
    public static void onStop(ServerStoppingEvent e) { // Stopping: the saved scoreboard must not keep the item in the team
        if (current != null) e.getServer().getScoreboard().removePlayerFromTeam(current.getStringUUID());
        LIT.clear();
        MARKED.clear();
        TEST.clear();
        current = testItem = null;
    }

    @SubscribeEvent
    public static void onCommands(RegisterCommandsEvent e) { // merged into the /mcv bomb of McvFog
        e.getDispatcher().register(Commands.literal("mcv").then(Commands.literal("bomb").then(Commands.literal("mark").requires(s -> s.hasPermission(2))
                .then(Commands.literal("test")
                        .then(Commands.literal("t").executes(ctx -> test(ctx.getSource().getPlayerOrException(), "mcv.t")))
                        .then(Commands.literal("ct").executes(ctx -> test(ctx.getSource().getPlayerOrException(), "mcv.ct")))
                        .then(Commands.literal("clear").executes(ctx -> {
                            TEST.clear();
                            if (testItem != null) testItem.discard();
                            testItem = null;
                            return 1;
                        }))))));
    }

    /** A C4 that nobody can pick up, 3 blocks ahead. The caller counts as that team. */
    private static int test(ServerPlayer p, String team) {
        if (testItem != null) testItem.discard();
        Vec3 look = p.getLookAngle().multiply(1, 0, 1).normalize().scale(3), at = p.position().add(look);
        testItem = new ItemEntity(p.serverLevel(), at.x, at.y + 0.5, at.z, new ItemStack(McvFog.C4.get()), 0, 0, 0);
        testItem.setNeverPickUp();
        testItem.setUnlimitedLifetime();
        testItem.setInvulnerable(true);
        p.serverLevel().addFreshEntity(testItem);
        TEST.clear();
        TEST.put(p.getUUID(), team);
        p.sendSystemMessage(Component.literal("Test bomb dropped, you are " + (team.equals("mcv.t") ? "T" : "CT")));
        return 1;
    }

    /** Only loaded with Xaero's Minimap; its world map reads the same third party waypoints. Client side. */
    private static final class Xaero {
        private static xaero.hud.minimap.waypoint.thirdparty.ThirdPartyWaypoints shown;

        static void set(BlockPos pos) {
            if (shown != null) shown.remove("bomb");
            shown = null;
            if (pos == null) return;
            var session = xaero.hud.minimap.BuiltInHudModules.MINIMAP.getCurrentSession();
            var world = session == null ? null : session.getWorldManager().getCurrentWorld();
            if (world == null) return;
            shown = world.getContainer().getThirdPartyWaypointManager().get(McvFog.id("bomb"));
            shown.add("bomb", new xaero.common.minimap.waypoints.Waypoint(pos.getX(), pos.getY(), pos.getZ(), "Bomb", "B",
                    xaero.hud.minimap.waypoint.WaypointColor.GOLD, xaero.hud.minimap.waypoint.WaypointPurpose.NORMAL));
        }
    }

    private BombMark() {}
}
