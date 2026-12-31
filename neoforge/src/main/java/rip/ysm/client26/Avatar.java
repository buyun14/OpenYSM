package rip.ysm.client26;

import com.elfmcys.yesstevemodel.resource.pojo.RawYsmModel.RawAnimation;
import com.elfmcys.yesstevemodel.resource.pojo.RawYsmModel.RawBone;
import com.elfmcys.yesstevemodel.resource.pojo.RawYsmModel.RawBoneAnimation;
import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.blaze3d.vertex.VertexConsumer;
import com.mojang.math.Axis;
import net.minecraft.client.Minecraft;
import net.minecraft.client.model.geom.ModelPart;
import net.minecraft.client.model.player.PlayerModel;
import net.minecraft.client.renderer.SubmitNodeCollector;
import net.minecraft.client.renderer.entity.LivingEntityRenderer;
import net.minecraft.client.renderer.entity.layers.PlayerItemInHandLayer;
import net.minecraft.client.renderer.entity.state.AvatarRenderState;
import net.minecraft.client.renderer.item.ItemStackRenderState;
import net.minecraft.client.renderer.rendertype.RenderTypes;
import net.minecraft.client.renderer.texture.OverlayTexture;
import net.minecraft.resources.Identifier;
import net.minecraft.tags.TagKey;
import net.minecraft.util.LightCoordsUtil;
import net.minecraft.util.Mth;
import net.minecraft.world.entity.HumanoidArm;
import net.minecraft.world.entity.Pose;
import net.minecraft.world.item.ItemStack;
import net.neoforged.neoforge.client.event.RenderArmEvent;
import net.neoforged.neoforge.client.event.RenderHandEvent;
import net.neoforged.neoforge.client.event.RenderPlayerEvent;
import org.joml.Matrix4f;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.core.registries.Registries;
import net.minecraft.world.entity.EquipmentSlot;
import net.minecraft.world.item.ItemUseAnimation;
import net.minecraft.core.component.DataComponents;
import net.minecraft.client.player.AbstractClientPlayer;
import net.minecraft.network.chat.Component;
import net.neoforged.neoforge.client.event.RenderNameTagEvent;
import net.neoforged.neoforge.common.NeoForge;
import rip.ysm.sync26.ModelState;

final class Avatar {
    private static final int PART_LEFT = 1, PART_RIGHT = 2, PART_BACKGROUND = 3;
    private static final EquipmentSlot[] ARMOR_SLOTS = {
            EquipmentSlot.HEAD, EquipmentSlot.CHEST, EquipmentSlot.LEGS, EquipmentSlot.FEET
    };
    private static final String[] ARMOR_NAMES = {"head", "chest", "legs", "feet"};

    private final ModelPack pack;
    private final Animator animator;
    private final Identifier texture;
    private final boolean translucent;
    private final Matrix4f[] transforms, armTransforms;
    private final boolean[] visible, armVisible;
    private final boolean[] glow, armGlow;
    private final int[] armParts, mainArmParts;
    private final String[] names;
    private final boolean[] leftLocators, rightLocators;
    private final boolean hasLeftArm, hasRightArm, hasBackground;
    private final int fallbackLeftArm, fallbackRightArm;
    private boolean hasHandLocators;
    private float crouchDrop;
    private int lastUpdate = -1;
    private int groundTick = -1;
    private boolean supported;

    Avatar(ModelPack pack, Identifier texture) {
        this(pack, texture, false);
    }

    Avatar(ModelPack pack, Identifier texture, boolean translucent) {
        this.pack = pack;
        animator = pack.animations() == null ? null : new Animator(pack);
        this.texture = texture;
        this.translucent = translucent;
        transforms = new Matrix4f[pack.joints().size()];
        visible = new boolean[transforms.length];
        leftLocators = new boolean[transforms.length];
        rightLocators = new boolean[transforms.length];
        glow = new boolean[transforms.length];
        names = new String[transforms.length];
        mainArmParts = new int[transforms.length];
        int leftRoot = -1, rightRoot = -1;
        for (int i = 0; i < transforms.length; i++) {
            transforms[i] = new Matrix4f();
            var joint = pack.joints().get(i);
            String name = joint.bone().name;
            glow[i] = name.startsWith("ysmGlow");
            names[i] = joint.role().toLowerCase(Locale.ROOT).replace("_", "");
            leftLocators[i] = names[i].startsWith("lefthandlocator");
            rightLocators[i] = names[i].startsWith("righthandlocator");
            hasHandLocators |= leftLocators[i] || rightLocators[i];
            if (leftLocators[i] || rightLocators[i]) {
                mainArmParts[i] = -1;
            } else if (names[i].equals("leftarm")) {
                mainArmParts[i] = PART_LEFT;
                if (leftRoot < 0) leftRoot = i;
            } else if (names[i].equals("rightarm")) {
                mainArmParts[i] = PART_RIGHT;
                if (rightRoot < 0) rightRoot = i;
            } else if (joint.parent() >= 0) {
                mainArmParts[i] = mainArmParts[joint.parent()];
            }
            if (names[i].equals("leftleg")) {
                // The hips lower as the two leg segments fold. Keep the feet near the ground.
                crouchDrop = Math.max(0, joint.bone().pivot[1]) * .095f / 16;
            }
        }
        fallbackLeftArm = leftRoot;
        fallbackRightArm = rightRoot;

        var armJoints = pack.armJoints();
        armTransforms = new Matrix4f[armJoints.size()];
        armVisible = new boolean[armJoints.size()];
        armGlow = new boolean[armJoints.size()];
        armParts = new int[armJoints.size()];
        boolean left = false, right = false, bg = false;
        for (int i = 0; i < armJoints.size(); i++) {
            armTransforms[i] = new Matrix4f();
            var joint = armJoints.get(i);
            String boneName = joint.bone().name;
            armGlow[i] = boneName.startsWith("ysmGlow");
            String role = joint.role().toLowerCase(Locale.ROOT).replace("_", "");
            String raw = boneName.toLowerCase(Locale.ROOT).replace("_", "");
            int part;
            if (role.equals("leftarm") || raw.equals("leftarm")) part = PART_LEFT;
            else if (role.equals("rightarm") || raw.equals("rightarm")) part = PART_RIGHT;
            else if (role.equals("background") || raw.equals("background")) part = PART_BACKGROUND;
            else part = joint.parent() >= 0 ? armParts[joint.parent()] : 0;
            armParts[i] = part;
            if (!joint.faces().isEmpty()) {
                if (part == PART_LEFT) left = true;
                else if (part == PART_RIGHT) right = true;
                else if (part == PART_BACKGROUND) bg = true;
            }
        }
        hasLeftArm = left;
        hasRightArm = right;
        hasBackground = bg;
    }

    boolean hasDedicatedArm() { return hasLeftArm || hasRightArm; }
    boolean hasFirstPersonBackground() { return hasBackground && pack.firstPersonArm(); }

    String textureName(int slot) {
        var set = pack.animations();
        if (set == null || set.textures.size() != pack.textureCount() || slot < 1 || slot > pack.textureCount())
            return "";
        String name = set.textures.get(slot - 1).strip();
        return name.chars().anyMatch(Character::isISOControl) ? "" : name;
    }

    Map<String, String> actions() { return animator == null ? Map.of() : animator.actions(); }
    boolean play(String id) { return animator != null && animator.play(id); }
    void stop() { if (animator != null) animator.stop(); }
    void reset() {
        if (animator != null) animator.reset();
        lastUpdate = -1;
    }
    String playing() { return animator == null ? "" : animator.playing(); }
    float cameraDistance(float base) { return animator == null ? base : animator.cameraDistance(base); }
    AnimationSet.Form form(String id) { return animator == null ? null : pack.animations().forms.get(id); }
    float value(String id) { return animator == null ? 0 : animator.value(id); }
    boolean configure(String id, float value) { return animator != null && animator.configure(id, value); }
    void copySettings(Avatar from) {
        if (animator != null && from.animator != null) animator.copySettings(from.animator);
    }
    void variable(String name, float value) { if (animator != null) animator.vm.set(name, value); }

    ModelState snapshot(String key, int revision) {
        if (pack.textureSlot() > 1024) return ModelState.VANILLA;
        return animator == null ? new ModelState(key, pack.textureSlot(), revision, 0, 0, 0, Map.of(), Map.of())
                : animator.snapshot(key, pack.textureSlot(), revision);
    }

    void receive(ModelState state, int elapsedTicks) {
        if (animator != null) animator.receive(state, elapsedTicks);
    }

    // First-person players do not normally submit their own body. Run active timelines even
    // there so other players can see the resulting form, including after the action ends.
    void advanceUnseen(AbstractClientPlayer player) {
        if (animator == null) return;
        // Respawn and dimension changes can replace the player and restart its age at zero.
        // Keep the model's form, but never wait for the new entity to reach the old tick.
        if (player.tickCount >= lastUpdate && lastUpdate >= 0
                && (playing().isEmpty() || player.tickCount - lastUpdate <= 1)) return;
        var renderer = Minecraft.getInstance().getEntityRenderDispatcher().getRenderer(player);
        if (renderer.createRenderState(player, 0) instanceof AvatarRenderState state)
            update(state, player, pack.simpleCrouch() && state.isCrouching && !state.isPassenger);
    }

    private boolean grounded(AbstractClientPlayer player, double vertical) {
        if (player.onGround()) return true;
        if (player == Minecraft.getInstance().player || Math.abs(vertical) > 1e-5 || player.isPassenger()) return false;
        // A newly tracked stationary player may not have received a ground flag yet. Sample
        // the narrow slab under their feet for rendering only. Never change entity physics.
        if (groundTick != player.tickCount) {
            groundTick = player.tickCount;
            var box = player.getBoundingBox();
            var feet = new net.minecraft.world.phys.AABB(box.minX, box.minY - .02, box.minZ,
                    box.maxX, box.minY, box.maxZ);
            supported = player.level().getBlockCollisions(player, feet).iterator().hasNext();
        }
        return supported;
    }

    private void update(AvatarRenderState s, AbstractClientPlayer player, boolean simpleCrouch) {
        if (!animator.begin(s.ageInTicks / 20f)) return;
        lastUpdate = player.tickCount;
        Molang vm = animator.vm;
        String main = player.getMainHandItem().isEmpty() ? "" : BuiltInRegistries.ITEM.getKey(player.getMainHandItem().getItem()).toString();
        String off = player.getOffhandItem().isEmpty() ? "" : BuiltInRegistries.ITEM.getKey(player.getOffhandItem().getItem()).toString();
        var speed = player == Minecraft.getInstance().player ? player.getDeltaMovement()
                : player.position().subtract(player.oldPosition());
        boolean grounded = grounded(player, speed.y);
        vm.set("q.ground_speed", (float)speed.horizontalDistance() * 20);
        vm.set("q.vertical_speed", grounded ? 0 : (float)speed.y * 20);
        vm.set("q.position_delta.0", (float)speed.x);
        vm.set("q.position_delta.1", grounded ? 0 : (float)speed.y);
        vm.set("q.position_delta.2", (float)speed.z);
        vm.set("q.yaw_speed", net.minecraft.util.Mth.wrapDegrees(player.getYRot() - player.yRotO) * 20);
        vm.set("q.head_x_rotation", s.yRot);
        vm.set("q.head_y_rotation", s.xRot);
        float partial = Math.clamp(s.ageInTicks - player.tickCount, 0f, 1f);
        vm.set("q.body_x_rotation", player.getViewXRot(partial));
        vm.set("q.body_y_rotation", net.minecraft.util.Mth.wrapDegrees(s.bodyRot));
        vm.set("q.eye_target_x_rotation", player.getViewXRot(partial));
        vm.set("q.eye_target_y_rotation", player.getViewYRot(partial));
        vm.set("q.is_eating", player.getUseItem().getUseAnimation() == ItemUseAnimation.EAT ? 1 : 0);
        vm.set("q.is_drinking", player.getUseItem().getUseAnimation() == ItemUseAnimation.DRINK ? 1 : 0);
        vm.set("q.using_offhand", player.getUsedItemHand() == net.minecraft.world.InteractionHand.OFF_HAND ? 1 : 0);
        vm.set("q.is_on_ground", grounded ? 1 : 0);
        vm.set("q.is_sneaking", s.isCrouching ? 1 : 0);
        vm.set("q.is_swimming", player.isSwimming() ? 1 : 0);
        vm.set("q.is_sprinting", player.isSprinting() ? 1 : 0);
        vm.set("q.is_moving", s.walkAnimationSpeed > .04f ? 1 : 0);
        vm.set("q.is_jumping", !grounded && speed.y > 0 ? 1 : 0);
        vm.set("q.health", player.getHealth());
        vm.set("q.max_health", player.getMaxHealth());
        vm.set("q.time_stamp", player.level().getOverworldClockTime());
        vm.set("ysm.head_pitch", s.xRot);
        vm.set("ysm.head_yaw", s.yRot);
        vm.set("ysm.food_level", player.getFoodData().getFoodLevel());
        vm.set("ysm.input_vertical", player.zza);
        vm.set("ysm.has_mainhand", main.isEmpty() ? 0 : 1);
        vm.set("ysm.has_offhand", off.isEmpty() ? 0 : 1);
        vm.text("ysm.mainhand", main);
        vm.text("ysm.offhand", off);
        vm.set("ysm.has_helmet", player.getItemBySlot(EquipmentSlot.HEAD).isEmpty() ? 0 : 1);
        var chest = player.getItemBySlot(EquipmentSlot.CHEST);
        vm.set("ysm.has_chest_plate", chest.isEmpty() ? 0 : 1);
        vm.set("ysm.has_elytra", chest.has(DataComponents.GLIDER) ? 1 : 0);
        vm.set("ysm.elytra_rot_z", (float)Math.toDegrees(s.elytraRotZ));
        vm.set("ysm.has_leggings", player.getItemBySlot(EquipmentSlot.LEGS).isEmpty() ? 0 : 1);
        vm.set("ysm.has_boots", player.getItemBySlot(EquipmentSlot.FEET).isEmpty() ? 0 : 1);
        long offset = Math.abs(player.getUUID().getLeastSignificantBits() % 10);
        vm.set("ysm.is_close_eyes", (s.ageInTicks + offset) % 90 > 85 ? 1 : 0);
        boolean isSelf = player == Minecraft.getInstance().player;
        int cameraType = isSelf ? Minecraft.getInstance().options.getCameraType().ordinal() : 1;
        vm.set("ysm.person_view", cameraType);
        vm.set("q.is_first_person", isSelf && cameraType == 0 ? 1 : 0);
        vm.set("ysm.first_person_mod_hide", 0);
        var swing = s.currentSwing != null ? s.currentSwing : player.getCurrentSwing();
        float swingAnim = s.swingAnimation > 0 ? s.swingAnimation : player.getSwingAnimation(partial);
        vm.set("ysm.swinging", player.isSwinging() || swingAnim > 0 ? 1 : 0);
        vm.set("ysm.swing_time", swing != null ? swingAnim * swing.durationTicks() : 0);
        vm.set("ysm.swinging_arm", swing != null && swing.hand() == net.minecraft.world.InteractionHand.OFF_HAND ? 1 : 0);
        vm.set("ysm.attack_time", swingAnim);
        vm.set("ysm.hurt_time", player.hurtTime);
        vm.set("ysm.armor_value", player.getArmorValue());
        vm.set("ysm.xxa", player.xxa);
        vm.set("ysm.yya", player.yya);
        vm.set("ysm.zza", player.zza);
        vm.set("ysm.is_passenger", s.isPassenger ? 1 : 0);
        vm.set("ysm.is_sneak", grounded && s.isCrouching ? 1 : 0);
        vm.set("ctrl.playing_extra_animation", animator.playing().isEmpty() ? 0 : 1);
        String clip;
        if (s.isPassenger) clip = "sit";
        else if (player.getAbilities().flying) clip = "fly";
        else if (player.onClimbable()) clip = speed.y > .01 ? "ladder_up" : speed.y < -.01 ? "ladder_down" : "ladder_stillness";
        else if (player.isInWater()) clip = s.walkAnimationSpeed > .04f ? "swim" : "swim_stand";
        else if (!grounded) clip = "jump";
        else if (!simpleCrouch && s.isCrouching) clip = s.walkAnimationSpeed > .04f ? "sneak" : "sneaking";
        else clip = s.walkAnimationSpeed > .04f ? (player.isSprinting() ? "run" : "walk") : "idle";
        animator.animate(clip, main, off, s.swingAnimation > 0, s.isUsingItem);
    }

    private boolean skipFirstPerson(AvatarRenderState s, AbstractClientPlayer player) {
        return !pack.firstPersonArm() || s == null || s.id != player.getId()
                || s.isInvisible || s.isSpectator || s.deathTime > 0 || s.hasPose(Pose.SLEEPING);
    }

    private void updateFirstPersonPose(AvatarRenderState s, AbstractClientPlayer player) {
        if (animator != null) {
            update(s, player, pack.simpleCrouch() && s.isCrouching && !s.isPassenger);
            if (!pack.armJoints().isEmpty() && animator.beginFirstPerson(s.ageInTicks / 20f)) {
                ItemStack[] stacks = new ItemStack[4];
                String[] ids = new String[4];
                for (int i = 0; i < 4; i++) {
                    stacks[i] = player.getItemBySlot(ARMOR_SLOTS[i]);
                    ids[i] = stacks[i].isEmpty() ? "" : BuiltInRegistries.ITEM.getKey(stacks[i].getItem()).toString();
                }
                animator.animateFirstPerson(ids, (slot, tag) -> {
                    Identifier id = Identifier.tryParse(tag);
                    return id != null && !stacks[slot].isEmpty()
                            && stacks[slot].is(TagKey.create(Registries.ITEM, id));
                });
            }
        }
        var armJoints = pack.armJoints();
        if (armJoints.isEmpty()) return;
        List<RawAnimation> fallbackClips = null;
        float seconds = s.ageInTicks / 20f;
        if (animator == null && !pack.fpArmClips().isEmpty()) {
            fallbackClips = new ArrayList<>();
            for (int i = 0; i < 8; i++) {
                RawAnimation clip = pack.fpArmClips().get("parallel" + i);
                if (clip != null) fallbackClips.add(clip);
            }
            for (int i = 0; i < 4; i++) {
                ItemStack stack = player.getItemBySlot(ARMOR_SLOTS[i]);
                if (stack.isEmpty()) continue;
                String itemId = BuiltInRegistries.ITEM.getKey(stack.getItem()).toString();
                RawAnimation clip = pack.fpArmClips().get(ARMOR_NAMES[i] + "$" + itemId);
                if (clip == null) clip = pack.fpArmClips().get(ARMOR_NAMES[i] + ":default");
                if (clip != null) fallbackClips.add(clip);
            }
        }
        for (int i = 0; i < armJoints.size(); i++) {
            var joint = armJoints.get(i);
            Matrix4f transform = armTransforms[i];
            if (joint.parent() >= 0 && !armVisible[joint.parent()]) {
                armVisible[i] = false;
                continue;
            }
            if (joint.parent() < 0) transform.identity();
            else transform.set(armTransforms[joint.parent()]);
            if (animator != null) {
                Motion.pose(transform, joint.bone(), animator.armPose(i), 0, 0, 0);
            } else if (fallbackClips != null && !fallbackClips.isEmpty()) {
                float[] frame = {0, 0, 0, 0, 0, 0, 1, 1, 1};
                for (RawAnimation clip : fallbackClips) {
                    RawBoneAnimation track = joint.tracks().get(clip.name);
                    if (track == null) continue;
                    float time = seconds;
                    if (clip.length > 0 && Float.isFinite(clip.length))
                        time = clip.loopMode == 1 || clip.loopMode == 2 ? time % clip.length : Math.min(time, clip.length);
                    if (!track.rotation.isEmpty()) {
                        frame[0] += Motion.sample(track.rotation, time, 0, 0);
                        frame[1] += Motion.sample(track.rotation, time, 1, 0);
                        frame[2] += Motion.sample(track.rotation, time, 2, 0);
                    }
                    if (!track.position.isEmpty()) {
                        frame[3] = Motion.sample(track.position, time, 0, frame[3]);
                        frame[4] = Motion.sample(track.position, time, 1, frame[4]);
                        frame[5] = Motion.sample(track.position, time, 2, frame[5]);
                    }
                    if (!track.scale.isEmpty()) {
                        frame[6] = Motion.sample(track.scale, time, 0, frame[6]);
                        frame[7] = Motion.sample(track.scale, time, 1, frame[7]);
                        frame[8] = Motion.sample(track.scale, time, 2, frame[8]);
                    }
                }
                Motion.pose(transform, joint.bone(), frame, 0, 0, 0);
            } else {
                Motion.pose(transform, joint.bone(), (RawBoneAnimation) null, 0, 0, 0, 0);
            }
            armVisible[i] = Motion.drawable(transform);
        }
    }

    private static void restTransform(Matrix4f transform, RawBone bone, boolean includeRotation, float[] frame) {
        float sx = frame == null ? 1f : frame[6];
        float sy = frame == null ? 1f : frame[7];
        float sz = frame == null ? 1f : frame[8];
        float pitch = includeRotation ? bone.rotation[0] : 0f;
        float yaw = includeRotation ? bone.rotation[1] : 0f;
        float roll = includeRotation ? bone.rotation[2] : 0f;
        boolean rotate = pitch != 0 || yaw != 0 || roll != 0;
        boolean scale = sx != 1 || sy != 1 || sz != 1;
        if (!rotate && !scale) return;
        float x = bone.pivot[0] / 16f, y = bone.pivot[1] / 16f, z = bone.pivot[2] / 16f;
        transform.translate(x, y, z);
        if (rotate) transform.rotateZYX(roll, yaw, pitch);
        if (scale) transform.scale(sx, sy, sz);
        transform.translate(-x, -y, -z);
    }

    void submitArm(RenderArmEvent event, AbstractClientPlayer player) {
        AvatarRenderState s = event.getPlayerRenderState().avatarRenderState;
        if (skipFirstPerson(s, player)) return;
        updateFirstPersonPose(s, player);
        int targetPart = event.getArm() == HumanoidArm.LEFT ? PART_LEFT : PART_RIGHT;
        PoseStack stack = event.getPoseStack();
        var nodes = event.getSubmitNodeCollector();
        int lightCoords = event.getLightCoords();
        var type = translucent ? RenderTypes.entityTranslucent(texture) : RenderTypes.entityCutout(texture);
        float fpScale = pack.firstPersonScale();

        var armJoints = pack.armJoints();
        if (!armJoints.isEmpty()) {
            if (!(targetPart == PART_LEFT ? hasLeftArm : hasRightArm)) return;
            boolean submitted = false;
            stack.pushPose();
            try {
                stack.translate(event.getArm() == HumanoidArm.LEFT ? .25f : -.25f, 1.8f, 0f);
                stack.scale(-fpScale, -fpScale, fpScale);
                for (int i = 0; i < armJoints.size(); i++) {
                    if (armParts[i] != targetPart || !armVisible[i]) continue;
                    var joint = armJoints.get(i);
                    if (joint.faces().isEmpty()) continue;
                    stack.pushPose();
                    try {
                        stack.mulPose(armTransforms[i]);
                        int light = armGlow[i] ? LightCoordsUtil.FULL_BRIGHT : lightCoords;
                        nodes.submitCustomGeometry(stack, type, (pose, out) -> draw(joint, pose, out, light, OverlayTexture.NO_OVERLAY));
                        submitted = true;
                    } finally {
                        stack.popPose();
                    }
                }
            } finally {
                stack.popPose();
            }
            if (submitted) event.setCanceled(true);
            return;
        }

        // Fallback for models / OYC v1 caches without a dedicated arm mesh: render the main arm subtree.
        int root = targetPart == PART_LEFT ? fallbackLeftArm : fallbackRightArm;
        if (root < 0) return;
        var joints = pack.joints();
        boolean submitted = false;
        float[] pivot = joints.get(root).bone().pivot;
        stack.pushPose();
        try {
            stack.translate(event.getArm() == HumanoidArm.LEFT ? 5f / 16f : -5f / 16f, 2f / 16f, 0f);
            stack.scale(-fpScale, -fpScale, fpScale);
            stack.translate(-pivot[0] / 16f, -pivot[1] / 16f, -pivot[2] / 16f);
            for (int i = root; i < joints.size(); i++) {
                if (i != root && mainArmParts[i] != targetPart) continue;
                var joint = joints.get(i);
                Matrix4f transform = transforms[i];
                if (i == root) {
                    transform.identity();
                } else {
                    if (!visible[joint.parent()]) {
                        visible[i] = false;
                        continue;
                    }
                    transform.set(transforms[joint.parent()]);
                }
                restTransform(transform, joint.bone(), i != root, animator == null ? null : animator.pose(i));
                visible[i] = Motion.drawable(transform);
                if (!visible[i] || joint.faces().isEmpty()) continue;
                stack.pushPose();
                try {
                    stack.mulPose(transform);
                    int light = glow[i] ? LightCoordsUtil.FULL_BRIGHT : lightCoords;
                    nodes.submitCustomGeometry(stack, type, (pose, out) -> draw(joint, pose, out, light, OverlayTexture.NO_OVERLAY));
                    submitted = true;
                } finally {
                    stack.popPose();
                }
            }
        } finally {
            stack.popPose();
        }
        if (submitted) event.setCanceled(true);
    }

    void submitFirstPersonBackground(RenderHandEvent event, AbstractClientPlayer player) {
        AvatarRenderState s = event.getPlayerState().avatarRenderState;
        if (skipFirstPerson(s, player) || !hasBackground) return;
        updateFirstPersonPose(s, player);
        PoseStack stack = event.getPoseStack();
        var nodes = event.getSubmitNodeCollector();
        int lightCoords = event.getPackedLight();
        var type = translucent ? RenderTypes.entityTranslucent(texture) : RenderTypes.entityCutout(texture);
        var armJoints = pack.armJoints();
        stack.pushPose();
        try {
            if (Minecraft.getInstance().options.bobView().get()) {
                var entity = Minecraft.getInstance().gameRenderer.gameRenderState()
                        .levelRenderState.cameraRenderState.entityRenderState;
                if (entity.isPlayer && entity.bob != 0) {
                    float walk = entity.backwardsInterpolatedWalkDistance;
                    float bob = entity.bob;
                    stack.rotateDegrees(Axis.XP, -Math.abs(Mth.cos(walk * Mth.PI - .2f) * bob) * 5f);
                    stack.rotateDegrees(Axis.ZP, -Mth.sin(walk * Mth.PI) * bob * 3f);
                    stack.translate(-Mth.sin(walk * Mth.PI) * bob * .5f, Math.abs(Mth.cos(walk * Mth.PI) * bob), 0f);
                }
            }
            stack.translate(0f, -1.5f, 0f);
            for (int i = 0; i < armJoints.size(); i++) {
                if (armParts[i] != PART_BACKGROUND || !armVisible[i]) continue;
                var joint = armJoints.get(i);
                if (joint.faces().isEmpty()) continue;
                stack.pushPose();
                try {
                    stack.mulPose(armTransforms[i]);
                    int light = armGlow[i] ? LightCoordsUtil.FULL_BRIGHT : lightCoords;
                    nodes.submitCustomGeometry(stack, type, (pose, out) -> draw(joint, pose, out, light, OverlayTexture.NO_OVERLAY));
                } finally {
                    stack.popPose();
                }
            }
        } finally {
            stack.popPose();
        }
    }

    private void heldItem(int index, ItemStackRenderState item, PoseStack stack, SubmitNodeCollector nodes,
                          AvatarRenderState state) {
        if (item.isEmpty() || index < 0 || !visible[index]) return;
        float[] pivot = pack.joints().get(index).bone().pivot;
        stack.pushPose();
        try {
            stack.scale(pack.width(), pack.height(), pack.width());
            stack.mulPose(transforms[index]);
            stack.translate(pivot[0] / 16, pivot[1] / 16, pivot[2] / 16);
            stack.scale(1 / pack.width(), 1 / pack.height(), 1 / pack.width());
            // Match OpenYSM's CustomPlayerItemInHandLayer grip offset.
            stack.translate(0, -.0625f, -.1f);
            stack.rotateDegrees(Axis.XP, -90);
            item.submit(stack, nodes, state.lightCoords, OverlayTexture.NO_OVERLAY, state.outlineColor);
        } finally {
            stack.popPose();
        }
    }

    private String clip(AvatarRenderState state, AbstractClientPlayer player) {
        boolean moving = state.walkAnimationSpeed > .04f;
        if (pack.simpleCrouch() && state.isCrouching && !state.isPassenger)
            return moving && pack.clips().containsKey("walk") ? "walk" : "idle";
        String key = state.isPassenger ? "sit" : state.isCrouching ? (moving ? "sneak" : "sneaking")
                : !moving ? "idle" : player.isSprinting() ? "run" : "walk";
        return pack.clips().containsKey(key) ? key : moving && pack.clips().containsKey("walk") ? "walk" : "idle";
    }

    void submit(RenderPlayerEvent.Pre<?> event, AbstractClientPlayer player) {
        AvatarRenderState s = event.getRenderState();
        if (s.id != player.getId() || s.isInvisible || s.isSpectator
                || s.deathTime > 0 || s.isFallFlying || s.isVisuallySwimming || s.isAutoSpinAttack
                || s.hasPose(Pose.SLEEPING) || s.isUpsideDown || s.appearsGlowing()) return;

        PlayerModel vanilla = event.getRenderer().getModel();
        vanilla.setupAnim(s);
        String clip = clip(s, player);
        boolean crouch = pack.simpleCrouch() && s.isCrouching && !s.isPassenger;
        if (animator != null) update(s, player, crouch);
        boolean authoredCrouch = animator != null && animator.hasCrouchPose();
        var animation = pack.clips().get(clip);
        float time = s.ageInTicks / 20f;
        if (animation != null && animation.length > 0 && Float.isFinite(animation.length)) {
            if (clip.equals("walk") || clip.equals("run") || clip.equals("sneak"))
                time = s.walkAnimationPos * animation.length / 9.43f;
            // State clips loop by default unless explicitly set to play once or hold.
            time = animation.loopMode == 1 || animation.loopMode == 2
                    ? time % animation.length : Math.min(time, animation.length);
        }

        PoseStack stack = event.getPoseStack();
        var nodes = event.getSubmitNodeCollector();
        int overlay = LivingEntityRenderer.getOverlayCoords(s, 0);
        var type = translucent ? RenderTypes.entityTranslucent(texture) : RenderTypes.entityCutout(texture);
        boolean submitted = false;
        int leftHand = -1, rightHand = -1;
        stack.pushPose();
        try {
            stack.rotateDegrees(Axis.YP, 180 - s.bodyRot);
            stack.scale(s.scale, s.scale, s.scale);
            stack.pushPose();
            try {
                stack.scale(pack.width(), pack.height(), pack.width());
                for (int i = 0; i < transforms.length; i++) {
                    var joint = pack.joints().get(i);
                    Matrix4f transform = transforms[i];
                    // The hierarchy is parent-first. Hidden subtrees cannot yield usable locator matrices.
                    if (joint.parent() >= 0 && !visible[joint.parent()]) {
                        visible[i] = false;
                        continue;
                    }
                    if (joint.parent() < 0) transform.translation(0, crouch ? -crouchDrop : 0, 0);
                    else transform.set(transforms[joint.parent()]);
                    var track = joint.tracks().get(clip);
                    ModelPart part = switch (names[i]) {
                        case "head" -> vanilla.head;
                        case "leftarm" -> vanilla.leftArm;
                        case "rightarm" -> vanilla.rightArm;
                        case "leftleg" -> vanilla.leftLeg;
                        case "rightleg" -> vanilla.rightLeg;
                        case "body" -> vanilla.body;
                        default -> null;
                    };
                    boolean useArm = part != null && (part == vanilla.leftArm || part == vanilla.rightArm)
                            && (s.swingAnimation > 0 || s.isUsingItem);
                    boolean follow = part != null && (animator != null ? !animator.rotated(i)
                            : part == vanilla.head || track == null || useArm);
                    // Some rigs bend UpBody or Root and leave the intermediate Body bone neutral.
                    // Applying the vanilla crouching pitch to Body as well bends the entire chain twice.
                    float pitch = follow && !(authoredCrouch && part == vanilla.body) ? -part.xRot : 0;
                    if (crouch) pitch += Motion.crouchPitch(names[i]);
                    if (animator != null) Motion.pose(transform, joint.bone(), animator.pose(i), pitch,
                            follow ? -part.yRot : 0, follow ? part.zRot : 0);
                    else Motion.pose(transform, joint.bone(), track, time, pitch,
                                follow ? -part.yRot : 0, follow ? part.zRot : 0, useArm);
                    visible[i] = Motion.drawable(transform);
                    if (visible[i]) {
                        if (leftLocators[i] && leftHand < 0) leftHand = i;
                        if (rightLocators[i] && rightHand < 0) rightHand = i;
                    }
                    if (!visible[i] || joint.faces().isEmpty()) continue;
                    // Submission copies the pose. The deferred callback must not reference mutable player state.
                    stack.pushPose();
                    try {
                        stack.mulPose(transform);
                        int light = glow[i] ? LightCoordsUtil.FULL_BRIGHT : s.lightCoords;
                        nodes.submitCustomGeometry(stack, type, (pose, out) -> draw(joint, pose, out, light, overlay));
                        submitted = true;
                    } finally {
                        stack.popPose();
                    }
                }
            } finally {
                stack.popPose();
            }
            // Do not hide the vanilla player when the model contains no drawable geometry this frame.
            if (!submitted) return;
            // Authored arm tracks hide the vanilla item by scaling its locator to zero.
            if ((animator != null && hasHandLocators) ||
                    ((leftHand >= 0 || s.leftHandItemState.isEmpty()) && (rightHand >= 0 || s.rightHandItemState.isEmpty()))) {
                heldItem(leftHand, s.leftHandItemState, stack, nodes, s);
                heldItem(rightHand, s.rightHandItemState, stack, nodes, s);
            } else if (!s.leftHandItemState.isEmpty() || !s.rightHandItemState.isEmpty()) {
                stack.scale(-.9375f, -.9375f, .9375f);
                stack.translate(0, -1.501f, 0);
                new PlayerItemInHandLayer<>(event.getRenderer()).submit(stack, nodes, s.lightCoords, s, s.yRot, s.xRot);
            }
            event.setCanceled(true);
        } finally {
            stack.popPose();
        }
        if (player != Minecraft.getInstance().player && s.nameTagAttachment != null) {
            stack.pushPose();
            try {
                if (s.scoreText != null) {
                    name(event, s, s.scoreText);
                    stack.translate(0, .25875f, 0);
                }
                if (s.nameTag != null) name(event, s, s.nameTag);
            } finally {
                stack.popPose();
            }
        }
    }

    // Cancelling the vanilla model also suppresses its labels. Use only labels approved by
    // vanilla (sneaking, team rules, hidden HUD) and respect other mods' cancellation events.
    private static void name(RenderPlayerEvent.Pre<?> event, AvatarRenderState state, Component label) {
        var stack = event.getPoseStack();
        var nodes = event.getSubmitNodeCollector();
        var camera = Minecraft.getInstance().gameRenderer.gameRenderState().levelRenderState.cameraRenderState;
        if (NeoForge.EVENT_BUS.post(new RenderNameTagEvent.DoRender(state, label, event.getRenderer(),
                stack, nodes, camera, event.getPartialTick())).isCanceled()) return;
        nodes.submitNameTag(stack, state.nameTagAttachment, state.showExtraEars ? -10 : 0, label,
                !state.isDiscrete, state.lightCoords, camera);
    }

    private static void draw(ModelPack.Joint joint, PoseStack.Pose pose, VertexConsumer out, int light, int overlay) {
        for (var face : joint.faces()) {
            float[] normal = face.normal;
            for (int i = 0; i < 4; i++) {
                float[] p = face.positions[i];
                out.addVertex(pose, p[0], p[1], p[2]).setColor(-1).setUv(face.u[i], face.v[i])
                        .setOverlay(overlay).setLight(light).setNormal(pose, normal[0], normal[1], normal[2]);
            }
        }
    }
}
