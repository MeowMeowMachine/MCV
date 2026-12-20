package mcv.mcvfog;

import com.mojang.blaze3d.platform.InputConstants;
import com.mojang.blaze3d.platform.Lighting;
import com.mojang.logging.LogUtils;
import com.mojang.math.Axis;
import com.tacz.guns.api.TimelessAPI;
import net.minecraft.client.renderer.texture.OverlayTexture;
import net.minecraft.world.item.ItemDisplayContext;
import net.minecraft.client.KeyMapping;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.resources.sounds.SimpleSoundInstance;
import net.minecraft.core.component.DataComponents;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.sounds.SoundEvent;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.component.CustomData;
import net.neoforged.api.distmarker.Dist;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.neoforge.client.event.ClientPlayerNetworkEvent;
import net.neoforged.neoforge.client.event.ClientTickEvent;
import net.neoforged.neoforge.client.event.RegisterKeyMappingsEvent;
import net.neoforged.neoforge.network.PacketDistributor;
import org.lwjgl.glfw.GLFW;

import java.util.HashMap;
import java.util.List;
import java.util.Map;

/** Client side of the cases: payload handlers, the key J (skin bar), and the helpers the two screens share. */
@EventBusSubscriber(modid = McvFog.MODID, value = Dist.CLIENT)
public final class CasesClient {
    static final KeyMapping KEY = new KeyMapping("key.mcvfog.skins", InputConstants.Type.KEYSYM, GLFW.GLFW_KEY_J, "key.categories.mcvfog");
    static final List<String> RARITIES = List.of("blue", "purple", "pink", "red", "gold");
    private static final org.slf4j.Logger LOG = LogUtils.getLogger();
    private static final Map<String, ItemStack> STACKS = new HashMap<>();

    static void open(Cases.Open o) {
        Minecraft mc = Minecraft.getInstance();
        if (o.mode() == 1) mc.setScreen(new SkinScreen(o));
        else mc.setScreen(new CaseScreen(o));
    }

    static void state(Cases.State s) {
        if (Minecraft.getInstance().screen instanceof CaseScreen c) c.onState(s);
    }

    static void roll(Cases.Roll r) {
        if (Minecraft.getInstance().screen instanceof CaseScreen s) s.onRoll(r);
    }

    @SubscribeEvent
    public static void onTick(ClientTickEvent.Post e) {
        Minecraft mc = Minecraft.getInstance();
        while (KEY.consumeClick()) if (mc.screen == null && mc.player != null) PacketDistributor.sendToServer(new Cases.Req(1));
    }

    @SubscribeEvent
    public static void onLogout(ClientPlayerNetworkEvent.LoggingOut e) { STACKS.clear(); MISSING.clear(); BOUNDS.clear(); CASES.clear(); }

    @EventBusSubscriber(modid = McvFog.MODID, value = Dist.CLIENT)
    static final class Keys {
        @SubscribeEvent
        public static void register(RegisterKeyMappingsEvent e) { e.register(KEY); }
    }

    /** The default look of a gun, as a pseudo skin (never owned or sent: the screens build it). */
    static Cases.SkinInfo vanilla(String gun, String cat) { return new Cases.SkinInfo("vanilla:" + gun, gun, "", "default", "Default", "", cat); }

    static String typeName(String cat) {
        return switch (cat) {
            case "pistol" -> "Pistol";
            case "smg" -> "SMG";
            case "shotgun" -> "Shotgun";
            case "rifle" -> "Rifle";
            case "sniper" -> "Sniper";
            case "mg" -> "Machine Gun";
            case "knife" -> "Knife";
            default -> "";
        };
    }

    /** The big card of the unbox result and of the skin inspect view: the item turning, name in rarity colour, gun name. */
    static void drawInspect(GuiGraphics g, net.minecraft.client.gui.Font font, int width, int height, Cases.SkinInfo s) {
        int cx = width / 2, col = 0xFF000000 | Cases.rgb(s.rarity());
        int left = 10, top = 10, right = width - 10, bottom = height - 58, pw = right - left, ph = bottom - top;
        g.fill(left, top, right, bottom, 0xFF1c1c26);
        int gcy = top + (ph - 62) / 2, rad = (int) Math.min(pw * 0.4f, ph * 0.45f); // soft glow behind the model: three discs
        for (int k = 0; k < 3; k++) {
            int r = rad * (3 - k) / 3, alpha = 0x16;
            for (int dy = -r; dy <= r; dy++) {
                int half = (int) Math.sqrt((double) r * r - (double) dy * dy);
                g.fill(cx - half, gcy + dy, cx + half, gcy + dy + 1, (alpha << 24) | (col & 0xFFFFFF));
            }
        }
        g.fillGradient(left, top + ph / 2, right, bottom - 4, 0x00000000, (col & 0xFFFFFF) | 0x60000000);
        g.fill(left, bottom - 4, right, bottom, col);
        g.fill(left, top, right, top + 3, col);
        if (s.hidden()) g.drawCenteredString(font, "★ Rare Special Item", cx, top + 10, col);
        view(g, stack(s), cx, gcy, Math.min(pw * 0.8f, (ph - 66) * 1.35f), left, top, right, bottom - 62); // model above the name zone: width and height both fit
        var pose = g.pose();
        pose.pushPose();
        pose.translate(cx, bottom - 56, 0);
        pose.scale(2, 2, 1);
        g.drawCenteredString(font, s.name(), 0, 0, col);
        pose.popPose();
        String type = typeName(s.cat());
        if (!type.isEmpty()) g.drawCenteredString(font, type, cx, bottom - 36, 0xE0E0E0); // under the name
        g.drawCenteredString(font, Cases.gunName(s.gun()), cx, bottom - 24, 0xAAAAAA);
        g.drawString(font, "Drag: turn   Wheel: zoom   R: reset", left + 6, top + 6, 0x777777);
    }

    static int rank(String rarity) { return Math.max(0, RARITIES.indexOf(rarity)); }

    private static final java.util.Set<String> MISSING = new java.util.HashSet<>();

    /**
     * The item of a skin: a TaCZ gun with GunId + GunDisplayId (the plain gun when TaCZ does not know the display id: logged once), or for the knife
     * an lrtactical:melee with MeleeWeaponId = the display of the skin (the way Kit builds it).
     */
    static ItemStack stack(Cases.SkinInfo s) {
        return STACKS.computeIfAbsent(s.id(), k -> {
            CompoundTag d = new CompoundTag();
            ItemStack st;
            boolean plain = s.id().startsWith("vanilla:"); // the default look of a gun
            if (s.gun().equals(Skins.KNIFE_GUN)) {
                d.putString("MeleeWeaponId", plain ? Skins.DAGGER : s.display());
                st = new ItemStack(BuiltInRegistries.ITEM.get(ResourceLocation.parse("lrtactical:melee")));
            } else {
                d.putString("GunId", s.gun());
                boolean known = !plain && TimelessAPI.getGunDisplay(ResourceLocation.parse(s.display()), ResourceLocation.parse(s.gun())).isPresent();
                if (known) d.putString("GunDisplayId", s.display());
                else if (MISSING.add(s.display())) LOG.warn("mcvfog skins: TaCZ does not know display {} (gun {}), showing the plain gun", s.display(), s.gun());
                d.putString("GunFireMode", "SEMI");
                d.putBoolean("HasBulletInBarrel", true);
                d.putBoolean("AttachmentLock", true);
                st = new ItemStack(BuiltInRegistries.ITEM.get(ResourceLocation.parse("tacz:modern_kinetic_gun")));
            }
            st.set(DataComponents.CUSTOM_DATA, CustomData.of(d));
            return st;
        });
    }

    static void play(SoundEvent sound, float pitch) {
        Minecraft.getInstance().getSoundManager().play(SimpleSoundInstance.forUI(sound, pitch, 0.7f));
    }

    // ---------------------------------------------------------------- 3D items, fitted

    private static final Map<ItemStack, float[]> BOUNDS = new java.util.IdentityHashMap<>();
    private static Map<String, float[]> TABLE; // gun id -> {minX, minY, minZ, maxX, maxY, maxZ} in Bedrock model pixels (16 = 1 block), from the geo files
    private static final float FALLBACK_EXT = 2.5f;
    /** Turn of a gun for the side view (TaCZ draws FIXED side on); 0 or 180 swaps which way the muzzle points. One knob. */
    private static final float BASE_YAW = 0f;
    /** Screen x = SIDE * model z (the muzzle, -z, goes to the right when -1). One knob with BASE_YAW. */
    private static final float SIDE = -1f;
    private static final java.util.Set<String> UNKNOWN = new java.util.HashSet<>();

    private static Map<String, float[]> table() {
        if (TABLE == null) {
            Map<String, float[]> t = new HashMap<>();
            try (var in = CasesClient.class.getResourceAsStream("/assets/mcvfog/skin_bounds.json")) {
                if (in != null) {
                    var o = com.google.gson.JsonParser.parseReader(new java.io.InputStreamReader(in, java.nio.charset.StandardCharsets.UTF_8)).getAsJsonObject();
                    for (var e : o.entrySet()) {
                        var a = e.getValue().getAsJsonArray();
                        float[] f = new float[6];
                        for (int i = 0; i < 6; i++) f[i] = a.get(i).getAsFloat();
                        t.put(e.getKey(), f);
                    }
                }
            } catch (Exception ex) {
                LOG.warn("mcvfog skins: skin_bounds.json unreadable: {}", ex.toString());
            }
            TABLE = t;
        }
        return TABLE;
    }

    /**
     * {centre x, centre y, extent in blocks, base yaw} of a model, never 0. A gun: length and height from the table of the geo bounds, times the
     * FIXED scale of its display (the model is drawn at px / 16 blocks times that scale). A knife: the karambit entry. Not in the table: a guess, logged once.
     * The position stays where TaCZ puts the model (the offsets of the Bedrock origin are not known), so only the size is fitted.
     */
    private static float[] bounds(ItemStack st, boolean orient) {
        return BOUNDS.computeIfAbsent(st, k -> {
            if (!orient) return new float[] {0, 0, 0.95f, 180f, 0}; // the case models: 14 x 10 x 8 of 16; turned so that the front (latches, emblem) faces the viewer and the lid opens toward him
            if (knife(st)) return new float[] {0, 0, 1f, 0f, 0}; // knives are drawn in GUI context: LR Tactical's slot icon, a unit square around the origin
            CompoundTag d = st.getOrDefault(DataComponents.CUSTOM_DATA, CustomData.EMPTY).copyTag();
            String id = d.getString("GunId");
            float[] b = table().get(id);
            if (b == null) {
                if (UNKNOWN.add(id)) LOG.warn("mcvfog skins: no model bounds for '{}', using a guess size", id);
                return new float[] {0, 0, FALLBACK_EXT, BASE_YAW, 0};
            }
            float fixed = 1f;
            float[] sh = null; // centre of the bounds in the item frame, found with TaCZ's own FIXED transform
            if (!d.contains("MeleeWeaponId")) {
                try {
                    String disp = d.getString("GunDisplayId");
                    var inst = disp.isEmpty() ? TimelessAPI.getClientGunIndex(ResourceLocation.parse(id)).map(i -> (Object) i.getDefaultDisplay()).orElse(null)
                            : TimelessAPI.getGunDisplay(ResourceLocation.parse(disp), ResourceLocation.parse(id)).orElse(null);
                    if (inst instanceof com.tacz.guns.client.resource.GunDisplayInstance gi && gi.getTransform() != null && gi.getTransform().getScale() != null
                            && gi.getTransform().getScale().getFixed() != null) fixed = gi.getTransform().getScale().getFixed().x();
                    if (inst instanceof com.tacz.guns.client.resource.GunDisplayInstance gi && gi.getGunModel() != null) {
                        // chain: T(.5,2,.5) S(-1,-1,1) positioning node of the 'fixed' bone, scale about y=1.5; Bedrock point (x,y,z)px -> model (-x, 24-y, z)/16
                        com.mojang.blaze3d.vertex.PoseStack ps = new com.mojang.blaze3d.vertex.PoseStack();
                        com.tacz.guns.client.renderer.item.GunItemTransforms.apply(ItemDisplayContext.FIXED, gi.getTransform().getScale(), gi.getGunModel(), ps);
                        org.joml.Vector3f v = ps.last().pose().transformPosition(new org.joml.Vector3f(-(b[0] + b[3]) / 32f, (24f - (b[1] + b[4]) / 2f) / 16f, (b[2] + b[5]) / 32f));
                        sh = new float[] {v.x - 0.5f, v.y - 0.5f, v.z - 0.5f};
                        LOG.info("mcvfog skins: {} centre in item frame {} {} {}", id, sh[0], sh[1], sh[2]);
                    }
                } catch (RuntimeException | LinkageError ex) {
                    LOG.warn("mcvfog skins: no FIXED scale for {}: {}", id, ex.toString());
                }
            }
            float len = (b[5] - b[2]) / 16f * fixed, high = (b[4] - b[1]) / 16f * fixed;
            float ext = Math.max(len, high * 1.2f);
            float kk = fixed / 16f; // block per model pixel
            // the long axis (z) lies along the screen x: SIDE gives which way. The bounds centre goes to the middle of the box. Origin offsets of TaCZ are not known: SIDE / Y knobs.
            float e = ext > 0.05f ? ext : FALLBACK_EXT;
            if (sh != null) return new float[] {sh[0], sh[1], e, BASE_YAW, sh[2]};
            return new float[] {SIDE * (b[2] + b[5]) / 2f * kk, (b[1] + b[4]) / 2f * kk, e, BASE_YAW, 0};
        });
    }

    // view of the inspect screens (drag = turn, wheel = zoom, double click or R = reset)
    private static float vYaw, vPitch, vZoom = 1f;
    private static boolean vManual;
    private static long vClick;

    static void viewReset() { vYaw = 0; vPitch = 0; vZoom = 1f; vManual = false; }

    static void viewDrag(double dx, double dy) {
        vManual = true;
        vYaw += (float) dx * 0.7f;
        vPitch = Math.max(-70f, Math.min(70f, vPitch + (float) dy * 0.7f));
    }

    static void viewZoom(double dy) { vZoom = Math.max(0.5f, Math.min(3f, vZoom * (1f + (float) dy * 0.1f))); }

    /** True (and reset) on the second click within 300 ms. */
    static boolean viewDoubleClick() {
        long now = System.currentTimeMillis();
        boolean dbl = now - vClick < 300;
        vClick = now;
        if (dbl) viewReset();
        return dbl;
    }

    /** The model of an inspect view: dragged by the player, else a gentle +-25 degree swing. Clipped to the outer frame l,t,r,b only. */
    static void view(GuiGraphics g, ItemStack stack, int cx, int cy, float box, int l, int t, int r, int bt) {
        float yaw = vManual ? vYaw : 25f * (float) Math.sin(System.currentTimeMillis() % 6000L / 6000.0 * Math.PI * 2);
        draw(g, stack, null, bounds(stack, true), cx, cy, box, 0.8f, yaw, vPitch, vZoom, 0, l, t, r, bt);
    }

    /** Card and strip: the whole model in the side view, clipped to its own square. */
    static void render(GuiGraphics g, ItemStack stack, int cx, int cy, float box, float swing) {
        int c = (int) Math.ceil(box / 2);
        draw(g, stack, null, bounds(stack, true), cx, cy, box, 0.8f, swing, 0, 1f, 0, cx - c, cy - c, cx + c, cy + c);
    }

    private static void draw(GuiGraphics g, ItemStack stack, ItemStack lid, float[] b, int cx, int cy, float box, float fill, float yaw, float pitch, float zoom, float lidDeg,
                             int cl, int ct, int cr, int cb) {
        Minecraft mc = Minecraft.getInstance();
        float s = box * fill / b[2] * zoom;
        var pose = g.pose();
        var buf = g.bufferSource();
        g.flush(); // what is queued is drawn before the model
        g.enableScissor(cl, ct, cr, cb);
        pose.pushPose();
        pose.translate(cx, cy, 100);
        pose.scale(s, -s, s);
        if (pitch != 0) pose.mulPose(Axis.XP.rotationDegrees(pitch));
        pose.mulPose(Axis.YP.rotationDegrees(b[3] + yaw));
        pose.translate(-b[0], -b[1], -b[4]); // the middle of the bounds to the middle of the box
        // LR Tactical's melee renderer has no fitted FIXED frame (its geo origin is unknown, the knife fell outside the scissor box);
        // in GUI context it draws the skin's slot icon centred like in the inventory, with no tuning needed.
        boolean flat = knife(stack);
        if (flat) Lighting.setupForFlatItems(); else Lighting.setupFor3DItems();
        var r = mc.getItemRenderer();
        r.renderStatic(stack, flat ? ItemDisplayContext.GUI : ItemDisplayContext.FIXED, 0xF000F0, OverlayTexture.NO_OVERLAY, pose, buf, mc.level, 0);
        if (lid != null) {
            pose.pushPose();
            pose.translate(0, -3 / 16f, 3.5f / 16f); // hinge: back edge, y 5, z 11.5 of the model (centre 8,8,8)
            pose.mulPose(Axis.XP.rotationDegrees(lidDeg));
            pose.translate(0, 3 / 16f, -3.5f / 16f);
            r.renderStatic(lid, ItemDisplayContext.FIXED, 0xF000F0, OverlayTexture.NO_OVERLAY, pose, buf, mc.level, 0);
            pose.popPose();
        }
        buf.endBatch();
        Lighting.setupForFlatItems();
        pose.popPose();
        g.disableScissor();
    }

    private static ItemStack fitStack = ItemStack.EMPTY;

    /** The weapon case, closed or opening: lidDeg 0 = closed, up to ~110 = open. angle = turn around the up axis. The front faces the viewer, the lid opens toward him. */
    static void renderCase(GuiGraphics g, String caseId, int cx, int cy, float box, float angle, float lidDeg) {
        fitStack = caseStack(caseId, "");
        float[] b = bounds(fitStack, false);
        int c = (int) Math.ceil(box / 2) + (lidDeg > 0 ? (int) (box * 0.5f) : 0); // the open lid reaches above
        draw(g, lidDeg > 0 ? caseStack(caseId, "_base") : fitStack, lidDeg > 0 ? caseStack(caseId, "_lid") : null, b, cx, cy, box, 0.72f, angle, 0, 1f, lidDeg, cx - c, cy - c, cx + c, cy + c);
    }

    private static final Map<String, ItemStack> CASES = new HashMap<>();

    static ItemStack caseStack(String caseId, String part) { return CASES.computeIfAbsent(caseId + part, k -> CaseItems.stack(caseId, part)); }

    static void icon(GuiGraphics g, ItemStack stack, int cx, int cy, float box) { render(g, stack, cx, cy, box, 0); }

    private static boolean knife(ItemStack st) {
        return st.getOrDefault(DataComponents.CUSTOM_DATA, CustomData.EMPTY).copyTag().contains("MeleeWeaponId");
    }

    private CasesClient() {}
}
