package com.kltyton.bedrockruntime.animation.ik;

import java.util.List;
import java.util.Objects;

import com.kltyton.bedrockruntime.animation.pose.PoseBuffer;
import com.kltyton.bedrockruntime.animation.pose.SkeletonBinding;

import org.joml.Quaternionf;
import org.joml.Vector3f;

/**
 * Multi-bone weighted LookAt / Aim IK solver (for heads, necks, turrets, and weapon spines)
 * with yaw/pitch angular clamping.
 */
public final class AimIkSolver {
    private static final float EPSILON = 1.0E-5F;

    private AimIkSolver() {
    }

    public record BoneWeight(String boneName, float weight) {
        public BoneWeight {
            Objects.requireNonNull(boneName, "boneName");
            weight = Math.max(0.0F, Math.min(1.0F, weight));
        }
    }

    public record Config(
            List<BoneWeight> bones,
            Vector3f localForwardAxis,
            float maxAngleRadians,
            float globalWeight) {
        public Config {
            bones = List.copyOf(Objects.requireNonNull(bones, "bones"));
            localForwardAxis = new Vector3f(localForwardAxis == null ? new Vector3f(0.0F, 0.0F, -1.0F) : localForwardAxis).normalize();
            maxAngleRadians = Math.max(0.0F, Math.min((float) Math.PI, maxAngleRadians));
            globalWeight = Math.max(0.0F, Math.min(1.0F, globalWeight));
        }
    }

    public static boolean solve(PoseBuffer pose, SkeletonPoseSpace space, Config config, Vector3f targetModelPos) {
        Objects.requireNonNull(pose, "pose");
        Objects.requireNonNull(space, "space");
        Objects.requireNonNull(config, "config");
        Objects.requireNonNull(targetModelPos, "targetModelPos");
        if (config.globalWeight() <= 1.0E-6F || config.bones().isEmpty()) {
            return false;
        }
        SkeletonBinding binding = pose.binding();
        boolean modified = false;
        for (BoneWeight entry : config.bones()) {
            float effectiveWeight = entry.weight() * config.globalWeight();
            if (effectiveWeight <= 1.0E-6F) {
                continue;
            }
            int idx = binding.indexOf(entry.boneName());
            if (idx < 0) {
                continue;
            }
            Vector3f bonePos = space.pivotModelPosition(idx, new Vector3f());
            Vector3f desiredDir = new Vector3f(targetModelPos).sub(bonePos);
            if (desiredDir.lengthSquared() <= EPSILON * EPSILON) {
                continue;
            }
            desiredDir.normalize();

            Quaternionf boneRot = space.boneModelRotation(idx, new Quaternionf());
            Vector3f curForward = boneRot.transform(new Vector3f(config.localForwardAxis())).normalize();
            float dot = Math.max(-1.0F, Math.min(1.0F, curForward.dot(desiredDir)));
            float angle = (float) Math.acos(dot);
            if (angle <= EPSILON) {
                continue;
            }
            float clampedAngle = Math.min(angle, config.maxAngleRadians());
            Vector3f axis = new Vector3f(curForward).cross(desiredDir);
            if (axis.lengthSquared() <= EPSILON * EPSILON) {
                continue;
            }
            axis.normalize();
            Quaternionf delta = new Quaternionf().fromAxisAngleRad(axis, clampedAngle);
            space.applyModelDeltaRotation(pose, idx, delta, effectiveWeight);
            modified = true;
        }
        return modified;
    }
}
