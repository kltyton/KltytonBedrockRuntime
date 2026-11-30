package com.kltyton.bedrockruntime.animation.ik;

import java.util.List;
import java.util.Objects;

import com.kltyton.bedrockruntime.animation.pose.PoseBuffer;
import com.kltyton.bedrockruntime.animation.pose.SkeletonBinding;

import org.joml.Quaternionf;
import org.joml.Vector3f;

/**
 * Iterative Forward And Backward Reaching Inverse Kinematics (FABRIK) solver for arbitrary multi-bone
 * chains (tails, tentacles, necks, mechanical arms) with optional angular cone limits.
 */
public final class FabrikSolver {
    private static final float EPSILON = 1.0E-5F;

    private FabrikSolver() {
    }

    public record Config(
            List<String> chainBones,
            int maxIterations,
            float tolerance,
            float maxJointBendRadians,
            float weight) {
        public Config {
            chainBones = List.copyOf(Objects.requireNonNull(chainBones, "chainBones"));
            if (chainBones.size() < 2) {
                throw new IllegalArgumentException("FABRIK chain requires at least 2 bones");
            }
            maxIterations = Math.max(1, Math.min(64, maxIterations));
            tolerance = Math.max(1.0E-4F, tolerance);
            maxJointBendRadians = Float.isFinite(maxJointBendRadians) && maxJointBendRadians > 0.0F
                    ? Math.min((float) Math.PI, maxJointBendRadians) : (float) Math.PI;
            weight = Math.max(0.0F, Math.min(1.0F, weight));
        }

        public Config(List<String> chainBones) {
            this(chainBones, 12, 0.005F, (float) Math.PI, 1.0F);
        }
    }

    public static boolean solve(PoseBuffer pose, SkeletonPoseSpace space, Config config, Vector3f targetModelPos) {
        Objects.requireNonNull(pose, "pose");
        Objects.requireNonNull(space, "space");
        Objects.requireNonNull(config, "config");
        Objects.requireNonNull(targetModelPos, "targetModelPos");
        if (config.weight() <= 1.0E-6F) {
            return false;
        }

        SkeletonBinding binding = pose.binding();
        int count = config.chainBones().size();
        int[] indices = new int[count];
        for (int i = 0; i < count; i++) {
            indices[i] = binding.indexOf(config.chainBones().get(i));
            if (indices[i] < 0) {
                return false;
            }
        }

        Vector3f[] positions = new Vector3f[count];
        float[] lengths = new float[count - 1];
        float totalLength = 0.0F;
        for (int i = 0; i < count; i++) {
            positions[i] = space.pivotModelPosition(indices[i], new Vector3f());
        }
        for (int i = 0; i < count - 1; i++) {
            lengths[i] = positions[i].distance(positions[i + 1]);
            totalLength += lengths[i];
        }
        if (totalLength < EPSILON) {
            return false;
        }

        Vector3f rootOrigin = new Vector3f(positions[0]);
        float rootToTarget = rootOrigin.distance(targetModelPos);
        if (rootToTarget >= totalLength) {
            Vector3f dir = new Vector3f(targetModelPos).sub(rootOrigin).normalize();
            for (int i = 0; i < count - 1; i++) {
                positions[i + 1].set(positions[i]).add(new Vector3f(dir).mul(lengths[i]));
            }
        } else {
            float tolSq = config.tolerance() * config.tolerance();
            for (int iter = 0; iter < config.maxIterations(); iter++) {
                if (positions[count - 1].distanceSquared(targetModelPos) <= tolSq) {
                    break;
                }
                // Backward reaching (end -> root).
                positions[count - 1].set(targetModelPos);
                for (int i = count - 2; i >= 0; i--) {
                    Vector3f dir = new Vector3f(positions[i]).sub(positions[i + 1]);
                    if (dir.lengthSquared() > EPSILON * EPSILON) {
                        dir.normalize();
                    } else {
                        dir.set(0.0F, 1.0F, 0.0F);
                    }
                    positions[i].set(positions[i + 1]).add(dir.mul(lengths[i]));
                }
                // Forward reaching (root -> end) with optional cone bend limit.
                positions[0].set(rootOrigin);
                Vector3f prevDir = null;
                for (int i = 0; i < count - 1; i++) {
                    Vector3f dir = new Vector3f(positions[i + 1]).sub(positions[i]);
                    if (dir.lengthSquared() > EPSILON * EPSILON) {
                        dir.normalize();
                    } else {
                        dir.set(0.0F, 1.0F, 0.0F);
                    }
                    if (prevDir != null && config.maxJointBendRadians() < (float) Math.PI - 1.0E-3F) {
                        dir = clampDirectionCone(prevDir, dir, config.maxJointBendRadians());
                    }
                    positions[i + 1].set(positions[i]).add(new Vector3f(dir).mul(lengths[i]));
                    prevDir = dir;
                }
            }
        }

        // Write solved segment directions back as minimal rotation deltas along the chain.
        for (int i = 0; i < count - 1; i++) {
            Vector3f curA = space.pivotModelPosition(indices[i], new Vector3f());
            Vector3f curB = space.pivotModelPosition(indices[i + 1], new Vector3f());
            Vector3f curDir = curB.sub(curA);
            Vector3f targetDir = new Vector3f(positions[i + 1]).sub(positions[i]);
            if (curDir.lengthSquared() <= EPSILON * EPSILON || targetDir.lengthSquared() <= EPSILON * EPSILON) {
                continue;
            }
            curDir.normalize();
            targetDir.normalize();
            Quaternionf delta = new Quaternionf().rotationTo(curDir, targetDir);
            space.applyModelDeltaRotation(pose, indices[i], delta, config.weight());
        }
        return true;
    }

    private static Vector3f clampDirectionCone(Vector3f axis, Vector3f dir, float maxAngle) {
        float dot = Math.max(-1.0F, Math.min(1.0F, axis.dot(dir)));
        float angle = (float) Math.acos(dot);
        if (angle <= maxAngle || angle < EPSILON) {
            return dir;
        }
        Vector3f rotAxis = new Vector3f(axis).cross(dir);
        if (rotAxis.lengthSquared() < EPSILON * EPSILON) {
            return dir;
        }
        rotAxis.normalize();
        return new Quaternionf().fromAxisAngleRad(rotAxis, maxAngle).transform(new Vector3f(axis)).normalize();
    }
}
