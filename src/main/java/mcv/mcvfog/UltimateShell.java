package mcv.mcvfog;

import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.renderer.LightTexture;
import net.minecraft.client.renderer.Sheets;
import net.minecraft.client.renderer.texture.OverlayTexture;
import net.minecraft.client.resources.model.ModelResourceLocation;
import net.minecraft.client.resources.sounds.AbstractTickableSoundInstance;
import net.minecraft.sounds.SoundSource;
import net.minecraft.util.RandomSource;
import net.neoforged.api.distmarker.Dist;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.neoforge.client.event.ClientTickEvent;
import net.neoforged.neoforge.client.event.ModelEvent;
import net.neoforged.neoforge.client.event.RenderLevelStageEvent;
import net.neoforged.neoforge.client.model.data.ModelData;

import java.util.ArrayList;
import java.util.List;

/** Artillery shells on their way down: model, smoke and whistle. Only a picture, the impact comes from the server (Ultimate.impact). */
@EventBusSubscriber(modid = McvFog.MODID, value = Dist.CLIENT)
public final class UltimateShell {
    /** Blocks per tick, and how many ticks before the impact it can be seen: 60 blocks in half a second. */
    private static final int SPEED = 6, SEEN = 10;
    private static final float SIZE = 1.3F; // the model is 2 blocks long
    private static final ModelResourceLocation MODEL = ModelResourceLocation.standalone(McvFog.id("item/artillery_shell"));

    private static final class Fall {
        final Ultimate.Falling to;
        final ClientLevel level;
        int left;

        Fall(Ultimate.Falling to, ClientLevel level) {
            this.to = to;
            this.level = level;
            left = to.ticks();
        }
    }

    /** Comes down with the shell, but never so high that nobody hears it. */
    private static final class Whistle extends AbstractTickableSoundInstance {
        private final Fall fall;

        Whistle(Fall fall) {
            super(McvFog.sound("ult_shell"), SoundSource.MASTER, RandomSource.create());
            this.fall = fall;
            volume = 4; // heard 64 blocks away
            x = fall.to.x();
            z = fall.to.z();
            tick();
        }

        @Override public void tick() {
            y = fall.to.y() + Math.clamp(fall.left * 3, 0, 30);
            if (fall.left <= 0) stop();
        }
    }

    private static final List<Fall> FALLS = new ArrayList<>();

    static void add(Ultimate.Falling f) {
        Minecraft mc = Minecraft.getInstance();
        if (mc.level == null) return;
        Fall fall = new Fall(f, mc.level);
        FALLS.add(fall);
        mc.getSoundManager().play(new Whistle(fall));
    }

    @SubscribeEvent
    public static void onTick(ClientTickEvent.Post e) {
        Minecraft mc = Minecraft.getInstance();
        if (FALLS.isEmpty() || mc.isPaused()) return;
        for (Fall f : FALLS) {
            if (f.level != mc.level) f.left = 0; // left the world
            else if (--f.left < SEEN && f.left >= 0) UltimateFxWorld.trail(f.to.x(), f.to.y() + f.left * SPEED + 2, f.to.z(), SPEED);
        }
        FALLS.removeIf(f -> f.left <= 0);
    }

    @SubscribeEvent
    public static void onRender(RenderLevelStageEvent e) {
        if (FALLS.isEmpty() || e.getStage() != RenderLevelStageEvent.Stage.AFTER_ENTITIES) return;
        Minecraft mc = Minecraft.getInstance();
        var model = mc.getModelManager().getModel(MODEL);
        var buffers = mc.renderBuffers().bufferSource();
        var type = Sheets.solidBlockSheet();
        var camera = e.getCamera().getPosition();
        var pose = e.getPoseStack();
        for (Fall f : FALLS) {
            double left = f.left - e.getPartialTick().getGameTimeDeltaPartialTick(false);
            if (left > SEEN || left < 0) continue;
            pose.pushPose();
            pose.translate(f.to.x() - camera.x, f.to.y() + left * SPEED - camera.y, f.to.z() - camera.z);
            pose.scale(SIZE, SIZE, SIZE);
            pose.translate(-0.5, 0, -0.5);
            mc.getBlockRenderer().getModelRenderer().renderModel(pose.last(), buffers.getBuffer(type), null, model, 1, 1, 1, LightTexture.FULL_BRIGHT, OverlayTexture.NO_OVERLAY, ModelData.EMPTY, null);
            pose.popPose();
        }
        buffers.endBatch(type);
    }

    @EventBusSubscriber(modid = McvFog.MODID, value = Dist.CLIENT, bus = EventBusSubscriber.Bus.MOD)
    public static final class Setup {
        @SubscribeEvent
        public static void models(ModelEvent.RegisterAdditional e) { e.register(MODEL); }
    }

    private UltimateShell() {}
}
