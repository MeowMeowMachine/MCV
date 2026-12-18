package mcv.mcvfog;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import net.minecraft.nbt.CompoundTag;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.function.BiPredicate;

/** Loadouts per team against the real catalog, without a game: main(path of catalog.json). */
final class LoadoutCheck {
    public static void main(String[] args) throws Exception {
        JsonObject cat = JsonParser.parseString(Files.readString(Path.of(args[0]))).getAsJsonObject();
        BiPredicate<String, String> other = (id, side) -> Shop.otherTeam(cat, id, side);
        Loadouts.Loadout l = new Loadouts.Loadout(new ArrayList<>(List.of(gun("tacz:ak47"), gun("tacz:m4a1"), gun("tacz:m1014"))), new ArrayList<>(List.of("defuse")));
        check("CT keeps M4 and M1014", l.clean("CT", other).equals(List.of("tacz:ak47")) && l.guns().size() == 2 && l.gear().size() == 1);
        check("T keeps M1014", l.clean("T", other).equals(List.of("tacz:m4a1", "defuse")) && l.guns().size() == 1 && l.gear().isEmpty());

        CompoundTag old = new CompoundTag();
        put(old, 0, "tacz:ak47", "tacz:m1014");
        put(old, 1, "tacz:m4a1");
        put(old, 2, "tacz:m1014");
        put(old, 3, "tacz:ak47", "tacz:m4a1");
        check("old loadouts are split", Loadouts.split(old, other));
        check("only teams are left", old.getAllKeys().equals(java.util.Set.of("CT", "T")));
        check("CT slots", old.getCompound("CT").getAllKeys().equals(java.util.Set.of("1", "2", "3")));
        check("T slots", old.getCompound("T").getAllKeys().equals(java.util.Set.of("0", "2", "3")));
        check("T slot 0 keeps both guns", old.getCompound("T").getCompound("0").getList("guns", 10).size() == 2);
        check("mixed: AK not for CT", old.getCompound("CT").getCompound("3").getList("guns", 10).getCompound(0).getString("id").equals("tacz:m4a1"));
        check("second run changes nothing", !Loadouts.split(old, other));
        System.out.println("OK");
    }

    private static CompoundTag gun(String id) {
        CompoundTag g = new CompoundTag();
        g.putString("id", id);
        g.put("atts", new CompoundTag());
        return g;
    }

    private static void put(CompoundTag root, int slot, String... guns) {
        net.minecraft.nbt.ListTag list = new net.minecraft.nbt.ListTag();
        for (String id : guns) list.add(gun(id));
        CompoundTag t = new CompoundTag();
        t.put("guns", list);
        root.put("" + slot, t);
    }

    private static void check(String what, boolean ok) { if (!ok) throw new AssertionError(what); }
}
