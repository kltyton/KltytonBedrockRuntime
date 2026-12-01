package com.kltyton.bedrockruntime.animation.locomotion;

import java.util.List;
import java.util.Objects;

import com.kltyton.bedrockruntime.animation.pose.PoseBuffer;
import com.kltyton.bedrockruntime.animation.pose.SkeletonBinding;

/**
 * Orientation warping processor rotating lower-body/pelvis bones toward movement direction while
 * counter-rotating upper spine/head bones so aim direction stays locked (K38).
 */
public final class OrientationWarper {
    private final String lowerBodyBone;
    private final List<String> spineCounterBones;
    private final float maxWarpRad;

    public OrientationWarper(String lowerBodyBone, List<String> spineCounterBones, float maxWarpDegrees) {
        this.lowerBodyBone = Objects.requireNonNull(lowerBodyBone, "lowerBodyBone");
        this.spineCounterBones = spineCounterBones == null ? List.of() : List.copyOf(spineCounterBones);
        this.maxWarpRad = (float) Math.toRadians(Math.max(0.0F, Math.min(90.0F, maxWarpDegrees)));
    }

    /**
     * Applies orientation warp for movement yaw offset {@code movementYawOffsetRad} relative to
     * entity facing direction, returning the clamped applied lower-body yaw in radians.
     */
    public float apply(PoseBuffer pose, float movementYawOffsetRad, float alpha) {
        Objects.requireNonNull(pose, "pose");
        float w = Math.max(0.0F, Math.min(1.0F, alpha));
        if (w <= 1.0E-5F) {
            return 0.0F;
        }
        float wrapped = wrapRadians(movementYawOffsetRad);
        // Keep legs within forward/backward cone: if running backward (> 90 deg), warp toward opposite leg heading
        if (wrapped > Math.PI * 0.5) {
            wrapped -= (float) Math.PI;
        } else if (wrapped < -Math.PI * 0.5) {
            wrapped += (float) Math.PI;
        }
        float clamped = Math.max(-maxWarpRad, Math.min(maxWarpRad, wrapped)) * w;
        if (Math.abs(clamped) <= 1.0E-5F) {
            return 0.0F;
        }

        SkeletonBinding binding = pose.binding();
        int lowerIdx = binding.indexOf(lowerBodyBone);
        if (lowerIdx >= 0) {
            addYaw(pose, binding, lowerIdx, clamped);
        }
        if (!spineCounterBones.isEmpty()) {
            float perSpine = -clamped / spineCounterBones.size();
            for (String spineName : spineCounterBones) {
                int sIdx = binding.indexOf(spineName);
                if (sIdx >= 0) {
                    addYaw(pose, binding, sIdx, perSpine);
                }
            }
        }
        return clamped;
    }

    private static void addYaw(PoseBuffer pose, SkeletonBinding binding, int idx, float deltaY) {
        SkeletonBinding.Bone b = binding.bone(idx);
        float rx = pose.hasRotation(idx) ? pose.rotationX(idx) : b.bindRotX();
        float ry = pose.hasRotation(idx) ? pose.rotationY(idx) : b.bindRotY();
        float rz = pose.hasRotation(idx) ? pose.rotationZ(idx) : b.bindRotZ();
        pose.setRotation(idx, rx, ry + deltaY, rz);
    }

    private static float wrapRadians(float rad) {
        double r = rad % (2.0 * Math.PI);
        if (r > Math.PI) r -= 2.0 * Math.PI;
        if (r < -Math.PI) r += 2.0 * Math.PI;
        return (float) r;
    }
}
