package mcv.mcvfog.actor;

import com.mojang.authlib.GameProfile;
import com.mojang.blaze3d.vertex.DefaultVertexFormat;
import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.blaze3d.vertex.VertexConsumer;
import com.mojang.blaze3d.vertex.VertexFormat;
import com.mojang.math.Axis;
import mcv.mcvfog.Kit;
import net.minecraft.Util;
import net.minecraft.client.Minecraft;
import net.minecraft.core.BlockPos;
import net.minecraft.client.model.HumanoidModel;
import net.minecraft.client.model.geom.ModelPart;
import net.minecraft.client.multiplayer.PlayerInfo;
import net.minecraft.client.renderer.MultiBufferSource;
import net.minecraft.client.renderer.RenderStateShard;
import net.minecraft.client.renderer.RenderType;
import net.minecraft.client.renderer.entity.EntityRendererProvider;
import net.minecraft.client.resources.DefaultPlayerSkin;
import net.minecraft.client.resources.PlayerSkin;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.util.Mth;
import net.minecraft.world.entity.EquipmentSlot;
import net.minecraft.world.item.ItemDisplayContext;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.phys.Vec3;
import net.neoforged.bus.api.IEventBus;
import net.neoforged.neoforge.client.event.EntityRenderersEvent;
import software.bernie.geckolib.animation.AnimationState;
import software.bernie.geckolib.cache.object.BakedGeoModel;
import software.bernie.geckolib.cache.object.GeoBone;
import software.bernie.geckolib.model.GeoModel;
import software.bernie.geckolib.renderer.GeoArmorRenderer;
import software.bernie.geckolib.renderer.GeoEntityRenderer;
import software.bernie.geckolib.renderer.layer.AutoGlowingGeoLayer;
import software.bernie.geckolib.renderer.layer.BlockAndItemGeoLayer;
import software.bernie.geckolib.renderer.layer.GeoRenderLayer;
import software.bernie.geckolib.renderer.layer.ItemArmorGeoLayer;
import software.bernie.geckolib.util.RenderUtil;

import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.Function;

/** Drawing of actors and vehicles. */
final class ActorsClient {
    static void init(IEventBus modBus) {
        modBus.addListener((EntityRenderersEvent.RegisterRenderers e) -> {
            e.registerEntityRenderer(Actors.ACTOR.get(), ActorRenderer::new);
            e.registerEntityRenderer(Actors.TRUCK.get(), VehicleRenderer::new);
            e.registerEntityRenderer(Actors.VAN.get(), VehicleRenderer::new);
            for (var t : List.of(Actors.TANK, Actors.TANK_WRECK, Actors.MLRS, Actors.MLRS_WRECK, Actors.CARGO, Actors.CARGO_WRECK, Actors.JET, Actors.AC130, Actors.PARACHUTE, Actors.CHINOOK,
                    Actors.RPG_ROCKET, Actors.JET_MISSILE, Actors.MLRS_ROCKET, Actors.FLARE, Actors.BULLET)) e.registerEntityRenderer(t.get(), VehicleRenderer::new);
        });
    }

    private static ResourceLocation id(String path) { return ResourceLocation.fromNamespaceAndPath("mcvfog", path); }

    // ---------------------------------------------------------------- actor

    /** Skin of the player: online players first, theirs is loaded already. A mirror shows who looks at it. */
    private static PlayerSkin skin(Actor a) {
        if (a.mirror() && Minecraft.getInstance().player != null) return Minecraft.getInstance().player.getSkin();
        GameProfile p = a.profile();
        if (p == null) return DefaultPlayerSkin.get(new UUID(0, 0));
        // film NPCs: a "textures" value "mcvfog:<path>" is a skin texture of this mod (PassSkins), classic arms
        String tex = p.getProperties().get("textures").stream().findFirst().map(com.mojang.authlib.properties.Property::value).orElse("");
        if (tex.startsWith("mcvfog:")) return new PlayerSkin(ResourceLocation.parse(tex), null, null, null, PlayerSkin.Model.WIDE, false);
        var net = Minecraft.getInstance().getConnection();
        PlayerInfo info = net == null ? null : net.getPlayerInfo(p.getId());
        return info != null ? info.getSkin() : Minecraft.getInstance().getSkinManager().getInsecureSkin(p);
    }

    private static final class ActorModel extends GeoModel<Actor> {
        private static final ResourceLocation GEO = id("geo/actor.geo.json"), ANIMATIONS = id("animations/actor.animation.json");
        /** Bones that exist twice, for normal and for slim arms. */
        private static final String[] ARMS = {"arm_right", "arm_left", "elbow_right", "elbow_left", "arm_right_lower", "arm_left_lower"};

        @Override
        public ResourceLocation getModelResource(Actor a) { return GEO; }

        @Override
        public ResourceLocation getTextureResource(Actor a) { return skin(a).texture(); }

        @Override
        public ResourceLocation getAnimationResource(Actor a) { return ANIMATIONS; }

        @Override
        public void setCustomAnimations(Actor a, long id, AnimationState<Actor> state) {
            boolean slim = skin(a).model() == PlayerSkin.Model.SLIM;
            for (String arm : ARMS) {
                getBone(arm + "_wide").ifPresent(b -> b.setHidden(slim));
                getBone(arm + "_slim").ifPresent(b -> b.setHidden(!slim));
            }
            // the joint turns half as far as the limb below it: no gap at the outer side
            half("arm_right_lower", "elbow_right");
            half("arm_left_lower", "elbow_left");
            half("leg_right_lower", "knee_right");
            half("leg_left_lower", "knee_left");
            float t = state.getPartialTick();
            getBone("look").ifPresent(b -> {
                b.setRotY(-Mth.DEG_TO_RAD * Mth.lerp(t, a.lookYawO, a.lookYaw));
                b.setRotX(-Mth.DEG_TO_RAD * Mth.lerp(t, a.lookPitchO, a.lookPitch));
            });
        }

        private void half(String limb, String joint) {
            GeoBone from = getBone(limb).orElse(null), to = getBone(joint).orElse(null);
            if (from == null || to == null) return;
            to.setRotX(from.getRotX() / 2);
            to.setRotY(from.getRotY() / 2);
            to.setRotZ(from.getRotZ() / 2);
        }
    }

    private static final class ActorRenderer extends GeoEntityRenderer<Actor> {
        ActorRenderer(EntityRendererProvider.Context c) {
            super(c, new ActorModel());
            withScale(0.9375F); // like every player
            addRenderLayer(new Armor(this));
            addRenderLayer(new Held(this));
        }

        @Override
        public RenderType getRenderType(Actor a, ResourceLocation texture, MultiBufferSource buffers, float partial) { return RenderType.entityTranslucent(texture); }

        @Override
        public boolean shouldShowName(Actor a) { return false; }

        @Override
        public void render(Actor a, float yaw, float partial, PoseStack pose, MultiBufferSource buffers, int light) {
            pose.pushPose();
            shadowRadius = 0.5F;
            if (a.getVehicle() instanceof Vehicle v) {
                shadowRadius = 0;
                if (v.seatAnchor(a.seat()) == Vehicle.HIDDEN) { // inside a tank or jet: not seen
                    pose.popPose();
                    return;
                }
                // hang it on the drawn vehicle instead of its own place: no jitter between the two, and it rolls with the body
                Vec3 off = v.getPosition(partial).subtract(a.getPosition(partial));
                pose.translate(off.x, off.y, off.z);
                pose.mulPose(Axis.YP.rotationDegrees(180 - Mth.rotLerp(partial, v.yRotO, v.getYRot())));
                pose.mulPose(v.sway);
                Vehicle.Anchor seat = v.seatAnchor(a.seat());
                pose.translate(-seat.left(), seat.up(), -seat.front());
                pose.mulPose(Axis.YP.rotationDegrees(-seat.yaw()));
            }
            super.render(a, yaw, partial, pose, buffers, light);
            pose.popPose();
        }

        @Override
        protected void applyRotations(Actor a, PoseStack pose, float age, float yaw, float partial, float scale) {
            if (!(a.getVehicle() instanceof Vehicle)) pose.mulPose(Axis.YP.rotationDegrees(180 - yaw));
        }
    }

    /**
     * Vest and helmet. The GeckoLib armor of the shop is drawn whole. Of vanilla armor only helmet and chest, its sleeves are one stiff piece
     * and would stick out of a bent elbow. Trousers and boots are left out for the same reason.
     */
    private static final class Armor extends ItemArmorGeoLayer<Actor> {
        private static final ModelPart NOTHING = new ModelPart(List.of(), Map.of());

        Armor(ActorRenderer r) { super(r); }

        @Override
        protected ItemStack getArmorItemForBone(GeoBone bone, Actor a) {
            ItemStack s = switch (bone.getName()) {
                case "armor_head" -> a.getItemBySlot(EquipmentSlot.HEAD);
                case "armor_body", "armor_arm_right", "armor_arm_left" -> a.getItemBySlot(EquipmentSlot.CHEST);
                default -> ItemStack.EMPTY;
            };
            return s.isEmpty() ? null : s;
        }

        @Override
        protected EquipmentSlot getEquipmentSlotForBone(GeoBone bone, ItemStack stack, Actor a) {
            return bone.getName().equals("armor_head") ? EquipmentSlot.HEAD : EquipmentSlot.CHEST;
        }

        @Override
        protected ModelPart getModelPartForBone(GeoBone bone, EquipmentSlot slot, ItemStack stack, Actor a, HumanoidModel<?> m) {
            return switch (bone.getName()) {
                case "armor_head" -> m.head;
                case "armor_body" -> m.body;
                default -> !(m instanceof GeoArmorRenderer<?>) ? NOTHING : bone.getName().equals("armor_arm_right") ? m.rightArm : m.leftArm;
            };
        }
    }

    /** Items in the hands, drawn like on a player, and the pistol at the thigh: muzzle down, the bone goes with the leg. */
    private static final class Held extends BlockAndItemGeoLayer<Actor> {
        private static ItemStack flare, binoculars;

        Held(ActorRenderer r) { super(r); }

        @Override
        protected ItemStack getStackForBone(GeoBone bone, Actor a) {
            ItemStack s = switch (bone.getName()) {
                case "hand_right" -> a.getItemBySlot(EquipmentSlot.MAINHAND);
                case "holster" -> a.holster();
                case "hand_left" -> a.getItemBySlot(EquipmentSlot.OFFHAND);
                default -> ItemStack.EMPTY;
            };
            if (s.isEmpty() || Kit.isPane(s)) return null;
            // vanilla stand-ins of the films get our prop models: a burning road flare, binoculars with the lenses forward (S3, F4)
            if (s.is(net.minecraft.world.item.Items.REDSTONE_TORCH)) return flare == null ? flare = Actor.prop(Actor.FLARE) : flare;
            if (s.is(net.minecraft.world.item.Items.SPYGLASS)) return binoculars == null ? binoculars = Actor.prop(Actor.BINOCULARS) : binoculars;
            return s;
        }

        @Override
        protected void renderStackForBone(PoseStack pose, GeoBone bone, ItemStack stack, Actor a, MultiBufferSource buffers, float partial, int light, int overlay) {
            boolean left = bone.getName().equals("hand_left");
            pose.mulPose(Axis.XP.rotationDegrees(-90)); // the same turn as in ItemInHandLayer
            // TaCZ's third-person muzzle flash needs to know whose gun it draws (PassGunsClient): the films' shots flash at the real muzzle
            mcv.mcvfog.PassGunsClient.held(a, () -> Minecraft.getInstance().getItemRenderer().renderStatic(a, stack,
                    left ? ItemDisplayContext.THIRD_PERSON_LEFT_HAND : ItemDisplayContext.THIRD_PERSON_RIGHT_HAND, left, pose, buffers, a.level(), light, overlay, a.getId()));
        }
    }

    // ---------------------------------------------------------------- vehicle

    private static final class VehicleModel extends GeoModel<Vehicle> {
        @Override
        public ResourceLocation getModelResource(Vehicle v) { return id("geo/" + v.kind.id + ".geo.json"); }

        @Override
        public ResourceLocation getTextureResource(Vehicle v) { return id("textures/entity/" + v.kind.id + ".png"); }

        @Override
        public ResourceLocation getAnimationResource(Vehicle v) { return id("animations/" + v.kind.id + ".animation.json"); }

        @Override
        public void setCustomAnimations(Vehicle v, long id, AnimationState<Vehicle> state) {
            float t = state.getPartialTick(), way = Mth.lerp(t, v.wayO, v.way), steer = -Mth.DEG_TO_RAD * Mth.lerp(t, v.steerO, v.steer);
            for (String w : new String[]{"fl", "fr", "ml", "mr", "rl", "rr"}) {
                getBone("wheel_" + w + "_spin").ifPresent(b -> b.setRotX(-way * 16 / b.getPivotY())); // pivot height = radius
                if (w.startsWith("f")) getBone("wheel_" + w).ifPresent(b -> b.setRotY(steer));
            }
            getBone("steering").ifPresent(b -> b.setRotZ(b.getInitialSnapshot().getRotZ() + steer * 2.5F));
            getBone("light_red").ifPresent(b -> b.setHidden(!v.lamp(true)));
            getBone("light_blue").ifPresent(b -> b.setHidden(!v.lamp(false)));

            PoseStack pose = new PoseStack();
            getBone("root").ifPresent(b -> RenderUtil.prepMatrixForBone(pose, b));
            getBone("body").ifPresent(b -> RenderUtil.prepMatrixForBone(pose, b));
            v.sway.set(pose.last().pose());
        }
    }

    private static final class VehicleRenderer extends GeoEntityRenderer<Vehicle> {
        /** Second pass: only the bones that begin with "glass", the first pass leaves them out. */
        private boolean glass;

        VehicleRenderer(EntityRendererProvider.Context c) {
            super(c, new VehicleModel());
            shadowRadius = 1.6F;
            addRenderLayer(new Glow(this));
            addRenderLayer(new Glass(this));
        }

        @Override
        public RenderType getRenderType(Vehicle v, ResourceLocation texture, MultiBufferSource buffers, float partial) { return RenderType.entityCutoutNoCull(texture); }

        /** GeckoLib turns only living entities. */
        @Override
        protected void applyRotations(Vehicle v, PoseStack pose, float age, float yaw, float partial, float scale) {
            pose.mulPose(Axis.YP.rotationDegrees(180 - Mth.rotLerp(partial, v.yRotO, v.getYRot())));
            pose.mulPose(Axis.XP.rotationDegrees(-Mth.lerp(partial, v.xRotO, v.getXRot()))); // nose down for a positive pitch
        }

        @Override
        public void render(Vehicle v, float yaw, float partial, PoseStack pose, MultiBufferSource buffers, int light) {
            shadowRadius = v.kind.projectile() ? 0 : 1.6F;
            super.render(v, yaw, partial, pose, buffers, light);
        }

        /**
         * Light of the block the wheels stand in as well: the probe at the eye height (2.55 up) lies in the rock of a low corridor or under a roof
         * edge and would be 0, then the whole vehicle is black.
         */
        @Override
        protected int getBlockLightLevel(Vehicle v, BlockPos pos) { return Math.max(super.getBlockLightLevel(v, pos), super.getBlockLightLevel(v, v.blockPosition())); }

        @Override
        protected int getSkyLightLevel(Vehicle v, BlockPos pos) { return Math.max(super.getSkyLightLevel(v, pos), super.getSkyLightLevel(v, v.blockPosition())); }

        @Override
        public void renderCubesOfBone(PoseStack pose, GeoBone bone, VertexConsumer buffer, int light, int overlay, int colour) {
            if (bone.getName().startsWith("glass") == glass) super.renderCubesOfBone(pose, bone, buffer, light, overlay, colour);
        }
    }

    /**
     * Glowing parts, only for models with a _glowmask.png. Without one GeckoLib's layer binds an empty texture and paints the whole model
     * black over the lit one (the black tank, MLRS, cargo truck, AC-130 and parachute).
     */
    private static final class Glow extends AutoGlowingGeoLayer<Vehicle> {
        private static final Map<ResourceLocation, Boolean> HAS = new java.util.concurrent.ConcurrentHashMap<>();

        Glow(VehicleRenderer r) { super(r); }

        @Override
        public void render(PoseStack pose, Vehicle v, BakedGeoModel model, RenderType type, MultiBufferSource buffers, VertexConsumer buffer, float partial, int light, int overlay) {
            ResourceLocation t = getTextureResource(v);
            if (HAS.computeIfAbsent(t, k -> Minecraft.getInstance().getResourceManager().getResource(k.withPath(k.getPath().replace(".png", "_glowmask.png"))).isPresent()))
                super.render(pose, v, model, type, buffers, buffer, partial, light, overlay);
        }
    }

    private static final class Glass extends GeoRenderLayer<Vehicle> {
        private static final Function<ResourceLocation, RenderType> TYPE = Util.memoize(GlassType::of);
        private final VehicleRenderer renderer;

        Glass(VehicleRenderer r) {
            super(r);
            renderer = r;
        }

        @Override
        public void render(PoseStack pose, Vehicle v, BakedGeoModel model, RenderType type, MultiBufferSource buffers, VertexConsumer buffer, float partial, int light, int overlay) {
            RenderType glass = TYPE.apply(getTextureResource(v));
            renderer.glass = true;
            renderer.reRender(model, pose, buffers, v, glass, buffers.getBuffer(glass), partial, light, overlay, -1);
            renderer.glass = false;
        }
    }

    /** Like entityTranslucent, but without depth: the actors behind a pane are drawn even when their turn comes later. */
    private static final class GlassType extends RenderStateShard {
        private GlassType() { super("", () -> {}, () -> {}); }

        static RenderType of(ResourceLocation texture) {
            return RenderType.create("mcvfog_glass", DefaultVertexFormat.NEW_ENTITY, VertexFormat.Mode.QUADS, 1536, true, true, RenderType.CompositeState.builder()
                    .setShaderState(RENDERTYPE_ENTITY_TRANSLUCENT_SHADER).setTextureState(new TextureStateShard(texture, false, false))
                    .setTransparencyState(TRANSLUCENT_TRANSPARENCY).setCullState(NO_CULL).setLightmapState(LIGHTMAP).setOverlayState(OVERLAY)
                    .setWriteMaskState(COLOR_WRITE).createCompositeState(false));
        }
    }

    private ActorsClient() {}
}
