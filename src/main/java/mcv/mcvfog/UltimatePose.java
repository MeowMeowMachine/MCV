package mcv.mcvfog;

import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.math.Axis;
import net.minecraft.Util;
import net.minecraft.client.Minecraft;
import net.minecraft.client.model.EntityModel;
import net.minecraft.client.model.HumanoidModel;
import net.minecraft.client.model.PlayerModel;
import net.minecraft.client.model.geom.ModelPart;
import net.minecraft.client.player.AbstractClientPlayer;
import net.minecraft.client.renderer.MultiBufferSource;
import net.minecraft.client.renderer.RenderType;
import net.minecraft.client.renderer.entity.player.PlayerRenderer;
import net.minecraft.client.renderer.entity.RenderLayerParent;
import net.minecraft.client.renderer.entity.layers.RenderLayer;
import net.minecraft.client.renderer.texture.OverlayTexture;
import net.minecraft.client.resources.model.BakedModel;
import net.minecraft.client.resources.model.ModelResourceLocation;
import net.minecraft.client.resources.sounds.EntityBoundSoundInstance;
import net.minecraft.client.resources.sounds.SoundInstance;
import net.minecraft.sounds.SoundSource;
import net.minecraft.util.Mth;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.player.PlayerModelPart;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemDisplayContext;
import net.minecraft.world.item.ItemStack;
import net.neoforged.api.distmarker.Dist;
import net.neoforged.bus.api.EventPriority;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.neoforge.client.event.ClientTickEvent;
import net.neoforged.neoforge.client.event.EntityRenderersEvent;
import net.neoforged.neoforge.client.event.InputEvent;
import net.neoforged.neoforge.client.event.ModelEvent;
import net.neoforged.neoforge.client.event.RenderHandEvent;
import org.joml.Vector3f;

import java.util.HashMap;
import java.util.Map;
import java.util.function.Supplier;

/**
 * Casting an ultimate: arms of the player (UltimatePoseMixin, after every other mod) and what is in the hands. Nothing of it is in the
 * inventory, so nothing can be dropped or kept. The real item is hidden meanwhile (PaneInHandMixin).
 *
 * One table (hold) says per ultimate and arm where the hand is and how the thing in it is turned. The arm of the others is aimed at that
 * point and the thing is drawn where the hand really is, so both always fit. Turns of a thing are meant as its holder sees it: x to the
 * right, y up, z towards him; the front of a device looks at him (tools/ult_props.py).
 */
@EventBusSubscriber(modid = McvFog.MODID, value = Dist.CLIENT)
public final class UltimatePose {
    /** The shock after the cast of Revive, ticks. */
    private static final int SHOCK = 8;
    /** Ticks to come into the pose and to leave it. */
    private static final float IN = 5, OUT = 5;
    /** The rising tone of Revive is this long before its loudest moment, ticks (mob/warden/sonic_charge: 1.45 s). */
    private static final int RISE = 29;
    private static final String[] CUES = {"ult_cast_artillery", "ult_cast_revive", "ult_cast_sabotage", "ult_cast_lockdown", "ult_cast_ee1d"};

    /** Something a hand holds. grip: the point of the model (0 to 16) that sits in the hand. */
    private static final class Prop {
        final ModelResourceLocation alone;
        final Supplier<Item> item;
        final float gx, gy, gz;
        private ItemStack stack;

        Prop(String alone, Supplier<Item> item, float gx, float gy, float gz) {
            this.alone = alone == null ? null : ModelResourceLocation.standalone(McvFog.id("item/" + alone));
            this.item = item;
            this.gx = gx;
            this.gy = gy;
            this.gz = gz;
        }

        ItemStack stack() { return stack == null ? stack = new ItemStack(item.get()) : stack; }

        BakedModel model() {
            Minecraft mc = Minecraft.getInstance();
            return alone != null ? mc.getModelManager().getModel(alone) : mc.getItemRenderer().getItemModelShaper().getItemModel(item.get());
        }
    }

    // grips as in tools/ult_props.py
    private static final Prop PADDLE = new Prop("defib_paddle", UltimateItems.DEFIBRILLATOR, 8, 8, 10.8F), CARD = new Prop("key_card", UltimateItems.LOCKDOWN_KEY, 8, 10.5F, 8),
            MAP = new Prop("field_map", UltimateItems.FIELD_RADIO, 8, 4.5F, 8), RADIO = new Prop(null, UltimateItems.FIELD_RADIO, 8, 7, 8),
            JAMMER = new Prop(null, UltimateItems.JAMMER, 8, 5.5F, 8), TERMINAL = new Prop(null, UltimateItems.LOCKDOWN_KEY, 8, 6.5F, 8),
            SCANNER = new Prop(null, UltimateItems.SCANNER, 8, 4.5F, 8.5F);
    /** From the grip of a paddle to its plate, in model units. */
    private static final float PLATE = 10.8F - 3;
    private static final float PADDLE_3 = 0.55F, PADDLE_1 = 0.4F;

    private static final class Cast {
        final int kind, ticks;
        final long since = Util.getMillis();
        /** Age at which it was called off, or -1. */
        double cut = -1;
        SoundInstance sound;
        boolean sounded;

        Cast(int kind, int ticks) {
            this.kind = kind;
            this.ticks = ticks;
        }

        double age() { return (Util.getMillis() - since) / 50.0; }

        double end() { return cut >= 0 ? cut : ticks + (kind == Ultimate.REVIVE ? SHOCK : 0); }

        /** The hands are busy. */
        boolean busy() { return age() < end(); }

        /** Also the way out of the pose is done. */
        boolean over() { return age() >= end() + OUT; }

        /** 0 to 1: how much of the pose shows. */
        float weight() { return smooth((float) age() / IN) * (1 - smooth((float) (age() - end()) / OUT)); }

        /** Age inside the cast: stands still when it was called off. */
        float t() { return (float) Math.min(age(), end()); }

        /** -1 to 1, rubbing the paddles: three times a second, five at the end. */
        float rub() {
            float s = Math.min(t(), ticks) / 20F;
            return Mth.sin((3 * s + s * s * 20 / Math.max(1, ticks)) * Mth.TWO_PI);
        }

        /** 0 to 1 in the last ticks of the charge: the paddles part and go up. */
        float lift() { return smooth((t() - (ticks - 5)) / 4F); }

        /** 0 to 1: the paddles come down. */
        float slam() { return smooth((t() - ticks + 1) / 2F); }
    }

    private static final Map<Integer, Cast> CASTS = new HashMap<>(); // entity id

    private static float smooth(float v) {
        v = Mth.clamp(v, 0, 1);
        return v * v * (3 - 2 * v);
    }

    static void set(Ultimate.Pose3 p) {
        Cast old = CASTS.get(p.entity());
        if (p.ticks() == 0) {
            if (old != null && old.busy()) {
                old.cut = old.age();
                hush(old);
            }
            return;
        }
        if (old != null) hush(old);
        CASTS.put(p.entity(), new Cast(p.kind(), p.ticks()));
    }

    static void forget() {
        CASTS.values().forEach(UltimatePose::hush);
        CASTS.clear();
    }

    private static Cast of(Entity e) {
        Cast c = e == null || CASTS.isEmpty() ? null : CASTS.get(e.getId());
        return c == null || c.over() ? null : c;
    }

    /** Hands are busy. Who was just revived only shakes, the hands are free. */
    public static boolean casting(Entity e) {
        Cast c = of(e);
        return c != null && c.busy() && c.kind != Ultimate.REVIVED;
    }

    // ---------------------------------------------------------------- what the hands do

    /** One hand at one moment. */
    private static final class Hold {
        Prop prop;
        /** Others: where the hand is, in pixels of the player model (x: his right is negative, y: down, shoulder 2, eyes -4). The depth follows from the length of the arm. */
        float tx, ty;
        /** Others: the thing is this far in front of the hand (negative) or behind it, pixels. */
        float dz;
        /** Own eyes: where the thing is. */
        float fx, fy, fz;
        float yaw, pitch, roll, size3 = 0.55F, size1 = 0.45F;
        /** Own eyes: another yaw than the others see (the sweep looks stronger from outside). */
        float yaw1 = Float.NaN;

        Hold at(float tx, float ty) {
            this.tx = tx;
            this.ty = ty;
            return this;
        }

        Hold eyes(float fx, float fy, float fz) {
            this.fx = fx;
            this.fy = fy;
            this.fz = fz;
            return this;
        }

        Hold turn(float yaw, float pitch, float roll) {
            this.yaw = yaw;
            this.pitch = pitch;
            this.roll = roll;
            return this;
        }

        Hold with(Prop prop, float size3, float size1) {
            this.prop = prop;
            this.size3 = size3;
            this.size1 = size1;
            return this;
        }
    }

    /** Null: this arm stays as it is. */
    private static Hold hold(Cast c, boolean right) {
        float t = c.t(), f = right ? 1 : -1;
        Hold h = new Hold();
        switch (c.kind) {
            case Ultimate.ARTILLERY -> { // radio at the head, the map in the other hand
                float talk = Mth.sin(t * 0.5F);
                if (right) h.with(RADIO, 0.55F, 0.5F).at(-5.5F, -6.5F + 0.25F * talk).turn(-50, 10, 8).eyes(0.42F, -0.2F + 0.008F * talk, -0.6F);
                else h.with(MAP, 0.6F, 0.55F).at(4, 7 + 0.2F * Mth.sin(t * 0.23F)).turn(-8, -55, 0).eyes(-0.3F, -0.36F, -0.72F);
            }
            case Ultimate.REVIVE -> { // plates on each other and rubbing, then apart, up and down on the chest
                float rub = c.rub() * (1 - c.lift()), lift = c.lift(), slam = c.slam();
                float touch3 = PLATE * PADDLE_3, touch1 = PLATE / 16 * PADDLE_1; // hand to the middle: the plates are in one plane
                h.with(PADDLE, PADDLE_3, PADDLE_1)
                        .at(-f * Mth.lerp(lift, touch3, 3.6F), 5 - f * 1.6F * rub - 3.5F * lift + 7 * slam)
                        .turn(f * 90 * (1 - lift), -25 * slam, 0)
                        .eyes(f * Mth.lerp(lift, touch1, 0.25F), -0.3F - f * 0.05F * rub + 0.1F * lift - 0.16F * slam, -0.72F - 0.28F * slam);
                h.dz = -2 * slam;
            }
            case Ultimate.SABOTAGE -> { // the jammer in the left hand, the right one types and then holds the red button
                float press = smooth((t - (c.ticks - 5)) / 3F), tap = Mth.sin(t * 2.4F) * (1 - press);
                if (right) h.at(-0.8F + 1.2F * press, 5.4F + 0.7F * tap + 0.5F * press).eyes(0.1F - 0.03F * press, -0.36F + 0.025F * tap, -0.6F - 0.03F * press);
                else h.with(JAMMER, 0.5F, 0.45F).at(2.6F, 5.5F).turn(0, -25, 0).eyes(-0.13F, -0.3F, -0.7F);
            }
            case Ultimate.LOCKDOWN -> { // the terminal in the left hand, the card goes down through its slot once a second
                float q = t % 20, up = smooth(q / 5F) - smooth((q - 8) / 4F);
                if (right) {
                    // the slot is on the right side of the terminal and open to the right: the card stands in it with its left edge
                    h.with(CARD, 0.55F, 0.5F).at(-0.2F, 6.8F - 3.8F * up).eyes(0.06F, -0.36F + 0.24F * up, -0.7F);
                    h.dz = -0.6F;
                } else h.with(TERMINAL, 0.55F, 0.5F).at(3.5F, 7).turn(0, 0, 0).eyes(-0.14F, -0.3F, -0.7F);
            }
            case Ultimate.EE1D -> { // the scanner high, swept from side to side
                if (!right) return null;
                float sweep = Mth.sin(t * 0.32F);
                h.with(SCANNER, 0.6F, 0.5F).at(-5 + 3.2F * sweep, -7).turn(28 * sweep, -12, 0).eyes(0.27F - 0.12F * sweep, -0.16F, -0.62F);
                h.yaw1 = 20 * sweep;
            }
            default -> { return null; }
        }
        return h;
    }

    /** How far the head looks down, or NaN. */
    private static float look(int kind) {
        return switch (kind) {
            case Ultimate.REVIVE -> 0.35F;
            case Ultimate.SABOTAGE, Ultimate.LOCKDOWN -> 0.4F;
            case Ultimate.ARTILLERY -> 0.15F;
            default -> Float.NaN;
        };
    }

    // ---------------------------------------------------------------- seen by the others

    /** The point of an arm where ItemInHandLayer puts an item, from the shoulder, pixels. */
    private static Vector3f palm(boolean right) { return new Vector3f(right ? -1 : 1, 10, -2); }

    /** Where the hand of this arm is right now, pixels of the model. */
    private static Vector3f hand(ModelPart arm, boolean right) {
        return palm(right).rotateX(arm.xRot).rotateY(arm.yRot).rotateZ(arm.zRot).add(arm.x, arm.y, arm.z);
    }

    private static float towards(float from, float to, float w) { return from + w * Mth.wrapDegrees((to - from) * Mth.RAD_TO_DEG) * Mth.DEG_TO_RAD; }

    /** Turns the arm so that its hand is at tx, ty in front of the body (as far as the arm is long). w: 0 leaves it, 1 all the way. */
    private static void aim(ModelPart arm, boolean right, float tx, float ty, float w) {
        Vector3f h = palm(right);
        double reach = Math.hypot(h.y, h.z), a = Mth.clamp(ty - arm.y, -reach * 0.999, reach * 0.999);
        double x = -Math.acos(a / reach) - Math.atan2(h.z, h.y), b = -Math.sqrt(reach * reach - a * a);
        double flat = Math.hypot(h.x, b), dx = Mth.clamp(tx - arm.x, -flat * 0.999, flat * 0.999);
        double y = Math.atan2(dx, -Math.sqrt(flat * flat - dx * dx)) - Math.atan2(h.x, b);
        arm.xRot = towards(arm.xRot, (float) x, w);
        arm.yRot = towards(arm.yRot, (float) y, w);
        arm.zRot = towards(arm.zRot, 0, w);
    }

    /** After setupAnim. Negative xRot lifts an arm to the front. */
    public static void pose(Entity e, EntityModel<?> model) {
        Cast c = of(e);
        if (c == null || !(model instanceof HumanoidModel<?> m)) return;
        var r = m.rightArm;
        var l = m.leftArm;
        float w = c.weight();
        if (c.kind == Ultimate.REVIVED) { // the shock goes through the body
            float t = (float) c.age(), left = Math.max(0, 1 - t / c.ticks) * w, shake = left * Mth.sin(t * 2.6F);
            r.xRot = towards(r.xRot, -0.5F + 0.25F * shake, left);
            l.xRot = towards(l.xRot, -0.5F - 0.25F * shake, left);
            r.zRot = towards(r.zRot, 0.9F, left);
            l.zRot = towards(l.zRot, -0.9F, left);
            m.head.xRot = towards(m.head.xRot, -0.6F + 0.1F * shake, left);
        } else {
            for (int i = 0; i < 2; i++) {
                Hold h = hold(c, i == 0);
                if (h != null) aim(i == 0 ? r : l, i == 0, h.tx, h.ty, w);
            }
            float look = look(c.kind);
            if (look > m.head.xRot) m.head.xRot = Mth.lerp(w, m.head.xRot, look);
        }
        m.hat.copyFrom(m.head);
        if (m instanceof PlayerModel<?> p) {
            p.rightSleeve.copyFrom(r);
            p.leftSleeve.copyFrom(l);
        }
    }

    private static final class Hands extends RenderLayer<AbstractClientPlayer, PlayerModel<AbstractClientPlayer>> {
        Hands(RenderLayerParent<AbstractClientPlayer, PlayerModel<AbstractClientPlayer>> of) { super(of); }

        @Override public void render(PoseStack pose, MultiBufferSource buffers, int light, AbstractClientPlayer p, float a, float b, float part, float c, float d, float e) {
            Cast cast = of(p);
            if (cast == null || p.isInvisible()) return;
            float w = cast.weight();
            for (int i = 0; i < 2; i++) {
                Hold h = hold(cast, i == 0);
                if (h == null || h.prop == null) continue;
                Vector3f at = hand(i == 0 ? getParentModel().rightArm : getParentModel().leftArm, i == 0);
                pose.pushPose();
                pose.translate(at.x / 16, at.y / 16, (at.z + h.dz * w) / 16);
                pose.mulPose(Axis.ZP.rotationDegrees(180)); // the model is drawn upside down: now x is his right, y up, z towards him
                draw(pose, buffers, light, h, h.yaw, h.size3 * w);
                pose.popPose();
            }
        }
    }

    private static void draw(PoseStack pose, MultiBufferSource buffers, int light, Hold h, float yaw, float size) {
        if (size < 0.01F) return;
        pose.mulPose(Axis.YP.rotationDegrees(yaw));
        pose.mulPose(Axis.XP.rotationDegrees(h.pitch));
        pose.mulPose(Axis.ZP.rotationDegrees(h.roll));
        pose.scale(size, size, size);
        pose.translate(0.5F - h.prop.gx / 16, 0.5F - h.prop.gy / 16, 0.5F - h.prop.gz / 16); // render takes the half block away again
        Minecraft.getInstance().getItemRenderer().render(h.prop.stack(), ItemDisplayContext.NONE, false, pose, buffers, light, OverlayTexture.NO_OVERLAY, h.prop.model());
    }

    // ---------------------------------------------------------------- own eyes

    @SubscribeEvent(priority = EventPriority.HIGHEST)
    public static void onHand(RenderHandEvent e) {
        var p = Minecraft.getInstance().player;
        Cast c = of(p);
        if (c == null || c.kind == Ultimate.REVIVED || e.isCanceled()) return;
        e.setCanceled(true);
        if (e.getHand() != InteractionHand.MAIN_HAND) return;
        PoseStack pose = e.getPoseStack();
        float w = c.weight(), down = (1 - w) * -0.6F; // comes up from below and goes back there
        for (int i = 0; i < 2; i++) {
            boolean right = i == 0;
            Hold h = hold(c, right);
            if (h == null) continue;
            float f = right ? 1 : -1;
            pose.pushPose();
            pose.translate(h.fx, h.fy + down, h.fz);
            if (h.prop != null) {
                pose.pushPose();
                draw(pose, e.getMultiBufferSource(), e.getPackedLight(), h, Float.isNaN(h.yaw1) ? h.yaw : h.yaw1, h.size1);
                pose.popPose();
            }
            // ItemInHandRenderer.renderPlayerArm at rest, its hand a bit below the thing
            pose.translate(f * 0.12F, -0.2F, 0.05F);
            pose.mulPose(Axis.YP.rotationDegrees(f * 45));
            pose.translate(f * -1, 3.6F, 3.5F);
            pose.mulPose(Axis.ZP.rotationDegrees(f * 120));
            pose.mulPose(Axis.XP.rotationDegrees(200));
            pose.mulPose(Axis.YP.rotationDegrees(f * -135));
            pose.translate(f * 5.6F, 0, 0);
            if (Minecraft.getInstance().getEntityRenderDispatcher().getRenderer(p) instanceof PlayerRenderer r) {
                // not renderRightHand: TaCZ bends the arm there as if it held the gun
                var m = r.getModel();
                var skin = p.getSkin().texture();
                var bare = right ? m.rightArm : m.leftArm;
                var sleeve = right ? m.rightSleeve : m.leftSleeve;
                bare.resetPose();
                bare.visible = true;
                sleeve.copyFrom(bare);
                sleeve.visible = p.isModelPartShown(right ? PlayerModelPart.RIGHT_SLEEVE : PlayerModelPart.LEFT_SLEEVE);
                bare.render(pose, e.getMultiBufferSource().getBuffer(RenderType.entitySolid(skin)), e.getPackedLight(), OverlayTexture.NO_OVERLAY);
                sleeve.render(pose, e.getMultiBufferSource().getBuffer(RenderType.entityTranslucent(skin)), e.getPackedLight(), OverlayTexture.NO_OVERLAY);
            }
            pose.popPose();
        }
    }

    /** No hit, no throw, no use. Guns: Ballistics. The knives of LrTactical have own keys and still hit. */
    @SubscribeEvent
    public static void onClick(InputEvent.InteractionKeyMappingTriggered e) {
        if (!casting(Minecraft.getInstance().player)) return;
        e.setCanceled(true);
        e.setSwingHand(false);
    }

    // ---------------------------------------------------------------- heard

    /** The sound of a cast comes from the caster, so the others hear where he is. A cue without an entry in sounds.json stays silent. */
    @SubscribeEvent
    public static void onTick(ClientTickEvent.Post e) {
        if (CASTS.isEmpty()) return;
        Minecraft mc = Minecraft.getInstance();
        CASTS.values().removeIf(Cast::over);
        if (mc.level == null) return;
        for (var entry : CASTS.entrySet()) {
            Cast c = entry.getValue();
            // a cue may be longer than the cast: only the tone of Revive rings out
            if (c.sound != null && !c.busy() && c.kind != Ultimate.REVIVE) hush(c);
            if (c.sounded || c.kind < 1 || c.kind > CUES.length || !c.busy()) continue;
            // Revive: the tone rises and is loudest when the paddles come down
            if (c.kind == Ultimate.REVIVE && c.age() < c.ticks - RISE) continue;
            c.sounded = true;
            Entity by = mc.level.getEntity(entry.getKey());
            if (by == null || mc.getSoundManager().getSoundEvent(McvFog.id(CUES[c.kind - 1])) == null) continue;
            c.sound = new EntityBoundSoundInstance(McvFog.sound(CUES[c.kind - 1]), SoundSource.PLAYERS, 1, 1, by, by.getId());
            mc.getSoundManager().play(c.sound);
        }
    }

    /** Called off or replaced: no more sound. A cast that ended well lets it ring out. */
    private static void hush(Cast c) {
        if (c.sound != null) Minecraft.getInstance().getSoundManager().stop(c.sound);
        c.sounded = true;
    }

    @EventBusSubscriber(modid = McvFog.MODID, value = Dist.CLIENT, bus = EventBusSubscriber.Bus.MOD)
    public static final class Setup {
        @SubscribeEvent
        public static void models(ModelEvent.RegisterAdditional e) {
            for (Prop p : new Prop[] {PADDLE, CARD, MAP}) e.register(p.alone);
        }

        @SubscribeEvent
        public static void layers(EntityRenderersEvent.AddLayers e) {
            for (var skin : e.getSkins()) if (e.getSkin(skin) instanceof PlayerRenderer r) r.addLayer(new Hands(r));
        }
    }

    private UltimatePose() {}
}
