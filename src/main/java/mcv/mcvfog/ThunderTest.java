package mcv.mcvfog;

import net.minecraft.commands.CommandSourceStack;
import net.minecraft.commands.Commands;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.LightningBolt;
import net.minecraft.world.level.levelgen.Heightmap;
import net.minecraft.world.phys.Vec3;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.neoforge.event.RegisterCommandsEvent;

/** /mcv weather test thunder [near|mid|far]: one bolt straight ahead, 20, 80 or 130 blocks away. Thunder writes flash, thunder and shake tick. */
@EventBusSubscriber(modid = McvFog.MODID)
public final class ThunderTest {
    @SubscribeEvent
    public static void onCommands(RegisterCommandsEvent e) { // merged into the /mcv of McvFog
        var thunder = Commands.literal("thunder").executes(ctx -> strike(ctx.getSource(), 80));
        for (String far : new String[] {"near", "mid", "far"})
            thunder.then(Commands.literal(far).executes(ctx -> strike(ctx.getSource(), far.equals("near") ? 20 : far.equals("mid") ? 80 : 130)));
        e.getDispatcher().register(Commands.literal("mcv").then(Commands.literal("weather").requires(s -> s.hasPermission(2))
                .then(Commands.literal("test").then(thunder))));
    }

    private static int strike(CommandSourceStack src, int dist) throws com.mojang.brigadier.exceptions.CommandSyntaxException {
        ServerPlayer me = src.getPlayerOrException();
        ServerLevel level = me.serverLevel();
        Vec3 look = Vec3.directionFromRotation(0, me.getYRot());
        Vec3 at = me.position().add(look.scale(dist));
        int y = level.getHeight(Heightmap.Types.MOTION_BLOCKING, (int) Math.floor(at.x), (int) Math.floor(at.z));
        LightningBolt bolt = EntityType.LIGHTNING_BOLT.create(level);
        if (bolt == null) return 0;
        bolt.moveTo(at.x, y, at.z);
        bolt.setVisualOnly(true);
        bolt.setCustomName(Component.literal(Thunder.TEST));
        level.addFreshEntity(bolt);
        src.sendSuccess(() -> Component.literal("Bolt " + dist + " blocks ahead at server tick " + level.getGameTime() + ". Flash, thunder and shake ticks follow from your client."), false);
        return 1;
    }

    private ThunderTest() {}
}
