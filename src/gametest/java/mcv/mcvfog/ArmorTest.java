package mcv.mcvfog;

import net.minecraft.core.component.DataComponents;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.decoration.ArmorStand;
import net.minecraft.world.entity.decoration.ItemFrame;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.inventory.AbstractContainerMenu;
import net.minecraft.world.inventory.ClickType;
import net.minecraft.world.inventory.Slot;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.neoforged.neoforge.common.NeoForge;
import net.neoforged.neoforge.event.entity.EntityJoinLevelEvent;
import net.neoforged.neoforge.event.entity.living.LivingDropsEvent;
import net.neoforged.neoforge.network.handling.IPayloadContext;
import top.theillusivec4.curios.api.CuriosApi;

import java.lang.reflect.Proxy;
import java.util.ArrayList;
import java.util.List;

import static mcv.mcvfog.RoundTest.check;
import static mcv.mcvfog.RoundTest.level;

/** Armor: repair instead of free renewal, never weaker, never off. Corpses: only guns and utility come out, nothing goes in. */
final class ArmorTest {
    private static Entity last;

    private static int cash(ServerPlayer p) { return Loot.score("mcv.cash", p.getScoreboardName()); }

    private static void click(ServerPlayer p, int slot, int button) {
        p.containerMenu.clicked(slot, button, ClickType.PICKUP, p);
        RoundTest.drain();
    }

    /** Opens the armor tab and gives the slot of this entry. */
    private static int find(ServerPlayer p, String name) {
        Shop.open(p, false);
        click(p, 11, 0);
        for (int i = 18; i < 36; i++) if (p.containerMenu.getSlot(i).getItem().getHoverName().getString().equals(name)) return i;
        throw new IllegalStateException("not in the shop: " + name);
    }

    /** Clicks the entry, gives the money it cost. */
    private static int buy(ServerPlayer p, String name) {
        int slot = find(p, name), before = cash(p);
        click(p, slot, 0);
        return before - cash(p);
    }

    private static String lore(ServerPlayer p, String name) {
        int slot = find(p, name); // opens a new menu
        var icon = p.containerMenu.getSlot(slot).getItem();
        StringBuilder b = new StringBuilder(icon.hasFoil() ? "GLINT" : "");
        icon.get(DataComponents.LORE).lines().forEach(l -> b.append(" | ").append(l.getString()));
        return b.toString();
    }

    private static void round(int n) { Loot.setScore("mcv.game", "#round", n); }

    private static ItemStack helmet(ServerPlayer p) { return p.getInventory().getItem(39); }

    private static ItemStack vest(ServerPlayer p) { return p.getInventory().getItem(38); }

    private static ItemStack plate(ServerPlayer p, String slot) {
        return CuriosApi.getCuriosInventory(p).flatMap(c -> c.getStacksHandler(slot)).map(h -> h.getStacks().getStackInSlot(0)).orElse(ItemStack.EMPTY);
    }

    private static String worn(ServerPlayer p) {
        return p.getInventory().armor + " " + plate(p, "zc_front_plate") + plate(p, "zc_back_plate") + vest(p).getDamageValue() + "/" + helmet(p).getDamageValue();
    }

    static void run(ServerPlayer p, ServerPlayer other) {
        shop(p);
        locked(p);
        try {
            corpse(p, other);
        } catch (ReflectiveOperationException e) {
            RoundTest.LOG.error("corpse", e);
            check("corpse menus and messages can be made", false);
        }
        for (ServerPlayer q : List.of(p, other)) {
            Shop.unequip(q);
            for (int i = 36; i < 40; i++) q.getInventory().setItem(i, ItemStack.EMPTY);
            Kit.giveFree(q);
            Loot.setScore("mcv.cash", q.getScoreboardName(), 16000);
        }
    }

    private static void shop(ServerPlayer p) {
        Loot.setScore("mcv.cash", p.getScoreboardName(), 16000);
        round(5);
        check("armor: scout vest $500", buy(p, "Scout Vest") == 500);
        check("armor: worn set glows: " + lore(p, "Scout Vest"), lore(p, "Scout Vest").startsWith("GLINT") && lore(p, "Scout Vest").contains("You already wear this") && !lore(p, "Patrol Vest").startsWith("GLINT"));
        check("armor: worn and whole, nothing to buy", buy(p, "Scout Vest") == 0);

        vest(p).setDamageValue(vest(p).getMaxDamage() / 2);
        helmet(p).setDamageValue(3);
        plate(p, "zc_front_plate").setDamageValue(2);
        String hurt = worn(p);
        round(6);
        Kit.giveFree(p);
        check("armor: damage stays in the next round", worn(p).equals(hurt) && vest(p).isDamaged());
        check("armor: repair offer: " + lore(p, "Scout Vest"), lore(p, "Scout Vest").startsWith("GLINT") && lore(p, "Scout Vest").contains("Click to repair") && lore(p, "Scout Vest").contains("$350"));
        check("armor: repair costs 2/3", buy(p, "Scout Vest") == 350);
        check("armor: repair fixes vest and plates, not the helmet", !vest(p).isDamaged() && helmet(p).isDamaged() && !plate(p, "zc_front_plate").isEmpty() && !plate(p, "zc_front_plate").isDamaged());
        int cash = cash(p);
        click(p, find(p, "Scout Vest"), 1);
        Shop.refund(p, 38);
        Shop.refund(p, 39);
        check("armor: repair is not refunded", cash(p) == cash);

        Loot.setScore("mcv.cash", p.getScoreboardName(), 400);
        vest(p).setDamageValue(5);
        check("armor: no repair without money", buy(p, "Scout Vest") == 0 && vest(p).getDamageValue() == 5);
        Loot.setScore("mcv.cash", p.getScoreboardName(), 16000);
        check("armor: better set at normal price", buy(p, "Patrol Vest") == 1050);
        vest(p).setDamageValue(50);
        int scout = buy(p, "Scout Vest"), single = buy(p, "Scout Vest");
        check("armor: weaker sets refused, also when damaged: " + scout + " " + single + " " + worn(p), scout == 0 && single == 0 && vest(p).isDamaged());
        int better = buy(p, "Bastion Helmet");
        check("armor: better helmet alone: " + better + " " + worn(p), better == 650);
        check("armor: weaker helmet refused: " + lore(p, "Ballistic Helmet"), buy(p, "Ballistic Helmet") == 0 && lore(p, "Ballistic Helmet").contains("You wear better armor"));
        check("armor: vest repair leaves the helmet", buy(p, "Patrol Vest") == 700 && Kit.data(helmet(p)).getString("mcv_gear").equals("helmet_heavy"));
        Shop.refund(p, 39);

        // buy, refund, repair in every order: never a gain
        cash = 16000;
        Loot.setScore("mcv.cash", p.getScoreboardName(), cash);
        java.util.Random random = new java.util.Random(7);
        String[] names = {"Scout Vest", "Patrol Vest", "Assault Vest", "Juggernaut Vest", "Ballistic Helmet", "Bastion Helmet", "Juggernaut Mask"};
        boolean gain = false;
        for (int i = 0; i < 1500; i++) {
            if (i % 60 == 0) { // dead: everything is gone
                Shop.unequip(p);
                for (int k = 36; k < 40; k++) p.getInventory().setItem(k, ItemStack.EMPTY);
                Kit.giveFree(p);
                cash = 16000;
                Loot.setScore("mcv.cash", p.getScoreboardName(), cash);
                round(5 + i / 60 % 2);
            }
            int what = random.nextInt(10);
            if (what == 0 && !helmet(p).isEmpty()) helmet(p).setDamageValue(1 + random.nextInt(5));
            else if (what == 1) vest(p).setDamageValue(1 + random.nextInt(5));
            else if (what == 2) Shop.refund(p, 38 + random.nextInt(2));
            else click(p, find(p, names[random.nextInt(names.length)]), what < 5 ? 1 : 0);
            gain |= cash(p) > cash;
        }
        check("armor: 1500 random buys, hits, refunds and repairs never make money", !gain);

        // vest shot to pieces: normal price again
        Shop.unequip(p);
        for (int k = 36; k < 40; k++) p.getInventory().setItem(k, ItemStack.EMPTY);
        Kit.giveFree(p);
        Loot.setScore("mcv.cash", p.getScoreboardName(), 16000);
        round(5);
        buy(p, "Scout Vest");
        round(6);
        p.getInventory().setItem(38, ItemStack.EMPTY);
        Kit.giveFree(p);
        check("armor: vest gone, normal price", Kit.has(vest(p), "mcv_free") && buy(p, "Scout Vest") == 500);
        vest(p).setDamageValue(7);
        round(7);
        p.closeContainer();
    }

    /** Every way to take armor off, or to put it somewhere. */
    private static void locked(ServerPlayer p) {
        String before = worn(p);
        List<AbstractContainerMenu> menus = new ArrayList<>(List.of(p.inventoryMenu));
        menus.add(new top.theillusivec4.curios.common.inventory.container.CuriosContainer(77, p.getInventory()));
        menus.add(net.minecraft.world.inventory.ChestMenu.threeRows(78, p.getInventory()));
        boolean ok = true;
        for (AbstractContainerMenu m : menus) for (ClickType type : ClickType.values()) for (int slot = -1; slot < m.slots.size(); slot++)
            for (int b : new int[]{0, 1, 4, 8, 40}) {
                m.clicked(slot, b, type, p);
                RoundTest.drain();
                ok &= m.getCarried().isEmpty();
            }
        check("armor: no click takes it off (inventory, Curios, chest)", ok && worn(p).equals(before));
        for (Slot s : menus.get(2).slots) if (s.container != p.getInventory()) ok &= s.getItem().isEmpty();
        check("armor: nothing got into the chest", ok);

        int hand = p.getInventory().selected;
        p.getInventory().setItem(hand, new ItemStack(Items.DIAMOND_HELMET));
        p.gameMode.useItem(p, level, p.getMainHandItem(), InteractionHand.MAIN_HAND);
        check("armor: right click with another helmet does not swap", worn(p).equals(before));
        ArmorStand stand = new ArmorStand(level, p.getX(), p.getY(), p.getZ());
        ItemFrame frame = new ItemFrame(level, p.blockPosition(), net.minecraft.core.Direction.UP);
        var at = new net.neoforged.neoforge.event.entity.player.PlayerInteractEvent.EntityInteractSpecific(p, InteractionHand.MAIN_HAND, stand, new net.minecraft.world.phys.Vec3(0, 1.6, 0));
        NeoForge.EVENT_BUS.post(at);
        p.interactOn(frame, InteractionHand.MAIN_HAND);
        check("armor: armor stand and item frame take nothing", at.isCanceled() && frame.getItem().isEmpty());
        Kit.fill(p);
    }

    private static Object call(Object on, String method) throws ReflectiveOperationException { return on.getClass().getMethod(method).invoke(on); }

    /** A message of the Corpse mod as if the client of p had sent it. */
    private static void send(ServerPlayer p, String message, Object... args) throws ReflectiveOperationException {
        Class<?> c = Class.forName("de.maxhenkel.corpse.net." + message);
        Object m = args.length == 0 ? c.getConstructor().newInstance() : c.getConstructor(int.class).newInstance(args);
        Object ctx = Proxy.newProxyInstance(ArmorTest.class.getClassLoader(), new Class[]{IPayloadContext.class}, (o, method, a) -> method.getName().equals("player") ? p : null);
        c.getMethod("executeServerSide", IPayloadContext.class).invoke(m, ctx);
        RoundTest.drain();
    }

    private static int taken(ServerPlayer p) {
        int n = 0;
        for (int i = 0; i < 41; i++) {
            ItemStack s = p.getInventory().getItem(i);
            if (i < 36 || i == 40) if (Kit.has(s, "mcv_test")) n++;
        }
        return n;
    }

    private static ItemStack mark(ItemStack s) {
        var d = Kit.data(s);
        d.putBoolean("mcv_test", true);
        s.set(DataComponents.CUSTOM_DATA, net.minecraft.world.item.component.CustomData.of(d));
        return s;
    }

    private static void corpse(ServerPlayer p, ServerPlayer dead) throws ReflectiveOperationException {
        // what a dead player leaves
        ItemStack gun = mark(Shop.gunStack(p.server, Maps.ladder(p.server).getFirst()));
        List<ItemEntity> drops = new ArrayList<>();
        List<ItemStack> all = new ArrayList<>(List.of(gun.copy(), plate(p, "zc_front_plate").copy()));
        for (int i = 0; i < 41; i++) if (!dead.getInventory().getItem(i).isEmpty()) all.add(dead.getInventory().getItem(i).copy());
        for (ItemStack s : all) drops.add(new ItemEntity(level, 0, 80, 0, s));
        // every real corpse of this and all later tests
        NeoForge.EVENT_BUS.addListener((EntityJoinLevelEvent e) -> {
            if (!BuiltInRegistries.ENTITY_TYPE.getKey(e.getEntity().getType()).toString().equals("corpse:corpse") || e.getLevel().isClientSide) return;
            last = e.getEntity();
            try {
                Object death = call(e.getEntity(), "getDeath");
                List<ItemStack> in = new ArrayList<>();
                for (String part : List.of("getMainInventory", "getArmorInventory", "getOffHandInventory", "getAdditionalItems"))
                    for (Object s : (List<?>) call(death, part)) if (!((ItemStack) s).isEmpty()) in.add((ItemStack) s);
                check("real corpse holds only loot: " + in, in.stream().allMatch(Loot::lootable));
            } catch (ReflectiveOperationException x) {
                check("real corpse can be read " + x, false);
            }
        });

        last = null;
        NeoForge.EVENT_BUS.post(new LivingDropsEvent(dead, p.damageSources().generic(), drops, true)); // the mod makes its corpse from what is left
        Entity body = last;
        check("corpse: real one made from " + all.size() + " things", body != null);
        Object death = call(body, "getDeath");
        @SuppressWarnings("unchecked") List<ItemStack> main = (List<ItemStack>) call(death, "getMainInventory"), more = (List<ItemStack>) call(death, "getAdditionalItems");
        check("corpse: only the gun is in it", main.stream().filter(x -> !x.isEmpty()).count() + more.size() == 1);
        main.clear(); // a NonNullList of fixed size: all slots empty
        more.clear();
        ItemStack pistol = mark(dead.getInventory().getItem(1).copy()), pane = mark(new ItemStack(Items.ORANGE_STAINED_GLASS_PANE)), armor = mark(vest(p).copy()), plate = mark(plate(p, "zc_back_plate").copy());
        List<ItemStack> junk = List.of(pistol, pane, armor, plate, mark(new ItemStack(Items.NETHER_STAR)), mark(dead.getInventory().getItem(Kit.AMMO).copy()));
        for (ServerPlayer q : List.of(p, dead)) {
            for (int i = 0; i < 7; i++) if (i != 1) q.getInventory().setItem(i, ItemStack.EMPTY);
            Kit.fill(q);
        }
        Class<?> guis = Class.forName("de.maxhenkel.corpse.gui.Guis");
        for (boolean second : new boolean[]{false, true}) for (ServerPlayer q : List.of(p, dead)) {
            for (int i = 0; i < junk.size(); i++) main.set(i, junk.get(i).copy());
            if (more.isEmpty()) for (ItemStack s : junk) more.add(s.copy());
            guis.getMethod("openCorpseGUI", ServerPlayer.class, body.getClass()).invoke(null, q, body);
            if (second) send(q, "MessageOpenAdditionalItems");
            AbstractContainerMenu menu = q.containerMenu;
            String where = q.getScoreboardName() + " " + menu.getClass().getSimpleName();
            check("corpse: real window open: " + where, menu.getClass().getName().equals("de.maxhenkel.corpse.gui." + (second ? "CorpseAdditionalContainer" : "CorpseInventoryContainer")));
            String before = worn(q);
            List<ItemStack> in = second ? more : main;
            in.set(8 % in.size(), gun.copy());
            send(q, "MessageTransferItems");
            check("corpse: the transfer button takes the gun: " + where, taken(q) == 1 && in.stream().noneMatch(x -> Kit.isGun(x) && Loot.lootable(x)));
            in.set(8 % in.size(), gun.copy());
            send(q, "MessageTransferItems");
            check("corpse: no free slot, the guns are swapped: " + where, taken(q) == 1 && in.stream().filter(x -> Kit.isGun(x) && Loot.lootable(x)).count() == 1);
            for (int i = 0; i <= Kit.SPECIAL; i++) if (Kit.has(q.getInventory().getItem(i), "mcv_test")) q.getInventory().setItem(i, ItemStack.EMPTY);
            Kit.fill(q);
            in.set(8 % in.size(), ItemStack.EMPTY);
            send(q, "MessageSwitchInventoryPage", 1);
            send(q, "MessageSwitchInventoryPage", 0);
            check("corpse: page button keeps the guarded slots: " + where, menu.slots.stream().filter(x -> x.container != q.getInventory()).allMatch(x -> x.getClass().getName().contains("Loot")));
            for (ClickType type : ClickType.values()) for (int slot = -1; slot < menu.slots.size(); slot++) for (int b : new int[]{0, 1, 5, 40}) {
                if (slot >= 0 && menu.slots.get(slot).container == q.getInventory() && b == 1) continue; // refund
                menu.clicked(slot, b, type, q);
                RoundTest.drain();
            }
            check("corpse: no pane, armor, plate, free pistol or button comes out: " + where, taken(q) == 0 && menu.getCarried().isEmpty() && worn(q).equals(before));
            int slots = 0;
            boolean put = false;
            for (Slot s : menu.slots) if (s.container != q.getInventory()) {
                if (s.getItem().isEmpty()) slots++;
                put |= !s.getItem().isEmpty() && !Kit.has(s.getItem(), "mcv_test") || s.mayPlace(vest(q));
            }
            menu.setCarried(vest(q).copy());
            for (int i = 0; i < menu.slots.size(); i++) if (menu.slots.get(i).container != q.getInventory()) menu.clicked(i, 0, ClickType.PICKUP, q);
            menu.setCarried(ItemStack.EMPTY);
            for (Slot s : menu.slots) if (s.container != q.getInventory() && s.getItem().isEmpty()) slots--;
            check("corpse: nothing can be put in: " + where, !put && slots == 0);
            q.closeContainer();
            more.clear();
        }
        // two players at the same body: the gun exists once
        main.set(0, gun.copy());
        for (ServerPlayer q : List.of(p, dead)) guis.getMethod("openCorpseGUI", ServerPlayer.class, body.getClass()).invoke(null, q, body);
        for (ServerPlayer q : List.of(p, dead)) for (int i = 0; i < q.containerMenu.slots.size(); i++)
            if (q.containerMenu.slots.get(i).container != q.getInventory()) q.containerMenu.clicked(i, 0, ClickType.QUICK_MOVE, q);
        check("corpse: two looters, one gun: " + taken(p) + "+" + taken(dead), taken(p) + taken(dead) == 1);
        for (ServerPlayer q : List.of(p, dead)) {
            q.closeContainer();
            for (int i = 0; i < 7; i++) if (Kit.has(q.getInventory().getItem(i), "mcv_test")) q.getInventory().setItem(i, ItemStack.EMPTY);
            Kit.fill(q);
        }
        main.clear(); // a removed corpse throws out what is left in it
        more.clear();
        body.discard();
        RoundTest.drain();
    }

    private ArmorTest() {}
}
