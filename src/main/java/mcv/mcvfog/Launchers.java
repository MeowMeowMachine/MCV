package mcv.mcvfog;

import com.mojang.brigadier.arguments.FloatArgumentType;
import com.tacz.guns.api.TimelessAPI;
import com.tacz.guns.api.event.common.GunReloadEvent;
import com.tacz.guns.api.event.common.GunShootEvent;
import com.tacz.guns.entity.EntityKineticBullet;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.commands.Commands;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.component.DataComponents;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.tags.DamageTypeTags;
import net.minecraft.world.damagesource.DamageSource;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EquipmentSlot;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.component.CustomData;
import net.minecraft.world.level.BlockGetter;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.phys.Vec3;
import net.neoforged.bus.api.EventPriority;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.neoforge.common.damagesource.DamageContainer;
import net.neoforged.neoforge.event.RegisterCommandsEvent;
import net.neoforged.neoforge.event.entity.living.LivingIncomingDamageEvent;
import net.neoforged.neoforge.event.tick.EntityTickEvent;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * Specials (catalog "heavy": RPG-7, M79, M320). User 2026-12-20:
 * - Blast: Scout and below die anywhere in the radius, Patrol and Assault only in a small inner zone, Juggernaut never from one rocket.
 *   TaCZ deals power * (1 - d / r), d = distance to the nearest unshielded point of the body; that damage gives back x = d / r,
 *   this class replaces it by its own table (Blast). Vanilla armor and Blast Protection no longer count for these blasts, the blast perk does.
 * - Rockets fly through the blocks bullets fly through (TaCZ PassThroughBlocks), but a barrier stops them.
 * - Few shots per round: tag mcv_left on the gun item (shots left, the loaded one included). Pickups carry it, the ammo box cannot refill it.
 */
@EventBusSubscriber(modid = McvFog.MODID)
public final class Launchers {
    /** Shots per round, loaded one included. */
    static final Map<String, Integer> PER_ROUND = Map.of("tacz:rpg7", 2, "daffas_arsenal:m79", 4, "tacz:m320", 4);
    static final String LEFT = "mcv_left";

    /**
     * Damage of one blast. kill: Scout and below everywhere, Patrol for x up to inPatrol, Assault up to inAssault.
     * near / far: Patrol, Assault, Juggernaut at the end of their inner zone (Juggernaut: the middle) and at the radius, straight line between.
     */
    record Blast(float kill, float inPatrol, float inAssault, float[] near, float[] far) {
        float damage(int level, float x) {
            if (level <= 1 || level == 2 && x <= inPatrol || level == 3 && x <= inAssault) return kill;
            int i = Math.min(level, 4) - 2;
            float from = level == 2 ? inPatrol : level == 3 ? inAssault : 0;
            return near[i] + (far[i] - near[i]) * Math.clamp((x - from) / (1 - from), 0, 1);
        }
    }

    static final Blast RPG = new Blast(50, 0.20F, 0.12F, new float[]{24, 20, 22}, new float[]{12, 10, 6});   // radius 5
    static final Blast GL = new Blast(40, 0.15F, 0.08F, new float[]{20, 16, 16}, new float[]{9, 7, 4});     // radius 4
    static final Map<String, Blast> BLAST = Map.of("tacz:rpg7", RPG, "daffas_arsenal:m79", GL, "tacz:m320", GL);

    // ---------------------------------------------------------------- blast

    @SubscribeEvent(priority = EventPriority.HIGH) // before the blast perk (McvFog.onDamage)
    public static void onDamage(LivingIncomingDamageEvent e) {
        DamageSource src = e.getSource();
        if (!(src.getDirectEntity() instanceof EntityKineticBullet b) || !src.is(DamageTypeTags.IS_EXPLOSION)) return;
        Blast k = BLAST.get(b.getGunId().toString());
        if (k == null) return; // grenades, C4: unchanged
        float power = TimelessAPI.getCommonGunIndex(b.getGunId()).map(i -> i.getGunData().getBulletData().getExplosionData().getDamage()).orElse(0F);
        if (power <= 0) return;
        float x = Math.clamp(1 - e.getContainer().getOriginalDamage() / power, 0, 1);
        e.setAmount(k.damage(vestLevel(e.getEntity()), x));
        e.addReductionModifier(DamageContainer.Reduction.ARMOR, (c, r) -> 0);
        e.addReductionModifier(DamageContainer.Reduction.ENCHANTMENTS, (c, r) -> 0);
    }

    // ponytail: copy of Ballistics.ARMOR (vests) and Ballistics.wornOut, without the plate check; use a Ballistics accessor once it exists
    private static final Map<String, Integer> VESTS = Map.of("armor_fcpc_v5", 1, "armor_6b23_1", 2, "armor_iotv_gen4", 3, "armor_lv119_wedge", 4);

    static int vestLevel(LivingEntity v) {
        ItemStack s = v.getItemBySlot(EquipmentSlot.CHEST);
        if (s.isEmpty() || s.isDamageableItem() && s.getMaxDamage() - s.getDamageValue() <= 1) return 0;
        return VESTS.getOrDefault(BuiltInRegistries.ITEM.getKey(s.getItem()).getPath(), 0);
    }

    // ---------------------------------------------------------------- barriers stop rockets

    @SubscribeEvent
    public static void onTick(EntityTickEvent.Pre e) {
        if (!(e.getEntity() instanceof EntityKineticBullet b) || !(b.level() instanceof ServerLevel level)
                || !Shop.category(level.getServer(), b.getGunId().toString()).equals("heavy")) return;
        Vec3 from = b.position(), to = from.add(b.getDeltaMovement());
        BlockPos wall = BlockGetter.traverseBlocks(from, to, level, (l, pos) -> l.getBlockState(pos).is(Blocks.BARRIER) ? pos.immutable() : null, l -> null);
        if (wall == null) return;
        b.discard(); // ponytail: vanishes at the invisible wall, no blast there
        e.setCanceled(true);
    }

    // ---------------------------------------------------------------- shots per round

    private static CompoundTag data(ItemStack s) { return s.getOrDefault(DataComponents.CUSTOM_DATA, CustomData.EMPTY).copyTag(); }

    /** Shop.gunStack: a new special starts with its shots of the round. */
    static void tag(CompoundTag gun) {
        Integer cap = PER_ROUND.get(gun.getString("GunId"));
        if (cap != null) gun.putInt(LEFT, cap);
    }

    /** "2 rockets per round" for the shop lore, null for other guns. */
    static String perRoundText(String gunId) {
        Integer cap = PER_ROUND.get(gunId);
        return cap == null ? null : cap + (gunId.equals("tacz:rpg7") ? " rockets" : " grenades") + " per round";
    }

    @SubscribeEvent(priority = EventPriority.HIGH) // both sides: the item data is the same on the client
    public static void onShoot(GunShootEvent e) {
        CompoundTag d = data(e.getGunItemStack());
        if (d.contains(LEFT) && d.getInt(LEFT) <= 0) e.setCanceled(true);
    }

    @SubscribeEvent(priority = EventPriority.LOWEST) // after every cancel (Ballistics: defusing, frozen, ...)
    public static void onShot(GunShootEvent e) {
        if (e.getLogicalSide().isClient() || !data(e.getGunItemStack()).contains(LEFT)) return;
        CustomData.update(DataComponents.CUSTOM_DATA, e.getGunItemStack(), t -> t.putInt(LEFT, Math.max(0, t.getInt(LEFT) - 1)));
    }

    @SubscribeEvent
    public static void onReload(GunReloadEvent e) {
        CompoundTag d = data(e.getGunItemStack());
        if (!d.contains(LEFT) || d.getInt(LEFT) > d.getInt("GunCurrentAmmoCount")) return;
        e.setCanceled(true);
        if (!e.getLogicalSide().isClient() && e.getEntity() instanceof ServerPlayer p)
            p.displayClientMessage(Component.literal(d.getString("GunId").equals("tacz:rpg7") ? "No rockets left this round" : "No grenades left this round"), true);
    }

    /** Maps.round: every special a player carries gets its shots of the new round. */
    static void round(MinecraftServer server) {
        for (ServerPlayer p : server.getPlayerList().getPlayers()) {
            var inv = p.getInventory();
            for (int i = 0; i < inv.getContainerSize(); i++) {
                ItemStack s = inv.getItem(i);
                CompoundTag d = data(s);
                Integer cap = PER_ROUND.get(d.getString("GunId"));
                if (cap != null && d.contains(LEFT)) CustomData.update(DataComponents.CUSTOM_DATA, s, t -> t.putInt(LEFT, cap));
            }
        }
    }

    // ---------------------------------------------------------------- /mcv blast test [distance]

    private static final String TEST = "mcv.blasttest";
    private static final ResourceLocation TARGET = ResourceLocation.fromNamespaceAndPath("dummmmmmy", "target_dummy");
    private static final String[] VEST_IDS = {null, "armor_fcpc_v5", "armor_6b23_1", "armor_iotv_gen4", "armor_lv119_wedge"};
    private static final String[] NAMES = {"none", "Scout", "Patrol", "Assault", "Juggernaut"};

    @SubscribeEvent
    public static void onCommands(RegisterCommandsEvent e) { // merged into the /mcv of McvFog
        e.getDispatcher().register(Commands.literal("mcv").then(Commands.literal("blast").requires(s -> s.hasPermission(2)).then(Commands.literal("test")
                .executes(ctx -> test(ctx.getSource(), 3))
                .then(Commands.argument("distance", FloatArgumentType.floatArg(0, 6)).executes(ctx -> test(ctx.getSource(), FloatArgumentType.getFloat(ctx, "distance")))))));
    }

    /** 5 dummies (no armor .. Juggernaut) in a ring, their bodies "distance" blocks from the red marker 8 blocks ahead. Again: removes them. */
    private static int test(CommandSourceStack src, float distance) throws com.mojang.brigadier.exceptions.CommandSyntaxException {
        ServerPlayer p = src.getPlayerOrException();
        List<Entity> old = new ArrayList<>();
        for (ServerLevel l : src.getServer().getAllLevels()) l.getAllEntities().forEach(x -> { if (x != null && x.getTags().contains(TEST)) old.add(x); });
        old.forEach(Entity::discard);
        if (!old.isEmpty()) {
            src.sendSuccess(() -> Component.literal("Blast test removed"), false);
            return 1;
        }
        ServerLevel level = p.serverLevel();
        Direction to = p.getDirection();
        BlockPos c = p.blockPosition().relative(to, 8);
        if (!level.getBlockState(c.below()).isFaceSturdy(level, c.below(), Direction.UP)) {
            src.sendFailure(Component.literal("Stand on flat ground: the spot 8 blocks ahead needs a floor"));
            return 0;
        }
        Vec3 mid = Vec3.atBottomCenterOf(c);
        for (int lvl = 0; lvl < 5; lvl++) {
            Entity z = BuiltInRegistries.ENTITY_TYPE.getOptional(TARGET).map(t -> t.create(level)).orElse(null);
            if (z == null) {
                src.sendFailure(Component.literal("The mod MmmMmmMmmMmm (dummmmmmy) is missing"));
                return 0;
            }
            double a = Math.PI * 2 * lvl / 5, r = distance + 0.3; // 0.3: half the body, distance counts to its nearest side
            Vec3 at = mid.add(Math.cos(a) * r, 0, Math.sin(a) * r);
            float yaw = (float) Math.toDegrees(Math.atan2(mid.z - at.z, mid.x - at.x)) - 90;
            z.addTag(TEST);
            z.moveTo(at.x, at.y, at.z, yaw, 0);
            z.setCustomName(Component.literal(NAMES[lvl]));
            if (z instanceof LivingEntity le && VEST_IDS[lvl] != null)
                le.setItemSlot(EquipmentSlot.CHEST, new ItemStack(BuiltInRegistries.ITEM.get(ResourceLocation.fromNamespaceAndPath("zerocontact", VEST_IDS[lvl]))));
            level.addFreshEntity(z);
        }
        src.getServer().getCommands().performPrefixedCommand(src.withSuppressedOutput().withPosition(mid),
                "summon block_display ~-0.15 ~ ~-0.15 {Tags:[\"" + TEST + "\"],block_state:{Name:\"minecraft:red_concrete\"},transformation:{left_rotation:[0f,0f,0f,1f],right_rotation:[0f,0f,0f,1f],translation:[0f,0f,0f],scale:[0.3f,0.3f,0.3f]}}");
        StringBuilder msg = new StringBuilder("Shoot the red marker. Bodies " + distance + " blocks from it. Expected (none / Scout / Patrol / Assault / Jugg):");
        for (var g : List.of(Map.entry("RPG-7 (radius 5)", RPG), Map.entry("M79 / M320 (radius 4)", GL))) {
            float x = distance / (g.getValue() == RPG ? 5 : 4);
            msg.append("\n").append(g.getKey()).append(": ");
            for (int lvl = 0; lvl < 5; lvl++) msg.append(lvl > 0 ? " / " : "").append(x > 1 ? "0" : String.format("%.1f", g.getValue().damage(lvl, x)));
        }
        msg.append("\n/mcv blast test again removes them.");
        src.sendSuccess(() -> Component.literal(msg.toString()), false);
        return 1;
    }

    // ---------------------------------------------------------------- self check: java Launchers.java is not enough (needs the classpath), run from the IDE

    public static void main(String[] args) {
        float[] xs = {0.1F, 0.6F, 0.95F};
        float[][] rpg = {{50, 50, 50}, {50, 50, 50}, {50, 18, 12.75F}, {50, 14.55F, 10.57F}, {20.4F, 12.4F, 6.8F}};
        float[][] gl = {{40, 40, 40}, {40, 40, 40}, {40, 14.18F, 9.65F}, {15.8F, 10.91F, 7.49F}, {14.8F, 8.8F, 4.6F}};
        for (int lvl = 0; lvl < 5; lvl++)
            for (int i = 0; i < 3; i++) {
                check("RPG", lvl, xs[i], RPG.damage(lvl, xs[i]), rpg[lvl][i]);
                check("GL", lvl, xs[i], GL.damage(lvl, xs[i]), gl[lvl][i]);
            }
        // Juggernaut never dies from one rocket, direct hit (20 * 0.95 / (3.4 * 1.25) = 4.47) included
        if (RPG.damage(4, 0) + 4.47F >= 30) throw new AssertionError("Juggernaut dies from one rocket");
        System.out.println("Launchers ok");
    }

    private static void check(String what, int lvl, float x, float got, float want) {
        if (Math.abs(got - want) > 0.05F) throw new AssertionError(what + " armor " + lvl + " x " + x + ": " + got + " != " + want);
    }

    private Launchers() {}
}
