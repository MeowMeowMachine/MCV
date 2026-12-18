package mcv.mcvfog;

import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.inventory.ChestMenu;
import net.minecraft.world.inventory.ClickType;

import java.util.Random;

/** Money cannot be made: whatever is clicked in one round, refunding everything gives exactly the start money back. */
final class ShopTest {
    private static final int CASH = 16000, MAIN = 54 + 27;

    private static int cash(ServerPlayer p) { return Loot.score("mcv.cash", p.getScoreboardName()); }

    private static void click(ServerPlayer p, int slot, int button) {
        p.containerMenu.clicked(slot, button, ClickType.PICKUP, p);
        RoundTest.drain();
    }

    private static void refundAll(ServerPlayer p) {
        for (int i = 0; i < 41; i++) Shop.refund(p, i);
        for (int tab : new int[]{7, 8}) {
            click(p, tab, 0);
            for (int round = 0; round < 6; round++) for (int i = 18; i < 36; i++) click(p, i, 1);
        }
        for (int i = 0; i < 41; i++) Shop.refund(p, i);
    }

    /** Tabs 5 = machine guns: price order, the last one of the tab is tier 6. */
    private static boolean buyLast(ServerPlayer p) {
        Loot.setScore("mcv.cash", p.getScoreboardName(), CASH);
        Shop.open(p, false);
        click(p, 5, 0);
        for (int i = 35; i >= 18; i--) if (!p.containerMenu.getSlot(i).getItem().isEmpty() && Kit.isGun(p.containerMenu.getSlot(i).getItem())) {
            click(p, i, 0);
            break;
        }
        return cash(p) < CASH;
    }

    /** Tier 6: not before round 5 of a half, one per team, free again after a refund. */
    private static void tiers(ServerPlayer ct, ServerPlayer t) {
        RoundTest.check("tier 6 locked in round 1", !buyLast(ct));
        Loot.setScore("mcv.game", "#round", 5);
        RoundTest.check("tier 6 open in round 5", buyLast(ct) && Shop.tier(ct.server, ct.getInventory().getItem(0)) == 6);
        var team = t.getTeam();
        ct.server.getScoreboard().addPlayerToTeam(t.getScoreboardName(), ct.getTeam());
        RoundTest.check("second tier 6 gun in the team refused", !buyLast(t));
        Shop.refund(ct, 0);
        RoundTest.check("after the refund the teammate can buy it", buyLast(t));
        Shop.refund(t, 0);
        ct.server.getScoreboard().addPlayerToTeam(t.getScoreboardName(), ct.server.getScoreboard().getPlayerTeam(team.getName()));
        Loot.setScore("mcv.game", "#round", 1);
        RoundTest.check("off hand locked", Kit.isPane(ct.getOffhandItem()));
    }

    static void shop(ServerPlayer ct, ServerPlayer t) {
        tiers(ct, t);
        Loot.setScore("mcv.game", "#round", 5); // everything unlocked
        for (ServerPlayer p : new ServerPlayer[]{ct, t}) {
            Loot.setScore("mcv.cash", p.getScoreboardName(), CASH);
            Shop.open(p, false);
            int bought = 0;
            StringBuilder wrong = new StringBuilder();
            for (int tab = 0; tab < 9; tab++) for (int page = 0; page < 4; page++) for (int i = 18; i < 36; i++) {
                click(p, tab, 0);
                for (int k = 0; k < page; k++) click(p, 52, 0);
                click(p, i, 0);
                if (cash(p) != CASH) bought++;
                click(p, i, 1);
                if (cash(p) == CASH) continue;
                wrong.append(tab).append('/').append(page).append('/').append(i).append('=').append(cash(p)).append(' ');
                refundAll(p);
                Loot.setScore("mcv.cash", p.getScoreboardName(), CASH);
            }
            RoundTest.check(p.getScoreboardName() + " shop: buy and refund " + bought + " times, wrong: " + wrong, bought > 60 && wrong.isEmpty());

            Random random = new Random(5);
            int low = CASH;
            for (int i = 0; i < 4000; i++) {
                click(p, random.nextInt(90), random.nextInt(3) == 0 ? 1 : 0);
                if (!(p.containerMenu instanceof ChestMenu)) Shop.open(p, false);
                low = Math.min(low, cash(p));
            }
            RoundTest.LOG.info("SLOTS after fuzz {}", RoundTest.slots(p));
            refundAll(p);
            RoundTest.check("shop: 4000 random clicks, lowest $" + low + ", after refunds $" + cash(p), low >= 0 && low < CASH / 2 && cash(p) == CASH);
            RoundTest.check("shop: ammo box and free pistol still there", RoundTest.count(p, "tacz:ammo_box") == 1 && Kit.isGun(p.getInventory().getItem(1)));
        }
        // Next round: no refund, one special per half
        click(ct, 3, 0);
        click(ct, 18, 0);
        click(ct, 6, 0);
        click(ct, 18, 0);
        int cash = cash(ct);
        RoundTest.check("main gun and special bought, knife in slot 3", Kit.isGun(ct.getInventory().getItem(Kit.SPECIAL)) && Kit.isGun(ct.getInventory().getItem(0)) && Kit.data(ct.getInventory().getItem(2)).contains("MeleeWeaponId") && cash < CASH);
        Loot.setScore("mcv.game", "#round", 6);
        click(ct, MAIN, 1);
        click(ct, 18, 1);
        click(ct, 19, 0);
        RoundTest.check("next round: no refund, no second special", cash(ct) == cash && Kit.isGun(ct.getInventory().getItem(0)));
        Loot.setScore("mcv.game", "#round", 5);
        Shop.refund(ct, 0);
        Shop.refund(ct, Kit.SPECIAL);
        RoundTest.check("same round: all money back", cash(ct) == CASH);
        RoundTest.check("free armor on head and chest, armor " + ct.getArmorValue(), !ct.getInventory().armor.get(3).isEmpty() && !ct.getInventory().armor.get(2).isEmpty());
        ArmorTest.run(ct, t);
        Loot.setScore("mcv.game", "#round", 1);
        ct.closeContainer();
        t.closeContainer();
    }

    private ShopTest() {}
}
