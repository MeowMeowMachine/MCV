package mcv.mcvfog;

import com.mojang.blaze3d.vertex.VertexConsumer;
import net.minecraft.client.DeltaTracker;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.screens.ChatScreen;
import net.minecraft.client.renderer.RenderType;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.util.Mth;
import net.minecraft.world.entity.EquipmentSlot;
import net.minecraft.world.entity.ai.attributes.AttributeModifier;
import net.minecraft.world.entity.ai.attributes.Attributes;
import net.neoforged.api.distmarker.Dist;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.neoforge.client.event.ComputeFovModifierEvent;
import net.neoforged.neoforge.client.event.RegisterGuiLayersEvent;
import net.neoforged.neoforge.client.gui.VanillaGuiLayers;
import org.joml.Matrix4f;

/** The Juggernaut Mask hides the edge of the screen. And no vest changes the field of view by its speed. Test: /mcv shop test mask|vest (Juggernaut). */
@EventBusSubscriber(modid = McvFog.MODID, value = Dist.CLIENT)
public final class JuggernautClient {
    private static final String MASK = "zerocontact:mask_tagilla_manhunt";
    /** Rounded rectangles in parts of the half screen: clear up to the first, black from the second on. Hides about a quarter of the screen (user: stronger armor, worse sight). */
    private static final float CLEAR = 0.78F, BLACK = 0.96F, OUT = 1.5F;
    private static final int PARTS = 96;

    /** First of all layers, the HUD stays readable. Rides and the intro hide it like every layer they do not know. */
    private static void draw(GuiGraphics g, DeltaTracker delta) {
        Minecraft mc = Minecraft.getInstance();
        if (mc.player == null || mc.getCameraEntity() != mc.player || mc.player.isSpectator() || !mc.options.getCameraType().isFirstPerson()) return;
        if (mc.screen != null && !(mc.screen instanceof ChatScreen)) return;
        if (!BuiltInRegistries.ITEM.getKey(mc.player.getItemBySlot(EquipmentSlot.HEAD).getItem()).toString().equals(MASK)) return;
        Matrix4f at = g.pose().last().pose();
        VertexConsumer to = g.bufferSource().getBuffer(RenderType.gui());
        float w = g.guiWidth() / 2F, h = g.guiHeight() / 2F;
        for (int i = 0; i < PARTS; i++) {
            float a = Mth.TWO_PI * i / PARTS, b = Mth.TWO_PI * (i + 1) / PARTS;
            ring(to, at, w, h, a, b, CLEAR, BLACK, 0, 0xFF000000);
            ring(to, at, w, h, a, b, BLACK, OUT, 0xFF000000, 0xFF000000);
        }
        g.flush();
    }

    private static void ring(VertexConsumer to, Matrix4f at, float w, float h, float a, float b, float in, float out, int inner, int outer) {
        point(to, at, w, h, a, in, inner);
        point(to, at, w, h, b, in, inner);
        point(to, at, w, h, b, out, outer);
        point(to, at, w, h, a, out, outer);
    }

    /** |x|^4 + |y|^4 = size^4 */
    private static void point(VertexConsumer to, Matrix4f at, float w, float h, float angle, float size, int color) {
        float x = Mth.cos(angle), y = Mth.sin(angle), r = size / (float) Math.pow(x * x * x * x + y * y * y * y, 0.25);
        to.addVertex(at, w + w * x * r, h + h * y * r, 0).setColor(color);
    }

    /** The mask also dampens everything its wearer hears (user: about 30 % less). Master gain only, the option itself stays. */
    private static final float HEAR = 0.7F;
    private static boolean muffled;

    @SubscribeEvent
    public static void onTick(net.neoforged.neoforge.client.event.ClientTickEvent.Post e) {
        Minecraft mc = Minecraft.getInstance();
        boolean worn = mc.player != null && !mc.player.isSpectator()
                && BuiltInRegistries.ITEM.getKey(mc.player.getItemBySlot(EquipmentSlot.HEAD).getItem()).toString().equals(MASK);
        if (worn == muffled && (!worn || mc.player.tickCount % 20 != 0)) return; // again every second: the volume slider resets the gain
        muffled = worn;
        var master = net.minecraft.sounds.SoundSource.MASTER;
        mc.getSoundManager().updateSourceVolume(master, mc.options.getSoundSourceVolume(master) * (worn ? HEAR : 1));
    }

    /** The game zooms with the speed of the player: take the part of the vest out again. */
    @SubscribeEvent
    public static void onFov(ComputeFovModifierEvent e) {
        var speed = e.getPlayer().getAttribute(Attributes.MOVEMENT_SPEED);
        AttributeModifier kit = speed == null ? null : speed.getModifier(McvFog.id("kit"));
        float walk = e.getPlayer().getAbilities().getWalkingSpeed();
        if (kit == null || walk == 0) return;
        double base = 1;
        for (AttributeModifier m : speed.getModifiers()) if (m.operation() == AttributeModifier.Operation.ADD_MULTIPLIED_BASE) base += m.amount();
        if (base <= 0 || base - kit.amount() <= 0) return;
        double now = speed.getValue(), without = now * (base - kit.amount()) / base;
        float scale = Minecraft.getInstance().options.fovEffectScale().get().floatValue(), fov = e.getFovModifier();
        e.setNewFovModifier(e.getNewFovModifier() * Mth.lerp(scale, 1, fov * (float) ((without / walk + 1) / (now / walk + 1))) / Mth.lerp(scale, 1, fov));
    }

    @EventBusSubscriber(modid = McvFog.MODID, value = Dist.CLIENT, bus = EventBusSubscriber.Bus.MOD)
    public static final class Layer {
        @SubscribeEvent
        public static void register(RegisterGuiLayersEvent e) { e.registerBelow(VanillaGuiLayers.CAMERA_OVERLAYS, McvFog.id("mask"), JuggernautClient::draw); } // below: the minimap (Xaero sits above CAMERA_OVERLAYS) and the HUD stay visible
    }

    private JuggernautClient() {}
}
