package mcv.mcvfog;

import com.mojang.brigadier.arguments.FloatArgumentType;
import net.minecraft.ChatFormatting;
import net.minecraft.commands.Commands;
import net.minecraft.core.Direction;
import net.minecraft.core.component.DataComponents;
import net.minecraft.nbt.StringTag;
import net.minecraft.network.chat.ClickEvent;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.item.component.CustomData;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.HitResult;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.FloatTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.nbt.Tag;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.util.Mth;
import net.minecraft.world.entity.Display;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.ai.attributes.AttributeModifier;
import net.minecraft.world.entity.ai.attributes.Attributes;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;
import net.neoforged.bus.api.EventPriority;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.neoforge.event.RegisterCommandsEvent;
import net.neoforged.neoforge.event.entity.living.LivingIncomingDamageEvent;
import net.neoforged.neoforge.event.entity.player.PlayerInteractEvent;
import net.neoforged.neoforge.event.tick.ServerTickEvent;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;

/**
 * Shooting range of the lobby. In the west wing (range and armoury) a player gets the shop inventory, everything free (Shop.pay), and can
 * take the guns from the walls. Shots only leave the gun at the counter while looking north. Not while a match is running.
 * Places are relative to the lobby spawn, see tools/mcbuild/lobby.py (spawn 35.5 2 45.5 in the building).
 */
@EventBusSubscriber(modid = McvFog.MODID)
final class Range {
    private static final String TAG = "mcv.range";
    private static final AABB WING = new AABB(-30.5, -1, -40, -16, 6, 3), LINE = new AABB(-29, -0.5, -24.6, -17, 1.5, -22.8);
    /** Same modifier as in the buy phase: the client knows it too and does not even start to shoot (McvFog.frozen). */
    private static final ResourceLocation SAFE = ResourceLocation.parse("mcv:buy");

    private static boolean in(net.minecraft.world.entity.Entity e, AABB box) {
        CompoundTag at = e.getServer().getCommandStorage().get(Maps.GAME).getCompound("lobby_spawn");
        return !at.isEmpty() && e.level() == e.getServer().overworld() && box.contains(e.position().subtract(at.getDouble("x"), at.getDouble("y"), at.getDouble("z")));
    }

    /** Looser rules than in a match: the shop takes no money, no panes, thrown away = gone, right click in the shop always takes the item away. */
    static boolean here(ServerPlayer p) { return p.getTags().contains(TAG); }

    @SubscribeEvent
    public static void onTick(ServerTickEvent.Post e) {
        int now = e.getServer().getTickCount();
        for (ServerPlayer p : e.getServer().getPlayerList().getPlayers()) {
            boolean was = p.getTags().contains(TAG);
            boolean is = Lobby.on() && !Loot.matchRunning() && p.getTags().contains("mcv.in_lobby") && p.isAlive()
                    && !p.isCreative() && !p.isSpectator() && in(p, WING);
            if (is && !(was && p.getTags().contains("mcv.shoptest"))) { // also with a shop test that is already on, and again after one was ended in here
                p.closeContainer();
                p.addTag(TAG);
                p.addTag("mcv.shoptest");
                Kit.shopTest(p, true);
                p.displayClientMessage(Component.literal("Shooting range: click a gun on the wall or open the shop. Shoot at the counter, looking north.")
                        .withStyle(ChatFormatting.GREEN), false);
            } else if (!is && was) {
                p.removeTag(TAG);
                // a started match has already put the things away (match/start)
                if (p.removeTag("mcv.shoptest")) {
                    p.removeTag("mcv.shopping"); // of a test started by command
                    p.closeContainer();
                    Kit.shopTest(p, false);
                }
                safe(p, false);
                continue;
            }
            if (!is || !p.getTags().contains(TAG)) continue;
            if (now % 20 == 0) Kit.fill(p);
            safe(p, !(in(p, LINE) && Math.abs(Mth.wrapDegrees(p.getYRot() - 180)) < 60));
        }
        if (now % 40 == 0 && Lobby.on()) shrink(e.getServer().overworld());
    }

    private static void safe(ServerPlayer p, boolean on) {
        var speed = p.getAttribute(Attributes.MOVEMENT_SPEED);
        if (speed == null || speed.hasModifier(SAFE) == on) return;
        if (on) speed.addTransientModifier(new AttributeModifier(SAFE, 0, AttributeModifier.Operation.ADD_VALUE));
        else speed.removeModifier(SAFE);
    }

    /** Nobody gets hurt in the lobby (only the void and /kill). */
    @SubscribeEvent(priority = EventPriority.HIGHEST)
    public static void onDamage(LivingIncomingDamageEvent e) {
        if (Lobby.on() && e.getEntity() instanceof ServerPlayer p && p.getTags().contains("mcv.in_lobby")
                && !e.getSource().is(net.minecraft.tags.DamageTypeTags.BYPASSES_INVULNERABILITY)) e.setCanceled(true);
    }

    // ---------------------------------------------------------------- guns on the walls

    @SubscribeEvent
    public static void onRight(PlayerInteractEvent.RightClickBlock e) { if (take(e.getEntity())) e.setCanceled(true); }

    @SubscribeEvent
    public static void onRightItem(PlayerInteractEvent.RightClickItem e) { if (!McvFog.isShopItem(e.getItemStack()) && take(e.getEntity())) e.setCanceled(true); }

    @SubscribeEvent
    public static void onLeft(PlayerInteractEvent.LeftClickBlock e) { if (take(e.getEntity())) e.setCanceled(true); }

    /** The gun on the wall the player looks at. Also called for a click with a gun in the hand, which cannot shoot here (Ballistics). */
    static boolean take(Player who) {
        if (!(who instanceof ServerPlayer p) || !p.getTags().contains(TAG) || !McvFog.frozen(p) && in(p, LINE)) return false;
        Vec3 eye = p.getEyePosition(), look = p.getLookAngle();
        String best = null;
        CompoundTag own = null;
        double near = 0.6;
        for (Display.ItemDisplay d : displays(p.serverLevel(), p.getBoundingBox().inflate(5))) {
            CompoundTag t = d.saveWithoutId(new CompoundTag());
            String id = gunId(t);
            double along = d.position().subtract(eye).dot(look), off = d.position().distanceTo(eye.add(look.scale(along)));
            if (id.isEmpty() || along < 0 || along > 5 || off >= near) continue;
            near = off;
            best = id;
            own = d.getTags().contains(OWN) ? t : null;
        }
        if (best == null) return false;
        // a display made with /mcv display here hands out the gun as it hangs there (its attachments too)
        ItemStack gun = own != null ? ItemStack.parseOptional(p.registryAccess(), own.getCompound("item")) : Shop.gunStack(p.server, best);
        if (gun.isEmpty()) return false;
        String sc = own != null ? "" : scope(p.server, best);
        if (!sc.isEmpty()) CustomData.update(DataComponents.CUSTOM_DATA, gun, d -> d.put("AttachmentSCOPE", Shop.attachmentStack(sc).save(p.registryAccess())));
        String cat = Shop.category(p.server, best);
        int slot = cat.equals("pistol") ? Kit.SECOND : cat.equals("heavy") ? Kit.SPECIAL : Kit.MAIN;
        p.getInventory().setItem(slot, gun);
        Kit.hold(p, slot);
        p.playNotifySound(McvFog.sound("buy"), net.minecraft.sounds.SoundSource.MASTER, 0.7F, 1);
        return true;
    }

    private static List<Display.ItemDisplay> displays(net.minecraft.server.level.ServerLevel level, AABB box) {
        return level.getEntities(EntityType.ITEM_DISPLAY, box, d -> d.getTags().contains("mcv.lobby_deco") || d.getTags().contains(OWN));
    }

    /** User: the snipers in the range come with a scope. The SVD keeps its own PSO-1 (x8.25), the others get the x4.5-10 scope. "" = none. */
    static String scope(MinecraftServer server, String gunId) {
        if (!Shop.category(server, gunId).equals("sniper")) return "";
        String sc = gunId.equals("tacz:svd") ? "tacz:scope_pso_1" : "tacz:scope_standard_8x";
        return Shop.gun(Shop.catalog(server), gunId).getAsJsonObject("atts").has(sc) ? sc : "";
    }

    private static String gunId(CompoundTag display) {
        return display.getCompound("item").getCompound("components").getCompound("minecraft:custom_data").getString("GunId");
    }

    /** Guns on the old walls that the shop does not sell, and what hangs there instead. */
    private static final Map<String, String> OTHER = Map.of("tacz:aug", "tacz:qr_24", "tacz:scar_h", "tacz:fn_fal", "tacz:m700", "tacz:m95",
            "tacz:hk_mp5a5", "tacz:vector45", "tacz:m870", "tacz:m1014");

    /** Every gun on display once: a bit smaller, and one that can be taken. */
    private static void shrink(net.minecraft.server.level.ServerLevel level) {
        for (Display.ItemDisplay d : level.getEntities(EntityType.ITEM_DISPLAY, d -> d.getTags().contains("mcv.lobby_deco") && !d.getTags().contains("mcv.small"))) {
            CompoundTag t = d.saveWithoutId(new CompoundTag());
            String id = gunId(t);
            if (!id.isEmpty()) {
                t.getCompound("item").getCompound("components").getCompound("minecraft:custom_data").putString("GunId", OTHER.getOrDefault(id, id));
                scale(t, 0.8F);
                d.load(t);
            }
            d.addTag("mcv.small");
        }
        // user: in the range and armoury two blocks long, not three
        for (Display.ItemDisplay d : level.getEntities(EntityType.ITEM_DISPLAY, d -> d.getTags().contains("mcv.small") && !d.getTags().contains("mcv.small2") && in(d, WING))) {
            CompoundTag t = d.saveWithoutId(new CompoundTag());
            if (!gunId(t).isEmpty()) {
                scale(t, 2 / 3F);
                d.load(t);
            }
            d.addTag("mcv.small2");
        }
        for (Display.ItemDisplay d : level.getEntities(EntityType.ITEM_DISPLAY, d -> d.getTags().contains("mcv.small") && !d.getTags().contains("mcv.scoped"))) {
            CompoundTag t = d.saveWithoutId(new CompoundTag());
            CompoundTag data = t.getCompound("item").getCompound("components").getCompound("minecraft:custom_data");
            String sc = scope(level.getServer(), data.getString("GunId"));
            if (!sc.isEmpty() && !data.contains("AttachmentSCOPE")) {
                data.put("AttachmentSCOPE", Shop.attachmentStack(sc).save(level.registryAccess()));
                d.load(t);
            }
            d.addTag("mcv.scoped");
        }
    }

    private static void scale(CompoundTag display, float by) {
        ListTag old = display.getCompound("transformation").getList("scale", Tag.TAG_FLOAT), now = new ListTag();
        for (int i = 0; i < old.size(); i++) now.add(FloatTag.valueOf(old.getFloat(i) * by));
        if (now.size() == 3) display.getCompound("transformation").put("scale", now);
    }

    // ---------------------------------------------------------------- /mcv display: the user hangs up what he holds

    /** Own tag: not mcv.lobby_deco, so the lobby rebuild (lobby/points, lobby/figures) neither kills nor shrinks these. */
    private static final String OWN = "mcv.user_display";

    @SubscribeEvent
    public static void onCommands(RegisterCommandsEvent e) { // merged into the /mcv of McvFog
        e.getDispatcher().register(Commands.literal("mcv").then(Commands.literal("display").requires(s -> s.hasPermission(2))
                .then(Commands.literal("here").executes(c -> here(c.getSource().getPlayerOrException(), 0))
                        .then(Commands.argument("scale", FloatArgumentType.floatArg(0.05F, 10))
                                .executes(c -> here(c.getSource().getPlayerOrException(), FloatArgumentType.getFloat(c, "scale")))))
                .then(Commands.literal("rotate").then(Commands.argument("degrees", FloatArgumentType.floatArg(-360, 360))
                        .executes(c -> rotate(c.getSource().getPlayerOrException(), FloatArgumentType.getFloat(c, "degrees")))))
                .then(Commands.literal("remove").executes(c -> remove(c.getSource().getPlayerOrException())))
                .then(Commands.literal("list").executes(c -> list(c.getSource().getPlayerOrException())))));
    }

    /** At the block face looked at (flat on it, like the guns on the walls), else at the feet. Size and mode of the nearest display of the same kind. */
    private static int here(ServerPlayer p, float scale) {
        ItemStack held = p.getMainHandItem();
        if (held.isEmpty()) return say(p, "Hold the item to display.", ChatFormatting.RED);
        ServerLevel level = p.serverLevel();
        Vec3 pos;
        float yaw = p.getDirection().getOpposite().toYRot(), pitch = 0;
        if (p.pick(6, 1, false) instanceof BlockHitResult b && b.getType() == HitResult.Type.BLOCK) {
            Direction f = b.getDirection();
            pos = b.getLocation().add(Vec3.atLowerCornerOf(f.getNormal()).scale(0.1));
            if (f.getAxis().isHorizontal()) yaw = f.toYRot();
            else pitch = f == Direction.UP ? -90 : 90;
        } else pos = p.position().add(0, 0.5, 0);
        boolean gun = held.has(DataComponents.CUSTOM_DATA) && held.get(DataComponents.CUSTOM_DATA).contains("GunId");
        Vec3 at = pos;
        List<Display.ItemDisplay> all = displays(level, AABB.ofSize(pos, 64, 64, 64));
        Comparator<Display.ItemDisplay> by = Comparator.comparingDouble(d -> d.distanceToSqr(at));
        Display.ItemDisplay near = all.stream().filter(d -> gunId(d.saveWithoutId(new CompoundTag())).isEmpty() != gun).min(by)
                .orElse(all.stream().min(by).orElse(null));
        CompoundTag t = new CompoundTag(), tr;
        String mode = "fixed";
        if (near != null) {
            CompoundTag n = near.saveWithoutId(new CompoundTag());
            tr = n.getCompound("transformation").copy();
            mode = n.getString("item_display");
        } else {
            tr = new CompoundTag();
            tr.put("translation", floats(0, 0, 0));
            tr.put("left_rotation", floats(0, 0, 0, 1));
            tr.put("right_rotation", floats(0, 0, 0, 1));
            tr.put("scale", floats(1, 1, 1));
        }
        if (scale > 0) tr.put("scale", floats(scale, scale, scale));
        t.putString("id", "minecraft:item_display");
        t.put("item", held.copyWithCount(1).save(p.registryAccess()));
        t.putString("item_display", mode);
        t.put("transformation", tr);
        ListTag tags = new ListTag();
        tags.add(StringTag.valueOf(OWN));
        t.put("Tags", tags);
        float y = yaw, x = pitch;
        Entity d = EntityType.loadEntityRecursive(t, level, en -> { en.moveTo(at.x, at.y, at.z, y, x); return en; });
        if (d == null || !level.addFreshEntity(d)) return say(p, "Could not place the display.", ChatFormatting.RED);
        return say(p, "Display placed" + (near != null && scale <= 0 ? " (size of the nearest one)" : "") + ". /mcv display rotate|remove", ChatFormatting.GREEN);
    }

    /** Nearest display made by /mcv display here, at most 8 blocks away. */
    private static Display.ItemDisplay nearest(ServerPlayer p) {
        return p.serverLevel().getEntities(EntityType.ITEM_DISPLAY, p.getBoundingBox().inflate(8), d -> d.getTags().contains(OWN)).stream()
                .min(Comparator.comparingDouble(d -> d.distanceToSqr(p))).orElse(null);
    }

    private static int rotate(ServerPlayer p, float deg) {
        Display.ItemDisplay d = nearest(p);
        if (d == null) return say(p, "No own display within 8 blocks.", ChatFormatting.RED);
        d.setYRot(Mth.wrapDegrees(d.getYRot() + deg));
        return say(p, "Turned to " + Math.round(d.getYRot()) + " degrees.", ChatFormatting.GREEN);
    }

    private static int remove(ServerPlayer p) {
        Display.ItemDisplay d = nearest(p);
        if (d == null) return say(p, "No own display within 8 blocks.", ChatFormatting.RED);
        d.discard();
        return say(p, "Display removed.", ChatFormatting.GREEN);
    }

    /** Only displays in loaded chunks. A click teleports there. */
    private static int list(ServerPlayer p) {
        List<Component> lines = new ArrayList<>();
        for (ServerLevel level : p.server.getAllLevels())
            for (Display.ItemDisplay d : level.getEntities(EntityType.ITEM_DISPLAY, d -> d.getTags().contains(OWN))) {
                ItemStack item = ItemStack.parseOptional(p.registryAccess(), d.saveWithoutId(new CompoundTag()).getCompound("item"));
                String tp = String.format(java.util.Locale.ROOT, "/execute in %s run tp @s %.1f %.1f %.1f", level.dimension().location(), d.getX(), d.getY(), d.getZ());
                lines.add(Component.literal(String.format(java.util.Locale.ROOT, "%d %d %d ", d.getBlockX(), d.getBlockY(), d.getBlockZ())).append(Shop.name(item))
                        .withStyle(s -> s.withColor(ChatFormatting.AQUA).withClickEvent(new ClickEvent(ClickEvent.Action.RUN_COMMAND, tp))));
            }
        say(p, lines.size() + " own displays (loaded chunks):", ChatFormatting.GOLD);
        lines.forEach(l -> p.sendSystemMessage(l));
        return lines.size();
    }

    private static ListTag floats(float... v) {
        ListTag l = new ListTag();
        for (float f : v) l.add(FloatTag.valueOf(f));
        return l;
    }

    private static int say(ServerPlayer p, String text, ChatFormatting color) {
        p.sendSystemMessage(Component.literal(text).withStyle(color));
        return 1;
    }

    private Range() {}
}
