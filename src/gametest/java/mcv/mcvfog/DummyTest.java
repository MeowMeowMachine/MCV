package mcv.mcvfog;

import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.component.DataComponents;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.ai.attributes.Attributes;
import net.minecraft.world.entity.monster.Husk;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.component.CustomData;
import net.minecraft.world.level.GameType;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.Vec3;
import net.neoforged.neoforge.common.CommonHooks;

import java.util.List;

/** Every egg of the test box gives one dummy that stands still, dies, comes back and can be removed. */
final class DummyTest {
    private static int eggs;

    private static List<Husk> all(ServerPlayer p) {
        return p.serverLevel().getEntitiesOfClass(Husk.class, p.getBoundingBox().inflate(60));
    }

    static void start(ServerPlayer p) {
        p.setGameMode(GameType.CREATIVE);
        p.teleportTo(224.5, 75, 200.5);
        RoundTest.runAs(p, "function mcv:test/dummy");
        RoundTest.check("control book", RoundTest.count(p, "minecraft:written_book") == 1);
        ItemStack gun = new ItemStack(BuiltInRegistries.ITEM.get(ResourceLocation.parse("tacz:modern_kinetic_gun")));
        CompoundTag d = new CompoundTag();
        d.putString("GunId", "tacz:ak47");
        d.putString("GunFireMode", "AUTO");
        gun.set(DataComponents.CUSTOM_DATA, CustomData.of(d));
        p.setItemInHand(InteractionHand.OFF_HAND, gun);
        int x = 213;
        for (ItemStack s : List.copyOf(p.getInventory().items)) {
            if (!s.is(Items.ZOMBIE_SPAWN_EGG)) continue;
            p.setItemInHand(InteractionHand.MAIN_HAND, s);
            BlockPos at = new BlockPos(x++, 74, 192);
            CommonHooks.onRightClickBlock(p, InteractionHand.MAIN_HAND, at, new BlockHitResult(Vec3.atCenterOf(at).add(0, 0.5, 0), Direction.UP, at, false));
            eggs++;
        }
        RoundTest.check(eggs + " eggs, " + all(p).size() + " dummies", eggs >= 8 && all(p).size() == eggs);
    }

    static void end(ServerPlayer p) {
        List<Husk> all = all(p);
        for (Husk z : all) RoundTest.LOG.info("DUMMY {} armor {} toughness {} at {}", z.getName().getString(), z.getArmorValue(),
                z.getAttributeValue(Attributes.ARMOR_TOUGHNESS), z.position());
        RoundTest.check("dummies do not move", all.stream().allMatch(z -> z.getY() == 75 && z.getZ() == 192.5));
        LivingEntity first = all.getFirst();
        first.hurt(p.damageSources().playerAttack(p), 5);
        RoundTest.check("dummy takes damage", first.getHealth() < 20);
        RoundTest.runAs(p, "function mcv:test/dummy_heal");
        RoundTest.check("heal", first.getHealth() == 20);
        first.invulnerableTime = 0;
        first.hurt(p.damageSources().genericKill(), 1000);
        RoundTest.check("dead dummy is gone", all(p).size() == eggs - 1);
        RoundTest.runAs(p, "function mcv:test/dummy_respawn");
        RoundTest.check("respawn", all(p).size() == eggs);
        double z = all(p).getFirst().getZ();
        RoundTest.runAs(p, "function mcv:test/dummy_forward");
        RoundTest.check("10 blocks forward", Math.abs(all(p).getFirst().getZ() - z) == 10);
        RoundTest.runAs(p, "function mcv:test/dummy_remove");
        RoundTest.check("remove all", all(p).isEmpty());
    }

    private DummyTest() {}
}
