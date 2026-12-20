package mcv.mcvfog;

import com.mojang.brigadier.builder.LiteralArgumentBuilder;
import com.mojang.brigadier.context.CommandContext;
import com.mojang.brigadier.exceptions.CommandSyntaxException;
import net.minecraft.commands.arguments.EntityArgument;
import net.minecraft.ChatFormatting;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.commands.Commands;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.Style;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerPlayer;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.neoforge.event.RegisterCommandsEvent;
import net.neoforged.neoforge.event.entity.player.PlayerEvent;
import net.neoforged.neoforge.event.server.ServerStoppedEvent;
import net.neoforged.neoforge.event.tick.ServerTickEvent;
import net.neoforged.neoforge.network.PacketDistributor;
import net.neoforged.neoforge.network.event.RegisterPayloadHandlersEvent;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * Gold cases, server side. The server decides everything: the client only says "open case X". Payloads (all own registrar, McvFog needs no line):
 * case_open (to client: case list, skin list, gold, mode), case_req (to server: open the screen, mode 1 = skin bar), case_buy, case_roll (to client),
 * One roll per player at a time; the chat line comes when the strip has stopped.
 */
@EventBusSubscriber(modid = McvFog.MODID)
public final class Cases {
    static final int STRIP = 72, WIN = 62, DELAY = 210; // WIN: index of the winning card (client stops there). DELAY: ticks until the chat line = lid 0.8 s + strip 9 s + hold 0.7 s of CaseScreen

    record CaseInfo(String id, String name, int price, String legendary, List<Double> odds, double craft) {} // odds in the order of CasesClient.RARITIES, percent; craft = material factor
    record SkinInfo(String id, String gun, String caseId, String rarity, String name, String display, String cat) {
        /** Gold and every knife skin: a ★ card until the result. */
        boolean hidden() { return rarity.equals("gold") || gun.equals(Skins.KNIFE_GUN); }
        boolean in(String caseId) { return this.caseId.equals(caseId) || this.caseId.equals("all"); }
    }

    /** mode 0: case screen, 1: skin bar. */
    record Open(int mode, int gold, List<CaseInfo> cases, List<SkinInfo> skins, String pre, Stat stat) implements CustomPacketPayload {
        static final Type<Open> TYPE = new Type<>(ResourceLocation.fromNamespaceAndPath(McvFog.MODID, "case_open"));
        static final StreamCodec<FriendlyByteBuf, Open> CODEC = StreamCodec.of(
                (b, v) -> {
                    b.writeByte(v.mode).writeVarInt(v.gold);
                    b.writeCollection(v.cases, (o, c) -> { o.writeUtf(c.id, 64).writeUtf(c.name, 64).writeVarInt(c.price).writeUtf(c.legendary, 64).writeCollection(c.odds, (q, d) -> q.writeDouble(d)); o.writeDouble(c.craft); });
                    b.writeCollection(v.skins, (o, s) -> o.writeUtf(s.id, 64).writeUtf(s.gun, 64).writeUtf(s.caseId, 64).writeUtf(s.rarity, 16).writeUtf(s.name, 64).writeUtf(s.display, 64).writeUtf(s.cat, 16));
                    b.writeUtf(v.pre, 64);
                    writeStat(b, v.stat);
                },
                b -> new Open(b.readByte(), b.readVarInt(),
                        b.readList(o -> new CaseInfo(o.readUtf(64), o.readUtf(64), o.readVarInt(), o.readUtf(64), o.readList(q -> q.readDouble()), o.readDouble())),
                        b.readList(o -> new SkinInfo(o.readUtf(64), o.readUtf(64), o.readUtf(64), o.readUtf(16), o.readUtf(64), o.readUtf(64), o.readUtf(16))), b.readUtf(64), readStat(b)));
        @Override public Type<Open> type() { return TYPE; }
    }

    /** Pity progress x per rarity (RARITIES order, blue 0) and crafting material per rarity. */
    record Stat(List<Double> pity, List<Integer> mats) {
        static final Stat EMPTY = new Stat(List.of(0.0, 0.0, 0.0, 0.0, 0.0), List.of(0, 0, 0, 0, 0));
    }

    static void writeStat(FriendlyByteBuf b, Stat s) {
        b.writeCollection(s.pity, (o, d) -> o.writeDouble(d));
        b.writeCollection(s.mats, (o, i) -> o.writeVarInt(i));
    }

    static Stat readStat(FriendlyByteBuf b) { return new Stat(b.readList(o -> o.readDouble()), b.readList(o -> o.readVarInt())); }

    /** Answer to a craft: new stats and a short line for the screen. */
    record State(Stat stat, String msg) implements CustomPacketPayload {
        static final Type<State> TYPE = new Type<>(ResourceLocation.fromNamespaceAndPath(McvFog.MODID, "case_state"));
        static final StreamCodec<FriendlyByteBuf, State> CODEC = StreamCodec.of((b, v) -> { writeStat(b, v.stat); b.writeUtf(v.msg, 120); }, b -> new State(readStat(b), b.readUtf(120)));
        @Override public Type<State> type() { return TYPE; }
    }

    record Craft(String skin) implements CustomPacketPayload {
        static final Type<Craft> TYPE = new Type<>(ResourceLocation.fromNamespaceAndPath(McvFog.MODID, "case_craft"));
        static final StreamCodec<FriendlyByteBuf, Craft> CODEC = StreamCodec.of((b, v) -> b.writeUtf(v.skin, 64), b -> new Craft(b.readUtf(64)));
        @Override public Type<Craft> type() { return TYPE; }
    }

    record Req(int mode) implements CustomPacketPayload {
        static final Type<Req> TYPE = new Type<>(ResourceLocation.fromNamespaceAndPath(McvFog.MODID, "case_req"));
        static final StreamCodec<FriendlyByteBuf, Req> CODEC = StreamCodec.of((b, v) -> b.writeByte(v.mode), b -> new Req(b.readByte()));
        @Override public Type<Req> type() { return TYPE; }
    }

    record Buy(String caseId) implements CustomPacketPayload {
        static final Type<Buy> TYPE = new Type<>(ResourceLocation.fromNamespaceAndPath(McvFog.MODID, "case_buy"));
        static final StreamCodec<FriendlyByteBuf, Buy> CODEC = StreamCodec.of((b, v) -> b.writeUtf(v.caseId, 64), b -> new Buy(b.readUtf(64)));
        @Override public Type<Buy> type() { return TYPE; }
    }

    /** strip empty: the buy was refused, the screen unlocks. */
    record Roll(String caseId, List<String> strip, int win, int gold, boolean dupe, Stat stat) implements CustomPacketPayload {
        static final Type<Roll> TYPE = new Type<>(ResourceLocation.fromNamespaceAndPath(McvFog.MODID, "case_roll"));
        static final StreamCodec<FriendlyByteBuf, Roll> CODEC = StreamCodec.of(
                (b, v) -> { b.writeUtf(v.caseId, 64); b.writeCollection(v.strip, (o, s) -> o.writeUtf(s, 64)); b.writeVarInt(v.win).writeVarInt(v.gold); b.writeBoolean(v.dupe); writeStat(b, v.stat); },
                b -> new Roll(b.readUtf(64), b.readList(o -> o.readUtf(64)), b.readVarInt(), b.readVarInt(), b.readBoolean(), readStat(b)));
        @Override public Type<Roll> type() { return TYPE; }
    }

    /** The player skips the animation: the chat line goes out at once. */
    record Skip() implements CustomPacketPayload {
        static final Type<Skip> TYPE = new Type<>(ResourceLocation.fromNamespaceAndPath(McvFog.MODID, "case_skip"));
        static final StreamCodec<FriendlyByteBuf, Skip> CODEC = StreamCodec.unit(new Skip());
        @Override public Type<Skip> type() { return TYPE; }
    }

    @EventBusSubscriber(modid = McvFog.MODID, bus = EventBusSubscriber.Bus.MOD)
    public static final class Setup {
        @SubscribeEvent
        public static void payloads(RegisterPayloadHandlersEvent e) {
            e.registrar("cases1")
                    .playToClient(Open.TYPE, Open.CODEC, (p, ctx) -> ctx.enqueueWork(() -> CasesClient.open(p)))
                    .playToClient(Roll.TYPE, Roll.CODEC, (p, ctx) -> ctx.enqueueWork(() -> CasesClient.roll(p)))
                    .playToClient(State.TYPE, State.CODEC, (p, ctx) -> ctx.enqueueWork(() -> CasesClient.state(p)))
                    .playToServer(Craft.TYPE, Craft.CODEC, (p, ctx) -> ctx.enqueueWork(() -> craft((ServerPlayer) ctx.player(), p.skin())))
                    .playToServer(Req.TYPE, Req.CODEC, (p, ctx) -> ctx.enqueueWork(() -> { if (p.mode() == 2) Shop.open((ServerPlayer) ctx.player(), false); else send((ServerPlayer) ctx.player(), p.mode(), ""); }))
                    .playToServer(Buy.TYPE, Buy.CODEC, (p, ctx) -> ctx.enqueueWork(() -> buy((ServerPlayer) ctx.player(), p.caseId())))
                    .playToServer(Skip.TYPE, Skip.CODEC, (p, ctx) -> ctx.enqueueWork(() -> skip((ServerPlayer) ctx.player())));
        }
    }

    /** Kept by uuid and name: the chat line still goes out when the player has left. */
    private record Later(int tick, UUID who, String name, Skins.Skin skin) {}
    private static final List<Later> LATER = new ArrayList<>();
    private static final Map<UUID, Integer> BUSY = new HashMap<>(); // player -> tick when the roll is over

    /** Opens the case screen. Lobby, shop and /mcv cases open call this. */
    static void open(ServerPlayer p) { send(p, 0, ""); }

    /** Opens the screen with this case selected (null or unknown: the picker starts on the first). */
    public static void open(ServerPlayer p, String caseId) { send(p, 0, caseId == null ? "" : caseId); }

    /** The skin overview (key J, shop). gun "" = every gun, else only that gun (right click in the shop). */
    public static void openSkins(ServerPlayer p, String gun) { send(p, 1, "shop:" + (gun == null ? "" : gun)); } // only the shop calls this: the client shows a Back to the shop

    private static void send(ServerPlayer p, int mode, String pre) {
        List<CaseInfo> cases = Skins.cases().stream().map(c -> new CaseInfo(c.id(), c.name(), c.price(), c.legendary() == null ? "" : c.legendary(), CasesClient.RARITIES.stream().map(r -> c.odds().getOrDefault(r, 0.0)).toList(), c.craft())).toList();
        List<SkinInfo> skins = Skins.all().stream().map(s -> new SkinInfo(s.id(), s.gun(), s.caseId(), s.rarity(), s.name(), s.display(), s.cat())).toList();
        PacketDistributor.sendToPlayer(p, new Open(mode, Gold.get(p), cases, skins, pre, stat(p)));
    }

    private static void refuse(ServerPlayer p, String why) {
        p.sendSystemMessage(Component.literal("[MCV] " + why).withStyle(ChatFormatting.RED));
        PacketDistributor.sendToPlayer(p, new Roll("", List.of(), 0, Gold.get(p), false, stat(p)));
    }

    private static void buy(ServerPlayer p, String caseId) { start(p, caseId, false); }

    /** Admin force (/mcv cases force): rarity or skin id, for the next roll only. Server memory. setter = who to tell when it cannot be used, null = the target. */
    private record Force(String what, UUID setter) {}
    private static final Map<UUID, Force> FORCE = new HashMap<>();

    private static void tell(ServerPlayer target, Force f, String msg) {
        ServerPlayer to = f.setter == null ? null : target.server.getPlayerList().getPlayer(f.setter);
        (to == null ? target : to).sendSystemMessage(Component.literal("[MCV] " + msg).withStyle(ChatFormatting.YELLOW));
    }

    // ---------------------------------------------------------------- saved data: <world>/mcv_cases.json (pity and crafting material per player)

    private static final com.google.gson.Gson GSON = new com.google.gson.GsonBuilder().setPrettyPrinting().create();
    static final List<String> TIERS = List.of("purple", "pink", "red", "gold"); // pity applies to these; blue is the rest
    static final int[] COST = {10, 8, 6, 4, 2}; // material per rarity in CasesClient.RARITIES order

    /** Material to craft a skin of this rarity from a case with this craft factor (premium case: more). */
    static int cost(int rarityIdx, double craft) { return (int) Math.ceil(COST[rarityIdx] * Math.max(1.0, craft) - 1e-9); }

    /** Craft factor of a skin: the one of its case; "all" (the plain karambit) and unknown cases 1. */
    static double craftOf(Skins.Skin s) {
        return Skins.cases().stream().filter(c -> c.id().equals(s.caseId())).mapToDouble(Skins.CaseDef::craft).findFirst().orElse(1.0);
    }

    private static final class Pd {
        Map<String, Double> pity = new java.util.TreeMap<>();
        Map<String, Integer> mats = new java.util.TreeMap<>();
    }

    private static Map<UUID, Pd> DB;
    private static java.nio.file.Path file;

    private static Pd pd(net.minecraft.server.MinecraftServer server, UUID id) {
        if (DB == null) {
            DB = new HashMap<>();
            file = server.getWorldPath(net.minecraft.world.level.storage.LevelResource.ROOT).resolve("mcv_cases.json");
            try {
                if (java.nio.file.Files.exists(file)) {
                    Map<String, Pd> m = GSON.fromJson(java.nio.file.Files.readString(file), new com.google.gson.reflect.TypeToken<Map<String, Pd>>() {}.getType());
                    if (m != null) m.forEach((k, v) -> DB.put(UUID.fromString(k), v));
                }
            } catch (Exception ex) {
                com.mojang.logging.LogUtils.getLogger().error("mcv_cases.json unreadable, starting empty", ex);
            }
        }
        return DB.computeIfAbsent(id, k -> new Pd());
    }

    private static void save() {
        if (DB == null || file == null) return;
        try {
            Map<String, Pd> m = new java.util.TreeMap<>();
            DB.forEach((k, v) -> m.put(k.toString(), v));
            java.nio.file.Files.writeString(file, GSON.toJson(m));
        } catch (Exception ex) {
            com.mojang.logging.LogUtils.getLogger().error("mcv_cases.json not saved", ex);
        }
    }

    static Stat stat(ServerPlayer p) {
        Pd d = pd(p.server, p.getUUID());
        return new Stat(CasesClient.RARITIES.stream().map(r -> d.pity.getOrDefault(r, 0.0)).toList(), CasesClient.RARITIES.stream().map(r -> d.mats.getOrDefault(r, 0)).toList());
    }

    // ---------------------------------------------------------------- pity

    /**
     * Chance of a rarity with base chance p (0..1) after progress x (x = sum of p over the opens since the last one of that rarity, 1.0 = "should have had it"):
     * m(x) = 1 below 0.4, else 2^((x - 0.4) / 0.3) (x2 at 0.7, x4 at 1.0). x <= 1: min(1, p * m(x)). 1 < x < 1.5: lerp from min(1, 4p) to 1 with t^2, t = (x - 1) / 0.5.
     * x >= 1.5: 1.
     */
    static double chance(double p, double x) {
        if (x >= 1.5) return 1;
        if (x <= 1) return Math.min(1, p * (x < 0.4 ? 1 : Math.pow(2, (x - 0.4) / 0.3)));
        double t = (x - 1) / 0.5, from = Math.min(1, p * 4);
        return from + (1 - from) * t * t;
    }

    /** Gold first, then red, pink, purple, else blue: every tier with its boosted chance. */
    private static String pityRarity(ServerPlayer p, Skins.CaseDef def) {
        Pd d = pd(p.server, p.getUUID());
        for (String r : List.of("gold", "red", "pink", "purple")) {
            double base = def.odds().getOrDefault(r, 0.0) / 100.0;
            if (base > 0 && p.getRandom().nextDouble() < chance(base, d.pity.getOrDefault(r, 0.0))) return r;
        }
        return "blue";
    }

    /** After a roll: every tier gains its base chance, the rarity that dropped starts again at 0. */
    private static void afterRoll(ServerPlayer p, Skins.CaseDef def, String got) {
        Pd d = pd(p.server, p.getUUID());
        for (String r : TIERS) d.pity.merge(r, def.odds().getOrDefault(r, 0.0) / 100.0, Double::sum);
        d.pity.remove(got); // 0
    }

    private static void craft(ServerPlayer p, String skinId) {
        Skins.Skin s = Skins.get(skinId);
        Pd d = pd(p.server, p.getUUID());
        String msg;
        int idx = s == null ? -1 : CasesClient.RARITIES.indexOf(s.rarity());
        if (s == null || idx < 0) msg = "Unknown skin";
        else if (Skins.owned(p).getOrDefault(skinId, 0) > 0) msg = "You own it already";
        else if (d.mats.getOrDefault(s.rarity(), 0) < cost(idx, craftOf(s))) msg = "Not enough " + s.rarity() + " material";
        else {
            d.mats.merge(s.rarity(), -cost(idx, craftOf(s)), Integer::sum);
            Skins.give(p, skinId);
            save();
            msg = "Crafted " + s.name();
        }
        PacketDistributor.sendToPlayer(p, new State(stat(p), msg));
    }

    /** The winner of the next roll: the forced one when it fits the case (the force is used up), else a skin of the rarity the pity rolled. */
    private static Skins.Skin pick(ServerPlayer p, Skins.CaseDef def, List<Skins.Skin> pool) {
        Force f = FORCE.get(p.getUUID());
        if (f != null) {
            Skins.Skin one = Skins.get(f.what);
            List<Skins.Skin> of = one != null ? pool.stream().filter(s -> s.id().equals(one.id())).toList() : pool.stream().filter(s -> s.rarity().equals(f.what)).toList();
            if (!of.isEmpty()) {
                FORCE.remove(p.getUUID());
                return of.get(p.getRandom().nextInt(of.size()));
            }
            tell(p, f, "Force '" + f.what + "' for " + p.getScoreboardName() + " is not in " + def.name() + ": ignored, still pending");
        }
        String rarity = pityRarity(p, def);
        List<Skins.Skin> of = pool.stream().filter(s -> s.rarity().equals(rarity)).toList();
        if (of.isEmpty()) of = pool;
        return of.get(p.getRandom().nextInt(of.size()));
    }

    /** Buy (free = false) or a free admin roll. */
    private static boolean start(ServerPlayer p, String caseId, boolean free) {
        int now = p.server.getTickCount();
        if (BUSY.getOrDefault(p.getUUID(), 0) > now) { refuse(p, "Wait for the roll"); return false; } // one roll at a time, also after a re-login
        Skins.CaseDef def = Skins.cases().stream().filter(c -> c.id().equals(caseId)).findFirst().orElse(null);
        if (def == null) { refuse(p, "Unknown case"); return false; }
        int gold = Gold.get(p);
        if (!free && gold < def.price()) { refuse(p, "Not enough gold"); return false; }
        List<Skins.Skin> pool = Skins.all().stream().filter(s -> s.caseId().equals(caseId) || s.caseId().equals("all")).toList();
        if (pool.isEmpty()) { refuse(p, "Case is empty"); return false; }
        Skins.Skin win = pick(p, def, pool);
        List<String> strip = new ArrayList<>();
        List<Skins.Skin> fillers = pool.stream().filter(s -> !s.rarity().equals("gold") && !s.gun().equals(Skins.KNIFE_GUN)).toList(); // like CS2: ★ only when it wins
        if (fillers.isEmpty()) fillers = pool;
        for (int i = 0; i < STRIP; i++) strip.add(i == WIN ? win.id() : draw(p, def, fillers).id());
        if (!free) Gold.set(p, gold - def.price());
        boolean dupe = Skins.owned(p).getOrDefault(win.id(), 0) > 0; // a second copy is worth one material of its rarity
        if (dupe) pd(p.server, p.getUUID()).mats.merge(win.rarity(), 1, Integer::sum);
        else Skins.give(p, win.id()); // writes mcv_skins.json at once
        afterRoll(p, def, win.rarity());
        save();
        BUSY.put(p.getUUID(), now + DELAY + 20);
        LATER.add(new Later(now + DELAY, p.getUUID(), p.getScoreboardName(), win));
        PacketDistributor.sendToPlayer(p, new Roll(caseId, strip, WIN, Gold.get(p), dupe, stat(p)));
        return true;
    }

    /** Rarity by the odds of the case, then a random skin of it (any skin when the rarity has none). */
    private static Skins.Skin draw(ServerPlayer p, Skins.CaseDef def, List<Skins.Skin> pool) {
        double total = def.odds().values().stream().mapToDouble(Double::doubleValue).sum(), r = p.getRandom().nextDouble() * total;
        String rarity = null;
        for (var en : def.odds().entrySet()) {
            r -= en.getValue();
            if (r < 0) { rarity = en.getKey(); break; }
        }
        String want = rarity;
        List<Skins.Skin> of = pool.stream().filter(s -> s.rarity().equals(want)).toList();
        if (of.isEmpty()) of = pool;
        return of.get(p.getRandom().nextInt(of.size()));
    }

    static int rgb(String rarity) {
        return switch (rarity) {
            case "blue" -> 0x5e98ff;
            case "purple" -> 0xa66bff;
            case "pink" -> 0xff4ff0;
            case "red" -> 0xff4d4d;
            case "default" -> 0xb0b8c4;
            default -> 0xffd34d;
        };
    }

    static String gunName(String gun) {
        String s = gun.substring(gun.indexOf(':') + 1).replace('_', ' ');
        return s.isEmpty() ? gun : Character.toUpperCase(s.charAt(0)) + s.substring(1);
    }

    private static void announce(net.minecraft.server.MinecraftServer server, Later l) {
        Component name = Component.literal((l.skin.rarity().equals("gold") || l.skin.gun().equals(Skins.KNIFE_GUN) ? "★ " : "") + l.skin.name()).withStyle(Style.EMPTY.withColor(rgb(l.skin.rarity())).withBold(l.skin.rarity().equals("gold")));
        server.getPlayerList().broadcastSystemMessage(Component.literal(l.name + " unboxed ").append(name)
                .append(Component.literal(" (" + gunName(l.skin.gun()) + ")")), false);
    }

    /** Skip with no running roll: nothing happens. */
    private static void skip(ServerPlayer p) {
        LATER.removeIf(l -> {
            if (!l.who.equals(p.getUUID())) return false;
            announce(p.server, l);
            return true;
        });
        BUSY.remove(p.getUUID());
    }

    @SubscribeEvent
    public static void onTick(ServerTickEvent.Post e) {
        if (LATER.isEmpty()) return;
        int now = e.getServer().getTickCount();
        LATER.removeIf(l -> {
            if (l.tick > now) return false;
            announce(e.getServer(), l);
            return true;
        });
    }

    @SubscribeEvent
    public static void onStop(ServerStoppedEvent e) {
        save();
        DB = null;
        file = null;
        LATER.clear();
        BUSY.clear();
        FORCE.clear();
    }

    private static final List<String> RARITIES = List.of("blue", "purple", "pink", "red", "gold");

    private static java.util.concurrent.CompletableFuture<com.mojang.brigadier.suggestion.Suggestions> suggest(Iterable<String> it, com.mojang.brigadier.suggestion.SuggestionsBuilder b) {
        return net.minecraft.commands.SharedSuggestionProvider.suggest(it, b);
    }

    private static com.mojang.brigadier.builder.RequiredArgumentBuilder<CommandSourceStack, String> caseArg(String name) {
        return Commands.argument(name, com.mojang.brigadier.arguments.StringArgumentType.word())
                .suggests((c, b) -> suggest(Skins.cases().stream().map(Skins.CaseDef::id).toList(), b));
    }

    private static int open(CommandContext<CommandSourceStack> ctx, String caseId) throws CommandSyntaxException {
        ServerPlayer t = EntityArgument.getPlayer(ctx, "player");
        open(t, caseId);
        ctx.getSource().sendSuccess(() -> Component.literal("Case screen opened for " + t.getScoreboardName()), true);
        return 1;
    }

    private static int roll(CommandContext<CommandSourceStack> ctx) throws CommandSyntaxException {
        ServerPlayer t = EntityArgument.getPlayer(ctx, "player");
        String id = com.mojang.brigadier.arguments.StringArgumentType.getString(ctx, "case");
        if (Skins.cases().stream().noneMatch(c -> c.id().equals(id))) { ctx.getSource().sendFailure(Component.literal("Unknown case " + id)); return 0; }
        if (BUSY.getOrDefault(t.getUUID(), 0) > t.server.getTickCount()) { ctx.getSource().sendFailure(Component.literal(t.getScoreboardName() + " is rolling already")); return 0; }
        open(t, id); // the screen first: the client handles both packets in order
        if (!start(t, id, true)) return 0;
        ctx.getSource().sendSuccess(() -> Component.literal("Free roll of " + id + " for " + t.getScoreboardName()), true);
        return 1;
    }

    private static int force(CommandContext<CommandSourceStack> ctx) throws CommandSyntaxException {
        ServerPlayer t = EntityArgument.getPlayer(ctx, "player");
        String what = com.mojang.brigadier.arguments.StringArgumentType.getString(ctx, "what");
        if (what.equals("clear")) {
            FORCE.remove(t.getUUID());
            ctx.getSource().sendSuccess(() -> Component.literal("Force cleared for " + t.getScoreboardName()), true);
            return 1;
        }
        if (!RARITIES.contains(what) && Skins.all().stream().noneMatch(s -> s.id().equals(what))) { ctx.getSource().sendFailure(Component.literal("Not a rarity or skin id: " + what)); return 0; }
        FORCE.put(t.getUUID(), new Force(what, ctx.getSource().getEntity() instanceof ServerPlayer sp ? sp.getUUID() : null));
        ctx.getSource().sendSuccess(() -> Component.literal("Next roll of " + t.getScoreboardName() + ": " + what), true);
        return 1;
    }

    @SubscribeEvent
    public static void onCommands(RegisterCommandsEvent e) { // merged into the /mcv of McvFog
        var players = Commands.argument("player", EntityArgument.player());
        LiteralArgumentBuilder<CommandSourceStack> cases = Commands.literal("cases")
                .then(Commands.literal("open").executes(ctx -> { open(ctx.getSource().getPlayerOrException()); return 1; })
                        .then(players.requires(s -> s.hasPermission(2)).executes(ctx -> open(ctx, null))
                                .then(caseArg("case").executes(ctx -> open(ctx, com.mojang.brigadier.arguments.StringArgumentType.getString(ctx, "case"))))))
                .then(Commands.literal("roll").requires(s -> s.hasPermission(2))
                        .then(Commands.argument("player", EntityArgument.player()).then(caseArg("case").executes(Cases::roll))))
                .then(Commands.literal("force").requires(s -> s.hasPermission(2))
                        .then(Commands.argument("player", EntityArgument.player())
                                .then(Commands.argument("what", com.mojang.brigadier.arguments.StringArgumentType.word())
                                        .suggests((c, b) -> {
                                            List<String> all = new ArrayList<>(RARITIES);
                                            all.add("clear");
                                            Skins.all().forEach(s -> all.add(s.id()));
                                            return suggest(all, b);
                                        }).executes(Cases::force))))
                .then(Commands.literal("test").requires(s -> s.hasPermission(2)).executes(ctx -> {
                    ServerPlayer p = ctx.getSource().getPlayerOrException();
                    Gold.set(p, Gold.get(p) + 500);
                    open(p);
                    return 1;
                }));
        e.getDispatcher().register(Commands.literal("mcv").then(cases));
    }

    @SubscribeEvent
    public static void onLeave2(PlayerEvent.PlayerLoggedOutEvent e) { FORCE.remove(e.getEntity().getUUID()); }

    private Cases() {}
}
