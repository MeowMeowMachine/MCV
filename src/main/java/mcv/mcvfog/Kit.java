package mcv.mcvfog;

import net.neoforged.neoforge.event.entity.player.PlayerInteractEvent;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.tags.BlockTags;
import net.minecraft.ChatFormatting;
import net.minecraft.core.BlockPos;
import net.minecraft.core.GlobalPos;
import net.minecraft.core.component.DataComponents;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.nbt.Tag;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.util.Unit;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.inventory.AbstractContainerMenu;
import net.minecraft.world.inventory.ClickType;
import net.minecraft.world.inventory.Slot;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.component.CustomData;
import net.minecraft.world.item.component.ItemLore;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.neoforge.common.util.TriState;
import net.neoforged.neoforge.event.entity.item.ItemTossEvent;
import net.neoforged.neoforge.event.entity.living.LivingSwapItemsEvent;
import net.neoforged.neoforge.event.entity.player.ItemEntityPickupEvent;
import net.neoforged.neoforge.event.server.ServerStoppedEvent;
import net.neoforged.neoforge.event.tick.ServerTickEvent;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * The fixed inventory of a match. Every slot has one job, empty ones show a named glass pane:
 *   1 main gun, 2 second gun, 3 knife, 4-6 utility, 7 extra utility (perk), 8 shop / C4 / defuse kit, 9 special. The ammo box lies in the first slot above the hotbar.
 * Clicks, drops and swaps are refused before they happen (ClickMixin, DropMixin), so nothing can be moved or doubled.
 * The tick only fills the slots and removes what commands or other mods put in the wrong place.
 */
@EventBusSubscriber(modid = McvFog.MODID)
public final class Kit {
    static final int MAIN = 0, SECOND = 1, KNIFE = 2, UTIL = 3, EXTRA = 6, MULTI = 7, SPECIAL = 8, AMMO = 9, OFFHAND = 40;

    /** Guns of this tier in a team, carried or dropped by one of its players. */
    static int teamGuns(ServerPlayer p, int tier) {
        int n = 0;
        for (ServerPlayer q : p.server.getPlayerList().getPlayers()) {
            if (q.getTeam() == null || q.getTeam() != p.getTeam()) continue;
            for (int i = MAIN; i <= SPECIAL; i++) if (Shop.tier(p.server, q.getInventory().getItem(i)) == tier) n++;
            ItemEntity e = GROUND.get(q.getUUID());
            if (e != null && e.isAlive() && Shop.tier(p.server, e.getItem()) == tier) n++;
        }
        return n;
    }

    /** Last dropped gun of each player: a second one removes the first. */
    private static final Map<UUID, ItemEntity> GROUND = new HashMap<>();

    // ---------------------------------------------------------------- who and what

    static boolean managed(ServerPlayer p) {
        if (p.getTags().contains("mcv.shoptest")) return true;
        return Loot.matchRunning() && p.getTags().contains("mcv.alive") && !p.isSpectator() && !p.isCreative();
    }

    /** Takes part in the running match but is dead, or a host in creative mode: touches no loot at all. */
    private static boolean out(ServerPlayer p) { return Loot.matchRunning() && p.getTags().contains("mcv.player") && !managed(p); }

    private static boolean corpse(AbstractContainerMenu menu) { return menu.getClass().getName().startsWith("de.maxhenkel.corpse."); }

    /** For mixins: both sides, only true for a managed player on the server. */
    public static boolean locked(Player p) { return p instanceof ServerPlayer sp && managed(sp); }

    /** For GunMessageMixin: also in the lobby (guns of the range). */
    public static boolean fixedGuns(Player p) { return locked(p) || p instanceof ServerPlayer sp && Lobby.locked(sp); }

    static CompoundTag data(ItemStack s) { return s.getOrDefault(DataComponents.CUSTOM_DATA, CustomData.EMPTY).copyTag(); }

    static boolean has(ItemStack s, String key) { return s.getOrDefault(DataComponents.CUSTOM_DATA, CustomData.EMPTY).contains(key); }

    public static boolean isPane(ItemStack s) { return has(s, "mcv_lock"); }

    private static boolean hasPane(ServerPlayer p) {
        Inventory inv = p.getInventory();
        for (int i = 0; i < inv.getContainerSize(); i++) if (isPane(inv.getItem(i))) return true;
        return false;
    }

    private static boolean free(ItemStack s) { return s.isEmpty() || isPane(s); }

    static boolean isGun(ItemStack s) { return BuiltInRegistries.ITEM.getKey(s.getItem()).toString().equals("tacz:modern_kinetic_gun"); }

    private static boolean isC4(ItemStack s) { return s.is(McvFog.C4.get()); }

    static int lastUtil(ServerPlayer p) { return Perk.level(p, "slot") > 0 ? EXTRA : EXTRA - 1; }

    /** May this item lie in this hotbar slot? */
    private static boolean fits(ServerPlayer p, int slot, ItemStack s) {
        if (isGun(s)) {
            String cat = Shop.category(p.server, data(s).getString("GunId"));
            return switch (slot) {
                case MAIN -> !cat.equals("pistol") && !cat.equals("heavy");
                case SECOND -> cat.equals("pistol") || !cat.equals("heavy") && Perk.level(p, "mains") > 0;
                case SPECIAL -> cat.equals("heavy");
                default -> false;
            };
        }
        if (isC4(s)) return slot == MULTI && !p.getTags().contains("mcv.shopping");
        return slot >= UTIL && slot <= lastUtil(p) && Loot.limit(s) > 0;
    }

    static int slotFor(ServerPlayer p, ItemStack s) {
        for (int i = 0; i <= SPECIAL; i++) {
            ItemStack old = p.getInventory().getItem(i);
            boolean free = free(old) || i == MULTI && !isC4(old) || i == SECOND && has(old, "mcv_free");
            if (free && fits(p, i, s)) return i;
        }
        return -1;
    }

    // ---------------------------------------------------------------- every tick

    @SubscribeEvent
    public static void onTick(ServerTickEvent.Post e) {
        for (ServerPlayer p : e.getServer().getPlayerList().getPlayers()) if (managed(p) && p.isAlive()) {
            // back from creative with /gamemode survival: nobody places or breaks blocks in a match
            if (Loot.matchRunning() && p.gameMode.isSurvival() && p.gameMode.getGameModeForPlayer() != net.minecraft.world.level.GameType.ADVENTURE) p.setGameMode(net.minecraft.world.level.GameType.ADVENTURE);
            fill(p);
        }
    }

    static void fill(ServerPlayer p) {
        Inventory inv = p.getInventory();
        for (int i = 0; i <= OFFHAND; i++) {
            if (i >= 36 && i < OFFHAND) continue; // armor
            ItemStack s = inv.getItem(i), want = wanted(p, i);
            boolean range = Range.here(p);
            if (want == null && (fits(p, i, s) || range && s.isEmpty() || !range && isPane(s) && data(s).getString("mcv_pane").equals(paneName(p, i)))) continue;
            if (i == KNIFE && data(s).getString("MeleeWeaponId").equals(data(want).getString("MeleeWeaponId"))) continue; // LR Tactical may write into its item
            if (want != null && s.getCount() == 1 && s.is(want.getItem()) && data(s).equals(data(want))) continue;
            ItemStack lost = s.copy();
            inv.setItem(i, want != null ? want : range ? ItemStack.EMPTY : pane(paneName(p, i)));
            rescue(p, lost);
        }
    }

    /** An item in the wrong slot: to its own slot, guns and the C4 else to the ground, everything else is gone. */
    private static void rescue(ServerPlayer p, ItemStack s) {
        if (!isC4(s) && !Loot.lootable(s)) return;
        int to = slotFor(p, s);
        if (to >= 0) p.getInventory().setItem(to, s);
        else if (isC4(s)) Bomb.throwC4(p);
        else ground(p, s);
    }

    private static final ItemStack[] FIXED = new ItemStack[4];

    /** The item that must be in this slot, null = free choice. */
    private static ItemStack wanted(ServerPlayer p, int slot) {
        if (slot == AMMO) return fixed(0);
        if (slot == OFFHAND) { // invisible and locked: no gun can be put there
            ItemStack s = new ItemStack(McvFog.EMPTY.get());
            s.set(DataComponents.CUSTOM_DATA, pane("").get(DataComponents.CUSTOM_DATA));
            s.set(DataComponents.HIDE_TOOLTIP, Unit.INSTANCE);
            return s;
        }
        if (slot == KNIFE) return knife(Skins.knifeId(p)); // everybody: the dagger, or the knife skin (dagger stats, karambit look)
        if (slot != MULTI) return null;
        if (p.getTags().contains("mcv.shopping") || p.getTags().contains("mcv.range")) return fixed(1);
        if (isC4(p.getInventory().getItem(MULTI))) return null;
        if (p.getTags().contains("mcv.kit")) return fixed(2);
        return Loot.matchRunning() && defuse(p) && p.getTeam() != null && p.getTeam().getName().equals("mcv.ct") ? fixed(3) : null;
    }

    private static final Map<String, ItemStack> KNIVES = new HashMap<>();

    /** Free for everybody, never lost, never worn out. */
    private static ItemStack knife(String id) {
        return KNIVES.computeIfAbsent(id, k -> {
            CompoundTag d = new CompoundTag();
            d.putString("MeleeWeaponId", k);
            d.putBoolean("mcv_free", true);
            ItemStack s = new ItemStack(BuiltInRegistries.ITEM.get(ResourceLocation.parse("lrtactical:melee")));
            s.set(DataComponents.CUSTOM_DATA, CustomData.of(d));
            s.set(DataComponents.UNBREAKABLE, new net.minecraft.world.item.component.Unbreakable(false));
            return s;
        }).copy();
    }

    private static ItemStack fixed(int i) {
        if (FIXED[i] == null) {
            CompoundTag d = new CompoundTag();
            ItemStack s;
            if (i == 0) {
                d.putBoolean("AllTypeCreative", true);
                d.putString("AmmoId", "tacz:556x45"); // any id: ZeroContact refuses to reload from a box without one, also from this all type box
                d.putBoolean("mcv_ammo", true);
                s = new ItemStack(BuiltInRegistries.ITEM.get(ResourceLocation.parse("tacz:ammo_box")));
                describe(s, "Ammo (infinite)", ChatFormatting.GOLD, "Reload as often as you want.", "Fits every gun.");
            } else if (i == 1) {
                d.putBoolean("mcv_shop", true);
                s = new ItemStack(Items.NETHER_STAR);
                describe(s, "Shop", ChatFormatting.GOLD, "Right click to open", "Right click something you bought", "this round to get the money back.");
            } else {
                d.putBoolean("mcv_kit", true);
                s = new ItemStack(UltimateItems.DEFUSE_KIT.get());
                if (i == 2) {
                    d.putBoolean("mcv_better", true);
                    s.set(DataComponents.ENCHANTMENT_GLINT_OVERRIDE, true);
                }
                describe(s, i == 2 ? "Better Defuse Kit" : "Defuse Kit", ChatFormatting.AQUA, "Hold right click on the bomb.", i == 2 ? "Defuses faster." : "A better one is in the shop.");
            }
            s.set(DataComponents.CUSTOM_DATA, CustomData.of(d));
            FIXED[i] = s;
        }
        return FIXED[i].copy();
    }

    static void describe(ItemStack s, String name, ChatFormatting color, String... lore) {
        s.set(DataComponents.CUSTOM_NAME, Component.literal(name).withStyle(st -> st.withItalic(false).withColor(color)));
        s.set(DataComponents.LORE, new ItemLore(Arrays.stream(lore)
                .map(l -> (Component) Component.literal(l).withStyle(st -> st.withItalic(false).withColor(ChatFormatting.GRAY))).toList()));
    }

    private static String paneName(ServerPlayer p, int slot) {
        return switch (slot) {
            case MAIN -> "First Weapon";
            case SECOND -> "Second Weapon";
            case SPECIAL -> "Special Slot";
            case UTIL, UTIL + 1, UTIL + 2 -> "Utility";
            case EXTRA -> lastUtil(p) == EXTRA ? "Utility" : Perk.enabled ? "Locked (Extra Slot perk)" : "Locked";
            case MULTI -> !defuse(p) ? "" : p.getTeam() != null && p.getTeam().getName().equals("mcv.t") ? "C4 Slot" : "Defuse Kit Slot";
            default -> "";
        };
    }

    private static boolean defuse(ServerPlayer p) { return !Loot.matchRunning() || p.server.getCommandStorage().get(Maps.GAME).getString("mode").equals("defuse"); }

    private static ItemStack pane(String name) {
        Item item = switch (name) {
            case "First Weapon", "Second Weapon" -> Items.ORANGE_STAINED_GLASS_PANE;
            case "Special Slot" -> Items.PURPLE_STAINED_GLASS_PANE;
            case "Utility" -> Items.LIME_STAINED_GLASS_PANE;
            case "C4 Slot" -> Items.RED_STAINED_GLASS_PANE;
            case "Defuse Kit Slot" -> Items.LIGHT_BLUE_STAINED_GLASS_PANE;
            case "" -> Items.LIGHT_GRAY_STAINED_GLASS_PANE;
            default -> Items.GRAY_STAINED_GLASS_PANE;
        };
        ItemStack s = new ItemStack(item);
        CompoundTag d = new CompoundTag();
        d.putBoolean("mcv_lock", true);
        d.putString("mcv_pane", name);
        s.set(DataComponents.CUSTOM_DATA, CustomData.of(d));
        s.set(DataComponents.MAX_STACK_SIZE, 1);
        s.set(DataComponents.ITEM_NAME, Component.literal(name.isEmpty() ? " " : name).withStyle(ChatFormatting.GRAY));
        if (name.isEmpty()) s.set(DataComponents.HIDE_TOOLTIP, Unit.INSTANCE);
        return s;
    }

    // ---------------------------------------------------------------- clicks, drops, swaps

    /** Called by ClickMixin for every click in any container. True = vanilla does nothing. */
    public static boolean refuseClick(AbstractContainerMenu menu, int index, int button, ClickType type, ServerPlayer p) {
        if (menu instanceof SettingsMenu || menu instanceof FreeShop.Menu) return false; // moves nothing itself
        if (ArmorLock.click(menu, index, type, p)) return true; // worn armor: refused, in the buy phase sold
        if (Lobby.locked(p)) return !(menu instanceof LobbyMenu);
        if (!managed(p)) return out(p) && (!p.isCreative() || corpse(menu));
        if (index < 0 || index >= menu.slots.size() || type != ClickType.PICKUP && type != ClickType.QUICK_MOVE) return true;
        Slot slot = menu.slots.get(index);
        if (slot.container == p.getInventory()) {
            if (button == 1 && type == ClickType.PICKUP && (p.getTags().contains("mcv.shopping") || Range.here(p)) && !Shop.jump(p, slot.getContainerSlot())) Shop.refund(p, slot.getContainerSlot());
        } else if (corpse(menu) && !Loot.history(menu)) {
            take(p, slot);
        }
        return true;
    }

    /** One thing out of a corpse: into its free slot, a gun else in exchange for an own one, which then lies in the corpse. */
    private static boolean take(ServerPlayer p, Slot slot) {
        ItemStack s = slot.getItem().copy(), old = ItemStack.EMPTY;
        if (s.isEmpty()) return false;
        int swap = slotFor(p, s) < 0 && Loot.lootable(s) && isGun(s) ? swapSlot(p, s) : -1;
        if (swap >= 0) {
            old = p.getInventory().getItem(swap);
            p.getInventory().setItem(swap, s);
            p.displayClientMessage(Component.literal("Swapped: your old gun is in the corpse now").withStyle(ChatFormatting.GRAY), false);
        } else if (!give(p, s)) return false;
        slot.setByPlayer(old);
        slot.setChanged();
        return true;
    }

    /** The gun in the hand if the new one may lie there, else the first gun slot it fits in. */
    private static int swapSlot(ServerPlayer p, ItemStack s) {
        int held = p.getInventory().selected;
        if (fits(p, held, s)) return held;
        for (int i = MAIN; i <= SPECIAL; i++) if (fits(p, i, s)) return i;
        return -1;
    }

    /** "Transfer items" button of the corpse window: everything that has a free slot. No gun among it: the main gun of the dead for the own one, if it is a better one. */
    public static void transfer(AbstractContainerMenu menu) {
        ServerPlayer p = null;
        List<Slot> loot = new ArrayList<>();
        for (Slot slot : menu.slots) {
            if (slot.container instanceof Inventory inv) p = inv.player instanceof ServerPlayer sp ? sp : null;
            else if (Loot.lootable(slot.getItem())) loot.add(slot);
        }
        if (p == null || !managed(p) || !menu.stillValid(p) || Loot.history(menu)) return;
        boolean gun = false;
        Slot swap = null;
        for (Slot slot : loot) {
            ItemStack s = slot.getItem();
            boolean isGun = isGun(s);
            if (slotFor(p, s) >= 0 && (isGun || p.getInventory().countItem(s.getItem()) + s.getCount() <= Loot.limit(s))) gun |= take(p, slot) && isGun;
            else if (isGun && (swap == null || !fits(p, MAIN, swap.getItem()) && fits(p, MAIN, s))) swap = slot;
        }
        int own = swap == null ? -1 : swapSlot(p, swap.getItem());
        if (!gun && own >= 0 && Shop.tier(p.server, swap.getItem()) > Shop.tier(p.server, p.getInventory().getItem(own))) take(p, swap);
        menu.sendAllDataToRemote();
    }

    /** Called by DropMixin (Q). Only guns and the C4 can be thrown away, never the free pistol. */
    public static boolean refuseDrop(ServerPlayer p) {
        if (Lobby.locked(p)) {
            p.inventoryMenu.sendAllDataToRemote();
            return true;
        }
        if (!managed(p)) {
            if (!out(p) || p.isCreative()) return false;
            p.inventoryMenu.sendAllDataToRemote();
            return true;
        }
        int at = p.getInventory().selected;
        ItemStack s = p.getInventory().getItem(at);
        if (Range.here(p)) {
            if (wanted(p, at) == null) p.getInventory().setItem(at, ItemStack.EMPTY);
        } else if (isC4(s)) Bomb.throwC4(p);
        else if (isGun(s) && Loot.lootable(s)) {
            p.getInventory().setItem(at, ItemStack.EMPTY);
            ground(p, s);
        }
        fill(p);
        p.inventoryMenu.sendAllDataToRemote(); // the client already removed the item on its side
        return true;
    }

    /** Doors used in this round, as they were before. */
    private static final Map<GlobalPos, BlockState> DOORS = new HashMap<>();

    private static boolean opens(BlockState s) { return s.is(BlockTags.DOORS) || s.is(BlockTags.TRAPDOORS) || s.is(BlockTags.FENCE_GATES); }

    /** Every round starts on the same map: doors as built, no flying grenades, smoke or flames of the last round. */
    static void clean(MinecraftServer server) {
        DOORS.forEach((at, was) -> {
            ServerLevel level = server.getLevel(at.dimension());
            if (level != null && level.getBlockState(at.pos()).is(was.getBlock())) level.setBlock(at.pos(), was, 2 | 16);
        });
        DOORS.clear();
        for (ServerLevel level : server.getAllLevels()) {
            List<Entity> old = new ArrayList<>();
            level.getAllEntities().forEach(q -> { if (q != null && BuiltInRegistries.ENTITY_TYPE.getKey(q.getType()).getNamespace().equals("lrtactical")) old.add(q); });
            old.forEach(Entity::discard);
        }
    }

    @SubscribeEvent
    public static void onStop(ServerStoppedEvent e) { DOORS.clear(); }

    /** Blocks that take or open something (pots, statues, chests, beds) do nothing for players; doors still work. */
    @SubscribeEvent
    public static void onBlock(PlayerInteractEvent.RightClickBlock e) {
        // both sides and every game mode: a glass pane of an empty slot can never be placed, a defuse kit cuts nothing
        if (isPane(e.getItemStack()) || has(e.getItemStack(), "mcv_kit")) e.setUseItem(TriState.FALSE);
        if (!(e.getEntity() instanceof ServerPlayer p) || !managed(p) && !Lobby.locked(p)) return;
        BlockState s = p.level().getBlockState(e.getPos());
        if (opens(s)) {
            // both halves, and the second wing of a double door
            for (BlockPos q : BlockPos.betweenClosed(e.getPos().offset(-1, -1, -1), e.getPos().offset(1, 1, 1)))
                if (opens(p.level().getBlockState(q))) DOORS.putIfAbsent(GlobalPos.of(p.level().dimension(), q.immutable()), p.level().getBlockState(q));
            return;
        }
        if (s.is(BlockTags.BUTTONS)) return;
        e.setUseBlock(TriState.FALSE);
        if (s.hasBlockEntity()) p.inventoryMenu.sendAllDataToRemote(); // the client may have put its item in already
    }

    /** Armor stands, item frames, animals, carts: nothing can be put on, in or taken. Only corpses open. */
    private static boolean refuseEntity(PlayerInteractEvent e, Entity target) {
        if (!(e.getEntity() instanceof ServerPlayer p) || !managed(p) && !Lobby.locked(p)) return false;
        if (managed(p) && BuiltInRegistries.ENTITY_TYPE.getKey(target.getType()).getNamespace().equals("corpse")) return false;
        p.inventoryMenu.sendAllDataToRemote();
        return true;
    }

    @SubscribeEvent
    public static void onEntity(PlayerInteractEvent.EntityInteract e) { if (refuseEntity(e, e.getTarget())) e.setCanceled(true); }

    @SubscribeEvent
    public static void onEntityAt(PlayerInteractEvent.EntityInteractSpecific e) { if (refuseEntity(e, e.getTarget())) e.setCanceled(true); }

    @SubscribeEvent
    public static void onSwap(LivingSwapItemsEvent.Hands e) {
        // in a match also for a host in creative mode
        if (!(e.getEntity() instanceof ServerPlayer p) || !managed(p) && !Lobby.locked(p) && !out(p)) return;
        e.setCanceled(true);
        p.inventoryMenu.sendAllDataToRemote();
    }

    /** Anything thrown in another way (full inventory, closed container): never lies around. */
    @SubscribeEvent
    public static void onToss(ItemTossEvent e) {
        if (e.getPlayer() instanceof ServerPlayer p && managed(p)) e.setCanceled(true);
    }

    /** Puts a found item into its slot. False (and a message) if that is not possible. */
    private static boolean give(ServerPlayer p, ItemStack s) {
        int to = slotFor(p, s);
        String why = !Loot.lootable(s) ? "You cannot take that"
                : !isGun(s) && p.getInventory().countItem(s.getItem()) + s.getCount() > Loot.limit(s) ? "You cannot carry more of these"
                : to < 0 ? isGun(s) ? "Slot full: drop your gun first (Q)" : "No free slot" : null;
        if (why == null) p.getInventory().setItem(to, s);
        else p.displayClientMessage(Component.literal(why).withStyle(ChatFormatting.RED), false);
        return why == null;
    }

    /** A gun on the ground in front of the player: one per player, the free pistol just vanishes. */
    static void ground(ServerPlayer p, ItemStack s) {
        if (!isGun(s) || has(s, "mcv_free") || Range.here(p)) return;
        ItemEntity old = GROUND.put(p.getUUID(), throwItem(p, s.copy()));
        if (old != null) old.discard();
    }

    static ItemEntity throwItem(ServerPlayer p, ItemStack s) {
        var look = p.getLookAngle();
        ItemEntity e = new ItemEntity(p.level(), p.getX(), p.getEyeY() - 0.3, p.getZ(), s, look.x * 0.3, look.y * 0.3 + 0.1, look.z * 0.3);
        e.setPickUpDelay(40);
        e.setThrower(p);
        e.addTag("mcv.seen");
        p.level().addFreshEntity(e);
        return e;
    }

    @SubscribeEvent
    public static void onPickup(ItemEntityPickupEvent.Pre e) {
        if (!(e.getPlayer() instanceof ServerPlayer p) || !managed(p) && !out(p)) return;
        e.setCanPickup(TriState.FALSE); // never the vanilla way, that would use any free slot
        if (!managed(p) || Afk.is(p)) return;
        ItemEntity item = e.getItemEntity();
        ItemStack s = item.getItem();
        if (item.hasPickUpDelay() || item.isRemoved() || !p.isAlive()) return;
        if (isC4(s) ? !Bomb.mayCarry(p) : !Loot.lootable(s) || !isGun(s) && p.getInventory().countItem(s.getItem()) >= Loot.limit(s)) return;
        int to = slotFor(p, s);
        if (to < 0) return;
        p.getInventory().setItem(to, s.copyWithCount(1));
        p.take(item, 1);
        item.discard();
        if (isC4(s)) McvFog.function(p, "bomb/given");
    }

    // ---------------------------------------------------------------- round start, shop test

    /** Free gear of every round: pistol (if there is no second gun) and standard armor. */
    static void giveFree(ServerPlayer p) {
        if (!isGun(p.getInventory().getItem(SECOND))) {
            boolean t = p.getTeam() != null && p.getTeam().getName().equals("mcv.t");
            p.getInventory().setItem(SECOND, freeGun(p, t ? "tacz:p320" : "tacz:glock_17"));
        }
        Shop.standard(p);
        Perk.apply(p);
        fill(p);
        // coming from the lobby menu or a grenade: a gun in the hand
        if (!isGun(p.getInventory().getSelected())) hold(p, isGun(p.getInventory().getItem(MAIN)) ? MAIN : SECOND);
    }

    static void hold(ServerPlayer p, int slot) {
        p.getInventory().selected = slot;
        p.connection.send(new net.minecraft.network.protocol.game.ClientboundSetCarriedItemPacket(slot));
    }

    /** Cannot be dropped, looted or refunded. */
    private static ItemStack freeGun(ServerPlayer p, String id) {
        ItemStack s = Skins.apply(p, Shop.gunStack(p.server, id));
        CompoundTag d = data(s);
        d.putBoolean("mcv_free", true);
        s.set(DataComponents.CUSTOM_DATA, CustomData.of(d));
        return s;
    }

    /** Gun game: only the gun of the own level (score mcv.score), standard armor, nothing else. */
    static void ladder(ServerPlayer p) {
        var guns = Maps.ladder(p.server);
        if (guns.isEmpty()) return;
        for (int i = MAIN; i <= SPECIAL; i++) p.getInventory().setItem(i, ItemStack.EMPTY);
        ItemStack gun = freeGun(p, guns.get(Math.clamp(Loot.score("mcv.score", p.getScoreboardName()), 0, guns.size() - 1)));
        CompoundTag d = data(gun);
        var parts = Maps.ladderParts(p.server, d.getString("GunId"));
        if (parts != null) {
            for (var part : parts.entrySet()) {
                if (part.getKey().equals("ammo")) d.putInt("GunCurrentAmmoCount", part.getValue().getAsInt());
                else {
                    var id = part.getValue().isJsonArray() ? part.getValue().getAsJsonArray().get(p.getRandom().nextInt(part.getValue().getAsJsonArray().size())) : part.getValue();
                    d.put("Attachment" + part.getKey(), Shop.attachmentStack(id.getAsString()).save(p.registryAccess()));
                }
            }
            gun.set(DataComponents.CUSTOM_DATA, CustomData.of(d));
        }
        int slot = Math.max(0, slotFor(p, gun));
        p.getInventory().setItem(slot, gun);
        hold(p, slot);
        Shop.standard(p);
        for (String id : Maps.ladderArmor(p.server, Loot.score("mcv.score", p.getScoreboardName()) + 1)) Shop.wear(p, id);
        fill(p);
    }

    /** Shop test outside a match: the own inventory waits in the player data (kept on death) and comes back. */
    static void shopTest(ServerPlayer p, boolean on) {
        CompoundTag root = p.getPersistentData(), keep = root.getCompound(Player.PERSISTED_NBT_TAG);
        if (!on && !keep.contains("mcv_inv")) return;
        if (on && keep.contains("mcv_inv") && hasPane(p)) return; // already in a test: never save the kit over the own things
        // on: always save the inventory of now. An old save (match/start ends a test by datapack only) would else come back on leaving
        if (on) keep.put("mcv_inv", p.getInventory().save(new ListTag()));
        root.put(Player.PERSISTED_NBT_TAG, keep);
        p.getInventory().clearContent();
        Shop.unequip(p); // after the vest is gone, else its speed stays
        p.removeTag("mcv.kit");
        if (on) giveFree(p);
        else {
            p.getInventory().load(keep.getList("mcv_inv", Tag.TAG_COMPOUND));
            Inventory inv = p.getInventory(); // slot panes of a match kit never come back into the lobby
            for (int i = 0; i < inv.getContainerSize(); i++) if (isPane(inv.getItem(i))) inv.setItem(i, ItemStack.EMPTY);
            keep.remove("mcv_inv");
            Perk.reset(p);
        }
    }

    private Kit() {}
}
