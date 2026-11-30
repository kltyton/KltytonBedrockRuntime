package com.kltyton.bedrockruntime.animation.ik;

import java.util.Objects;

import com.kltyton.bedrockruntime.animation.pose.PoseBuffer;
import com.kltyton.bedrockruntime.animation.pose.SkeletonBinding;

import org.joml.Quaternionf;
import org.joml.Vector3f;

/**
 * Analytical two-bone Inverse Kinematics solver (upper limb -> knee/elbow -> foot/hand) with
 * pole-vector plane control, soft maximum-reach clamping, and blend weight.
 */
public final class TwoBoneIkSolver {
    private static final float EPSILON = 1.0E-5F;

    private TwoBoneIkSolver() {
    }

    public record Config(
            String rootBone,
            String midBone,
            String endBone,
            float maxReachRatio,
            float weight) {
        public Config {
            Objects.requireNonNull(rootBone, "rootBone");
            Objects.requireNonNull(midBone, "midBone");
            Objects.requireNonNull(endBone, "endBone");
            maxReachRatio = Math.max(0.5F, Math.min(0.9995F, maxReachRatio));
            weight = Math.max(0.0F, Math.min(1.0F, weight));
        }

        public Config(String rootBone, String midBone, String endBone) {
            this(rootBone, midBone, endBone, 0.999F, 1.0F);
        }
    }

    /**
     * Solves two-bone IK in model-space block coordinates and writes updated rotations into {@code pose}.
     *
     * @param poleModelPos optional pole vector target in model space controlling bend plane; may be null
     */
    public static boolean solve(PoseBuffer pose, SkeletonPoseSpace space, Config config,
                                Vector3f targetModelPos, Vector3f poleModelPos) {
        Objects.requireNonNull(pose, "pose");
        Objects.requireNonNull(space, "space");
        Objects.requireNonNull(config, "config");
        Objects.requireNonNull(targetModelPos, "targetModelPos");
        if (config.weight() <= 1.0E-6F) {
            return false;
        }
        SkeletonBinding binding = pose.binding();
        int rootIdx = binding.indexOf(config.rootBone());
        int midIdx = binding.indexOf(config.midBone());
        int endIdx = binding.indexOf(config.endBone());
        if (rootIdx < 0 || midIdx < 0 || endIdx < 0) {
            return false;
        }

        Vector3f pA = space.pivotModelPosition(rootIdx, new Vector3f());
        Vector3f pB = space.pivotModelPosition(midIdx, new Vector3f());
        Vector3f pC = space.pivotModelPosition(endIdx, new Vector3f());

        Vector3f ab = new Vector3f(pB).sub(pA);
        Vector3f bc = new Vector3f(pC).sub(pB);
        Vector3f ac = new Vector3f(pC).sub(pA);
        Vector3f at = new Vector3f(targetModelPos).sub(pA);

        float lenAB = ab.length();
        float lenBC = bc.length();
        if (lenAB < EPSILON || lenBC < EPSILON) {
            return false;
        }

        float minDist = Math.abs(lenAB - lenBC) + EPSILON;
        float maxDist = (lenAB + lenBC) * config.maxReachRatio();
        float targetDist = Math.max(minDist, Math.min(maxDist, at.length()));
        if (targetDist < EPSILON) {
            return false;
        }
        Vector3f dirAT = new Vector3f(at).normalize();

        // Law of cosines for desired interior angles at root (angleA) and mid (angleB).
        float cosAngleA = clamp((lenAB * lenAB + targetDist * targetDist - lenBC * lenBC) / (2.0F * lenAB * targetDist), -1.0F, 1.0F);
        float desiredAngleA = (float) Math.acos(cosAngleA);

        // Compute current bend plane normal and align with pole vector if provided.
        Vector3f bendNormal = new Vector3f(ab).cross(bc);
        if (poleModelPos != null) {
            Vector3f ap = new Vector3f(poleModelPos).sub(pA);
            Vector3f poleProj = new Vector3f(ap).sub(new Vector3f(dirAT).mul(ap.dot(dirAT)));
            if (poleProj.lengthSquared() > EPSILON * EPSILON) {
                bendNormal.set(dirAT).cross(poleProj).normalize();
            }
        }
        if (bendNormal.lengthSquared() <= EPSILON * EPSILON) {
            bendNormal.set(dirAT).cross(0.0F, 1.0F, 0.0F);
            if (bendNormal.lengthSquared() <= EPSILON * EPSILON) {
                bendNormal.set(dirAT).cross(1.0F, 0.0F, 0.0F);
            }
        }
        bendNormal.normalize();

        // Compute desired mid joint position on the bend plane.
        Quaternionf rotAFromAT = new Quaternionf().fromAxisAngleRad(bendNormal, -desiredAngleA);
        Vector3f desiredDirAB = rotAFromAT.transform(new Vector3f(dirAT)).normalize();
        Vector3f desiredB = new Vector3f(pA).add(new Vector3f(desiredDirAB).mul(lenAB));
        Vector3f desiredDirBC = new Vector3f(pA).add(new Vector3f(dirAT).mul(targetDist)).sub(desiredB);
        if (desiredDirBC.lengthSquared() <= EPSILON * EPSILON) {
            return false;
        }
        desiredDirBC.normalize();

        // Rotate root bone so AB aligns with desiredDirAB (and matches bend plane twist).
        Vector3f curDirAB = new Vector3f(ab).normalize();
        Quaternionf rootDelta = new Quaternionf().rotationTo(curDirAB, desiredDirAB);
        space.applyModelDeltaRotation(pose, rootIdx, rootDelta, config.weight());

        // Re-read post-root mid->end vector and rotate mid bone onto desiredDirBC.
        Vector3f updatedB = space.pivotModelPosition(midIdx, new Vector3f());
        Vector3f updatedC = space.pivotModelPosition(endIdx, new Vector3f());
        Vector3f curDirBC = updatedC.sub(updatedB);
        if (curDirBC.lengthSquared() > EPSILON * EPSILON) {
            curDirBC.normalize();
            Quaternionf midDelta = new Quaternionf().rotationTo(curDirBC, desiredDirBC);
            space.applyModelDeltaRotation(pose, midIdx, midDelta, config.weight());
        }
        return true;
    }

    private static float clamp(float value, float min, float max) {
        return Math.max(min, Math.min(max, value));
    }
}
