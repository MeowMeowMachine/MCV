package mcv.mcvfog;

import com.mojang.blaze3d.vertex.VertexConsumer;
import com.mojang.brigadier.builder.LiteralArgumentBuilder;
import com.mojang.brigadier.exceptions.CommandSyntaxException;
import net.minecraft.client.Camera;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.RenderType;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.commands.Commands;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.phys.Vec3;
import net.neoforged.api.distmarker.Dist;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.neoforge.client.event.RenderLevelStageEvent;
import net.neoforged.neoforge.event.RegisterCommandsEvent;
import net.neoforged.neoforge.network.PacketDistributor;
import org.joml.Matrix4f;
import org.joml.Vector3f;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Muzzle flash of every shot, seen by the other players: the counter to thermal scopes. Big for heavy calibers, small for pistols,
 * a glimmer with a silencer. Drawn without fog and after the weather, so it shows through the storm; walls hide it (depth test).
 *
 * No own payload: the server sends a Tracer that is too short to be drawn as one (under 0.1 blocks, see Ballistics.after).
 * From = the muzzle, length = size / 100, silent = silencer. McvFogClient.tracer hands such markers to {@link #marker}.
 */
@EventBusSubscriber(modid = McvFog.MODID)
public final class MuzzleFlash {
    private static final double RANGE = 160;
    private static final long LIFE = 120_000_000L; // ns

    /** Size from the damage of one shot (all pellets) and the class of the gun: about 0.6 (pistol) to 6 (.50 BMG). */
    static float size(float damage, String type) {
        float f = switch (type) {
            case "pistol", "smg", "shotgun" -> 0.7F;
            case "sniper", "mg", "dmr" -> 1.5F;
            default -> 1;
        };
        return Math.min(6, (float) Math.pow(Math.max(damage, 1) / 7, 0.75) * f);
    }

    static McvFog.Tracer flash(Vec3 at, Vec3 dir, float size, boolean silent) {
        return new McvFog.Tracer(at.toVector3f(), at.add(dir.normalize().scale(size / 100)).toVector3f(), silent, false);
    }

    // ---------------------------------------------------------------- server: one flash per shot

    /** Own class: only loaded when TaCZ is installed (Ballistics.register). */
    static final class Guns {
        static void shot(com.tacz.guns.api.event.common.GunShootEvent e) {
            if (e.getLogicalSide().isClient() || !(e.getShooter().level() instanceof ServerLevel level)) return;
            var stack = e.getGunItemStack();
            var gun = com.tacz.guns.api.item.IGun.getIGunOrNull(stack);
            if (gun == null) return;
            var index = com.tacz.guns.api.TimelessAPI.getCommonGunIndex(gun.getGunId(stack)).orElse(null);
            if (index == null) return;
            float size = size(index.getGunData().getBulletData().getDamageAmount(), index.getType());
            boolean silent = gun.getAttachmentId(stack, com.tacz.guns.api.item.attachment.AttachmentType.MUZZLE).getPath().contains("silencer");
            var shooter = e.getShooter();
            Vec3 dir = shooter.getLookAngle(), at = shooter.getEyePosition().add(dir).add(0, -0.15, 0);
            PacketDistributor.sendToPlayersNear(level, shooter instanceof ServerPlayer p ? p : null, at.x, at.y, at.z, RANGE, flash(at, dir, size, silent));
        }
    }

    // ---------------------------------------------------------------- /mcv flash test <size>

    private static final Map<String, Float> TEST = new LinkedHashMap<>();
    static {
        TEST.put("small", size(6, "pistol"));
        TEST.put("rifle", size(13, "rifle"));
        TEST.put("sniper", size(24, "sniper"));
        TEST.put("fifty", size(75, "sniper"));
    }

    @SubscribeEvent
    public static void onCommands(RegisterCommandsEvent e) { // merged into the /mcv of McvFog
        LiteralArgumentBuilder<CommandSourceStack> test = Commands.literal("test");
        TEST.forEach((name, size) -> test.then(Commands.literal(name).executes(ctx -> test(ctx.getSource(), size))));
        e.getDispatcher().register(Commands.literal("mcv").then(Commands.literal("flash").requires(s -> s.hasPermission(2)).then(test)));
    }

    /** One flash 30 and one 120 blocks ahead at eye height, only for the tester. */
    private static int test(CommandSourceStack src, float size) throws CommandSyntaxException {
        ServerPlayer p = src.getPlayerOrException();
        Vec3 dir = Vec3.directionFromRotation(0, p.getYRot());
        for (int d : new int[] {30, 120}) PacketDistributor.sendToPlayer(p, flash(p.getEyePosition().add(dir.scale(d)), dir, size, false));
        src.sendSuccess(() -> Component.literal("Muzzle flash at 30 and 120 blocks"), false);
        return 1;
    }

    // ---------------------------------------------------------------- client

    private record Flash(float x, float y, float z, float size, boolean silent, float spin, long born) {}

    private static final List<Flash> FLASHES = new ArrayList<>();

    /** True if the tracer is a flash marker (then it is no tracer). Client main thread. */
    public static boolean marker(Vector3f from, Vector3f to, boolean silent) {
        float length = to.distance(from);
        if (length >= 0.1F) return false;
        FLASHES.add(new Flash(from.x, from.y, from.z, length * 100, silent, (float) (Math.random() * Math.PI), System.nanoTime()));
        return true;
    }

    @EventBusSubscriber(modid = McvFog.MODID, value = Dist.CLIENT)
    public static final class Client {
        @SubscribeEvent
        public static void onRender(RenderLevelStageEvent e) {
            if (e.getStage() != RenderLevelStageEvent.Stage.AFTER_WEATHER || FLASHES.isEmpty()) return;
            long now = System.nanoTime();
            FLASHES.removeIf(f -> now - f.born > LIFE);
            if (FLASHES.isEmpty()) return;
            Camera cam = e.getCamera();
            Vec3 c = cam.getPosition();
            Vector3f left = cam.getLeftVector(), up = cam.getUpVector();
            var buffers = Minecraft.getInstance().renderBuffers().bufferSource();
            RenderType type = RenderType.debugQuads(); // plain colour, no fog, alpha blend, depth tested
            VertexConsumer v = buffers.getBuffer(type);
            Matrix4f m = e.getPoseStack().last().pose();
            for (Flash f : FLASHES) {
                Vector3f p = new Vector3f(f.x - (float) c.x, f.y - (float) c.y, f.z - (float) c.z);
                float dist = p.length();
                if (dist > RANGE || dist < 0.5F) continue;
                float fade = 1 - (now - f.born) / (float) LIFE, size = f.silent ? f.size * 0.3F : f.size;
                float r = Math.max(size * 0.6F, dist * 0.007F * size); // never smaller than a few pixels far away
                Vector3f toCam = new Vector3f(p).normalize().mul(-0.002F * dist); // layers a bit closer each, no z-fighting
                disc(v, m, p, left, up, r * 1.8F, 1, 0.5F, 0.1F, 0.55F * fade);
                p.add(toCam);
                if (!f.silent) for (int i = 0; i < 5; i++) {
                    double a = f.spin + i * Math.PI * 2 / 5;
                    spike(v, m, p, left, up, (float) Math.cos(a), (float) Math.sin(a), r * 3, r * 0.25F, fade);
                }
                p.add(toCam);
                disc(v, m, p, left, up, r * 0.8F, 1, 0.95F, 0.75F, fade);
            }
            buffers.endBatch(type);
        }

        /** Bright centre, clear edge: 12 triangles as quads with a doubled centre. */
        private static void disc(VertexConsumer v, Matrix4f m, Vector3f p, Vector3f left, Vector3f up, float r, float red, float g, float b, float a) {
            for (int i = 0; i < 12; i++) {
                double a0 = i * Math.PI / 6, a1 = (i + 1) * Math.PI / 6;
                v.addVertex(m, p.x, p.y, p.z).setColor(red, g, b, a);
                v.addVertex(m, p.x, p.y, p.z).setColor(red, g, b, a);
                edge(v, m, p, left, up, r * (float) Math.cos(a1), r * (float) Math.sin(a1)).setColor(red, g * 0.6F, b * 0.3F, 0.01F);
                edge(v, m, p, left, up, r * (float) Math.cos(a0), r * (float) Math.sin(a0)).setColor(red, g * 0.6F, b * 0.3F, 0.01F);
            }
        }

        /** A thin ray from the centre outwards in screen direction (x, y). */
        private static void spike(VertexConsumer v, Matrix4f m, Vector3f p, Vector3f left, Vector3f up, float x, float y, float length, float width, float a) {
            edge(v, m, p, left, up, -y * width, x * width).setColor(1, 0.85F, 0.5F, a);
            edge(v, m, p, left, up, x * length, y * length).setColor(1, 0.6F, 0.2F, 0.01F);
            edge(v, m, p, left, up, x * length, y * length).setColor(1, 0.6F, 0.2F, 0.01F);
            edge(v, m, p, left, up, y * width, -x * width).setColor(1, 0.85F, 0.5F, a);
        }

        private static VertexConsumer edge(VertexConsumer v, Matrix4f m, Vector3f p, Vector3f left, Vector3f up, float x, float y) {
            return v.addVertex(m, p.x + left.x * x + up.x * y, p.y + left.y * x + up.y * y, p.z + left.z * x + up.z * y);
        }
    }

    private MuzzleFlash() {}
}
