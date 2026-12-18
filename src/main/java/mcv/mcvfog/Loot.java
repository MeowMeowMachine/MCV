package mcv.mcvfog;

import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.component.DataComponents;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.network.chat.Component;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.inventory.AbstractContainerMenu;
import net.minecraft.world.inventory.Slot;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.component.CustomData;
import net.minecraft.world.level.BlockGetter;
import net.minecraft.world.level.block.SnowLayerBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.scores.ScoreHolder;
import net.neoforged.bus.api.EventPriority;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.neoforge.common.util.TriState;
import net.neoforged.neoforge.event.entity.living.LivingDropsEvent;
import net.neoforged.neoforge.event.entity.player.ItemEntityPickupEvent;
import net.neoforged.neoforge.event.entity.player.PlayerContainerEvent;
import net.neoforged.neoforge.event.tick.ServerTickEvent;
import net.neoforged.neoforge.server.ServerLifecycleHooks;

/**
 * Match rules for items (only while the datapack says a match runs, score "#mode mcv.game" = 1):
 * what a dead player leaves in the corpse, and what a living player may take from a corpse or the ground.
 * Also keeps snow off glass.
 */
@EventBusSubscriber(modid = McvFog.MODID)
public final class Loot {
    private static final String GUN = "tacz:modern_kinetic_gun", GRENADE = "lrtactical:throwable",
            HEAL = "lrtactical:consumable", REPAIR = "zerocontact:kit_armor";

    /** Server side only. False on a client that is connected to a remote server. */
    public static boolean matchRunning() {
        return score("mcv.game", "#mode") == 1;
    }

    static boolean isGrenade(ItemStack s) { return BuiltInRegistries.ITEM.getKey(s.getItem()).toString().equals(GRENADE); }

    static int score(String objective, String holder) { return score(objective, holder, 0); }

    static int score(String objective, String holder, int missing) {
        MinecraftServer server = ServerLifecycleHooks.getCurrentServer();
        if (server == null) return missing;
        var obj = server.getScoreboard().getObjective(objective);
        if (obj == null) return missing;
        var info = server.getScoreboard().getPlayerScoreInfo(ScoreHolder.forNameOnly(holder), obj);
        return info == null ? missing : info.value();
    }

    static void setScore(String objective, String holder, int value) {
        MinecraftServer server = ServerLifecycleHooks.getCurrentServer();
        var obj = server == null ? null : server.getScoreboard().getObjective(objective);
        if (obj != null) server.getScoreboard().getOrCreatePlayerScore(ScoreHolder.forNameOnly(holder), obj).set(value);
    }

    /** Most of one item a player may own. 0 = never lootable (armor, fillers, ammo box, anything unknown). */
    static int limit(ItemStack stack) {
        return switch (BuiltInRegistries.ITEM.getKey(stack.getItem()).toString()) {
            case GUN -> 3;
            case GRENADE -> 4;
            case HEAL -> 2;
            case REPAIR -> 1;
            default -> 0;
        };
    }

    private static boolean tagged(ItemStack stack, String key) {
        return stack.getOrDefault(DataComponents.CUSTOM_DATA, CustomData.EMPTY).contains(key);
    }

    static boolean lootable(ItemStack stack) {
        return limit(stack) > 0 && !tagged(stack, "mcv_free") && !tagged(stack, "mcv_btn") && !tagged(stack, "mcv_lock");
    }

    private static boolean canTake(Player player, ItemStack stack) {
        if (player.isCreative()) return true;
        if (!lootable(stack)) return false;
        int owned = player.containerMenu.getCarried().is(stack.getItem()) ? player.containerMenu.getCarried().getCount() : 0;
        owned += player.getInventory().countItem(stack.getItem());
        return owned + stack.getCount() <= limit(stack);
    }

    /** LOW: after Curios added its drops, before the Corpse mod (LOWEST) stores what is left. */
    @SubscribeEvent(priority = EventPriority.LOW)
    public static void onDrops(LivingDropsEvent e) {
        if (e.getEntity() instanceof Player p && (matchRunning() || p.getTags().contains("mcv.shoptest"))) e.getDrops().removeIf(d -> !lootable(d.getItem()));
    }

    @SubscribeEvent
    public static void onPickup(ItemEntityPickupEvent.Pre e) {
        ItemStack stack = e.getItemEntity().getItem();
        // The shop item thrown during the buy phase comes back to its owner.
        if (matchRunning() && !tagged(stack, "mcv_shop") && !canTake(e.getPlayer(), stack)) e.setCanPickup(TriState.FALSE);
    }

    /** The death history (key U) shows copies of items from earlier deaths: only to look at. */
    static boolean history(AbstractContainerMenu menu) {
        try {
            return (boolean) menu.getClass().getMethod("isHistory").invoke(menu);
        } catch (ReflectiveOperationException e) {
            return true; // unknown version of the Corpse mod: better no loot than endless loot
        }
    }

    /** Corpse window: items can only be taken (within the limits), nothing can be put in. */
    @SubscribeEvent
    public static void onOpen(PlayerContainerEvent.Open e) {
        if (!matchRunning() || !e.getContainer().getClass().getName().startsWith("de.maxhenkel.corpse.")) return;
        var slots = e.getContainer().slots;
        for (int i = 0; i < slots.size(); i++) {
            Slot old = slots.get(i);
            if (old.container == e.getEntity().getInventory()) continue;
            Slot guarded = new Slot(old.container, old.getContainerSlot(), old.x, old.y) {
                @Override public boolean mayPlace(ItemStack stack) { return false; }
                @Override public boolean mayPickup(Player player) {
                    if (!old.mayPickup(player)) return false;
                    if (getItem().isEmpty() || canTake(player, getItem())) return true;
                    if (player instanceof ServerPlayer sp) sp.displayClientMessage(
                            Component.literal(limit(getItem()) > 1 ? "Full: drop something first (gun with Q)" : "You cannot take that"), false);
                    return false;
                }
            };
            guarded.index = old.index;
            slots.set(i, guarded);
        }
    }

    /** Grenades, rockets and TNT hurt players during a match, the map stays whole. */
    @SubscribeEvent
    public static void onExplosion(net.neoforged.neoforge.event.level.ExplosionEvent.Detonate e) {
        if (matchRunning() || Lobby.on()) e.getAffectedBlocks().clear(); // also rockets at the shooting range
    }

    // ---------------------------------------------------------------- no snow on glass

    private static boolean glass(BlockGetter level, BlockPos pos) {
        // By name: also covers the glass of Chipped, Macaw's Windows and others that miss in the glass tags.
        String id = BuiltInRegistries.BLOCK.getKey(level.getBlockState(pos).getBlock()).getPath();
        return id.contains("glass") || id.contains("window") || id.equals("barrier");
    }

    /** Called by LevelSnowMixin for every block change: layers on top of glass, or piled up against it, are refused. */
    public static boolean refuseSnow(BlockGetter level, BlockPos pos, BlockState state) {
        if (!(state.getBlock() instanceof SnowLayerBlock)) return false;
        if (matchRunning()) return true; // snowstorms pile up real layers, the map would be buried after some rounds
        if (score("mcv.fx", "$scene") == 0) return false; // building with snow is never disturbed
        if (glass(level, pos.below())) return true;
        for (Direction d : Direction.Plane.HORIZONTAL) if (glass(level, pos.relative(d))) return true;
        return false;
    }

    /** During a snowstorm: snow that already lies on glass near a player goes away (every 5 s, 24 blocks around). */
    @SubscribeEvent
    public static void onTick(ServerTickEvent.Post e) {
        if (e.getServer().getTickCount() % 100 != 0 || score("mcv.fx", "$scene") != 2) return;
        for (ServerPlayer p : e.getServer().getPlayerList().getPlayers()) {
            ServerLevel level = p.serverLevel();
            BlockPos c = p.blockPosition();
            for (BlockPos pos : BlockPos.betweenClosed(c.offset(-24, -8, -24), c.offset(24, 16, 24))) {
                if (level.isLoaded(pos) && level.getBlockState(pos).getBlock() instanceof SnowLayerBlock
                        && glass(level, pos.below())) level.removeBlock(pos, false);
            }
        }
    }

    private Loot() {}
}
