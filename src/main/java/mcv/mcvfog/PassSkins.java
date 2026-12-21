package mcv.mcvfog;

/**
 * NPC skins of the map 2 films: 24 CT soldiers (alpine army) and 18 T insurgents, each unique, drawn by tools/mcbuild/actors/soldier_skins.py
 * (sheet: docs/plan_map2/skins/soldiers_sheet.png). Values go into the "textures" property as they are; ActorsClient.skin reads a value that
 * starts with "mcvfog:" as a texture of this mod (classic arms). CT 0-15 / T 0-15 = PassIntro SKINS 0-15 / 16-31; CT 16-21 Chinook,
 * CT 22-23 the ending's CT doubles, T 16 the planter, T 17 the ending's T. The older mayor list in docs/plan_map2/skins/ is unused.
 */
final class PassSkins {
    private PassSkins() {}

    static final int CT = 24, T = 18;
    static final String[] ALL = new String[CT + T];
    static { for (int i = 0; i < ALL.length; i++) ALL[i] = i < CT ? ct(i) : t(i - CT); }

    static String ct(int i) { return "mcvfog:textures/entity/soldier/ct_%02d.png".formatted(Math.floorMod(i, CT)); }

    static String t(int i) { return "mcvfog:textures/entity/soldier/t_%02d.png".formatted(Math.floorMod(i, T)); }

    /** The i-th skin, cycling through the list. */
    static String get(int i) { return ALL[Math.floorMod(i, ALL.length)]; }
}
