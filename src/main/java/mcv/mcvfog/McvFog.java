package mcv.mcvfog;

import com.mojang.brigadier.arguments.FloatArgumentType;
import com.mojang.brigadier.arguments.IntegerArgumentType;
import com.mojang.brigadier.arguments.StringArgumentType;
import com.mojang.brigadier.context.CommandContext;
import com.mojang.brigadier.exceptions.CommandSyntaxException;
import io.netty.buffer.ByteBuf;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.commands.Commands;
import net.minecraft.commands.SharedSuggestionProvider;
import net.minecraft.commands.arguments.EntityArgument;
import net.minecraft.commands.arguments.coordinates.BlockPosArgument;
import net.minecraft.core.component.DataComponents;
import net.minecraft.network.chat.Component;
import net.minecraft.network.codec.ByteBufCodecs;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.tags.DamageTypeTags;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.component.CustomData;
import net.neoforged.bus.api.IEventBus;
import net.neoforged.fml.ModList;
import net.neoforged.fml.common.Mod;
import net.neoforged.neoforge.common.NeoForge;
import net.neoforged.neoforge.event.RegisterCommandsEvent;
import net.neoforged.neoforge.event.entity.EntityStruckByLightningEvent;
import net.neoforged.neoforge.event.entity.living.LivingIncomingDamageEvent;
import net.neoforged.neoforge.event.entity.player.PlayerEvent;
import net.neoforged.neoforge.event.entity.player.PlayerInteractEvent;
import net.neoforged.neoforge.event.server.ServerStoppedEvent;
import net.neoforged.neoforge.network.PacketDistributor;
import net.neoforged.neoforge.network.event.RegisterPayloadHandlersEvent;

import net.neoforged.neoforge.registries.DeferredItem;
import net.neoforged.neoforge.registries.DeferredRegister;

import org.joml.Vector3f;

import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Consumer;
import java.util.function.Function;

/**
 * Server commands for datapacks (all need permission level 2):
 *   /mcvfog paste <targets> <fog paste string>     FogTools fog, e.g. {(radius=..., colors=...)}
 *   /mcvfog clear <targets>                        remove that fog
 *   /mcvfog shake <targets> <intensity 0..10> <ticks>   camera rotation shake; ticks 0 = continuous until changed
 *   ... <ticks> weather                            the same, but not felt inside a building (Indoor)
 *   /mcvfog shake <targets> off                    stop every shake at once (same as "0 0")
 *   /mcvfog precip <targets> <auto|rain|snow>      client-side rain/snow override (world untouched)
 *   /mcvfog shop <targets> [ban]                   open the shop; ban = choose what cannot be bought
 *   /mcvfog unequip <targets>                      empty the armor mod's own slots (plates, mask, uniform)
 *   /mcvfog kit <targets>                          free gear of a round, perks, slots (Kit)
 *   /mcvfog shoptest <targets> on|off              shop inventory outside a match, the own one comes back
 *   /mcvfog perks reset|apply <targets>            all perks gone / after changing the scores by hand
 *   /mcvfog bomb give|reset|plant|defuse           C4 (Bomb); plant and defuse are for tests
 *   /mcvfog map anchor <map> <corner>|ct|t|a|b     where a map is (Maps); also: use, round, spawn, respawn, go, pos, show, release
 *   /mcvfog zone start <ticks>|stop                shrinking world border of a round
 *   /mcvfog board                                 kills and deaths of the match in the chat
 *   /mcvfog ladder <targets>                       gun game: the gun of the own level
 *   /mcvfog lobby next|spawn <targets>             host: next step now / to the lobby (Lobby). Players: /lobby [leave|rejoin]
 *   /mcvfog run <command>                          run a command at execution time (see below)
 *
 * Item rules of a match and snow on glass: Loot. Hold breath: Breath (client).
 *
 * Also: lightning never hurts or ignites players, and right-clicking an item with custom_data {mcv_shop:1b}
 * opens the shop (Shop). Bullet tracers and gun damage: Ballistics.
 *
 * mcvfog must be installed on clients too: its payloads are required (registrar not optional).
 */
@Mod(McvFog.MODID)
public final class McvFog {
    public static final String MODID = "mcvfog";
    static final int MAX_PASTE = 262144;
    static final String[] PRECIP_MODES = {"auto", "rain", "snow"};

    record Fog(String paste) implements CustomPacketPayload {
        static final Type<Fog> TYPE = new Type<>(id("fog"));
        static final StreamCodec<ByteBuf, Fog> CODEC = ByteBufCodecs.stringUtf8(MAX_PASTE).map(Fog::new, Fog::paste);
        @Override public Type<Fog> type() { return TYPE; }
    }

    record FogClear() implements CustomPacketPayload {
        static final Type<FogClear> TYPE = new Type<>(id("fog_clear"));
        static final StreamCodec<ByteBuf, FogClear> CODEC = StreamCodec.unit(new FogClear());
        @Override public Type<FogClear> type() { return TYPE; }
    }

    /** ticks 0: sets the continuous shake to this intensity; intensity 0 and ticks 0: stop everything. */
    record Shake(float intensity, int ticks, boolean weather) implements CustomPacketPayload {
        static final Type<Shake> TYPE = new Type<>(id("shake"));
        static final StreamCodec<ByteBuf, Shake> CODEC = StreamCodec.composite(
                ByteBufCodecs.FLOAT, Shake::intensity, ByteBufCodecs.VAR_INT, Shake::ticks, ByteBufCodecs.BOOL, Shake::weather, Shake::new);
        @Override public Type<Shake> type() { return TYPE; }
    }

    /** The player went into a building or came out (Indoor). */
    record Inside(boolean inside) implements CustomPacketPayload {
        static final Type<Inside> TYPE = new Type<>(id("inside"));
        static final StreamCodec<ByteBuf, Inside> CODEC = ByteBufCodecs.BOOL.map(Inside::new, Inside::inside);
        @Override public Type<Inside> type() { return TYPE; }
    }

    /** mode: 0 auto, 1 rain, 2 snow. */
    record Precip(int mode) implements CustomPacketPayload {
        static final Type<Precip> TYPE = new Type<>(id("precip"));
        static final StreamCodec<ByteBuf, Precip> CODEC = ByteBufCodecs.VAR_INT.map(Precip::new, Precip::mode);
        @Override public Type<Precip> type() { return TYPE; }
    }

    /** One tick of flight of one bullet. */
    record Tracer(Vector3f from, Vector3f to, boolean silent, boolean pellet) implements CustomPacketPayload {
        static final Type<Tracer> TYPE = new Type<>(id("tracer"));
        static final StreamCodec<ByteBuf, Tracer> CODEC = StreamCodec.composite(
                ByteBufCodecs.VECTOR3F, Tracer::from, ByteBufCodecs.VECTOR3F, Tracer::to, ByteBufCodecs.BOOL, Tracer::silent, ByteBufCodecs.BOOL, Tracer::pellet, Tracer::new);
        @Override public Type<Tracer> type() { return TYPE; }
    }

    /** Client to server: the use key went down or up. Planting and defusing are decided on the server (Bomb). */
    record Use(boolean down) implements CustomPacketPayload {
        static final Type<Use> TYPE = new Type<>(id("use"));
        static final StreamCodec<ByteBuf, Use> CODEC = ByteBufCodecs.BOOL.map(Use::new, Use::down);
        @Override public Type<Use> type() { return TYPE; }
    }

    /** Levels of the perks that work on the client. */
    record Perks(int gyro, int lungs) implements CustomPacketPayload {
        static final Type<Perks> TYPE = new Type<>(id("perks"));
        static final StreamCodec<ByteBuf, Perks> CODEC = StreamCodec.composite(
                ByteBufCodecs.VAR_INT, Perks::gyro, ByteBufCodecs.VAR_INT, Perks::lungs, Perks::new);
        @Override public Type<Perks> type() { return TYPE; }
    }

    /** One line of the kill feed. Killer empty: nobody. own: the receiver is the killer or the victim. */
    record Kill(Component killer, ItemStack weapon, boolean head, Component victim, boolean own) implements CustomPacketPayload {
        static final Type<Kill> TYPE = new Type<>(id("kill"));
        static final StreamCodec<net.minecraft.network.RegistryFriendlyByteBuf, Kill> CODEC = StreamCodec.composite(
                net.minecraft.network.chat.ComponentSerialization.TRUSTED_STREAM_CODEC, Kill::killer, ItemStack.OPTIONAL_STREAM_CODEC, Kill::weapon,
                ByteBufCodecs.BOOL, Kill::head, net.minecraft.network.chat.ComponentSerialization.TRUSTED_STREAM_CODEC, Kill::victim, ByteBufCodecs.BOOL, Kill::own, Kill::new);
        @Override public Type<Kill> type() { return TYPE; }
    }

    /** Whom a dead player watches (Spectate). locked: he cannot leave the camera. more: clicks change the player. bar: hotbar, empty = nobody. */
    record Watch(boolean locked, Component name, boolean more, int slot, List<ItemStack> bar) implements CustomPacketPayload {
        static final Watch NONE = new Watch(false, Component.empty(), false, 0, List.of());
        static final Type<Watch> TYPE = new Type<>(id("watch"));
        static final StreamCodec<net.minecraft.network.RegistryFriendlyByteBuf, Watch> CODEC = StreamCodec.composite(
                ByteBufCodecs.BOOL, Watch::locked, net.minecraft.network.chat.ComponentSerialization.TRUSTED_STREAM_CODEC, Watch::name,
                ByteBufCodecs.BOOL, Watch::more, ByteBufCodecs.VAR_INT, Watch::slot, ItemStack.OPTIONAL_LIST_STREAM_CODEC, Watch::bar, Watch::new);
        @Override public Type<Watch> type() { return TYPE; }
    }

    /** Client to server: a locked dead player wants to watch the next or the previous player. */
    record Next(boolean back) implements CustomPacketPayload {
        static final Type<Next> TYPE = new Type<>(id("next"));
        static final StreamCodec<ByteBuf, Next> CODEC = ByteBufCodecs.BOOL.map(Next::new, Next::back);
        @Override public Type<Next> type() { return TYPE; }
    }

    static final ResourceLocation KILL = ResourceLocation.fromNamespaceAndPath("mcv", "kill");

    private static final DeferredRegister.Items ITEMS = DeferredRegister.createItems(MODID);
    /** Invisible, locks the off hand (Kit). */
    static final DeferredItem<Item> EMPTY = ITEMS.registerSimpleItem("empty", new Item.Properties().stacksTo(1));
    static final DeferredItem<Item> C4 = ITEMS.registerSimpleItem("c4", new Item.Properties().stacksTo(1).fireResistant());

    /** Symbol for "ready" in the lobby. */
    static final DeferredItem<Item> CHECK = ITEMS.registerSimpleItem("check", new Item.Properties().stacksTo(1));

    /** Server-side precip override per player, re-sent on login. In memory only; datapacks set it again. */
    private static final Map<UUID, Integer> PRECIP = new ConcurrentHashMap<>();

    public McvFog(IEventBus modBus) {
        ITEMS.register(modBus);
        modBus.addListener(McvFog::registerPayloads);
        NeoForge.EVENT_BUS.addListener(McvFog::registerCommands);
        NeoForge.EVENT_BUS.addListener(McvFog::onStruck);
        NeoForge.EVENT_BUS.addListener(McvFog::onDamage);
        NeoForge.EVENT_BUS.addListener(McvFog::onUseItem);
        if (ModList.get().isLoaded("tacz")) Ballistics.register();
        mcv.mcvfog.actor.Actors.init(modBus);
        Intro.init();
        NeoForge.EVENT_BUS.addListener((ServerStoppedEvent e) -> PRECIP.clear()); // singleplayer: don't leak into next world
        NeoForge.EVENT_BUS.addListener((PlayerEvent.PlayerLoggedInEvent e) -> {
            Integer mode = PRECIP.get(e.getEntity().getUUID());
            if (mode != null && e.getEntity() instanceof ServerPlayer sp) PacketDistributor.sendToPlayer(sp, new Precip(mode));
            // Fog and the minimap rule are client state and gone after a relog: the datapack sends them again.
            if (e.getEntity() instanceof ServerPlayer sp) {
                Perk.apply(sp);
                if (Perk.off()) Shop.returnPerks(sp); // switched off while this player was away
                Shop.kitSpeed(sp);
                function(sp, "join");
            }
        });
        NeoForge.EVENT_BUS.addListener((PlayerEvent.PlayerRespawnEvent e) -> {
            if (!(e.getEntity() instanceof ServerPlayer sp)) return;
            Perk.apply(sp);
            // the next round started before the client asked for its new body: spawn again, now with a living player
            if (Loot.matchRunning() && sp.getTags().contains("mcv.alive") && Loot.score("mcv.deaths", sp.getScoreboardName()) == 0) {
                sp.removeTag("mcv.alive");
                function(sp, "round/spawn_player");
                return;
            }
            // dead players watch from where they died, not from the spawn
            if (Loot.matchRunning() && sp.getTags().contains("mcv.player")) sp.getLastDeathLocation().filter(at -> at.dimension() == sp.level().dimension() && at.pos().getY() > sp.level().getMinBuildHeight())
                    .ifPresent(at -> sp.teleportTo(at.pos().getX() + 0.5, at.pos().getY() + 1, at.pos().getZ() + 0.5));
        });
    }

    /** Runs the datapack function mcv:<path> as and at this player. */
    static void function(ServerPlayer p, String path) {
        var functions = p.server.getFunctions();
        functions.get(ResourceLocation.fromNamespaceAndPath("mcv", path)).ifPresent(f ->
                functions.execute(f, p.createCommandSourceStack().withPermission(2).withSuppressedOutput()));
    }

    /** Vanilla bolts: damage and fire in one go. Cancelled for players, mobs are still struck. */
    private static void onStruck(EntityStruckByLightningEvent e) {
        if (e.getEntity() instanceof Player) e.setCanceled(true);
    }

    /** Other mods (TempestFX near miss, ball lightning) hurt with the lightning damage type directly. */
    private static void onDamage(LivingIncomingDamageEvent e) {
        if (!(e.getEntity() instanceof Player victim)) return;
        if (Admin.paused() && !e.getSource().is(DamageTypeTags.BYPASSES_INVULNERABILITY)) e.setCanceled(true);
        if (victim instanceof ServerPlayer sp && Cinematic.shields(sp, e.getSource())) e.setCanceled(true);
        if (e.getSource().is(DamageTypeTags.IS_LIGHTNING) || e.getSource().getEntity() instanceof Player && frozen(victim)) e.setCanceled(true);
        if (victim instanceof ServerPlayer sp && Loot.matchRunning() && e.getSource().getEntity() == null && e.getSource().is(DamageTypeTags.IS_FIRE) && Kills.fire(sp)) e.setCanceled(true);
        // Friendly fire: the teams allow it (load.mcfunction), this line forbids it unless the host switched it on (settings, page Round).
        if (e.getSource().getEntity() instanceof Player attacker && victim instanceof Player mate && Kills.sameTeam(attacker, mate)
                && Loot.score("mcv.config", "FriendlyFire") != 1) e.setCanceled(true);
        if (victim instanceof ServerPlayer sp && e.getSource().is(DamageTypeTags.IS_EXPLOSION)) e.setAmount(e.getAmount() * Perk.blast(sp));
    }

    static boolean isShopItem(ItemStack stack) {
        return stack.getOrDefault(DataComponents.CUSTOM_DATA, CustomData.EMPTY).contains("mcv_shop");
    }

    /** Buy phase (mcv:buy) and pause (mcv:freeze, cannot move either): cannot shoot, throw or be hurt. The modifier is known to the client too. */
    static boolean frozen(net.minecraft.world.entity.LivingEntity e) {
        var speed = e.getAttribute(net.minecraft.world.entity.ai.attributes.Attributes.MOVEMENT_SPEED);
        return speed != null && (speed.hasModifier(FREEZE) || speed.hasModifier(BUY));
    }

    private static final ResourceLocation FREEZE = ResourceLocation.parse("mcv:freeze"), BUY = ResourceLocation.parse("mcv:buy");

    private static void onUseItem(PlayerInteractEvent.RightClickItem e) {
        if ((frozen(e.getEntity()) || e.getEntity().getTags().contains("mcv.range")) && Loot.isGrenade(e.getItemStack())) {
            e.setCanceled(true);
            e.setCancellationResult(InteractionResult.FAIL);
            return;
        }
        boolean menu = Lobby.isCompass(e.getItemStack()), vote = Lobby.isVote(e.getItemStack());
        if (!menu && !vote && !isShopItem(e.getItemStack())) return;
        e.setCanceled(true);
        e.setCancellationResult(InteractionResult.SUCCESS);
        if (!(e.getEntity() instanceof ServerPlayer sp)) return;
        if (vote) LobbyMenu.openVote(sp);
        else if (menu) LobbyMenu.open(sp);
        else Shop.open(sp, false);
    }

    /** Own sound (assets/mcvfog/sounds.json). Not registered: the server sends the name. */
    static net.minecraft.sounds.SoundEvent sound(String name) { return net.minecraft.sounds.SoundEvent.createVariableRangeEvent(id(name)); }

    static ResourceLocation id(String path) {
        return ResourceLocation.fromNamespaceAndPath(MODID, path);
    }

    private static void registerPayloads(RegisterPayloadHandlersEvent event) {
        // Except for Use and Next, handlers run only on the client. McvFogClient is referenced inside lambda bodies only, so the class is
        // never loaded on a dedicated server.
        var r = event.registrar("17");
        Skip.register(r);
        TopBar.register(r);
        Intro.register(r);
        PassFilm.register(r);
        Ultimate.register(r);
        Killcam.register(r);
        BombMark.register(r);
        r.playToServer(Use.TYPE, Use.CODEC, (p, ctx) -> Bomb.use((ServerPlayer) ctx.player(), p.down()))
                .playToServer(Next.TYPE, Next.CODEC, (p, ctx) -> Spectate.next((ServerPlayer) ctx.player(), p.back()))
                .playToClient(Watch.TYPE, Watch.CODEC, (p, ctx) -> ctx.enqueueWork(() -> SpectateClient.set(p)))
                .playToClient(Perks.TYPE, Perks.CODEC, (p, ctx) -> ctx.enqueueWork(() -> McvFogClient.perks(p.gyro(), p.lungs())))
                .playToClient(Fog.TYPE, Fog.CODEC, (p, ctx) -> ctx.enqueueWork(() -> McvFogClient.fog(p.paste())))
                .playToClient(FogClear.TYPE, FogClear.CODEC, (p, ctx) -> ctx.enqueueWork(McvFogClient::fogClear))
                .playToClient(Shake.TYPE, Shake.CODEC, (p, ctx) -> ctx.enqueueWork(() -> McvFogClient.shake(p.intensity(), p.ticks(), p.weather())))
                .playToClient(Cinematic.Ride.TYPE, Cinematic.Ride.CODEC, (p, ctx) -> ctx.enqueueWork(() -> CinematicClient.start(p)))
                .playToClient(Inside.TYPE, Inside.CODEC, (p, ctx) -> ctx.enqueueWork(() -> McvFogClient.inside(p.inside())))
                .playToClient(Tracer.TYPE, Tracer.CODEC, (p, ctx) -> ctx.enqueueWork(() -> { if (!KillcamClient.on()) McvFogClient.tracer(p.from(), p.to(), p.silent(), p.pellet()); })) // no live tracers inside the replay
                .playToClient(Kill.TYPE, Kill.CODEC, (p, ctx) -> ctx.enqueueWork(() -> KillFeed.add(p)))
                .playToClient(Precip.TYPE, Precip.CODEC, (p, ctx) -> ctx.enqueueWork(() -> McvFogClient.precip(p.mode())));
    }

    private static void registerCommands(RegisterCommandsEvent event) {
        event.getDispatcher().register(Commands.literal("lobby") // for everybody
                .executes(ctx -> Lobby.command(ctx.getSource().getPlayerOrException(), false))
                .then(Commands.literal("rejoin").executes(ctx -> Admin.rejoin(ctx.getSource().getPlayerOrException())))
                .then(Commands.literal("leave").executes(ctx -> Lobby.command(ctx.getSource().getPlayerOrException(), true))));
        event.getDispatcher().register(Commands.literal("mcv") // helper commands; Actors adds its own, so the permission sits on each branch
                .then(Dummy.bookCommand().requires(s -> s.hasPermission(2)))
                .then(TopBar.command().requires(s -> s.hasPermission(2)))
                .then(Ultimate.command())
                .then(Tune.command())
                .then(Loadouts.command())
                .then(Dummy.testCommand().requires(s -> s.hasPermission(2)))
                .then(Commands.literal("cinematic").requires(s -> s.hasPermission(2)).then(Cinematic.command()).then(Intro.command())));
        event.getDispatcher().register(Commands.literal("mcvsettings").requires(s -> s.hasPermission(2)).executes(ctx -> {
            SettingsMenu.open(ctx.getSource().getPlayerOrException());
            return 1;
        }));
        event.getDispatcher().register(Commands.literal("mcvfog")
                .requires(s -> s.hasPermission(2))
                .then(Commands.literal("paste")
                        .then(Commands.argument("targets", EntityArgument.players())
                                .then(Commands.argument("fog", StringArgumentType.greedyString())
                                        .executes(ctx -> {
                                            String fog = StringArgumentType.getString(ctx, "fog");
                                            if (fog.length() > MAX_PASTE) {
                                                ctx.getSource().sendFailure(Component.literal("Fog paste too long"));
                                                return 0;
                                            }
                                            return send(ctx, p -> new Fog(fog));
                                        }))))
                .then(Commands.literal("clear")
                        .then(Commands.argument("targets", EntityArgument.players())
                                .executes(ctx -> send(ctx, p -> new FogClear()))))
                .then(Commands.literal("shake")
                        .then(Commands.argument("targets", EntityArgument.players())
                                .then(Commands.literal("off").executes(ctx -> send(ctx, p -> new Shake(0, 0, false))))
                                .then(Commands.argument("intensity", FloatArgumentType.floatArg(0, 10))
                                        .then(Commands.argument("ticks", IntegerArgumentType.integer(0, 12000))
                                                .executes(ctx -> shake(ctx, false))
                                                .then(Commands.literal("weather").executes(ctx -> shake(ctx, true)))))))
                .then(Commands.literal("precip")
                        .then(Commands.argument("targets", EntityArgument.players())
                                .then(precipMode(0)).then(precipMode(1)).then(precipMode(2))))
                .then(Commands.literal("settings")
                        .then(Commands.argument("targets", EntityArgument.players()).executes(ctx -> each(ctx, SettingsMenu::open))))
                .then(Commands.literal("shop")
                        .then(Commands.argument("targets", EntityArgument.players())
                                .executes(ctx -> each(ctx, p -> Shop.open(p, false)))
                                .then(Commands.literal("ban").executes(ctx -> each(ctx, p -> Shop.open(p, true))))))
                .then(Commands.literal("unequip")
                        .then(Commands.argument("targets", EntityArgument.players()).executes(ctx -> each(ctx, Shop::unequip))))
                .then(Commands.literal("kit")
                        .then(Commands.argument("targets", EntityArgument.players()).executes(ctx -> each(ctx, Kit::giveFree))))
                .then(Commands.literal("shoptest")
                        .then(Commands.argument("targets", EntityArgument.players())
                                .then(Commands.literal("on").executes(ctx -> each(ctx, p -> Kit.shopTest(p, true))))
                                .then(Commands.literal("off").executes(ctx -> each(ctx, p -> Kit.shopTest(p, false))))))
                .then(Commands.literal("perks").then(Commands.literal("reset")
                        .then(Commands.argument("targets", EntityArgument.players()).executes(ctx -> each(ctx, Perk::reset))))
                        .then(Commands.literal("apply").then(Commands.argument("targets", EntityArgument.players()).executes(ctx -> each(ctx, Perk::apply)))))
                .then(Dummy.command())
                .then(Commands.literal("ladder").then(Commands.argument("targets", EntityArgument.players()).executes(ctx -> each(ctx, Kit::ladder))))
                .then(Commands.literal("lobby")
                        .then(Commands.literal("next").executes(ctx -> bomb(() -> Lobby.skip(ctx.getSource().getServer()))))
                        .then(Commands.literal("spawn").then(Commands.argument("targets", EntityArgument.players()).executes(ctx -> each(ctx, Lobby::spawn)))))
                .then(Commands.literal("killgun").then(Commands.argument("targets", EntityArgument.players()).executes(ctx -> each(ctx, Kills::killGun))))
                .then(Commands.literal("admin")
                        .then(Commands.literal("gone").executes(ctx -> bomb(() -> Admin.gone(ctx.getSource().getServer()))))
                        .then(Commands.literal("pause").executes(ctx -> bomb(() -> Admin.pause(ctx.getSource().getServer(), true))))
                        .then(Commands.literal("resume").executes(ctx -> bomb(() -> Admin.pause(ctx.getSource().getServer(), false))))
                        .then(Commands.literal("freeze").executes(ctx -> bomb(() -> ctx.getSource().getServer().getPlayerList().getPlayers().stream().filter(p -> p.getTags().contains("mcv.player")).forEach(Admin::freeze)))))
                .then(Commands.literal("board").executes(ctx -> bomb(() -> Hud.board(ctx.getSource().getServer()))))
                .then(Commands.literal("zone")
                        .then(Commands.literal("resume").executes(ctx -> bomb(() -> Maps.zoneResume(ctx.getSource().getServer()))))
                        .then(Commands.literal("start").then(Commands.argument("ticks", IntegerArgumentType.integer(20))
                                .executes(ctx -> bomb(() -> Maps.zoneStart(ctx.getSource().getServer(), IntegerArgumentType.getInteger(ctx, "ticks"))))))
                        .then(Commands.literal("stop").executes(ctx -> bomb(() -> Maps.zoneStop(ctx.getSource().getServer())))))
                .then(Commands.literal("map")
                        .then(Commands.literal("spawns").then(Commands.argument("team", StringArgumentType.word()).then(Commands.literal("next")
                                .executes(ctx -> map(ctx, SpawnTour.next(ctx.getSource().getPlayerOrException(), StringArgumentType.getString(ctx, "team"), 0)))
                                .then(Commands.argument("area", IntegerArgumentType.integer(1)).executes(ctx -> map(ctx, SpawnTour.next(ctx.getSource().getPlayerOrException(), StringArgumentType.getString(ctx, "team"), IntegerArgumentType.getInteger(ctx, "area")))))))) // SpawnTour: walk through the spawn points of an area
                        .then(Commands.literal("open").executes(ctx -> bomb(() -> { Maps.open(ctx.getSource().getServer()); Shop.rememberAll(ctx.getSource().getServer()); })))
                        .then(Commands.literal("round").executes(ctx -> bomb(() -> Maps.round(ctx.getSource().getServer()))))
                        .then(Commands.literal("release").executes(ctx -> bomb(() -> Maps.release(ctx.getSource().getServer()))))
                        .then(Commands.literal("spawn").then(Commands.argument("targets", EntityArgument.players()).executes(ctx -> each(ctx, Maps::spawn))))
                        .then(Commands.literal("respawn").then(Commands.argument("targets", EntityArgument.players()).executes(ctx -> each(ctx, Maps::respawn))))
                        .then(Commands.literal("use").then(mapArg().executes(ctx -> Maps.use(ctx.getSource().getServer(), mapKey(ctx)) ? 1 : 0)))
                        .then(Commands.literal("show").then(mapArg().executes(ctx -> map(ctx, Maps.show(ctx.getSource().getPlayerOrException(), mapKey(ctx))))))
                        .then(Commands.literal("pos").then(mapArg().executes(ctx -> map(ctx, Maps.position(ctx.getSource().getPlayerOrException(), mapKey(ctx))))))
                        .then(Commands.literal("go").then(Commands.argument("where", StringArgumentType.word())
                                .executes(ctx -> map(ctx, Maps.go(ctx.getSource().getPlayerOrException(), "", StringArgumentType.getString(ctx, "where"))))
                                .then(mapArg().executes(ctx -> map(ctx, Maps.go(ctx.getSource().getPlayerOrException(), mapKey(ctx), StringArgumentType.getString(ctx, "where")))))))
                        .then(Commands.literal("anchor").then(mapArg()
                                .then(Commands.argument("corner", BlockPosArgument.blockPos()).executes(ctx -> {
                                    Maps.anchor(ctx.getSource().getServer(), mapKey(ctx), BlockPosArgument.getBlockPos(ctx, "corner"));
                                    return 1;
                                }))
                                .then(Commands.argument("where", StringArgumentType.word()).suggests((ctx, b) -> SharedSuggestionProvider.suggest(List.of("ct", "t", "a", "b"), b))
                                        .executes(ctx -> map(ctx, Maps.anchorFrom(ctx.getSource().getPlayerOrException(), mapKey(ctx), StringArgumentType.getString(ctx, "where"))))))))
                .then(Commands.literal("bomb")
                        .then(Commands.literal("give").executes(ctx -> bomb(() -> Bomb.give(ctx.getSource().getServer()))))
                        .then(Commands.literal("reset").executes(ctx -> bomb(() -> Bomb.reset(ctx.getSource().getServer()))))
                        .then(Commands.literal("plant").executes(ctx -> {
                            ServerPlayer p = ctx.getSource().getPlayerOrException();
                            return bomb(() -> Bomb.plant(p));
                        }))
                        .then(Commands.literal("defuse").executes(ctx -> {
                            ServerPlayer p = ctx.getSource().getPlayerOrException();
                            return bomb(() -> Bomb.defuse(p));
                        })))
                // Runs a command string at execution time with the real source. Datapack functions are parsed with a
                // source that has no level, and weather2's requires() calls getLevel().dimension() -> NPE at load.
                .then(Commands.literal("run")
                        .then(Commands.argument("command", StringArgumentType.greedyString())
                                .executes(ctx -> {
                                    var src = ctx.getSource();
                                    src.getServer().getCommands().performPrefixedCommand(src.withSuppressedOutput(),
                                            StringArgumentType.getString(ctx, "command"));
                                    return 1;
                                }))));
    }

    private static com.mojang.brigadier.builder.LiteralArgumentBuilder<CommandSourceStack> precipMode(int mode) {
        return Commands.literal(PRECIP_MODES[mode]).executes(ctx -> send(ctx, p -> {
            if (mode == 0) PRECIP.remove(p.getUUID()); else PRECIP.put(p.getUUID(), mode);
            return new Precip(mode);
        }));
    }

    private static com.mojang.brigadier.builder.RequiredArgumentBuilder<CommandSourceStack, String> mapArg() {
        return Commands.argument("map", StringArgumentType.word()).suggests((ctx, b) ->
                SharedSuggestionProvider.suggest(Maps.all(ctx.getSource().getServer()).stream().map(m -> m.get("key").getAsString()), b));
    }

    private static String mapKey(CommandContext<CommandSourceStack> ctx) { return StringArgumentType.getString(ctx, "map"); }

    private static int map(CommandContext<CommandSourceStack> ctx, boolean ok) {
        if (!ok) ctx.getSource().sendFailure(Component.literal("Unknown map or point, or the map is not placed: /mcvfog map anchor <map> ..."));
        return ok ? 1 : 0;
    }

    private static int bomb(Runnable action) {
        action.run();
        return 1;
    }

    private static int each(CommandContext<CommandSourceStack> ctx, Consumer<ServerPlayer> action) throws CommandSyntaxException {
        Collection<ServerPlayer> targets = EntityArgument.getPlayers(ctx, "targets");
        targets.forEach(action);
        return targets.size();
    }

    private static int shake(CommandContext<CommandSourceStack> ctx, boolean weather) throws CommandSyntaxException {
        Shake shake = new Shake(FloatArgumentType.getFloat(ctx, "intensity"), IntegerArgumentType.getInteger(ctx, "ticks"), weather);
        return send(ctx, p -> shake);
    }

    private static int send(CommandContext<CommandSourceStack> ctx, Function<ServerPlayer, CustomPacketPayload> payload)
            throws CommandSyntaxException {
        Collection<ServerPlayer> targets = EntityArgument.getPlayers(ctx, "targets");
        for (ServerPlayer player : targets) PacketDistributor.sendToPlayer(player, payload.apply(player));
        int n = targets.size();
        ctx.getSource().sendSuccess(() -> Component.literal("mcvfog: sent to " + n + " player(s)"), false);
        return n;
    }
}
