package mcv.mcvfog;

import net.minecraft.ChatFormatting;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.commands.Commands;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.EquipmentSlot;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.inventory.AbstractContainerMenu;
import net.minecraft.world.inventory.ClickType;
import net.minecraft.world.inventory.Slot;
import net.minecraft.world.item.ItemStack;
import net.neoforged.bus.api.EventPriority;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.ModList;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.neoforge.event.RegisterCommandsEvent;
import net.neoforged.neoforge.event.tick.ServerTickEvent;
import top.theillusivec4.curios.api.CuriosApi;

import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;
import java.util.WeakHashMap;

/**
 * Armor stays on in a match. Free armor (standard helmet and vest, trousers, boots) and the plates and uniform of a
 * kit (Curios slots zc_*) always go back on. Bought helmet or vest: taken off or dropped in the buy phase = sold by
 * the rule of the shop (Shop.refund: money back if bought this round, then the free piece); in the live round it goes back on.
 *
 * Two guards: clicks on an armor slot (Kit.refuseClick calls click) and a check every tick for everything else
 * (ZeroContact plate and mount packets, Curios, a fast client): a piece that left its slot and is found again in the
 * inventory, the cursor, an open container or on the ground (just thrown by this player) is put back. A piece that is gone
 * completely was removed by the game itself (shop, round reset, death): that is accepted. Outside a match nothing is locked,
 * creative and spectators neither. /mcv shop test armorlock buy|live|off tries it alone.
 */
@EventBusSubscriber(modid = McvFog.MODID)
public final class ArmorLock {
    static final String TEST = "mcv.armortest", TEST_BUY = "mcv.armortest_buy";

    /** What each locked player wore at the end of the last tick: key -> copy. */
    private static final Map<ServerPlayer, Map<String, ItemStack>> WORN = new WeakHashMap<>();

    static boolean active(ServerPlayer p) {
        if (p.isCreative() || p.isSpectator()) return false;
        if (p.getTags().contains(TEST)) return true;
        return Loot.matchRunning() && p.getTags().contains("mcv.player") && p.getTags().contains("mcv.alive");
    }

    private static boolean buyPhase(ServerPlayer p) { return p.getTags().contains("mcv.shopping") || p.getTags().contains(TEST_BUY); }

    private static boolean free(ItemStack s) { return Kit.has(s, "mcv_free"); }

    // ---------------------------------------------------------------- clicks

    /** From Kit.refuseClick: true = refused (and maybe sold). Empty armor slots go on to Kit (right click opens the shop page). */
    static boolean click(AbstractContainerMenu menu, int index, ClickType type, ServerPlayer p) {
        if (!active(p) || index < 0 || index >= menu.slots.size()) return false;
        Slot slot = menu.slots.get(index);
        int at = slot.getContainerSlot();
        if (slot.container != p.getInventory() || at < 36 || at >= 40 || slot.getItem().isEmpty()) return false;
        if (Rule.click(buyPhase(p), free(slot.getItem())) == Rule.SELL) sell(p, at);
        return true;
    }

    // ---------------------------------------------------------------- every tick (before Kit.onTick removes items in wrong slots)

    @SubscribeEvent(priority = EventPriority.HIGH)
    public static void onTick(ServerTickEvent.Post e) {
        for (ServerPlayer p : e.getServer().getPlayerList().getPlayers()) {
            if (!active(p) || !p.isAlive()) {
                WORN.remove(p);
                continue;
            }
            Map<String, ItemStack> was = WORN.get(p), now = read(p);
            if (was != null) {
                boolean fixed = false;
                Set<String> keys = new HashSet<>(was.keySet());
                keys.addAll(now.keySet());
                for (String key : keys) {
                    ItemStack old = was.getOrDefault(key, ItemStack.EMPTY), cur = now.getOrDefault(key, ItemStack.EMPTY);
                    if (old.isEmpty() || ItemStack.isSameItemSameComponents(old, cur)) continue;
                    fixed |= bringBack(p, key, old, cur);
                }
                if (fixed) {
                    Shop.kitSpeed(p);
                    p.containerMenu.broadcastChanges();
                    p.inventoryMenu.broadcastChanges();
                    now = read(p);
                }
            }
            WORN.put(p, now);
        }
    }

    /** The old piece left its slot: find it, then put it back or sell it. False = gone for good (the game removed it). */
    private static boolean bringBack(ServerPlayer p, String key, ItemStack old, ItemStack cur) {
        Runnable take = find(p, key, old);
        if (take == null) return false;
        take.run();
        put(p, key, old);
        if (!cur.isEmpty() && !p.getInventory().add(cur.copy())) p.drop(cur.copy(), false); // a piece swapped in goes back to the inventory
        if (Rule.moved(buyPhase(p), !key.startsWith("curio:"), free(old)) == Rule.SELL) sell(p, 36 + slot(key).getIndex());
        return true;
    }

    /** Where the exact old stack is now, as an action that removes it there; null = nowhere. */
    private static Runnable find(ServerPlayer p, String key, ItemStack old) {
        var inv = p.getInventory();
        int own = key.startsWith("curio:") ? -1 : 36 + slot(key).getIndex();
        for (int i = 0; i < inv.getContainerSize(); i++) {
            int at = i;
            if (i != own && ItemStack.isSameItemSameComponents(inv.getItem(i), old)) return () -> inv.setItem(at, ItemStack.EMPTY);
        }
        if (ItemStack.isSameItemSameComponents(p.containerMenu.getCarried(), old)) return () -> p.containerMenu.setCarried(ItemStack.EMPTY);
        for (Slot s : p.containerMenu.slots)
            if (s.container != inv && ItemStack.isSameItemSameComponents(s.getItem(), old)) return () -> s.set(ItemStack.EMPTY);
        for (ItemEntity e : p.level().getEntitiesOfClass(ItemEntity.class, p.getBoundingBox().inflate(6),
                e -> e.tickCount <= 3 && e.getOwner() == p && ItemStack.isSameItemSameComponents(e.getItem(), old)))
            return e::discard;
        if (ModList.get().isLoaded("curios")) {
            String curio = Curio.find(p, old, key);
            if (curio != null) return () -> Curio.set(p, curio, ItemStack.EMPTY);
        }
        return null;
    }

    private static EquipmentSlot slot(String key) {
        return switch (key) {
            case "head" -> EquipmentSlot.HEAD;
            case "chest" -> EquipmentSlot.CHEST;
            case "legs" -> EquipmentSlot.LEGS;
            default -> EquipmentSlot.FEET;
        };
    }

    private static Map<String, ItemStack> read(ServerPlayer p) {
        Map<String, ItemStack> out = new LinkedHashMap<>();
        for (String key : new String[]{"head", "chest", "legs", "feet"}) {
            ItemStack s = p.getItemBySlot(slot(key));
            if (!s.isEmpty()) out.put(key, s.copy());
        }
        if (ModList.get().isLoaded("curios")) Curio.read(p, out);
        return out;
    }

    private static void put(ServerPlayer p, String key, ItemStack s) {
        if (key.startsWith("curio:")) Curio.set(p, key, s.copy());
        else p.setItemSlot(slot(key), s.copy());
    }

    /** Buy phase: the sell rule of the shop (money back only for what was bought this round; it puts the free piece on). Test: no money, just off. */
    private static void sell(ServerPlayer p, int invSlot) {
        if (!p.getTags().contains(TEST_BUY)) {
            Shop.refund(p, invSlot);
            return;
        }
        ItemStack s = p.getInventory().getItem(invSlot);
        if (free(s)) return;
        p.getInventory().setItem(invSlot, ItemStack.EMPTY);
        if (invSlot == 38) Shop.unequip(p);
        Shop.standard(p);
        p.sendSystemMessage(Component.literal("[Armor test] Sold: ").withStyle(ChatFormatting.GOLD).append(s.getHoverName()));
    }

    // ---------------------------------------------------------------- test command

    @SubscribeEvent
    public static void onCommands(RegisterCommandsEvent e) { // merged into /mcv shop test
        e.getDispatcher().register(Commands.literal("mcv").then(Commands.literal("shop").requires(s -> s.hasPermission(2)).then(Commands.literal("test")
                .then(Commands.literal("armorlock").requires(s -> s.hasPermission(2))
                        .then(Commands.literal("buy").executes(ctx -> test(ctx.getSource(), true, true)))
                        .then(Commands.literal("live").executes(ctx -> test(ctx.getSource(), true, false)))
                        .then(Commands.literal("off").executes(ctx -> test(ctx.getSource(), false, false)))))));
    }

    private static int test(CommandSourceStack src, boolean on, boolean buy) throws com.mojang.brigadier.exceptions.CommandSyntaxException {
        ServerPlayer p = src.getPlayerOrException();
        p.removeTag(TEST);
        p.removeTag(TEST_BUY);
        WORN.remove(p);
        if (on) {
            p.addTag(TEST);
            if (buy) p.addTag(TEST_BUY);
            if (p.getItemBySlot(EquipmentSlot.CHEST).isEmpty() && p.getItemBySlot(EquipmentSlot.HEAD).isEmpty()) Shop.standard(p);
        }
        src.sendSuccess(() -> Component.literal(!on ? "Armor lock test off"
                : (buy ? "Armor lock test: buy phase. Taking off bought armor sells it, free armor and plates go back on"
                : "Armor lock test: live round. Every piece goes back on") + (p.isCreative() ? " (switch to survival: creative is never locked)" : "")), false);
        return 1;
    }

    /** Own class: only loaded when Curios is installed. Keys "curio:<slot id>:<index>", only the zc_ slots of ZeroContact. */
    private static final class Curio {
        static void read(ServerPlayer p, Map<String, ItemStack> out) {
            CuriosApi.getCuriosInventory(p).ifPresent(c -> c.getCurios().forEach((id, h) -> {
                if (id.startsWith("zc_")) for (int i = 0; i < h.getSlots(); i++) {
                    ItemStack s = h.getStacks().getStackInSlot(i);
                    if (!s.isEmpty()) out.put("curio:" + id + ":" + i, s.copy());
                }
            }));
        }

        static String find(ServerPlayer p, ItemStack old, String except) {
            Map<String, ItemStack> all = new LinkedHashMap<>();
            read(p, all);
            for (var e : all.entrySet()) if (!e.getKey().equals(except) && ItemStack.isSameItemSameComponents(e.getValue(), old)) return e.getKey();
            return null;
        }

        static void set(ServerPlayer p, String key, ItemStack s) {
            String[] part = key.split(":");
            if (part.length < 3) return;
            CuriosApi.getCuriosInventory(p).ifPresent(c -> c.setEquippedCurio(part[1], Integer.parseInt(part[2]), s));
        }
    }

    /** The decisions, without Minecraft: java -cp build/classes/java/main mcv.mcvfog.ArmorLock$Rule */
    static final class Rule {
        static final int REFUSE = 0, RESTORE = 1, SELL = 2;

        /** Click on a worn helmet, vest, trousers or boots. */
        static int click(boolean buy, boolean free) { return buy && !free ? SELL : REFUSE; }

        /** A piece left its slot some other way. Plates and uniform (armor = false) always go back with the vest. */
        static int moved(boolean buy, boolean armor, boolean free) { return buy && armor && !free ? SELL : RESTORE; }

        public static void main(String[] args) {
            check(click(true, false) == SELL, "buy phase: clicking bought armor sells it");
            check(click(true, true) == REFUSE, "buy phase: free armor stays");
            check(click(false, false) == REFUSE && click(false, true) == REFUSE, "live round: nothing comes off by click");
            check(moved(true, true, false) == SELL, "buy phase: bought armor dropped is sold");
            check(moved(true, true, true) == RESTORE, "buy phase: free armor goes back on");
            check(moved(true, false, false) == RESTORE && moved(false, false, false) == RESTORE, "plates and uniform always go back");
            check(moved(false, true, false) == RESTORE && moved(false, true, true) == RESTORE, "live round: everything goes back");
            System.out.println("ArmorLock rules ok");
        }

        private static void check(boolean ok, String what) {
            if (!ok) throw new AssertionError(what);
        }
    }

    private ArmorLock() {}
}
