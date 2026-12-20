package mcv.mcvfog;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.mojang.blaze3d.vertex.VertexConsumer;
import io.netty.buffer.ByteBuf;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.RenderType;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.network.codec.ByteBufCodecs;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.server.MinecraftServer;
import net.minecraft.world.level.Level;
import net.minecraft.world.phys.Vec3;
import net.minecraft.world.phys.shapes.VoxelShape;
import net.neoforged.api.distmarker.Dist;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.neoforge.client.event.ClientTickEvent;
import net.neoforged.neoforge.client.event.RenderLevelStageEvent;
import net.neoforged.neoforge.event.tick.ServerTickEvent;
import net.neoforged.neoforge.network.PacketDistributor;
import net.neoforged.neoforge.network.registration.PayloadRegistrar;
import org.joml.Matrix4f;

import java.util.ArrayList;
import java.util.List;

/**
 * Glowing outline of the bomb sites of the current map: a low amber band on the ground along the edge of the plant area.
 * Depth-tested, so walls hide it. The server sends the boxes (world x0 z0 x1 z1 y) every 5 s; the client finds the floor per edge cell.
 */
@EventBusSubscriber(modid = McvFog.MODID)
public final class SiteGlow {
    record Boxes(List<Integer> v) implements CustomPacketPayload {
        static final Type<Boxes> TYPE = new Type<>(McvFog.id("site_glow"));
        static final StreamCodec<ByteBuf, Boxes> CODEC = ByteBufCodecs.VAR_INT.apply(ByteBufCodecs.list()).map(Boxes::new, Boxes::v);
        @Override public Type<Boxes> type() { return TYPE; }
    }

    /** From PassFilm.register. */
    static void register(PayloadRegistrar r) {
        r.playToClient(Boxes.TYPE, Boxes.CODEC, (p, ctx) -> ctx.enqueueWork(() -> Client.set(p.v())));
    }

    @SubscribeEvent
    public static void onTick(ServerTickEvent.Post e) {
        MinecraftServer server = e.getServer();
        if (server.getTickCount() % 100 != 7) return;
        PacketDistributor.sendToAllPlayers(new Boxes(boxes(server)));
    }

    /** x0 z0 x1 z1 y per site, world coordinates; empty when the current map is not placed. */
    static List<Integer> boxes(MinecraftServer server) {
        List<Integer> out = new ArrayList<>();
        String key = server.getCommandStorage().get(Maps.GAME).getString("map");
        JsonObject map = key.isEmpty() ? null : Maps.map(server, key);
        BlockPos o = map == null ? null : Maps.origin(server, key);
        if (o == null || !map.has("sites")) return out;
        for (var site : map.getAsJsonObject("sites").entrySet()) {
            JsonArray a = site.getValue().getAsJsonArray();
            int y = o.getY() + a.get(1).getAsInt();
            if (a.size() >= 8) out.addAll(List.of(o.getX() + a.get(4).getAsInt(), o.getZ() + a.get(5).getAsInt(), o.getX() + a.get(6).getAsInt(), o.getZ() + a.get(7).getAsInt(), y));
            else {
                int x = o.getX() + a.get(0).getAsInt(), z = o.getZ() + a.get(2).getAsInt(), r = a.get(3).getAsInt();
                out.addAll(List.of(x - r, z - r, x + r, z + r, y));
            }
        }
        return out;
    }

    @EventBusSubscriber(modid = McvFog.MODID, value = Dist.CLIENT)
    static final class Client {
        private static final float HIGH = 0.7F;
        private static List<Integer> boxes = List.of();
        /** Edge pieces: x0 z0 x1 z1 floor-y (one side of one cell). */
        private static final List<float[]> EDGES = new ArrayList<>();

        static void set(List<Integer> v) {
            boxes = v;
            build();
        }

        @SubscribeEvent
        public static void onTick(ClientTickEvent.Post e) {
            Level level = Minecraft.getInstance().level;
            if (!boxes.isEmpty() && level != null && level.getGameTime() % 40 == 0) build(); // chunks load later, blocks change
        }

        private static void build() {
            EDGES.clear();
            Level level = Minecraft.getInstance().level;
            if (level == null) return;
            for (int i = 0; i + 4 < boxes.size(); i += 5) {
                int x0 = boxes.get(i), z0 = boxes.get(i + 1), x1 = boxes.get(i + 2), z1 = boxes.get(i + 3), y = boxes.get(i + 4);
                for (int x = x0; x <= x1; x++)
                    for (int z = z0; z <= z1; z++) {
                        boolean w = x == x0, east = x == x1, n = z == z0, s = z == z1;
                        if (!(w || east || n || s)) continue;
                        float f = floor(level, x, y, z);
                        if (Float.isNaN(f)) continue;
                        if (w) EDGES.add(new float[]{x, z, x, z + 1, f});
                        if (east) EDGES.add(new float[]{x + 1, z, x + 1, z + 1, f});
                        if (n) EDGES.add(new float[]{x, z, x + 1, z, f});
                        if (s) EDGES.add(new float[]{x, z + 1, x + 1, z + 1, f});
                    }
            }
        }

        /** Top of the first solid block from y+3 down to y-3; NaN when there is none or the chunk is not loaded. */
        private static float floor(Level level, int x, int y, int z) {
            for (int h = y + 3; h >= y - 3; h--) {
                BlockPos p = new BlockPos(x, h, z);
                if (!level.isLoaded(p)) return Float.NaN;
                VoxelShape shape = level.getBlockState(p).getCollisionShape(level, p);
                if (!shape.isEmpty() && !level.getBlockState(p).is(net.minecraft.world.level.block.Blocks.BARRIER)) return (float) (h + shape.max(Direction.Axis.Y));
            }
            return Float.NaN;
        }

        @SubscribeEvent
        public static void onRender(RenderLevelStageEvent e) {
            if (e.getStage() != RenderLevelStageEvent.Stage.AFTER_TRANSLUCENT_BLOCKS || EDGES.isEmpty()) return;
            Vec3 c = e.getCamera().getPosition();
            var buffers = Minecraft.getInstance().renderBuffers().bufferSource();
            VertexConsumer v = buffers.getBuffer(RenderType.debugQuads());
            Matrix4f m = e.getPoseStack().last().pose();
            float pulse = 0.45F + 0.15F * (float) Math.sin(System.currentTimeMillis() / 400.0);
            for (float[] g : EDGES) {
                if (Math.abs(g[0] - c.x) > 96 || Math.abs(g[1] - c.z) > 96) continue;
                float ax = (float) (g[0] - c.x), az = (float) (g[1] - c.z), bx = (float) (g[2] - c.x), bz = (float) (g[3] - c.z);
                float lo = (float) (g[4] + 0.02 - c.y), hi = lo + HIGH;
                v.addVertex(m, ax, lo, az).setColor(1F, 0.72F, 0.15F, pulse);
                v.addVertex(m, bx, lo, bz).setColor(1F, 0.72F, 0.15F, pulse);
                v.addVertex(m, bx, hi, bz).setColor(1F, 0.8F, 0.3F, 0F);
                v.addVertex(m, ax, hi, az).setColor(1F, 0.8F, 0.3F, 0F);
            }
            buffers.endBatch(RenderType.debugQuads());
        }
    }

    private SiteGlow() {}
}
