package com.kltyton.bedrockruntime.animation.locomotion;

import java.util.List;
import java.util.Objects;

import com.kltyton.bedrockruntime.animation.pose.PoseBuffer;
import com.kltyton.bedrockruntime.animation.pose.SkeletonBinding;

import net.minecraft.world.phys.Vec3;

/**
 * Terrain slope warping processor adapting pelvis height/tilt and foot alignment to sloped ground
 * normals (K39).
 */
public final class SlopeWarper {
    private final String pelvisBone;
    private final List<String> footBones;
    private final float pelvisPitchFactor;
    private final float pelvisRollFactor;
    private final float maxSlopeRad;
    private final float footSpanPixels;

    public SlopeWarper(String pelvisBone, List<String> footBones,
                       float pelvisPitchFactor, float pelvisRollFactor,
                       float maxSlopeDegrees, float footSpanPixels) {
        this.pelvisBone = pelvisBone;
        this.footBones = footBones == null ? List.of() : List.copyOf(footBones);
        this.pelvisPitchFactor = Math.max(0.0F, Math.min(1.0F, pelvisPitchFactor));
        this.pelvisRollFactor = Math.max(0.0F, Math.min(1.0F, pelvisRollFactor));
        this.maxSlopeRad = (float) Math.toRadians(Math.max(0.0F, Math.min(60.0F, maxSlopeDegrees)));
        this.footSpanPixels = Math.max(0.0F, footSpanPixels);
    }

    public record SlopeAdjustment(float slopePitchRad, float slopeRollRad, float pelvisDropPixels) {
    }

    /**
     * Computes slope pitch/roll relative to {@code entityForward} from {@code groundNormal} and
     * applies pelvis drop/tilt plus foot alignment into {@code pose}.
     */
    public SlopeAdjustment apply(PoseBuffer pose, Vec3 groundNormal, Vec3 entityForward, float alpha) {
        Objects.requireNonNull(pose, "pose");
        float w = Math.max(0.0F, Math.min(1.0F, alpha));
        if (groundNormal == null || groundNormal.lengthSqr() <= 1.0E-8 || w <= 1.0E-5F) {
            return new SlopeAdjustment(0.0F, 0.0F, 0.0F);
        }
        Vec3 n = groundNormal.normalize();
        Vec3 fwd = (entityForward == null || entityForward.horizontalDistanceSqr() <= 1.0E-8)
                ? new Vec3(0.0, 0.0, 1.0)
                : new Vec3(entityForward.x, 0.0, entityForward.z).normalize();
        Vec3 right = new Vec3(0.0, 1.0, 0.0).cross(fwd).normalize();

        float rawPitch = (float) Math.atan2(n.dot(fwd), Math.max(1.0E-4, n.y));
        float rawRoll = (float) Math.atan2(n.dot(right), Math.max(1.0E-4, n.y));
        float pitch = Math.max(-maxSlopeRad, Math.min(maxSlopeRad, rawPitch)) * w;
        float roll = Math.max(-maxSlopeRad, Math.min(maxSlopeRad, rawRoll)) * w;
        float slopeMag = (float) Math.hypot(pitch, roll);
        float pelvisDrop = footSpanPixels * (float) Math.sin(slopeMag);

        SkeletonBinding binding = pose.binding();
        if (pelvisBone != null) {
            int pIdx = binding.indexOf(pelvisBone);
            if (pIdx >= 0) {
                SkeletonBinding.Bone b = binding.bone(pIdx);
                float rx = pose.hasRotation(pIdx) ? pose.rotationX(pIdx) : b.bindRotX();
                float ry = pose.hasRotation(pIdx) ? pose.rotationY(pIdx) : b.bindRotY();
                float rz = pose.hasRotation(pIdx) ? pose.rotationZ(pIdx) : b.bindRotZ();
                pose.setRotation(pIdx, rx + pitch * pelvisPitchFactor, ry, rz + roll * pelvisRollFactor);

                if (pelvisDrop > 1.0E-4F) {
                    float tx = pose.hasTranslation(pIdx) ? pose.translationX(pIdx) : 0.0F;
                    float ty = pose.hasTranslation(pIdx) ? pose.translationY(pIdx) : 0.0F;
                    float tz = pose.hasTranslation(pIdx) ? pose.translationZ(pIdx) : 0.0F;
                    pose.setTranslation(pIdx, tx, ty - pelvisDrop, tz);
                }
            }
        }

        for (String footName : footBones) {
            int fIdx = binding.indexOf(footName);
            if (fIdx < 0) continue;
            SkeletonBinding.Bone b = binding.bone(fIdx);
            float rx = pose.hasRotation(fIdx) ? pose.rotationX(fIdx) : b.bindRotX();
            float ry = pose.hasRotation(fIdx) ? pose.rotationY(fIdx) : b.bindRotY();
            float rz = pose.hasRotation(fIdx) ? pose.rotationZ(fIdx) : b.bindRotZ();
            pose.setRotation(fIdx, rx + pitch, ry, rz + roll);
        }
        return new SlopeAdjustment(pitch, roll, pelvisDrop);
    }
}
