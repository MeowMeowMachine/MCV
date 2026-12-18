package mcv.mcvfog;

import com.mojang.blaze3d.platform.InputConstants;
import com.tacz.guns.api.TimelessAPI;
import com.tacz.guns.api.item.IGun;
import net.minecraft.client.KeyMapping;
import net.minecraft.client.Minecraft;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.util.Mth;
import net.minecraft.world.item.ItemStack;
import net.neoforged.api.distmarker.Dist;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.ModList;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.neoforge.client.event.ClientTickEvent;
import net.neoforged.neoforge.client.event.RegisterKeyMappingsEvent;
import net.neoforged.neoforge.client.event.RenderFrameEvent;
import net.neoforged.neoforge.client.event.RenderGuiEvent;

import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.MethodType;

/**
 * Hold breath: aiming with a TaCZ gun sways a little (more in a storm). The key (mouse button 4) while aiming steadies the
 * gun: less sway, weather shake and recoil, much steadier with a sniper. Letting go early costs little, running out of air
 * costs a lot. The sway turns the player for real, so bullets go where the sight points.
 */
@EventBusSubscriber(modid = McvFog.MODID, value = Dist.CLIENT)
public final class Breath {
    // Values to tune. Times in ticks, the rest are factors.
    private static final float AIR = 100, MIN_AIR = 20, REFILL = 240;       // hold time, needed to start, empty to full
    private static final float SWAY = 0.16F;                                // degrees in calm weather
    private static final float HOLD_SWAY = 0.55F, HOLD_SWAY_SNIPER = 0.1F, HOLD_RECOIL = 0.5F;
    private static final float EARLY_SWAY = 1.4F, EMPTY_SWAY = 3, EMPTY_RECOIL = 1.5F;
    private static final int EARLY_TIME = 20, EMPTY_TIME = 60;

    private static final KeyMapping KEY = new KeyMapping("key.mcvfog.breath", InputConstants.Type.MOUSE, 3, "key.categories.mcvfog");

    static int lungs;                                               // perk level, +20 % air each
    private static float air = AIR;
    private static int gasp, gaspTotal;
    private static boolean holding, blocked, empty;                 // blocked: key must be released first; empty: kind of gasp
    private static float sway;                                      // current amplitude in degrees, smoothed
    private static float lastYaw, lastPitch;
    private static double time;

    private static MethodHandle fromLocalPlayer, isAim;
    private static boolean tried;

    public static float recoil() { return holding ? HOLD_RECOIL : gasp > 0 && empty ? EMPTY_RECOIL : 1; }
    /** Factor for the weather shake of the camera. */
    static float shake() { return holding ? 0.3F : 1; }

    private static float maxAir() { return AIR * (1 + 0.2F * lungs); }

    /** Only loaded with TaCZ. */
    private static final class Guns {
        static boolean sniper(ItemStack stack) {
            IGun gun = IGun.getIGunOrNull(stack);
            return gun != null && TimelessAPI.getCommonGunIndex(gun.getGunId(stack)).map(i -> i.getType().equals("sniper")).orElse(false);
        }
    }

    private static boolean aiming(LocalPlayer player) {
        if (!tried) {
            tried = true;
            if (ModList.get().isLoaded("tacz")) try {
                Class<?> op = Class.forName("com.tacz.guns.api.client.gameplay.IClientPlayerGunOperator");
                var lookup = MethodHandles.publicLookup();
                isAim = lookup.findVirtual(op, "isAim", MethodType.methodType(boolean.class));
                fromLocalPlayer = lookup.findStatic(op, "fromLocalPlayer", MethodType.methodType(op, LocalPlayer.class));
            } catch (ReflectiveOperationException e) {
                com.mojang.logging.LogUtils.getLogger().error("mcvfog: TaCZ API not found, hold breath disabled", e);
            }
        }
        if (fromLocalPlayer == null) return false;
        try {
            return (boolean) isAim.invoke(fromLocalPlayer.invoke(player));
        } catch (Throwable t) {
            fromLocalPlayer = null;
            com.mojang.logging.LogUtils.getLogger().error("mcvfog: hold breath disabled", t);
            return false;
        }
    }

    @SubscribeEvent
    public static void onTick(ClientTickEvent.Post e) {
        Minecraft mc = Minecraft.getInstance();
        // dead, or a new body after the respawn: full lungs, no gasp, no breath sound left from the last life
        if (mc.player == null || !mc.player.isAlive() || mc.player != body) {
            body = mc.player;
            air = maxAir();
            gasp = 0;
            holding = blocked = empty = false;
            sway = lastYaw = lastPitch = 0;
            mc.getSoundManager().stop(breath);
            return;
        }
        if (mc.isPaused()) return;
        boolean aim = mc.player.isAlive() && !mc.player.isSpectator() && aiming(mc.player);
        boolean want = aim && mc.screen == null && KEY.isDown();
        if (!want) blocked = false;
        if (gasp > 0) gasp--;

        if (holding && (!want || air <= 0)) {
            holding = false;
            blocked = want;
            empty = air <= 0;
            gasp = gaspTotal = empty ? EMPTY_TIME : EARLY_TIME;
            breathe(mc, empty ? "out_of_breath" : "exhale");
        } else if (want && !blocked && gasp == 0 && air >= MIN_AIR) {
            holding = true;
            // the aim state of TaCZ can flicker (shot, bolt), which restarted the hold and the sound every few ticks
            if (mc.level.getGameTime() - inhaled > 60) breathe(mc, "inhale");
            inhaled = mc.level.getGameTime();
        }
        if (holding) air--;
        else if (gasp == 0) air = Math.min(maxAir(), air + maxAir() / REFILL);

        float target = !aim ? 0 : SWAY * (1 + 1.5F * McvFogClient.steadyShake())
                * (holding ? Guns.sniper(mc.player.getMainHandItem()) ? HOLD_SWAY_SNIPER : HOLD_SWAY
                : gasp > 0 ? 1 + ((empty ? EMPTY_SWAY : EARLY_SWAY) - 1) * gasp / gaspTotal : 1);
        sway += (target - sway) * 0.2F;
        if (!aim && sway < 0.001F) sway = 0;
    }

    private static net.minecraft.client.resources.sounds.SoundInstance breath;
    private static long inhaled;
    private static LocalPlayer body;

    /** Only this player hears it. A new breath ends the last one. */
    private static void breathe(Minecraft mc, String name) {
        mc.getSoundManager().stop(breath);
        breath = net.minecraft.client.resources.sounds.SimpleSoundInstance.forUI(McvFog.sound(name), 1, 0.5F);
        mc.getSoundManager().play(breath);
    }

    /** Turns the player by the change of the sway since the last frame, so mouse movement is kept. */
    @SubscribeEvent
    public static void onFrame(RenderFrameEvent.Pre e) {
        Minecraft mc = Minecraft.getInstance();
        LocalPlayer p = mc.player;
        if (p == null || mc.isPaused() || (sway == 0 && lastYaw == 0 && lastPitch == 0)) return;
        time += e.getPartialTick().getGameTimeDeltaTicks() / 20.0;
        float yaw = sway * (float) (0.7 * Math.sin(time * 1.1) + 0.3 * Math.sin(time * 2.7));
        float pitch = sway * (float) (0.7 * Math.sin(time * 1.7 + 1) + 0.3 * Math.sin(time * 3.1));
        float dYaw = yaw - lastYaw, dPitch = pitch - lastPitch;
        lastYaw = yaw;
        lastPitch = pitch;
        p.setYRot(p.getYRot() + dYaw);
        p.yRotO += dYaw;
        p.setXRot(Mth.clamp(p.getXRot() + dPitch, -90, 90));
        p.xRotO = Mth.clamp(p.xRotO + dPitch, -90, 90);
    }

    /** Thin bar under the crosshair while the lungs are not full: white = air left, red = out of breath. */
    @SubscribeEvent
    public static void onGui(RenderGuiEvent.Post e) {
        Minecraft mc = Minecraft.getInstance();
        if (air >= maxAir() || mc.options.hideGui || mc.player == null) return;
        var g = e.getGuiGraphics();
        int x = g.guiWidth() / 2 - 30, y = g.guiHeight() / 2 + 34;
        g.fill(x - 1, y - 1, x + 61, y + 3, 0x80000000);
        g.fill(x, y, x + Math.round(60 * air / maxAir()), y + 2, gasp > 0 && empty ? 0xFFD04040 : 0xFFE8E8E8);
    }

    @EventBusSubscriber(modid = McvFog.MODID, value = Dist.CLIENT)
    static final class Keys {
        @SubscribeEvent
        public static void register(RegisterKeyMappingsEvent e) { e.register(KEY); }
    }

    private Breath() {}
}
