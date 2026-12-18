package mcv.mcvfog;

import mcv.mcvfog.mixin.SoundEngineAccess;
import mcv.mcvfog.mixin.SoundManagerAccess;
import net.minecraft.client.Minecraft;
import net.minecraft.client.resources.sounds.SoundInstance;
import net.minecraft.commands.Commands;
import net.minecraft.network.chat.Component;
import net.neoforged.api.distmarker.Dist;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.neoforge.client.event.RegisterClientCommandsEvent;

import java.util.ArrayList;

/** /mcv weather test wind (client command): what the mod thinks about the wind here. Other /mcv commands go on to the server. */
@EventBusSubscriber(modid = McvFog.MODID, value = Dist.CLIENT)
public final class WindTest {
    @SubscribeEvent
    public static void onCommands(RegisterClientCommandsEvent e) {
        e.getDispatcher().register(Commands.literal("mcv").then(Commands.literal("weather").then(Commands.literal("test").then(Commands.literal("wind").executes(ctx -> {
            Minecraft mc = Minecraft.getInstance();
            var winds = new ArrayList<String>();
            for (SoundInstance s : ((SoundEngineAccess) ((SoundManagerAccess) mc.getSoundManager()).mcvfog$engine()).mcvfog$playing().keySet())
                if (s.getLocation().getPath().contains("wind") && s.getSound() != null)
                    winds.add(String.format("%s %s %.2f", s.getLocation(), s.getSource().getName(), s.getVolume()));
            for (String line : new String[] {Wind.debug(), Room.debug(), "wind sounds playing: " + (winds.isEmpty() ? "none" : String.join(", ", winds))})
                ctx.getSource().sendSuccess(() -> Component.literal(line), false);
            return 1;
        })))));
    }

    private WindTest() {}
}
