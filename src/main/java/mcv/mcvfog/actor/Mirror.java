package mcv.mcvfog.actor;

import mcv.mcvfog.Stats;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.network.chat.Component;
import net.minecraft.network.protocol.game.ClientboundSetEntityDataPacket;
import net.minecraft.network.syncher.SynchedEntityData;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.Display;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.phys.Vec3;

import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * The figure in the hall of fame that shows every viewer himself: an actor without a profile wears the skin of who looks at it (ActorsClient).
 * Two text displays belong to it, lobby/figures puts them there (lobby.py): the name and below it the numbers. They are in the save, the actor
 * is not: it stands in front of every loaded name text and goes with it, so it is back after a restart.
 */
final class Mirror {
    private static final String NAME = "mcv.text.mine", NUMBERS = "mcv.text.mine.numbers", TEST = "mcv.statsnpc";
    /** Name text above the floor and behind the figure, numbers text above the floor. The same numbers are in lobby.py. */
    private static final double UP = 3.35, BACK = 0.75, NUMBERS_UP = 2.15;

    private static final Map<Entity, Actor> FIGURES = new HashMap<>();

    static void tick(MinecraftServer server) {
        if (server.getTickCount() % 20 != 0) return;
        FIGURES.entrySet().removeIf(e -> {
            if (e.getKey().isRemoved()) e.getValue().discard();
            return e.getValue().isRemoved();
        });
        for (ServerLevel level : server.getAllLevels()) {
            for (Display.TextDisplay t : level.getEntities(EntityType.TEXT_DISPLAY, t -> t.getTags().contains(NAME) || t.getTags().contains(NUMBERS))) {
                boolean name = t.getTags().contains(NAME);
                if (name && !FIGURES.containsKey(t)) stand(level, t);
                for (ServerPlayer p : level.players()) if (p.distanceToSqr(t) < 48 * 48) show(p, t, name ? Stats.name(p) : Stats.numbers(p));
            }
        }
    }

    /** The server stops: in single player the next world runs in the same game. */
    static void clear() {
        FIGURES.values().forEach(Entity::discard);
        FIGURES.clear();
    }

    private static void stand(ServerLevel level, Entity text) {
        Vec3 at = text.position().add(Vec3.directionFromRotation(0, text.getYRot()).scale(BACK)).subtract(0, UP, 0);
        if (!level.isPositionEntityTicking(net.minecraft.core.BlockPos.containing(at))) return;
        Actor a = new Actor(Actors.ACTOR.get(), level).put(at, text.getYRot());
        if (level.addFreshEntity(a)) FIGURES.put(text, a);
    }

    /** Only this player gets the text, the entity itself keeps its own. A second display that is not in the world knows how to write it. */
    private static void show(ServerPlayer p, Entity display, Component text) {
        CompoundTag t = new CompoundTag();
        t.putString("text", Component.Serializer.toJson(text, p.registryAccess()));
        t.putString("alignment", "center");   // without it Display logs "Display entityNot a string" on every load
        Display.TextDisplay other = new Display.TextDisplay(EntityType.TEXT_DISPLAY, p.level());
        other.load(t);
        List<SynchedEntityData.DataValue<?>> values = other.getEntityData().getNonDefaultValues();
        if (values == null) return;
        values = values.stream().filter(v -> v.value() instanceof Component).toList();
        if (!values.isEmpty()) p.connection.send(new ClientboundSetEntityDataPacket(display.getId(), values));
    }

    /** /mcv statsnpc: one 3 blocks in front of the player, again: it goes. The one of the lobby is left alone. */
    static int test(ServerPlayer p) {
        List<Display.TextDisplay> old = List.copyOf(p.serverLevel().getEntities(EntityType.TEXT_DISPLAY, t -> t.getTags().contains(TEST)));
        old.forEach(Entity::discard);
        if (!old.isEmpty()) return 1;
        Vec3 back = p.position().add(Vec3.directionFromRotation(0, p.getYRot()).scale(3 + BACK));
        text(p, back.add(0, UP, 0), NAME, 1.2F);
        text(p, back.add(0, NUMBERS_UP, 0), NUMBERS, 0.75F);
        return 1;
    }

    private static void text(ServerPlayer p, Vec3 at, String tag, float scale) {
        // the same display as text() in lobby.py
        String look = "{Tags:[\"" + tag + "\",\"" + TEST + "\"],billboard:\"fixed\",brightness:{sky:15,block:15},shadow:1b,background:0,line_width:240,text:'{\"text\":\"\"}',"
                + "transformation:{translation:[0f,0f,0f],left_rotation:[0f,0f,0f,1f],right_rotation:[0f,0f,0f,1f],scale:[" + scale + "f," + scale + "f," + scale + "f]}}";
        Display.TextDisplay t = new Display.TextDisplay(EntityType.TEXT_DISPLAY, p.level());
        try {
            t.load(net.minecraft.nbt.TagParser.parseTag(look));
        } catch (com.mojang.brigadier.exceptions.CommandSyntaxException e) {
            throw new IllegalStateException(e);
        }
        t.moveTo(at.x, at.y, at.z, p.getYRot() + 180, 0);
        p.serverLevel().addFreshEntity(t);
    }

    private Mirror() {}
}
