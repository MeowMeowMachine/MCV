package mcv.mcvfog;

import com.tacz.guns.entity.EntityKineticBullet;
import io.netty.buffer.ByteBuf;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.network.chat.Component;
import net.minecraft.network.codec.ByteBufCodecs;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.scores.criteria.ObjectiveCriteria;
import net.neoforged.bus.api.EventPriority;
import net.neoforged.fml.ModList;
import net.neoforged.neoforge.common.NeoForge;
import net.zerocontact.events.HitProcessEvent;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.neoforge.event.entity.player.PlayerEvent;
import net.neoforged.neoforge.event.server.ServerStartedEvent;
import net.neoforged.neoforge.network.PacketDistributor;

/**
 * Per-player presets. A player plays the active preset of the lobby (Tune.active()) unless he has an own recoil
 * preset (score mcv.recoil) or an own damage preset (score mcv.pdamage), 0 = lobby default, kept in the world.
 * Recoil: the server sends each player the vertical and horizontal factor of his recoil preset; the client multiplies
 * TaCZ's camera kick with it (GunRecoilMixin), next to the hold-breath factor. Damage: one ZeroContact listener at
 * LOWEST priority multiplies the final damage (after Ballistics' armor, pellet and sniper rules) with the damage factor
 * of the shooter's damage preset. Per-gun values always come from the active preset (Tune: gun data).
 * No gun data changes here, so a change costs one tiny packet and never reloads guns.
 */
@EventBusSubscriber(modid = McvFog.MODID)
public final class RecoilLevel {
    static final String OBJ = "mcv.recoil", DMG = "mcv.pdamage";
    static final String ORDER = "Own preset: recoil and damage of that preset, else the lobby's";

    /** Client: factors of the own player, set by the server. */
    private static volatile float pitch = 1, yaw = 1;

    public static float pitch() { return pitch; }

    public static float yaw() { return yaw; }

    static void set(float p, float y) {
        pitch = p;
        yaw = y;
    }

    record Level(float pitch, float yaw) implements CustomPacketPayload {
        static final Type<Level> TYPE = new Type<>(McvFog.id("recoil_level"));
        static final StreamCodec<ByteBuf, Level> CODEC = StreamCodec.composite(ByteBufCodecs.FLOAT, Level::pitch, ByteBufCodecs.FLOAT, Level::yaw, Level::new);
        @Override public Type<Level> type() { return TYPE; }
    }

    // ---------------------------------------------------------------- server

    /** Own preset of a player, "recoil" or "damage"; 0 = lobby default. */
    static int own(ServerPlayer p, String what) {
        int v = Loot.score(obj(what), p.getScoreboardName());
        return v >= 1 && v <= TuneEdit.PRESETS.length ? v : 0;
    }

    /** Preset the player plays for "recoil" or "damage". */
    static int of(ServerPlayer p, String what) { int v = own(p, what); return v > 0 ? v : Tune.active(); }

    static String name(int preset) { return preset == 0 ? "Lobby default" : "Preset " + preset + " (" + TuneEdit.LEVELS[preset - 1] + ")"; }

    /** 0 = back to the lobby default. */
    static void own(ServerPlayer p, String what, int preset) {
        Loot.setScore(obj(what), p.getScoreboardName(), preset);
        send(p);
    }

    static String text(ServerPlayer p) {
        int r = of(p, "recoil"), d = of(p, "damage");
        return p.getScoreboardName() + ": recoil " + name(r) + (own(p, "recoil") > 0 ? "" : " (lobby)") + " x" + TuneEdit.show(ratio(r))
                + ", damage " + name(d) + (own(p, "damage") > 0 ? "" : " (lobby)");
    }

    /** Recoil of preset n against the preset the lobby plays (its guns' data already have the lobby's). */
    private static double ratio(int n) { return TuneEdit.LADDER[n - 1] / TuneEdit.LADDER[Tune.active() - 1]; }

    static void send(ServerPlayer p) {
        float f = (float) ratio(of(p, "recoil"));
        PacketDistributor.sendToPlayer(p, new Level(f, f));
    }

    static void sendAll(MinecraftServer server) { server.getPlayerList().getPlayers().forEach(RecoilLevel::send); }

    /** Damage of this gun in the shooter's damage preset against the lobby's (x1 for non-players and without an own preset). */
    static float damage(Entity shooter, String gun) {
        return shooter instanceof ServerPlayer p && own(p, "damage") > 0 ? (float) Tune.damageRatio(p.server, gun, own(p, "damage")) : 1;
    }

    private static String obj(String what) { return what.equals("damage") ? DMG : OBJ; }

    private static boolean hooked;

    @SubscribeEvent
    static void onStarted(ServerStartedEvent e) {
        var board = e.getServer().getScoreboard();
        for (String o : new String[] {OBJ, DMG})
            if (board.getObjective(o) == null) board.addObjective(o, ObjectiveCriteria.DUMMY, Component.literal(o), ObjectiveCriteria.RenderType.INTEGER, false, null);
        if (!hooked && ModList.get().isLoaded("zerocontact")) {
            hooked = true;
            Hit.register();
        }
    }

    /** The client keeps the factors over respawns and team changes; a new connection gets them again. */
    @SubscribeEvent
    static void onJoin(PlayerEvent.PlayerLoggedInEvent e) {
        if (e.getEntity() instanceof ServerPlayer p) send(p);
    }

    /** Only loaded when ZeroContact is there. Range dummies (mod dummmmmmy) keep the base damage, so their DPS line stays the gun's. */
    private static final class Hit {
        private static final ResourceLocation DUMMY = ResourceLocation.fromNamespaceAndPath("dummmmmmy", "target_dummy");

        static void register() {
            NeoForge.EVENT_BUS.addListener(EventPriority.LOWEST, (HitProcessEvent.Pre e) -> {
                if (!(e.getBulletEntity() instanceof EntityKineticBullet b) || e.getHurtEntity() == null
                        || BuiltInRegistries.ENTITY_TYPE.getKey(e.getHurtEntity().getType()).equals(DUMMY)) return;
                float f = damage(b.getOwner(), b.getGunId().toString());
                if (f != 1) e.setDamageAmount(e.getFinalDamage() * f);
            });
        }
    }

    private RecoilLevel() {}
}
