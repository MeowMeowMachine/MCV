package mcv.mcvfog;

import com.mojang.blaze3d.vertex.DefaultVertexFormat;
import com.mojang.blaze3d.vertex.VertexConsumer;
import com.mojang.blaze3d.vertex.VertexFormat;
import com.mojang.brigadier.builder.LiteralArgumentBuilder;
import com.mojang.brigadier.exceptions.CommandSyntaxException;
import net.minecraft.client.Camera;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.RenderStateShard;
import net.minecraft.client.renderer.RenderType;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.commands.Commands;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.phys.Vec3;
import net.neoforged.api.distmarker.Dist;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.neoforge.client.event.ClientTickEvent;
import net.neoforged.neoforge.client.event.RegisterClientCommandsEvent;
import net.neoforged.neoforge.client.event.RenderLevelStageEvent;
import net.neoforged.neoforge.event.RegisterCommandsEvent;
import net.neoforged.neoforge.event.tick.ServerTickEvent;
import net.neoforged.neoforge.network.PacketDistributor;
import org.joml.Matrix4f;
import org.joml.Vector3f;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Muzzle flash of every shot, seen by the other players: the counter to thermal scopes. Big for heavy calibers, small for pistols,
 * one class smaller with a silencer. Drawn without fog and after the weather, so it shows through the storm; walls hide it
 * (depth test), but it never writes depth: players, held items and name tags drawn after it (Iris and Sodium draw entities late)
 * stay visible behind it.
 *
 * No own payload: the server sends a Tracer that is too short to be drawn as one (under 0.1 blocks, see Ballistics.after).
 * From = the muzzle, length = size / 100. McvFogClient.tracer hands such markers to {@link #marker}.
 * The client puts it at the muzzle TaCZ draws for that player's gun (MuzzlePosMixin). The shooter gets no marker: his client
 * draws a small glow of its own at the first-person muzzle (Client.own).
 */
@EventBusSubscriber(modid = McvFog.MODID)
public final class MuzzleFlash {
    private static final double RANGE = 160;
    private static final long LIFE = 120_000_000L, OWN_LIFE = 50_000_000L; // ns; TaCZ shows its own first-person flash 51 ms
    /** Factor of each class: silenced pistol/SMG, pistol/SMG/shotgun, rifle, sniper/MG/DMR. A silencer is one class lower. */
    private static final float[] TIERS = {0.45F, 0.7F, 1.5F, 2.2F};

    /** Size from the damage of one bullet and the class of the gun: about 0.6 (pistol) to 9 (.50 BMG). Under 10 (marker length). */
    static float size(float damage, String type, boolean silent) {
        int tier = switch (type) {
            case "pistol", "smg", "shotgun" -> 0;
            case "sniper", "mg", "dmr" -> 2;
            default -> 1; // rifle
        };
        return Math.min(9.5F, (float) Math.pow(Math.max(damage, 1) / 7, 0.6) * TIERS[tier + 1 - (silent ? 1 : 0)]);
    }

    static McvFog.Tracer flash(Vec3 at, Vec3 dir, float size) {
        return new McvFog.Tracer(at.toVector3f(), at.add(dir.normalize().scale(size / 100)).toVector3f(), false, false);
    }

    /** Guess of the muzzle when TaCZ drew no third-person gun this frame (out of sight, server side): ahead of the eye, a bit right and low. */
    static Vec3 muzzle(Entity e, float partial) {
        Vec3 dir = e.getViewVector(partial), right = dir.cross(new Vec3(0, 1, 0));
        right = right.lengthSqr() < 1.0E-4 ? Vec3.directionFromRotation(0, e.getYRot() + 90) : right.normalize();
        Vec3 up = right.cross(dir).normalize();
        return e.getEyePosition(partial).add(dir.scale(0.9)).add(right.scale(0.25)).add(up.scale(-0.2));
    }

    // ---------------------------------------------------------------- one flash per shot

    /** Own class: only loaded when TaCZ is installed (Ballistics.register). */
    static final class Guns {
        static void shot(com.tacz.guns.api.event.common.GunShootEvent e) {
            var stack = e.getGunItemStack();
            var gun = com.tacz.guns.api.item.IGun.getIGunOrNull(stack);
            if (gun == null) return;
            var index = com.tacz.guns.api.TimelessAPI.getCommonGunIndex(gun.getGunId(stack)).orElse(null);
            if (index == null) return;
            boolean silent = gun.getAttachmentId(stack, com.tacz.guns.api.item.attachment.AttachmentType.MUZZLE).getPath().contains("silencer");
            float size = size(index.getGunData().getBulletData().getDamageAmount(), index.getType(), silent);
            LivingEntity shooter = e.getShooter();
            if (e.getLogicalSide().isClient()) { // the own shot comes from TaCZ's auto-fire timer thread too
                Client.ownLater(shooter, size);
                return;
            }
            if (!(shooter.level() instanceof ServerLevel level)) return;
            Vec3 at = muzzle(shooter, 1);
            PacketDistributor.sendToPlayersNear(level, shooter instanceof ServerPlayer p ? p : null, at.x, at.y, at.z, RANGE, flash(at, shooter.getLookAngle(), size));
        }
    }

    // ---------------------------------------------------------------- /mcv flash test <size> [silenced]

    private static final Map<String, Float> TEST = new LinkedHashMap<>(); // damage, as Glock, M4, M700, .50 BMG
    private static final Map<String, String> TEST_TYPE = Map.of("small", "pistol", "rifle", "rifle", "sniper", "sniper", "fifty", "sniper");
    static {
        TEST.put("small", 6F);
        TEST.put("rifle", 7F);
        TEST.put("sniper", 24F);
        TEST.put("fifty", 75F);
    }

    /** A spray of 3 seconds 30 blocks ahead, an armor stand right behind the flash: it must stay visible. */
    private record Spray(ServerPlayer player, Vec3 at, Vec3 dir, float size, Entity stand, int[] ticks) {}

    private static final List<Spray> SPRAYS = new ArrayList<>();

    @SubscribeEvent
    public static void onCommands(RegisterCommandsEvent e) { // merged into the /mcv of McvFog
        LiteralArgumentBuilder<CommandSourceStack> test = Commands.literal("test");
        TEST.forEach((name, damage) -> test.then(Commands.literal(name).executes(ctx -> test(ctx.getSource(), size(damage, TEST_TYPE.get(name), false), false))
                .then(Commands.literal("silenced").executes(ctx -> test(ctx.getSource(), size(damage, TEST_TYPE.get(name), true), true)))));
        e.getDispatcher().register(Commands.literal("mcv").then(Commands.literal("flash").requires(s -> s.hasPermission(2)).then(test)));
    }

    private static int test(CommandSourceStack src, float size, boolean silent) throws CommandSyntaxException {
        ServerPlayer p = src.getPlayerOrException();
        Vec3 dir = Vec3.directionFromRotation(0, p.getYRot()), at = p.getEyePosition().add(dir.scale(30));
        Entity stand = EntityType.ARMOR_STAND.create(p.serverLevel());
        if (stand != null) {
            Vec3 feet = at.add(dir.scale(1.5)).subtract(0, 1.6, 0);
            stand.moveTo(feet.x, feet.y, feet.z, p.getYRot() + 180, 0);
            stand.setCustomName(Component.literal("Behind the flash"));
            stand.setCustomNameVisible(true);
            stand.addTag("mcv.flash_test");
            p.serverLevel().addFreshEntity(stand);
        }
        SPRAYS.add(new Spray(p, at, dir, size, stand, new int[] {60}));
        PacketDistributor.sendToPlayer(p, flash(p.getEyePosition().add(dir.scale(120)), dir, size));
        src.sendSuccess(() -> Component.literal(String.format("Muzzle flash size %.1f%s: spray at 30 blocks for 3 s, an armor stand behind it, one at 120",
                size, silent ? " (silenced)" : "")), false);
        return 1;
    }

    @SubscribeEvent
    public static void onServerTick(ServerTickEvent.Post e) {
        if (SPRAYS.isEmpty()) return;
        SPRAYS.removeIf(s -> {
            if (--s.ticks[0] % 2 == 0 && !s.player.isRemoved()) PacketDistributor.sendToPlayer(s.player, flash(s.at, s.dir, s.size));
            if (s.ticks[0] > 0) return false;
            if (s.stand != null) s.stand.discard();
            return true;
        });
    }

    // ---------------------------------------------------------------- client

    /** shooter: the player whose gun it is (null: stays where the server put it). */
    private record Flash(float x, float y, float z, float size, boolean own, float spin, long born, Entity shooter) {}

    private record Seen(double x, double y, double z, long at) {}

    private static final List<Flash> FLASHES = new ArrayList<>();
    /** Muzzle of each third-person gun TaCZ drew lately, world position (MuzzlePosMixin). */
    private static final Map<Entity, Seen> MUZZLES = new java.util.WeakHashMap<>();

    public static void seen(Entity e, double x, double y, double z) { MUZZLES.put(e, new Seen(x, y, z, System.nanoTime())); }

    /** True if the tracer is a flash marker (then it is no tracer). Client main thread. */
    public static boolean marker(Vector3f from, Vector3f to, boolean silent) {
        float length = to.distance(from);
        if (length >= 0.1F) return false;
        var level = Minecraft.getInstance().level;
        Entity shooter = null; // the player at the marker, so the flash sits at his gun as this client draws it
        if (level != null) for (var p : level.players())
            if (p != Minecraft.getInstance().player && p.distanceToSqr(from.x, from.y, from.z) < 9 && (shooter == null || p.distanceToSqr(from.x, from.y, from.z) < shooter.distanceToSqr(from.x, from.y, from.z))) shooter = p;
        FLASHES.add(new Flash(from.x, from.y, from.z, length * 100, false, (float) (Math.random() * Math.PI), System.nanoTime(), shooter));
        return true;
    }

    @EventBusSubscriber(modid = McvFog.MODID, value = Dist.CLIENT)
    public static final class Client {
        private static int ownTest;
        private static float ownTestSize;

        /**
         * The shooter's own shot. First person: TaCZ already draws its flash texture at the gun for 51 ms; this adds only a small,
         * soft glow around the muzzle, no rays, so it lights the view a little and never blinds. Third person: the flash the others see.
         */
        static void ownLater(LivingEntity shooter, float size) { Minecraft.getInstance().execute(() -> own(shooter, size)); }

        static void own(LivingEntity shooter, float size) {
            Minecraft mc = Minecraft.getInstance();
            if (shooter != mc.player) return;
            if (!mc.options.getCameraType().isFirstPerson()) {
                Vec3 at = muzzle(shooter, mc.getTimer().getGameTimeDeltaPartialTick(false));
                FLASHES.add(new Flash((float) at.x, (float) at.y, (float) at.z, size, false, (float) (Math.random() * Math.PI), System.nanoTime(), shooter));
                return;
            }
            Camera cam = mc.gameRenderer.getMainCamera();
            Vector3f look = cam.getLookVector(), left = cam.getLeftVector(), up = cam.getUpVector();
            float aim = mc.player == null ? 0 : com.tacz.guns.api.client.gameplay.IClientPlayerGunOperator.fromLocalPlayer(mc.player)
                    .getClientAimingProgress(mc.getTimer().getGameTimeDeltaPartialTick(false));
            float side = -0.14F * (1 - aim), down = -0.12F + 0.07F * aim; // hip: right and low; aimed: centre, just under the sight
            Vec3 c = cam.getPosition();
            FLASHES.add(new Flash((float) c.x + look.x * 0.9F + left.x * side + up.x * down, (float) c.y + look.y * 0.9F + left.y * side + up.y * down,
                    (float) c.z + look.z * 0.9F + left.z * side + up.z * down, size, true, 0, System.nanoTime(), null));
        }

        /** /mcv flash test own [size]: the own glow alone, 3 s of spray. Client command, the other tests go on to the server. */
        @SubscribeEvent
        public static void onClientCommands(RegisterClientCommandsEvent e) {
            LiteralArgumentBuilder<CommandSourceStack> own = Commands.literal("own");
            TEST.forEach((name, damage) -> own.then(Commands.literal(name).executes(ctx -> ownTest(size(damage, TEST_TYPE.get(name), false)))));
            e.getDispatcher().register(Commands.literal("mcv").then(Commands.literal("flash").then(Commands.literal("test").then(own.executes(ctx -> ownTest(size(7, "rifle", false))))
                    .then(Commands.literal("thermal").executes(ctx -> { // the rifle spray with the dummy behind it; look through a thermal scope
                        var mc = Minecraft.getInstance();
                        mc.player.displayClientMessage(Component.literal("Aim a thermal scope at the stand."), true);
                        mc.player.connection.sendCommand("mcv flash test rifle");
                        return 1;
                    })))));
        }

        private static int ownTest(float size) {
            ownTest = 60;
            ownTestSize = size;
            return 1;
        }

        @SubscribeEvent
        public static void onTick(ClientTickEvent.Post e) {
            if (ownTest > 0 && --ownTest % 2 == 0 && Minecraft.getInstance().player != null) own(Minecraft.getInstance().player, ownTestSize);
        }

        @SubscribeEvent
        public static void onRender(RenderLevelStageEvent e) {
            if (e.getStage() != RenderLevelStageEvent.Stage.AFTER_WEATHER || FLASHES.isEmpty()) return;
            long now = System.nanoTime();
            FLASHES.removeIf(f -> now - f.born > (f.own ? OWN_LIFE : LIFE));
            if (FLASHES.isEmpty()) return;
            Camera cam = e.getCamera();
            Vec3 c = cam.getPosition();
            Vector3f left = cam.getLeftVector(), up = cam.getUpVector();
            var buffers = Minecraft.getInstance().renderBuffers().bufferSource();
            RenderType type = FlashType.TYPE;
            VertexConsumer v = buffers.getBuffer(type);
            Matrix4f m = e.getPoseStack().last().pose();
            float partial = e.getPartialTick().getGameTimeDeltaPartialTick(false);
            for (Flash f : FLASHES) {
                Vector3f p = new Vector3f(f.x - (float) c.x, f.y - (float) c.y, f.z - (float) c.z);
                if (f.shooter != null && !f.shooter.isRemoved()) { // follows the gun: TaCZ's muzzle of this frame, else the shoulder guess
                    Seen s = MUZZLES.get(f.shooter);
                    Vec3 at = s != null && now - s.at < 100_000_000L ? new Vec3(s.x, s.y, s.z) : muzzle(f.shooter, partial);
                    p.set(at.x - c.x, at.y - c.y, at.z - c.z);
                }
                float dist = p.length();
                if (f.own) {
                    float fade = 1 - (now - f.born) / (float) OWN_LIFE;
                    disc(v, m, p, left, up, 0.05F + 0.012F * f.size, 1, 0.75F, 0.4F, 0.3F * fade);
                    continue;
                }
                if (dist > RANGE || dist < 0.5F) continue;
                float fade = 1 - (now - f.born) / (float) LIFE, size = f.size;
                float r = Math.max(size * 0.6F, dist * 0.007F * size); // never smaller than a few pixels far away
                Vector3f toCam = new Vector3f(p).normalize().mul(-0.002F * dist); // layers a bit closer each
                disc(v, m, p, left, up, r * 1.8F, 1, 0.5F, 0.1F, 0.55F * fade);
                p.add(toCam);
                for (int i = 0; i < 5; i++) {
                    double a = f.spin + i * Math.PI * 2 / 5;
                    spike(v, m, p, left, up, (float) Math.cos(a), (float) Math.sin(a), r * 3, r * 0.25F, fade);
                }
                p.add(toCam);
                disc(v, m, p, left, up, r * 0.8F, 1, 0.95F, 0.75F, 0.85F * fade); // never fully opaque: a player right behind shows through
                if (Thermal.on()) HEAT.add(new float[]{p.x, p.y, p.z, r * 2.7F, fade});
            }
            buffers.endBatch(type);
            heat(m, left, up);
        }

        /** Flashes for the thermal picture of this frame: x, y, z (camera space), radius, fade. */
        private static final List<float[]> HEAT = new ArrayList<>();
        private static java.lang.reflect.Field maskField;

        /**
         * Through a TaCZ thermal scope the lens shows heat = mix(cold, hot, mask.r) (scope_lens.fsh). The mask is TaCZ's own target
         * with only the heat-source bodies in it (ScopeThermalRenderer.onWorldStage, AFTER_PARTICLES); the normal frame adds at most a
         * dim 0.24 of brightness. So the flash adds itself to that mask here: white hot in the middle, soft edge, depth tested against
         * the scene (walls still hide it), max blend so a body under it stays as hot as it was. Gone with the flash.
         */
        private static void heat(Matrix4f m, Vector3f left, Vector3f up) {
            if (HEAT.isEmpty()) return;
            try {
                var main = Minecraft.getInstance().getMainRenderTarget();
                if (!com.tacz.guns.client.renderer.scope.ScopeThermalRenderer.isReady(main.width, main.height)) return;
                if (maskField == null) {
                    maskField = com.tacz.guns.client.renderer.scope.ScopeThermalRenderer.class.getDeclaredField("target");
                    maskField.setAccessible(true);
                }
                var mask = (com.mojang.blaze3d.pipeline.RenderTarget) maskField.get(null);
                if (mask == null) return;
                int bound = org.lwjgl.opengl.GL11.glGetInteger(org.lwjgl.opengl.GL30.GL_FRAMEBUFFER_BINDING);
                mask.bindWrite(false);
                com.tacz.guns.client.renderer.scope.ScopeThermalRenderer.attachSceneDepth(org.lwjgl.opengl.GL11.GL_TEXTURE, main.getDepthTextureId(), 0);
                com.mojang.blaze3d.systems.RenderSystem.enableDepthTest();
                com.mojang.blaze3d.systems.RenderSystem.depthFunc(org.lwjgl.opengl.GL11.GL_LEQUAL);
                com.mojang.blaze3d.systems.RenderSystem.depthMask(false);
                com.mojang.blaze3d.systems.RenderSystem.disableCull();
                com.mojang.blaze3d.systems.RenderSystem.enableBlend();
                com.mojang.blaze3d.systems.RenderSystem.blendEquation(org.lwjgl.opengl.GL14.GL_MAX);
                com.mojang.blaze3d.systems.RenderSystem.setShader(net.minecraft.client.renderer.GameRenderer::getPositionColorShader);
                var b = com.mojang.blaze3d.vertex.Tesselator.getInstance().begin(VertexFormat.Mode.QUADS, DefaultVertexFormat.POSITION_COLOR);
                for (float[] h : HEAT) {
                    Vector3f p = new Vector3f(h[0], h[1], h[2]);
                    for (int i = 0; i < 12; i++) {
                        double a0 = i * Math.PI / 6, a1 = (i + 1) * Math.PI / 6;
                        b.addVertex(m, p.x, p.y, p.z).setColor(h[4], h[4], h[4], 1);
                        b.addVertex(m, p.x, p.y, p.z).setColor(h[4], h[4], h[4], 1);
                        edge(b, m, p, left, up, h[3] * (float) Math.cos(a1), h[3] * (float) Math.sin(a1)).setColor(0, 0, 0, 1);
                        edge(b, m, p, left, up, h[3] * (float) Math.cos(a0), h[3] * (float) Math.sin(a0)).setColor(0, 0, 0, 1);
                    }
                }
                var mesh = b.build();
                if (mesh != null) com.mojang.blaze3d.vertex.BufferUploader.drawWithShader(mesh);
                com.mojang.blaze3d.systems.RenderSystem.blendEquation(org.lwjgl.opengl.GL14.GL_FUNC_ADD);
                com.mojang.blaze3d.systems.RenderSystem.defaultBlendFunc();
                com.mojang.blaze3d.systems.RenderSystem.disableBlend();
                com.mojang.blaze3d.systems.RenderSystem.enableCull();
                com.mojang.blaze3d.systems.RenderSystem.depthMask(true);
                com.tacz.guns.client.renderer.scope.ScopeThermalRenderer.attachSceneDepth(org.lwjgl.opengl.GL11.GL_TEXTURE, 0, 0);
                com.mojang.blaze3d.platform.GlStateManager._glBindFramebuffer(org.lwjgl.opengl.GL30.GL_FRAMEBUFFER, bound);
            } catch (ReflectiveOperationException | RuntimeException ignored) {
            } finally {
                HEAT.clear();
            }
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

    /** Like debugQuads (plain colour, no fog, alpha blend, depth tested), but it writes no depth (COLOR_WRITE). */
    private static final class FlashType extends RenderStateShard {
        static final RenderType TYPE = RenderType.create("mcvfog_flash", DefaultVertexFormat.POSITION_COLOR, VertexFormat.Mode.QUADS, 1536, false, true,
                RenderType.CompositeState.builder().setShaderState(POSITION_COLOR_SHADER).setTransparencyState(TRANSLUCENT_TRANSPARENCY)
                        .setCullState(NO_CULL).setWriteMaskState(COLOR_WRITE).createCompositeState(false));

        private FlashType() { super("", () -> {}, () -> {}); }
    }

    private MuzzleFlash() {}
}
