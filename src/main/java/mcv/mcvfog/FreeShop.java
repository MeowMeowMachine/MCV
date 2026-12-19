package mcv.mcvfog;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.mojang.serialization.JsonOps;
import net.minecraft.ChatFormatting;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.commands.Commands;
import net.minecraft.core.component.DataComponents;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.sounds.SoundEvents;
import net.minecraft.sounds.SoundSource;
import net.minecraft.world.SimpleContainer;
import net.minecraft.world.SimpleMenuProvider;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.inventory.ChestMenu;
import net.minecraft.world.inventory.ClickType;
import net.minecraft.world.inventory.MenuType;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.component.CustomData;
import net.minecraft.world.item.component.ItemLore;
import net.minecraft.world.item.enchantment.EnchantmentHelper;
import net.minecraft.world.item.enchantment.Enchantments;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.neoforge.event.RegisterCommandsEvent;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * /mcv shop test free: every gun, attachment, armor part and utility of both teams as normal items, for tests.
 * No money, no tier, team or slot rules, no buy phase; a click gives one more, nothing is taken away.
 * Touches no match state (money, loadout, stats, "same as last round") and sets no tag: closing the screen ends it.
 */
@EventBusSubscriber(modid = McvFog.MODID)
final class FreeShop {
    private static final int PAGE = 45, GUNS = 45, GEAR = 46, AMMO = 47, PREV = 50, NEXT = 52, BACK = 53;

    @SubscribeEvent
    public static void onCommands(RegisterCommandsEvent e) { // merged into the /mcv shop test of Juggernaut and McvFog
        e.getDispatcher().register(Commands.literal("mcv").then(Commands.literal("shop").requires(s -> s.hasPermission(2)).then(Commands.literal("test")
                .then(Commands.literal("free").requires(s -> s.hasPermission(2)).executes(ctx -> open(ctx.getSource()))))));
    }

    private static int open(CommandSourceStack src) throws com.mojang.brigadier.exceptions.CommandSyntaxException {
        ServerPlayer p = src.getPlayerOrException();
        if (Shop.catalog(p.server) == null) {
            src.sendFailure(Component.literal("Shop catalog missing"));
            return 0;
        }
        if (Kit.managed(p)) { // in a match or /mcv shoptest the kit would take the items away again
            src.sendFailure(Component.literal("Not during a match or shop test"));
            return 0;
        }
        p.openMenu(new SimpleMenuProvider((id, inv, pl) -> new Menu(id, inv, (ServerPlayer) pl), Component.literal("Free test shop")));
        return 1;
    }

    /** One entry: what the screen shows, what a click gives, the gun id for the attachment list ("" = none). */
    private record Entry(ItemStack icon, List<ItemStack> give, String gun) {}

    private static List<Entry> guns(ServerPlayer p) {
        Map<String, Entry> out = new LinkedHashMap<>(); // both teams, each gun once
        for (JsonElement e : Shop.catalog(p.server).getAsJsonArray("guns")) {
            String id = e.getAsJsonObject().get("id").getAsString();
            if (out.containsKey(id)) continue;
            ItemStack gun = Shop.gunStack(p.server, id);
            if (gun.isEmpty()) continue;
            Skins.apply(p, gun);
            CustomData.update(DataComponents.CUSTOM_DATA, gun, t -> t.remove("AttachmentLock")); // attachments go on in the TaCZ refit screen
            out.put(id, new Entry(label(gun, Shop.name(gun), "Click: take one", "Right click: attachments"), List.of(gun), id));
        }
        return new ArrayList<>(out.values());
    }

    private static List<Entry> gear(ServerPlayer p) {
        List<Entry> out = new ArrayList<>();
        for (String knife : List.of(Skins.DAGGER)) {
            CompoundTag d = new CompoundTag();
            d.putString("MeleeWeaponId", knife);
            ItemStack s = new ItemStack(BuiltInRegistries.ITEM.get(ResourceLocation.parse("lrtactical:melee")));
            s.set(DataComponents.CUSTOM_DATA, CustomData.of(d));
            out.add(new Entry(label(s, null, "Click: take one"), List.of(s), ""));
        }
        for (JsonElement e : Shop.catalog(p.server).getAsJsonArray("gear")) {
            JsonObject x = e.getAsJsonObject();
            List<ItemStack> give = new ArrayList<>();
            if (x.has("util")) give.add(parse(p, x.get("util")));
            if (x.has("give")) for (var part : x.getAsJsonObject("give").entrySet()) give.add(parse(p, part.getValue()));
            give.removeIf(ItemStack::isEmpty);
            for (ItemStack s : give) { // marked like Shop.gearStack, so Juggernaut and the rest see the gear; no curse: a test vest comes off again
                CustomData.update(DataComponents.CUSTOM_DATA, s, t -> t.putString("mcv_gear", x.get("id").getAsString()));
                EnchantmentHelper.updateEnchantments(s, m -> m.removeIf(h -> h.is(Enchantments.BINDING_CURSE)));
            }
            if (give.isEmpty()) continue; // a tag like the defuse kit is no item
            ItemStack icon = x.has("icon") ? parse(p, x.get("icon")) : give.get(0);
            out.add(new Entry(label(icon, Component.literal(x.get("name").getAsString()), give.size() > 1 ? "Click: take all " + give.size() + " parts" : "Click: take one"), give, ""));
        }
        return out;
    }

    private static List<Entry> attachments(ServerPlayer p, String gun) {
        List<Entry> out = new ArrayList<>();
        JsonObject g = Shop.gun(Shop.catalog(p.server), gun);
        if (g != null && g.has("atts")) for (String id : g.getAsJsonObject("atts").keySet()) {
            ItemStack a = Shop.attachmentStack(id);
            out.add(new Entry(label(a, Shop.name(a), "Click: take one"), List.of(a), ""));
        }
        return out;
    }

    private static ItemStack ammo() {
        CompoundTag d = new CompoundTag();
        d.putBoolean("AllTypeCreative", true);
        d.putString("AmmoId", "tacz:556x45"); // ZeroContact refuses to reload from a box without an id, as in Kit
        ItemStack s = new ItemStack(BuiltInRegistries.ITEM.get(ResourceLocation.parse("tacz:ammo_box")));
        s.set(DataComponents.CUSTOM_DATA, CustomData.of(d));
        return s;
    }

    private static ItemStack parse(ServerPlayer p, JsonElement json) {
        return ItemStack.CODEC.parse(p.registryAccess().createSerializationContext(JsonOps.INSTANCE), json).result().orElse(ItemStack.EMPTY);
    }

    private static ItemStack label(ItemStack stack, Component name, String... lore) {
        ItemStack out = stack.copy();
        if (name != null) out.set(DataComponents.CUSTOM_NAME, name.copy().withStyle(s -> s.withItalic(false)));
        List<Component> lines = new ArrayList<>();
        for (String l : lore) lines.add(Component.literal(l).withStyle(s -> s.withItalic(false).withColor(ChatFormatting.GRAY)));
        out.set(DataComponents.LORE, new ItemLore(lines));
        return out;
    }

    private static ItemStack button(String name) {
        ItemStack s = new ItemStack(Items.PAPER);
        s.set(DataComponents.CUSTOM_NAME, Component.literal(name).withStyle(st -> st.withItalic(false).withColor(ChatFormatting.GOLD)));
        return s;
    }

    static final class Menu extends ChestMenu {
        private final ServerPlayer player;
        private List<Entry> shown = List.of();
        private int page;
        private boolean atts;

        Menu(int id, Inventory inv, ServerPlayer player) {
            super(MenuType.GENERIC_9x6, id, inv, new SimpleContainer(54), 6);
            this.player = player;
            show(guns(player), false);
        }

        private void show(List<Entry> list, boolean atts) {
            shown = list;
            page = 0;
            this.atts = atts;
            draw();
        }

        private void draw() {
            var c = getContainer();
            c.clearContent();
            for (int i = 0; i < PAGE && page * PAGE + i < shown.size(); i++) c.setItem(i, shown.get(page * PAGE + i).icon());
            c.setItem(GUNS, button("Guns"));
            c.setItem(GEAR, button("Armor, utility, knives"));
            c.setItem(AMMO, label(ammo(), Component.literal("Ammo box (infinite)"), "Click: take one"));
            if (page > 0) c.setItem(PREV, button("Previous page"));
            if ((page + 1) * PAGE < shown.size()) c.setItem(NEXT, button("Next page"));
            if (atts) c.setItem(BACK, button("Back to guns"));
            broadcastChanges();
        }

        @Override
        public void clicked(int slot, int button, ClickType type, Player who) {
            if (type == ClickType.PICKUP && slot >= 0 && slot < 54) {
                if (slot < PAGE && page * PAGE + slot < shown.size()) {
                    Entry e = shown.get(page * PAGE + slot);
                    if (button == 1 && !e.gun().isEmpty()) show(attachments(player, e.gun()), true);
                    else give(e.give());
                } else if (slot == GUNS || slot == BACK && atts) show(guns(player), false);
                else if (slot == GEAR) show(gear(player), false);
                else if (slot == AMMO) give(List.of(ammo()));
                else if (slot == PREV && page > 0) { page--; draw(); }
                else if (slot == NEXT && (page + 1) * PAGE < shown.size()) { page++; draw(); }
            }
            sendAllDataToRemote(); // nothing moves by hand: the client view goes back to the server state
        }

        private void give(List<ItemStack> items) {
            for (ItemStack s : items) {
                if (!player.getInventory().add(s.copy())) {
                    player.playNotifySound(SoundEvents.DISPENSER_FAIL, SoundSource.MASTER, 0.7F, 1F);
                    player.sendSystemMessage(Component.literal("Inventory full").withStyle(ChatFormatting.RED));
                    return;
                }
            }
            player.playNotifySound(SoundEvents.ITEM_PICKUP, SoundSource.MASTER, 0.5F, 1.2F);
        }

        @Override
        public ItemStack quickMoveStack(Player who, int index) { return ItemStack.EMPTY; }

        @Override
        public boolean stillValid(Player who) { return true; }
    }

    private FreeShop() {}
}
