package mcv.mcvfog;

import net.minecraft.ChatFormatting;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerPlayer;
import net.neoforged.bus.api.EventPriority;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.neoforge.event.ServerChatEvent;

import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Consumer;

/** Asks a player for a value: the next chat line within 30 s is the answer, nobody else sees it. */
@EventBusSubscriber(modid = McvFog.MODID)
final class Ask {
    private record Open(Consumer<String> then, int until) {}

    private static final Map<UUID, Open> OPEN = new ConcurrentHashMap<>();

    static void start(ServerPlayer p, String what, String example, Consumer<String> then) {
        OPEN.put(p.getUUID(), new Open(then, p.server.getTickCount() + 600));
        p.sendSystemMessage(Component.literal("[MCV] ").withStyle(ChatFormatting.GOLD).append(Component.literal(what + ".\n").withStyle(ChatFormatting.YELLOW))
                .append(Component.literal("Type it in the chat: " + example + ". To stop: cancel").withStyle(ChatFormatting.GREEN)));
    }

    @SubscribeEvent(priority = EventPriority.HIGHEST)
    public static void onChat(ServerChatEvent e) {
        ServerPlayer p = e.getPlayer();
        Open open = OPEN.remove(p.getUUID());
        if (open == null || p.server.getTickCount() > open.until) return;
        e.setCanceled(true);
        String text = e.getRawText().trim().toLowerCase(Locale.ROOT);
        if (!text.equals("cancel")) p.server.execute(() -> { if (!p.hasDisconnected()) open.then.accept(text); });
    }

    /** "1:30", "90s", "2m", "2.5"; a number alone is in this unit (ticks). */
    static long ticks(String text, int unit) {
        String s = text.replace(" ", "").replace(',', '.');
        int colon = s.indexOf(':');
        if (colon >= 0) return (Long.parseLong(s.substring(0, colon)) * 60 + Long.parseLong(s.substring(colon + 1))) * 20;
        String digits = s.replaceAll("[a-z]+$", "");
        String end = s.substring(digits.length());
        return Math.round(Double.parseDouble(digits) * (end.startsWith("m") ? 1200 : end.startsWith("s") ? 20 : unit));
    }

    /** "$1,500", "150%", "1500". */
    static long number(String text) { return Long.parseLong(text.replaceAll("[$%,. ]", "")); }

    private Ask() {}
}
