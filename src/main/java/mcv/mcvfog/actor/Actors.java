package mcv.mcvfog.actor;

import com.mojang.brigadier.CommandDispatcher;
import com.mojang.brigadier.arguments.StringArgumentType;
import com.mojang.brigadier.builder.LiteralArgumentBuilder;
import com.mojang.brigadier.exceptions.CommandSyntaxException;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.commands.SharedSuggestionProvider;
import net.minecraft.core.registries.Registries;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.MobCategory;
import net.minecraft.world.phys.Vec3;
import net.neoforged.bus.api.IEventBus;
import net.neoforged.fml.loading.FMLEnvironment;
import net.neoforged.neoforge.common.NeoForge;
import net.neoforged.neoforge.event.RegisterCommandsEvent;
import net.neoforged.neoforge.event.entity.EntityAttributeCreationEvent;
import net.neoforged.neoforge.event.server.ServerStoppingEvent;
import net.neoforged.neoforge.event.tick.ServerTickEvent;
import net.neoforged.neoforge.registries.DeferredHolder;
import net.neoforged.neoforge.registries.DeferredRegister;

import java.util.List;
import java.util.stream.Stream;

import static net.minecraft.commands.Commands.argument;
import static net.minecraft.commands.Commands.literal;

/** Entity types and test commands of the cutscene actors. One line in the constructor of McvFog: Actors.init(modBus). */
public final class Actors {
    private static final DeferredRegister<EntityType<?>> TYPES = DeferredRegister.create(Registries.ENTITY_TYPE, "mcvfog");

    static final DeferredHolder<EntityType<?>, EntityType<Actor>> ACTOR = TYPES.register("actor",
            () -> prop(EntityType.Builder.<Actor>of(Actor::new, MobCategory.MISC).sized(0.6F, 1.8F).eyeHeight(1.62F)).build("actor"));
    static final DeferredHolder<EntityType<?>, EntityType<Vehicle>> TRUCK = vehicle(Vehicle.Type.TRUCK), VAN = vehicle(Vehicle.Type.VAN);
    static final DeferredHolder<EntityType<?>, EntityType<Vehicle>> TANK = vehicle(Vehicle.Type.TANK), TANK_WRECK = vehicle(Vehicle.Type.TANK_WRECK), MLRS = vehicle(Vehicle.Type.MLRS), MLRS_WRECK = vehicle(Vehicle.Type.MLRS_WRECK), CARGO = vehicle(Vehicle.Type.CARGO), CARGO_WRECK = vehicle(Vehicle.Type.CARGO_WRECK), JET = vehicle(Vehicle.Type.JET), AC130 = vehicle(Vehicle.Type.AC130), PARACHUTE = vehicle(Vehicle.Type.PARACHUTE), CHINOOK = vehicle(Vehicle.Type.CHINOOK);
    static final DeferredHolder<EntityType<?>, EntityType<Vehicle>> RPG_ROCKET = vehicle(Vehicle.Type.RPG_ROCKET), JET_MISSILE = vehicle(Vehicle.Type.JET_MISSILE), MLRS_ROCKET = vehicle(Vehicle.Type.MLRS_ROCKET), FLARE = vehicle(Vehicle.Type.FLARE), BULLET = vehicle(Vehicle.Type.BULLET);

    private static DeferredHolder<EntityType<?>, EntityType<Vehicle>> vehicle(Vehicle.Type kind) {
        return TYPES.register(kind.id, () -> prop(EntityType.Builder.<Vehicle>of((type, level) -> new Vehicle(type, level, kind), MobCategory.MISC).sized(3, 3)).build(kind.id));
    }

    /** Never in the save, no /summon, seen from far, position every tick. */
    private static <T extends Entity> EntityType.Builder<T> prop(EntityType.Builder<T> b) {
        return b.noSave().noSummon().fireImmune().clientTrackingRange(16).updateInterval(1);
    }

    public static void init(IEventBus modBus) {
        TYPES.register(modBus);
        modBus.addListener((EntityAttributeCreationEvent e) -> e.put(ACTOR.get(), LivingEntity.createLivingAttributes().build()));
        NeoForge.EVENT_BUS.addListener((RegisterCommandsEvent e) -> commands(e.getDispatcher()));
        NeoForge.EVENT_BUS.addListener((ServerTickEvent.Post e) -> {
            Stage.tick();
            Mirror.tick(e.getServer());
        });
        NeoForge.EVENT_BUS.addListener((ServerStoppingEvent e) -> {
            Stage.clear();
            Stage.unpark();
            Mirror.clear();
        });
        if (FMLEnvironment.dist.isClient()) ActorsClient.init(modBus);
    }

    /** /mcv actor, vehicle, stage, statsnpc. Brigadier puts them into the same /mcv as the commands of others. */
    private static void commands(CommandDispatcher<CommandSourceStack> d) {
        LiteralArgumentBuilder<CommandSourceStack> vehicle = op("vehicle"), demo = literal("demo"), park = literal("park");
        for (Vehicle.Type type : Vehicle.Type.values()) {
            String name = switch (type) { case TRUCK -> "truck"; case VAN -> "van"; default -> type.id; };
            List<String> known = Stream.of(Anim.BODY, type.doors, List.of("burn", "unburn")).flatMap(List::stream).toList();
            vehicle.then(literal(name).then(argument("animation", StringArgumentType.word())
                    .suggests((c, b) -> SharedSuggestionProvider.suggest(known, b))
                    .executes(c -> vehicle(c.getSource(), type, known, StringArgumentType.getString(c, "animation")))));
            demo.then(literal(name).executes(c -> {
                Stage.demo(c.getSource().getPlayerOrException(), type);
                return 1;
            }));
            park.then(literal(name).executes(c -> {
                ServerPlayer p = c.getSource().getPlayerOrException();
                Stage.park(type, p.serverLevel(), inFront(p, 7), p.getYRot() + 60);
                return 1;
            }));
        }
        List<String> all = Stream.concat(Anim.BASE.stream(), Anim.OVERLAY.stream()).toList();
        d.register(literal("mcv")
                .then(op("actor").then(argument("animation", StringArgumentType.word())
                        .suggests((c, b) -> SharedSuggestionProvider.suggest(all, b))
                        .executes(c -> actor(c.getSource(), all, StringArgumentType.getString(c, "animation")))))
                .then(vehicle)
                .then(op("statsnpc").executes(c -> Mirror.test(c.getSource().getPlayerOrException())))
                .then(op("stage").then(demo).then(park).then(literal("unpark").executes(c -> {
                    Stage.unpark();
                    return 1;
                })).then(literal("clear").executes(c -> {
                    Stage.clear();
                    c.getSource().sendSuccess(() -> Component.literal("Stage cleared"), false);
                    return 1;
                }))));
    }

    private static LiteralArgumentBuilder<CommandSourceStack> op(String name) {
        return LiteralArgumentBuilder.<CommandSourceStack>literal(name).requires(s -> s.hasPermission(2));
    }

    /** A double of the player 3 blocks in front, face to face. With idle its head looks at the player. */
    private static int actor(CommandSourceStack s, List<String> known, String animation) throws CommandSyntaxException {
        if (unknown(s, known, animation)) return 0;
        ServerPlayer p = s.getPlayerOrException();
        Actor a = Stage.spawnActor(p, inFront(p, 3), p.getYRot() + 180).play(animation);
        if (animation.equals("idle")) a.lookAt(p.getEyePosition());
        return 1;
    }

    /** The vehicle that is already there plays it, or a new one 7 blocks in front, seen from the side. */
    private static int vehicle(CommandSourceStack s, Vehicle.Type type, List<String> known, String animation) throws CommandSyntaxException {
        if (unknown(s, known, animation)) return 0;
        ServerPlayer p = s.getPlayerOrException();
        Vehicle v = Stage.vehicle(type);
        if (v == null || v.level() != p.level() || v.distanceToSqr(p) > 32 * 32)
            v = Stage.spawnVehicle(type, p.serverLevel(), inFront(p, 7), p.getYRot() + 60);
        if (animation.endsWith("burn")) v.burn(animation.equals("burn"));
        else v.play(animation);
        return 1;
    }

    private static Vec3 inFront(ServerPlayer p, double blocks) { return p.position().add(Vec3.directionFromRotation(0, p.getYRot()).scale(blocks)); }

    private static boolean unknown(CommandSourceStack s, List<String> known, String animation) {
        if (known.contains(animation)) return false;
        s.sendFailure(Component.literal("Unknown animation. Known: " + String.join(", ", known)));
        return true;
    }

    private Actors() {}
}
