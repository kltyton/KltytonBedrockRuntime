package com.kltyton.bedrockruntime.physics.ragdoll;

import java.util.Map;
import java.util.Objects;
import java.util.Set;

import com.kltyton.bedrockruntime.animation.ik.SkeletonPoseSpace;
import com.kltyton.bedrockruntime.animation.pose.PoseBuffer;
import com.kltyton.bedrockruntime.animation.pose.SkeletonBinding;

import org.joml.Matrix4f;
import org.joml.Quaternionf;
import org.joml.Vector3f;

/**
 * Synchronizes a {@link RagdollXpbdSolver} with an animated {@link PoseBuffer} and writes solved
 * physics bone orientations back into {@link PoseBuffer} with configurable blend weights.
 */
public final class RagdollPoseBlender {
    private static final float BLOCK_TO_PIXEL = 16.0F;

    private RagdollPoseBlender() {
    }

    /** Seeds every ragdoll body from the current animated skeleton pose in world space. */
    public static void seedFromPose(RagdollXpbdSolver solver, PoseBuffer pose,
                                    Matrix4f rootWorldTransform, Vector3f initialVelocity) {
        Objects.requireNonNull(solver, "solver");
        Objects.requireNonNull(pose, "pose");
        Objects.requireNonNull(rootWorldTransform, "rootWorldTransform");

        SkeletonPoseSpace space = new SkeletonPoseSpace(pose.binding());
        space.computeFromPose(pose);
        Quaternionf rootRot = rootWorldTransform.getNormalizedRotation(new Quaternionf());
        SkeletonBinding binding = pose.binding();

        for (int i = 0; i < binding.size(); i++) {
            String boneName = binding.bone(i).name();
            RagdollBody body = solver.body(boneName);
            if (body == null) continue;
            Vector3f modelPos = space.pivotModelPosition(i, new Vector3f());
            Vector3f worldPos = rootWorldTransform.transformPosition(modelPos, new Vector3f());
            Quaternionf worldRot = new Quaternionf(rootRot).mul(space.boneModelRotation(i, new Quaternionf())).normalize();
            body.teleport(worldPos, worldRot, initialVelocity);
        }
    }

    /**
     * Blends solved {@link RagdollXpbdSolver} world orientations into {@code pose} for all active
     * physics bones (or every bone when {@code activeBoneMask} is null/empty).
     */
    public static void applyToPose(RagdollXpbdSolver solver, PoseBuffer pose, Matrix4f rootWorldTransform,
                                   Set<String> activeBoneMask, float blendWeight) {
        float w = Math.max(0.0F, Math.min(1.0F, blendWeight));
        if (w <= 1.0E-5F) {
            return;
        }
        SkeletonBinding binding = pose.binding();
        SkeletonPoseSpace space = new SkeletonPoseSpace(pose.binding());
        space.computeFromPose(pose);

        Matrix4f invRoot = new Matrix4f(rootWorldTransform).invert();
        Quaternionf invRootRot = rootWorldTransform.getNormalizedRotation(new Quaternionf()).conjugate();

        for (int i = 0; i < binding.size(); i++) {
            SkeletonBinding.Bone bone = binding.bone(i);
            if (activeBoneMask != null && !activeBoneMask.isEmpty() && !activeBoneMask.contains(bone.name())) {
                continue;
            }
            RagdollBody body = solver.body(bone.name());
            if (body == null) {
                continue;
            }
            Quaternionf targetModelRot = new Quaternionf(invRootRot).mul(body.orientation(new Quaternionf())).normalize();
            Quaternionf currentModelRot = space.boneModelRotation(i, new Quaternionf());
            space.setBoneModelRotation(pose, i, currentModelRot.slerp(targetModelRot, w));

            // For root bones, also blend root translation offset from ragdoll body position.
            if (binding.parentIndex(i) < 0 && !body.isKinematic()) {
                Vector3f ragdollModelPos = invRoot.transformPosition(body.position(new Vector3f()), new Vector3f());
                Vector3f bindPivotModel = new Vector3f(bone.pivotX() / 16.0F, bone.pivotY() / 16.0F, bone.pivotZ() / 16.0F);
                Vector3f offsetPixels = ragdollModelPos.sub(bindPivotModel).mul(BLOCK_TO_PIXEL);
                Vector3f curTrans = pose.hasTranslation(i) ? pose.translation(i, new Vector3f()) : new Vector3f();
                pose.setTranslation(i, curTrans.lerp(offsetPixels, w));
                space.recomputeSubtree(pose, i);
            }
        }
    }

    /** Extracts target animated world orientations for partial powered ragdoll springs. */
    public static Map<String, Quaternionf> extractTargetWorldOrientations(PoseBuffer pose, Matrix4f rootWorldTransform) {
        SkeletonPoseSpace space = new SkeletonPoseSpace(pose.binding());
        space.computeFromPose(pose);
        Quaternionf rootRot = rootWorldTransform.getNormalizedRotation(new Quaternionf());
        SkeletonBinding binding = pose.binding();
        Map<String, Quaternionf> map = new java.util.HashMap<>(binding.size());
        for (int i = 0; i < binding.size(); i++) {
            Quaternionf worldRot = new Quaternionf(rootRot).mul(space.boneModelRotation(i, new Quaternionf())).normalize();
            map.put(binding.bone(i).name(), worldRot);
        }
        return map;
    }
}
