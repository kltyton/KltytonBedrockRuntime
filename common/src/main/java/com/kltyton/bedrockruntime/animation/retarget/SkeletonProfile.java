package com.kltyton.bedrockruntime.animation.retarget;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;

import com.kltyton.bedrockruntime.animation.pose.SkeletonBinding;

import org.joml.Quaternionf;
import org.joml.Vector3f;

/**
 * Semantic skeleton profile recording canonical bone slot aliases (e.g. {@code head}, {@code left_arm}),
 * bind-pose global orientations, and reference hip/bone lengths for cross-rig animation retargeting.
 */
public final class SkeletonProfile {
    private final SkeletonBinding skeleton;
    private final Map<String, String> slotToBone;
    private final Map<String, String> boneToSlot;
    private final Quaternionf[] bindModelRotations;
    private final float[] boneLengthsPixels;
    private final float referenceHeightPixels;

    private SkeletonProfile(SkeletonBinding skeleton, Map<String, String> slotToBone, float referenceHeightPixels) {
        this.skeleton = Objects.requireNonNull(skeleton, "skeleton");
        Map<String, String> s2b = new LinkedHashMap<>();
        Map<String, String> b2s = new LinkedHashMap<>();
        for (Map.Entry<String, String> entry : slotToBone.entrySet()) {
            String slot = entry.getKey().toLowerCase(Locale.ROOT).trim();
            String bone = entry.getValue();
            if (skeleton.indexOf(bone) >= 0) {
                s2b.put(slot, bone);
                b2s.put(bone, slot);
            }
        }
        this.slotToBone = Collections.unmodifiableMap(s2b);
        this.boneToSlot = Collections.unmodifiableMap(b2s);

        int n = skeleton.size();
        this.bindModelRotations = new Quaternionf[n];
        this.boneLengthsPixels = new float[n];
        float maxY = 0.0F;
        for (int i = 0; i < n; i++) {
            SkeletonBinding.Bone b = skeleton.bone(i);
            Quaternionf local = new Quaternionf().rotateZYX(b.bindRotZ(), b.bindRotY(), b.bindRotX());
            int parent = skeleton.parentIndex(i);
            bindModelRotations[i] = parent < 0 ? local : new Quaternionf(bindModelRotations[parent]).mul(local).normalize();
            if (parent >= 0) {
                SkeletonBinding.Bone p = skeleton.bone(parent);
                float dx = b.pivotX() - p.pivotX();
                float dy = b.pivotY() - p.pivotY();
                float dz = b.pivotZ() - p.pivotZ();
                boneLengthsPixels[i] = (float) Math.sqrt(dx * dx + dy * dy + dz * dz);
            } else {
                boneLengthsPixels[i] = 0.0F;
            }
            if (b.pivotY() > maxY) {
                maxY = b.pivotY();
            }
        }
        this.referenceHeightPixels = referenceHeightPixels > 0.0F ? referenceHeightPixels : Math.max(1.0F, maxY);
    }

    public static Builder builder(SkeletonBinding skeleton) {
        return new Builder(skeleton);
    }

    /** Automatically infers standard humanoid semantic slots from common Bedrock/Minecraft bone names. */
    public static SkeletonProfile autoHumanoid(SkeletonBinding skeleton) {
        Builder b = builder(skeleton);
        for (SkeletonBinding.Bone bone : skeleton.bones()) {
            String lower = bone.name().toLowerCase(Locale.ROOT);
            if (lower.equals("root") || lower.equals("waist") || lower.equals("pelvis")) b.slot("root", bone.name());
            else if (lower.equals("body") || lower.equals("torso") || lower.equals("chest")) b.slot("body", bone.name());
            else if (lower.equals("head")) b.slot("head", bone.name());
            else if (lower.contains("left") && lower.contains("arm") && !lower.contains("fore")) b.slot("left_arm", bone.name());
            else if (lower.contains("right") && lower.contains("arm") && !lower.contains("fore")) b.slot("right_arm", bone.name());
            else if (lower.contains("left") && lower.contains("leg")) b.slot("left_leg", bone.name());
            else if (lower.contains("right") && lower.contains("leg")) b.slot("right_leg", bone.name());
        }
        return b.build();
    }

    public SkeletonBinding skeleton() {
        return skeleton;
    }

    public Map<String, String> slotToBone() {
        return slotToBone;
    }

    public String boneForSlot(String slot) {
        return slotToBone.get(slot.toLowerCase(Locale.ROOT));
    }

    public String slotForBone(String boneName) {
        return boneToSlot.get(boneName);
    }

    public Quaternionf bindModelRotation(int boneIndex) {
        return new Quaternionf(bindModelRotations[boneIndex]);
    }

    public float boneLengthPixels(int boneIndex) {
        return boneLengthsPixels[boneIndex];
    }

    public float referenceHeightPixels() {
        return referenceHeightPixels;
    }

    public static final class Builder {
        private final SkeletonBinding skeleton;
        private final Map<String, String> slots = new LinkedHashMap<>();
        private float referenceHeightPixels;

        private Builder(SkeletonBinding skeleton) {
            this.skeleton = Objects.requireNonNull(skeleton, "skeleton");
        }

        public Builder slot(String semanticSlot, String boneName) {
            slots.put(Objects.requireNonNull(semanticSlot, "semanticSlot"), Objects.requireNonNull(boneName, "boneName"));
            return this;
        }

        public Builder referenceHeightPixels(float heightPixels) {
            this.referenceHeightPixels = heightPixels;
            return this;
        }

        public SkeletonProfile build() {
            return new SkeletonProfile(skeleton, slots, referenceHeightPixels);
        }
    }
}
