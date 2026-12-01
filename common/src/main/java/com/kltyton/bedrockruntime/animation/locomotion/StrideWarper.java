package com.kltyton.bedrockruntime.animation.locomotion;

import java.util.List;
import java.util.Objects;

import com.kltyton.bedrockruntime.animation.pose.PoseBuffer;
import com.kltyton.bedrockruntime.animation.pose.SkeletonBinding;

/**
 * Stride warping processor scaling leg swing amplitude and compensating pelvis height from
 * {@code actualSpeed / authoredSpeed} (K37).
 */
public final class StrideWarper {
    private final String pelvisBone;
    private final List<String> legBones;
    private final float authoredSpeed;
    private final float minScale;
    private final float maxScale;
    private final float legLengthPixels;

    public StrideWarper(String pelvisBone, List<String> legBones, float authoredSpeed,
                        float minScale, float maxScale, float legLengthPixels) {
        this.pelvisBone = pelvisBone;
        this.legBones = legBones == null ? List.of() : List.copyOf(legBones);
        this.authoredSpeed = Math.max(0.05F, authoredSpeed);
        this.minScale = Math.max(0.05F, minScale);
        this.maxScale = Math.max(this.minScale, maxScale);
        this.legLengthPixels = Math.max(1.0F, legLengthPixels);
    }

    public float computeStrideScale(float actualSpeed) {
        float ratio = Math.max(0.0F, actualSpeed) / authoredSpeed;
        return Math.max(minScale, Math.min(maxScale, ratio));
    }

    /** Applies stride scale to leg pitch swings and adjusts pelvis height to keep feet planted. */
    public float apply(PoseBuffer pose, float actualSpeed) {
        Objects.requireNonNull(pose, "pose");
        float scale = computeStrideScale(actualSpeed);
        if (Math.abs(scale - 1.0F) <= 1.0E-4F) {
            return scale;
        }
        SkeletonBinding binding = pose.binding();
        float maxOrigAngle = 0.0F;
        float maxWarpedAngle = 0.0F;

        for (String legName : legBones) {
            int idx = binding.indexOf(legName);
            if (idx < 0 || !pose.hasRotation(idx)) {
                continue;
            }
            SkeletonBinding.Bone bind = binding.bone(idx);
            float origDeltaX = pose.rotationX(idx) - bind.bindRotX();
            float warpedDeltaX = origDeltaX * scale;
            maxOrigAngle = Math.max(maxOrigAngle, Math.abs(origDeltaX));
            maxWarpedAngle = Math.max(maxWarpedAngle, Math.abs(warpedDeltaX));
            pose.setRotation(idx,
                    bind.bindRotX() + warpedDeltaX,
                    pose.rotationY(idx),
                    pose.rotationZ(idx));
        }

        if (pelvisBone != null) {
            int pIdx = binding.indexOf(pelvisBone);
            if (pIdx >= 0 && maxOrigAngle > 1.0E-4F) {
                float origDrop = legLengthPixels * (1.0F - (float) Math.cos(Math.min(1.2F, maxOrigAngle)));
                float warpedDrop = legLengthPixels * (1.0F - (float) Math.cos(Math.min(1.2F, maxWarpedAngle)));
                float deltaY = origDrop - warpedDrop;
                float tx = pose.hasTranslation(pIdx) ? pose.translationX(pIdx) : 0.0F;
                float ty = pose.hasTranslation(pIdx) ? pose.translationY(pIdx) : 0.0F;
                float tz = pose.hasTranslation(pIdx) ? pose.translationZ(pIdx) : 0.0F;
                pose.setTranslation(pIdx, tx, ty + deltaY, tz);
            }
        }
        return scale;
    }
}
