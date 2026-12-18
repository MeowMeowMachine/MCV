package mcv.mcvfog;

import net.minecraft.client.CameraType;
import net.minecraft.client.DeltaTracker;
import net.minecraft.client.KeyMapping;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.item.ItemStack;
import net.neoforged.api.distmarker.Dist;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.neoforge.client.event.ClientPlayerNetworkEvent;
import net.neoforged.neoforge.client.event.ClientTickEvent;
import net.neoforged.neoforge.client.event.InputEvent;
import net.neoforged.neoforge.client.event.MovementInputUpdateEvent;
import net.neoforged.neoforge.client.event.RegisterGuiLayersEvent;
import net.neoforged.neoforge.client.event.RenderPlayerEvent;
import net.neoforged.neoforge.network.PacketDistributor;

/** Client side of Spectate: keys of a locked player, name, health and hotbar of the watched one. The camera itself is set by the server. */
@EventBusSubscriber(modid = McvFog.MODID, value = Dist.CLIENT)
public final class SpectateClient {
    private static final ResourceLocation BAR = ResourceLocation.withDefaultNamespace("hud/hotbar"), HELD = ResourceLocation.withDefaultNamespace("hud/hotbar_selection");
    private static McvFog.Watch watch = McvFog.Watch.NONE;

    static void set(McvFog.Watch w) { watch = w; }

    private static boolean locked() {
        var p = Minecraft.getInstance().player;
        return watch.locked() && p != null && p.isSpectator();
    }

    private static boolean clicked(KeyMapping key) {
        boolean any = false;
        while (key.consumeClick()) any = true;
        return any;
    }

    /** Before the game looks at the keys. */
    @SubscribeEvent
    public static void onTick(ClientTickEvent.Pre e) {
        if (!locked()) return;
        var o = Minecraft.getInstance().options;
        boolean next = clicked(o.keyAttack), back = clicked(o.keyUse);
        if (next || back) PacketDistributor.sendToServer(new McvFog.Next(!next));
        for (KeyMapping key : o.keyHotbarSlots) clicked(key); // the teleport menu
        o.keySpectatorOutlines.setDown(false);                // players through walls
        if (!o.getCameraType().isFirstPerson()) o.setCameraType(CameraType.FIRST_PERSON);
    }

    /** Held keys: no chest or corpse opens through the eyes of the other one. */
    @SubscribeEvent
    public static void onClick(InputEvent.InteractionKeyMappingTriggered e) {
        if (!locked()) return;
        e.setCanceled(true);
        e.setSwingHand(false);
    }

    /** The middle button opens the teleport menu too. */
    @SubscribeEvent
    public static void onMouse(InputEvent.MouseButton.Pre e) {
        if (e.getButton() == 2 && Minecraft.getInstance().screen == null && locked()) e.setCanceled(true);
    }

    /** The wheel would change the speed of flying. */
    @SubscribeEvent
    public static void onWheel(InputEvent.MouseScrollingEvent e) { if (locked()) e.setCanceled(true); }

    @SubscribeEvent
    public static void onMove(MovementInputUpdateEvent e) {
        if (!locked()) return;
        var in = e.getInput();
        in.forwardImpulse = in.leftImpulse = 0;
        in.up = in.down = in.left = in.right = in.jumping = in.shiftKeyDown = false;
    }

    /** Others who look through the same eyes would have their heads in the picture. */
    @SubscribeEvent
    public static void onRender(RenderPlayerEvent.Pre e) {
        Minecraft mc = Minecraft.getInstance();
        if (e.getEntity().isSpectator() && (watch.locked() || mc.getCameraEntity() != mc.player)) e.setCanceled(true);
    }

    @SubscribeEvent
    public static void onLogout(ClientPlayerNetworkEvent.LoggingOut e) { watch = McvFog.Watch.NONE; }

    private static void draw(GuiGraphics g, DeltaTracker delta) {
        Minecraft mc = Minecraft.getInstance();
        if (watch.bar().isEmpty() || mc.options.hideGui || mc.player == null || !mc.player.isSpectator()) return;
        int x = g.guiWidth() / 2, y = g.guiHeight() - 22;
        g.blitSprite(BAR, x - 91, y, 182, 22);
        g.blitSprite(HELD, x - 92 + watch.slot() * 20, y - 1, 24, 23);
        for (int i = 0; i < watch.bar().size(); i++) {
            ItemStack item = watch.bar().get(i);
            g.renderItem(item, x - 88 + i * 20, y + 3);
            g.renderItemDecorations(mc.font, item, x - 88 + i * 20, y + 3);
        }
        var line = Component.empty().append(watch.name());
        if (mc.getCameraEntity() instanceof LivingEntity at && at != mc.player)
            line.append(Component.literal("   " + (int) Math.ceil(at.getHealth() / at.getMaxHealth() * 100) + " HP").withColor(0xFF5555));
        g.drawCenteredString(mc.font, line, x, y - 13, 0xFFFFFF);
        if (watch.more()) g.drawCenteredString(mc.font, "Left click: next   Right click: previous", x, y - 25, 0xAAAAAA);
    }

    @EventBusSubscriber(modid = McvFog.MODID, value = Dist.CLIENT, bus = EventBusSubscriber.Bus.MOD)
    public static final class Layer {
        @SubscribeEvent
        public static void register(RegisterGuiLayersEvent e) { e.registerAboveAll(McvFog.id("spectate"), SpectateClient::draw); }
    }

    private SpectateClient() {}
}
