package com.kltyton.bedrockruntime.animation.constraint;

import java.util.Objects;

import com.kltyton.bedrockruntime.animation.ik.AimIkSolver;
import com.kltyton.bedrockruntime.animation.ik.SkeletonPoseSpace;
import com.kltyton.bedrockruntime.animation.pose.PoseBuffer;
import com.kltyton.bedrockruntime.animation.pose.SkeletonBinding;

import org.joml.Quaternionf;
import org.joml.Vector3f;

/**
 * Deterministic post-pose bone constraints runnable identically on both server and client.
 */
public sealed interface BoneConstraint permits
        BoneConstraint.HingeConstraint,
        BoneConstraint.SwingTwistConstraint,
        BoneConstraint.CopyTransformConstraint,
        BoneConstraint.AimConstraint,
        BoneConstraint.ParentConstraint {

    void apply(PoseBuffer pose, SkeletonPoseSpace space);

    /**
     * Restricts a bone's local rotation (relative to its bind rotation) to a single hinge axis within [minRad, maxRad].
     */
    record HingeConstraint(String boneName, Vector3f localAxis, float minAngleRad, float maxAngleRad)
            implements BoneConstraint {
        public HingeConstraint {
            Objects.requireNonNull(boneName, "boneName");
            localAxis = new Vector3f(Objects.requireNonNull(localAxis, "localAxis")).normalize();
            if (minAngleRad > maxAngleRad) {
                throw new IllegalArgumentException("minAngleRad must be <= maxAngleRad");
            }
        }

        @Override
        public void apply(PoseBuffer pose, SkeletonPoseSpace space) {
            int idx = pose.binding().indexOf(boneName);
            if (idx < 0) return;
            SkeletonBinding.Bone bind = pose.binding().bone(idx);
            Quaternionf bindQ = new Quaternionf().rotateZYX(bind.bindRotZ(), bind.bindRotY(), bind.bindRotX());
            Quaternionf curQ = SkeletonPoseSpace.localRotationQuaternion(pose, idx);
            Quaternionf delta = new Quaternionf(bindQ).conjugate().mul(curQ).normalize();

            // Project rotation onto the hinge axis (twist decomposition).
            Quaternionf twist = extractTwist(delta, localAxis);
            float angle = signedTwistAngle(twist, localAxis);
            float clamped = Math.max(minAngleRad, Math.min(maxAngleRad, angle));
            Quaternionf constrained = new Quaternionf(bindQ)
                    .mul(new Quaternionf().fromAxisAngleRad(localAxis, clamped)).normalize();
            pose.setRotationQuaternion(idx, constrained);
            space.recomputeSubtree(pose, idx);
        }
    }

    /**
     * Decomposes a bone's bind-relative local rotation into swing (cone around twist axis) and twist
     * (roll around twist axis), clamping each independently.
     */
    record SwingTwistConstraint(String boneName, Vector3f twistAxis,
                                float maxSwingRad, float minTwistRad, float maxTwistRad)
            implements BoneConstraint {
        public SwingTwistConstraint {
            Objects.requireNonNull(boneName, "boneName");
            twistAxis = new Vector3f(Objects.requireNonNull(twistAxis, "twistAxis")).normalize();
            maxSwingRad = Math.max(0.0F, Math.min((float) Math.PI, maxSwingRad));
            if (minTwistRad > maxTwistRad) {
                throw new IllegalArgumentException("minTwistRad must be <= maxTwistRad");
            }
        }

        @Override
        public void apply(PoseBuffer pose, SkeletonPoseSpace space) {
            int idx = pose.binding().indexOf(boneName);
            if (idx < 0) return;
            SkeletonBinding.Bone bind = pose.binding().bone(idx);
            Quaternionf bindQ = new Quaternionf().rotateZYX(bind.bindRotZ(), bind.bindRotY(), bind.bindRotX());
            Quaternionf curQ = SkeletonPoseSpace.localRotationQuaternion(pose, idx);
            Quaternionf delta = new Quaternionf(bindQ).conjugate().mul(curQ).normalize();
            if (delta.w < 0.0F) {
                delta.set(-delta.x, -delta.y, -delta.z, -delta.w);
            }

            Quaternionf twist = extractTwist(delta, twistAxis);
            Quaternionf swing = new Quaternionf(delta).mul(new Quaternionf(twist).conjugate()).normalize();
            if (swing.w < 0.0F) {
                swing.set(-swing.x, -swing.y, -swing.z, -swing.w);
            }

            float twistAngle = signedTwistAngle(twist, twistAxis);
            float clampedTwist = Math.max(minTwistRad, Math.min(maxTwistRad, twistAngle));
            Quaternionf finalTwist = new Quaternionf().fromAxisAngleRad(twistAxis, clampedTwist);

            float swingAngle = 2.0F * (float) Math.acos(Math.max(-1.0F, Math.min(1.0F, swing.w)));
            Quaternionf finalSwing = swing;
            if (swingAngle > maxSwingRad && swingAngle > 1.0E-5F) {
                Vector3f swingAxis = new Vector3f(swing.x, swing.y, swing.z);
                if (swingAxis.lengthSquared() > 1.0E-10F) {
                    swingAxis.normalize();
                    finalSwing = new Quaternionf().fromAxisAngleRad(swingAxis, maxSwingRad);
                }
            }

            Quaternionf result = new Quaternionf(bindQ).mul(finalSwing).mul(finalTwist).normalize();
            pose.setRotationQuaternion(idx, result);
            space.recomputeSubtree(pose, idx);
        }
    }

    /**
     * Copies selected translation, rotation, and/or scale channels from {@code sourceBone} onto {@code targetBone}.
     */
    record CopyTransformConstraint(String targetBone, String sourceBone,
                                   boolean copyTranslation, boolean copyRotation, boolean copyScale,
                                   float weight) implements BoneConstraint {
        public CopyTransformConstraint {
            Objects.requireNonNull(targetBone, "targetBone");
            Objects.requireNonNull(sourceBone, "sourceBone");
            weight = Math.max(0.0F, Math.min(1.0F, weight));
        }

        @Override
        public void apply(PoseBuffer pose, SkeletonPoseSpace space) {
            int src = pose.binding().indexOf(sourceBone);
            int dst = pose.binding().indexOf(targetBone);
            if (src < 0 || dst < 0 || weight <= 1.0E-6F) return;
            if (copyTranslation && pose.hasTranslation(src)) {
                Vector3f st = pose.translation(src, new Vector3f());
                Vector3f dt = pose.hasTranslation(dst) ? pose.translation(dst, new Vector3f()) : new Vector3f();
                pose.setTranslation(dst, dt.lerp(st, weight));
            }
            if (copyRotation) {
                Quaternionf sq = SkeletonPoseSpace.localRotationQuaternion(pose, src);
                Quaternionf dq = SkeletonPoseSpace.localRotationQuaternion(pose, dst);
                pose.setRotationQuaternion(dst, dq.slerp(sq, weight));
            }
            if (copyScale && pose.hasScale(src)) {
                Vector3f ss = pose.scale(src, new Vector3f());
                Vector3f ds = pose.hasScale(dst) ? pose.scale(dst, new Vector3f()) : new Vector3f(1, 1, 1);
                pose.setScale(dst, ds.lerp(ss, weight));
            }
            space.recomputeSubtree(pose, dst);
        }
    }

    /**
     * Orients {@code boneName} to aim toward {@code targetBone} in model space.
     */
    record AimConstraint(String boneName, String targetBone, Vector3f localForwardAxis,
                         float maxAngleRad, float weight) implements BoneConstraint {
        public AimConstraint {
            Objects.requireNonNull(boneName, "boneName");
            Objects.requireNonNull(targetBone, "targetBone");
            localForwardAxis = new Vector3f(localForwardAxis == null ? new Vector3f(0, 0, -1) : localForwardAxis).normalize();
            weight = Math.max(0.0F, Math.min(1.0F, weight));
        }

        @Override
        public void apply(PoseBuffer pose, SkeletonPoseSpace space) {
            int targetIdx = pose.binding().indexOf(targetBone);
            if (targetIdx < 0) return;
            Vector3f targetPos = space.pivotModelPosition(targetIdx, new Vector3f());
            AimIkSolver.Config cfg = new AimIkSolver.Config(
                    java.util.List.of(new AimIkSolver.BoneWeight(boneName, 1.0F)),
                    localForwardAxis, maxAngleRad, weight);
            AimIkSolver.solve(pose, space, cfg, targetPos);
        }
    }

    /**
     * Drives {@code targetBone}'s model-space rotation toward a dynamic {@code parentBone}'s model-space rotation
     * (space-switching weapon/prop parent constraint).
     */
    record ParentConstraint(String targetBone, String parentBone, Quaternionf offsetRotation, float weight)
            implements BoneConstraint {
        public ParentConstraint {
            Objects.requireNonNull(targetBone, "targetBone");
            Objects.requireNonNull(parentBone, "parentBone");
            offsetRotation = new Quaternionf(offsetRotation == null ? new Quaternionf() : offsetRotation).normalize();
            weight = Math.max(0.0F, Math.min(1.0F, weight));
        }

        @Override
        public void apply(PoseBuffer pose, SkeletonPoseSpace space) {
            int parentIdx = pose.binding().indexOf(parentBone);
            int targetIdx = pose.binding().indexOf(targetBone);
            if (parentIdx < 0 || targetIdx < 0 || weight <= 1.0E-6F) return;
            Quaternionf desired = space.boneModelRotation(parentIdx, new Quaternionf()).mul(offsetRotation).normalize();
            Quaternionf current = space.boneModelRotation(targetIdx, new Quaternionf());
            space.setBoneModelRotation(pose, targetIdx, current.slerp(desired, weight));
        }
    }

    static Quaternionf extractTwist(Quaternionf q, Vector3f axis) {
        Vector3f r = new Vector3f(q.x, q.y, q.z);
        float proj = r.dot(axis);
        Quaternionf twist = new Quaternionf(axis.x * proj, axis.y * proj, axis.z * proj, q.w);
        if (twist.lengthSquared() < 1.0E-10F) {
            return new Quaternionf();
        }
        return twist.normalize();
    }

    static float signedTwistAngle(Quaternionf twist, Vector3f axis) {
        Quaternionf norm = new Quaternionf(twist).normalize();
        if (norm.w < 0.0F) {
            norm.set(-norm.x, -norm.y, -norm.z, -norm.w);
        }
        float sinHalf = (float) Math.sqrt(Math.max(0.0F, 1.0F - norm.w * norm.w));
        float angle = 2.0F * (float) Math.atan2(sinHalf, norm.w);
        float sign = norm.x * axis.x + norm.y * axis.y + norm.z * axis.z;
        return sign < 0.0F ? -angle : angle;
    }
}
