package mcv.mcvfog;

import com.mojang.blaze3d.platform.InputConstants;
import net.minecraft.client.CameraType;
import net.minecraft.client.KeyMapping;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.components.toasts.SystemToast;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.Component;
import net.neoforged.api.distmarker.Dist;
import net.neoforged.bus.api.EventPriority;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.fml.loading.FMLPaths;
import net.neoforged.neoforge.client.event.ClientTickEvent;
import net.neoforged.neoforge.client.event.ScreenEvent;
import net.neoforged.neoforge.client.gui.ModListScreen;

import java.nio.file.Files;
import java.util.List;
import java.util.Locale;

/**
 * Settings nobody may change in the game: the view from behind (F5) and the config screens of all mods.
 * An (empty) file config/mcv_unlock.txt turns this off, read at the start of the game.
 */
@EventBusSubscriber(modid = McvFog.MODID, value = Dist.CLIENT)
final class Locked {
    private static final boolean OPEN = Files.exists(FMLPaths.CONFIGDIR.get().resolve("mcv_unlock.txt"));
    /** Graphics, shaders and microphone: everybody needs them. Axiom (com.moulberry): the map is built with it. Easy NPC: its wand only comes from the creative menu. */
    private static final List<String> ALLOWED = List.of("net.minecraft.", "com.mojang.", "mcv.", "net.caffeinemc.", "net.irisshaders.", "de.maxhenkel.voicechat.", "com.moulberry.", "de.markusbordihn.easynpc.");

    @SubscribeEvent(priority = EventPriority.HIGHEST)
    public static void onScreen(ScreenEvent.Opening e) {
        Screen to = e.getNewScreen();
        if (OPEN || to == null || !config(to.getClass(), e.getCurrentScreen() instanceof ModListScreen)) return;
        e.setCanceled(true);
        SystemToast.add(Minecraft.getInstance().getToasts(), SystemToast.SystemToastId.PERIODIC_NOTIFICATION, Component.literal("Locked"), Component.literal("Mod settings cannot be changed"));
    }

    /** From the mod list only the config button opens a screen of a mod. Keys and buttons elsewhere: the name tells it. */
    private static boolean config(Class<?> screen, boolean modList) {
        if (ALLOWED.stream().anyMatch(screen.getName()::startsWith)) return false;
        for (Class<?> c = screen; c != null && !c.getName().startsWith("net.minecraft."); c = c.getSuperclass()) {
            String name = c.getName().toLowerCase(Locale.ROOT);
            if (modList || name.contains("config") || name.contains("setting") || name.contains("option")) return true;
        }
        return false;
    }

    /** Before the game and other mods look at their keys. Creative mode may look from behind (building). */
    @SubscribeEvent(priority = EventPriority.HIGHEST)
    public static void onTick(ClientTickEvent.Pre e) {
        Minecraft mc = Minecraft.getInstance();
        // Ctrl+Z and Ctrl+Y belong to Axiom (undo, redo). Z and Y alone are keys of Xaero and TaCZ, they opened a screen at the same time
        if (mc.player != null && mc.player.isCreative() && Screen.hasControlDown()) for (KeyMapping key : mc.options.keyMappings) {
            int k = key.getKey().getValue();
            if ((k == InputConstants.KEY_Y || k == InputConstants.KEY_Z) && !key.getName().contains("axiom")) while (key.consumeClick()) {}
        }
        if (OPEN || mc.player == null || mc.player.isCreative()) return;
        while (mc.options.keyTogglePerspective.consumeClick()) {}
        if (!mc.options.getCameraType().isFirstPerson()) mc.options.setCameraType(CameraType.FIRST_PERSON);
    }

    private Locked() {}
}
