package mcv.mcvfog;

import com.tacz.guns.particles.BulletHoleOption;
import net.minecraft.world.phys.BlockHitResult;

import com.tacz.guns.api.event.common.GunShootEvent;
import com.tacz.guns.api.event.common.EntityHurtByGunEvent;
import com.tacz.guns.api.item.IGun;
import com.tacz.guns.api.item.attachment.AttachmentType;
import com.tacz.guns.entity.EntityKineticBullet;
import com.tacz.guns.util.block.BlockRayTrace;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.tags.DamageTypeTags;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EquipmentSlot;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.ClipContext;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.HitResult;
import net.minecraft.world.phys.Vec3;
import net.neoforged.bus.api.EventPriority;
import net.neoforged.fml.ModList;
import net.neoforged.neoforge.common.NeoForge;
import net.neoforged.neoforge.common.damagesource.DamageContainer;
import net.neoforged.neoforge.event.entity.living.LivingIncomingDamageEvent;
import net.neoforged.neoforge.event.tick.EntityTickEvent;
import net.neoforged.neoforge.network.PacketDistributor;
import net.zerocontact.events.HitProcessEvent;

import java.util.Map;
import java.util.Optional;
import java.util.WeakHashMap;

/**
 * Bullet tracers and gun damage. Only registered when TaCZ is installed.
 *
 * Tracers follow the real bullet entity, so spread, drop and the hit point are exact. The server sends one segment
 * per bullet and tick, the clients draw the particles (McvFogClient.tracer). Off: score Tracers mcv.config = 0.
 *
 * Damage: the armor mod ZeroContact replaces the damage of the gun by a fixed value per caliber, so an HK417 and a
 * FAL, or a rifle with and without hollow points, hit the same, and it rolls dice for the penetration. Both are
 * replaced: a hit does the damage of the gun, divided by the DummyMeter.LIFE of the worn vest or helmet. Nothing else reduces it.
 */
final class Ballistics {
    private static final double RANGE = 120;
    /** User 2026-12-18: a sniper never kills with one hit through armor of its own tier or better. Most of the health one hit can take then. */
    static final float SNIPER_CAP = 0.95F;
    /** Free armor lets this much through. */
    private static final float FREE = 0.95F;
    /** User: every gun 1 to 2 hits more. Everybody has this many times the health against guns, not against snipers. Same numbers in tools/guns/overrides.py and page.html. */
    static final float TOUGH = 1.25F;
    /** Level of the four armors of the shop, worth DummyMeter.LIFE. Vests for the whole body, helmets for the head. */
    private static final Map<String, Integer> ARMOR = Map.of("armor_fcpc_v5", 1, "armor_6b23_1", 2, "armor_iotv_gen4", 3, "armor_lv119_wedge", 4,
            "helmet_phonetalker_iiia", 1, "helmet_tbh_iiia", 2, "helmet_bastion_black", 3, "mask_tagilla_manhunt", 4);

    /** Start and movement of the current tick; flown = distance before this tick. */
    private record Shot(Vec3 from, Vec3 motion, boolean silent, boolean pellet, boolean ap, boolean hp, double flown) {}

    private static final Map<Entity, Shot> SHOTS = new WeakHashMap<>();

    static void register() {
        NeoForge.EVENT_BUS.addListener(Ballistics::before);
        NeoForge.EVENT_BUS.addListener(Ballistics::after);
        NeoForge.EVENT_BUS.addListener((com.tacz.guns.api.event.common.GunMeleeEvent e) -> { if (Ultimate.casting(e.getShooter())) e.setCanceled(true); });
        NeoForge.EVENT_BUS.addListener((GunShootEvent e) -> { if (Bomb.isDefusing(e.getShooter()) || Ultimate.casting(e.getShooter()) || McvFog.frozen(e.getShooter())) e.setCanceled(true);
            if (e.isCanceled() && e.getShooter() instanceof net.minecraft.world.entity.player.Player p) Range.take(p); // lobby: the gun on the wall
        });
        NeoForge.EVENT_BUS.addListener(EventPriority.LOWEST, MuzzleFlash.Guns::shot); // after the cancels above
        NeoForge.EVENT_BUS.addListener(EventPriority.HIGHEST, (EntityHurtByGunEvent.Pre e) -> {
            if (!e.getLogicalSide().isClient() && e.getHurtEntity() != null) Kills.hit(e.getHurtEntity(), e.isHeadShot());
        });
        if (ModList.get().isLoaded("zerocontact")) Damage.register();
    }

    private static void before(EntityTickEvent.Pre e) {
        if (!(e.getEntity() instanceof EntityKineticBullet b) || b.level().isClientSide) return;
        Shot last = SHOTS.get(b);
        SHOTS.put(b, last == null ? new Shot(b.position(), b.getDeltaMovement(), silenced(b), b.getServer() != null && (Shop.category(b.getServer(), b.getGunId().toString()).equals("shotgun") || b.getGunId().getPath().equals("db_short")), ammo(b, "ammo_mod_fmj"), ammo(b, "ammo_mod_hp"), 0) // the DB-2 short is sold as a pistol, its shot stays pellets
                : new Shot(b.position(), b.getDeltaMovement(), last.silent, last.pellet, last.ap, last.hp, last.flown + last.motion.length()));
    }

    private static void after(EntityTickEvent.Post e) {
        if (!(e.getEntity() instanceof EntityKineticBullet b) || !(b.level() instanceof ServerLevel level)) return;
        Shot s = SHOTS.get(b);
        if (s != null && s.motion.lengthSqr() >= 0.01) holes(level, b, s.from, b.isRemoved() ? hitPoint(level, b, s.from, s.from.add(s.motion)) : s.from.add(s.motion));
        if (s == null || s.flown > RANGE || s.motion.lengthSqr() < 0.01 || Loot.score("mcv.config", "Tracers", 1) == 0) return;
        Vec3 from = s.from, to = from.add(s.motion);
        if (b.isRemoved()) to = hitPoint(level, b, from, to);
        if (s.flown == 0) { // not in the face of the shooter: start 2 blocks in front of the eye
            if (from.distanceTo(to) < 2.5) return;
            from = from.add(s.motion.normalize().scale(2));
        }
        if (from.distanceToSqr(to) < 0.01) return; // shorter is a MuzzleFlash marker
        PacketDistributor.sendToPlayersNear(level, null, from.x, from.y, from.z, RANGE,
                new McvFog.Tracer(from.toVector3f(), to.toVector3f(), s.silent, s.pellet));
    }

    /**
     * Wallbang: TaCZ lets the bullet fly through its PassThroughBlocks without a hole. Every block the game's own ray hits
     * on this tick's path before the bullet's real end gets the hole TaCZ would draw (its own hit block keeps TaCZ's).
     */
    private static void holes(ServerLevel level, EntityKineticBullet b, Vec3 from, Vec3 end) {
        Vec3 dir = end.subtract(from);
        if (dir.lengthSqr() < 1.0E-4) return;
        dir = dir.normalize();
        Vec3 at = from;
        for (int n = 0; n < 6; n++) { // ponytail: at most 6 thin blocks per tick
            BlockHitResult hit = level.clip(new ClipContext(at, end, ClipContext.Block.COLLIDER, ClipContext.Fluid.NONE, b));
            if (hit.getType() != HitResult.Type.BLOCK || hit.getLocation().distanceToSqr(end) < 1.0E-3) return;
            Vec3 p = hit.getLocation();
            var state = level.getBlockState(hit.getBlockPos());
            // where the ray leaves this block: the far face of its own shape (panes, slabs), seen from the end of the path
            BlockHitResult back = state.getCollisionShape(level, hit.getBlockPos()).clip(end, p, hit.getBlockPos());
            Vec3 out = back != null ? back.getLocation() : new AABB(hit.getBlockPos()).clip(end, p).orElse(p);
            if (!state.is(net.minecraft.world.level.block.Blocks.BARRIER)) { // barriers (invisible walls) get no hole
                level.sendParticles(new BulletHoleOption(hit.getDirection(), hit.getBlockPos(), b.getAmmoId().toString(), b.getGunId().toString(), b.getGunDisplayId().toString()),
                        p.x, p.y, p.z, 1, 0, 0, 0, 0);
                if (back != null && !back.isInside()) level.sendParticles(new BulletHoleOption(back.getDirection(), hit.getBlockPos(), b.getAmmoId().toString(), b.getGunId().toString(), b.getGunDisplayId().toString()),
                        out.x, out.y, out.z, 1, 0, 0, 0, 0); // exit hole on the far side
                var debris = new net.minecraft.core.particles.BlockParticleOption(net.minecraft.core.particles.ParticleTypes.BLOCK, state); // the block's own break particles
                level.sendParticles(debris, p.x, p.y, p.z, 3, 0.05, 0.05, 0.05, 0.05);
                level.sendParticles(debris, out.x + dir.x * 0.1, out.y + dir.y * 0.1, out.z + dir.z * 0.1, 8, 0.08, 0.08, 0.08, 0.15);
            }
            at = out.add(dir.scale(0.01));
            if (at.distanceToSqr(from) >= end.distanceToSqr(from)) return;
        }
    }

    /** The bullet is gone after its hit: end the trail at the wall or the body. */
    private static Vec3 hitPoint(ServerLevel level, EntityKineticBullet b, Vec3 from, Vec3 to) {
        // the ray of TaCZ, not of the game: it goes through the same blocks as the bullet (PassThroughBlocks in tacz-common.toml)
        HitResult wall = BlockRayTrace.rayTraceBlocks(level, new ClipContext(from, to, ClipContext.Block.COLLIDER, ClipContext.Fluid.NONE, b));
        Vec3 end = wall.getType() == HitResult.Type.MISS ? to : wall.getLocation();
        for (LivingEntity t : level.getEntitiesOfClass(LivingEntity.class, new AABB(from, end).inflate(1), t -> t != b.getOwner() && t.isPickable())) { // not cutscene actors
            Optional<Vec3> hit = t.getBoundingBox().inflate(0.3).clip(from, end);
            if (hit.isPresent()) end = hit.get();
        }
        return end;
    }

    private static boolean silenced(EntityKineticBullet b) {
        if (!(b.getOwner() instanceof LivingEntity shooter)) return false;
        IGun gun = IGun.getIGunOrNull(shooter.getMainHandItem());
        return gun != null && gun.getAttachmentId(shooter.getMainHandItem(), AttachmentType.MUZZLE).getPath().contains("silencer");
    }

    private static boolean ammo(EntityKineticBullet b, String id) {
        if (!(b.getOwner() instanceof LivingEntity shooter)) return false;
        IGun gun = IGun.getIGunOrNull(shooter.getMainHandItem());
        return gun != null && gun.getAttachmentId(shooter.getMainHandItem(), AttachmentType.EXTENDED_MAG).getPath().equals(id);
    }

    /** Read when the bullet started: the shooter may hold something else when it hits. */
    static boolean armorPiercing(Entity bullet) {
        Shot s = SHOTS.get(bullet);
        return s != null && s.ap;
    }

    /** Hollow-Point (User 2026-12-18): against free armor (level 0) +30 %, against bought armor -25 %. Read when the bullet started. */
    static final float HP_FREE = 1.3F, HP_ARMORED = 0.75F;

    static boolean hollowPoint(Entity bullet) {
        Shot s = SHOTS.get(bullet);
        return s != null && s.hp;
    }

    /** Own class: only loaded when ZeroContact is installed. */
    private static final class Damage {
        private static Entity bullet;
        private static float gunDamage;
        /** Tier of the gun if it is a sniper, else 0. */
        private static int sniper;
        private static float head;

        static void register() {
            NeoForge.EVENT_BUS.addListener(EventPriority.HIGHEST, Damage::onGunHit);
            NeoForge.EVENT_BUS.addListener(Damage::onArmorResult);
            NeoForge.EVENT_BUS.addListener((LivingIncomingDamageEvent e) -> { // armor points and Protection are for explosions, ARMOR is the whole armor against bullets
                if (!(e.getSource().getDirectEntity() instanceof EntityKineticBullet) || e.getSource().is(DamageTypeTags.IS_EXPLOSION)) return;
                e.addReductionModifier(DamageContainer.Reduction.ARMOR, (c, r) -> 0);
                e.addReductionModifier(DamageContainer.Reduction.ENCHANTMENTS, (c, r) -> 0);
            });
        }

        private static void onGunHit(EntityHurtByGunEvent.Pre e) {
            if (e.getLogicalSide().isClient()) return;
            bullet = e.getBullet();
            var server = e.getBullet().getServer();
            String gun = e.getGunId().toString();
            sniper = server != null && Shop.category(server, gun).equals("sniper") ? Shop.gun(Shop.catalog(server), gun).get("tier").getAsInt() : 0;
            head = e.getHeadshotMultiplier();
            gunDamage = e.getBaseAmount();
        }

        /** Posted by ZeroContact while it handles the event above, on the same thread. */
        private static void onArmorResult(HitProcessEvent.Pre e) {
            if (e.getBulletEntity() != bullet) return;
            if (!(e.getHurtEntity() instanceof LivingEntity victim)) return;
            ItemStack worn = victim.getItemBySlot(e.isHeadShot() ? EquipmentSlot.HEAD : EquipmentSlot.CHEST);
            // a plate sits in its own slot: the vest is worn out with it
            var a = e.getEventArmorContext();
            boolean gone = worn.isEmpty() || wornOut(worn) || !e.isHeadShot() && a != null && wornOut(a.plateStack());
            int level = gone ? 0 : ARMOR.getOrDefault(BuiltInRegistries.ITEM.getKey(worn.getItem()).getPath(), 0);
            float hp = !hollowPoint(bullet) ? 1 : level == 0 ? HP_FREE : HP_ARMORED; // respawn armor = no bought armor (or worn out)
            float dmg = gunDamage * hp;
            if (sniper > 0) { // armor of the hit part (vest or helmet, 0-4) against the tier of the sniper: DummyMeter.sniper
                e.setDamageAmount(DummyMeter.sniper(dmg * (e.isHeadShot() ? head : 1), sniper, level, victim.getMaxHealth()));
                return;
            }
            Shot shot = SHOTS.get(bullet);
            float life = (shot != null && shot.pellet ? DummyMeter.PELLET_LIFE : DummyMeter.LIFE)[DummyMeter.armor(level, armorPiercing(bullet))];
            e.setDamageAmount(dmg * (e.isHeadShot() ? head : 1) * FREE / (life * TOUGH));
        }

        /** ZeroContact never breaks armor, it stops at one point of durability. */
        private static boolean wornOut(ItemStack s) { return s.isDamageableItem() && s.getMaxDamage() - s.getDamageValue() <= 1; }
    }

    private Ballistics() {}
}
