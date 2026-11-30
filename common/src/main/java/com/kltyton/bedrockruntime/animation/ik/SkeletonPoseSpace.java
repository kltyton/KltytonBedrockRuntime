package com.kltyton.bedrockruntime.animation.ik;

import java.util.Objects;

import com.kltyton.bedrockruntime.animation.pose.PoseBuffer;
import com.kltyton.bedrockruntime.animation.pose.SkeletonBinding;
import com.kltyton.bedrockruntime.server.pose.ServerWorldPoseBuilder;

import org.joml.Matrix4f;
import org.joml.Quaternionf;
import org.joml.Vector3f;

/**
 * Scratch-friendly Forward Kinematics helper over a {@link SkeletonBinding} and {@link PoseBuffer}
 * in model-space blocks, supporting pivot queries and model-space rotation writebacks for IK and constraints.
 */
public final class SkeletonPoseSpace {
    private static final float PIXEL_TO_BLOCK = 1.0F / 16.0F;

    private final SkeletonBinding binding;
    private final Matrix4f[] modelMatrices;
    private final Quaternionf[] modelRotations;
    private final Vector3f[] pivotPositions;
    private final Vector3f tmpT = new Vector3f();
    private final Vector3f tmpR = new Vector3f();
    private final Vector3f tmpS = new Vector3f();

    public SkeletonPoseSpace(SkeletonBinding binding) {
        this.binding = Objects.requireNonNull(binding, "binding");
        int n = binding.size();
        this.modelMatrices = new Matrix4f[n];
        this.modelRotations = new Quaternionf[n];
        this.pivotPositions = new Vector3f[n];
        for (int i = 0; i < n; i++) {
            modelMatrices[i] = new Matrix4f();
            modelRotations[i] = new Quaternionf();
            pivotPositions[i] = new Vector3f();
        }
    }

    public SkeletonBinding binding() {
        return binding;
    }

    public void computeFromPose(PoseBuffer pose) {
        int n = binding.size();
        for (int i = 0; i < n; i++) {
            recomputeBone(pose, i);
        }
    }

    public void recomputeBone(PoseBuffer pose, int boneIndex) {
        SkeletonBinding.Bone bone = binding.bone(boneIndex);
        int parent = binding.parentIndex(boneIndex);
        Matrix4f local = ServerWorldPoseBuilder.localBoneMatrix(bone, pose, boneIndex, tmpT, tmpR, tmpS);
        if (parent < 0) {
            modelMatrices[boneIndex].set(local);
        } else {
            modelMatrices[parent].mul(local, modelMatrices[boneIndex]);
        }
        modelMatrices[boneIndex].getNormalizedRotation(modelRotations[boneIndex]);
        float px = bone.pivotX() * PIXEL_TO_BLOCK;
        float py = bone.pivotY() * PIXEL_TO_BLOCK;
        float pz = bone.pivotZ() * PIXEL_TO_BLOCK;
        modelMatrices[boneIndex].transformPosition(px, py, pz, pivotPositions[boneIndex]);
    }

    public void recomputeSubtree(PoseBuffer pose, int rootIndex) {
        recomputeBone(pose, rootIndex);
        int n = binding.size();
        for (int i = rootIndex + 1; i < n; i++) {
            if (binding.isDescendantOf(i, rootIndex)) {
                recomputeBone(pose, i);
            }
        }
    }

    public Vector3f pivotModelPosition(int boneIndex, Vector3f target) {
        return target.set(pivotPositions[boneIndex]);
    }

    public Quaternionf boneModelRotation(int boneIndex, Quaternionf target) {
        return target.set(modelRotations[boneIndex]);
    }

    public Matrix4f boneModelMatrix(int boneIndex, Matrix4f target) {
        return target.set(modelMatrices[boneIndex]);
    }

    /**
     * Applies a model-space delta rotation onto {@code boneIndex} (blended by {@code weight}) and
     * writes the resulting local ZYX Euler rotation back into {@code pose}.
     */
    public void applyModelDeltaRotation(PoseBuffer pose, int boneIndex, Quaternionf modelDelta, float weight) {
        float w = Math.max(0.0F, Math.min(1.0F, weight));
        if (w <= 1.0E-6F) {
            return;
        }
        Quaternionf blendedDelta = new Quaternionf().slerp(modelDelta, w);
        Quaternionf newModelRot = new Quaternionf(blendedDelta).mul(modelRotations[boneIndex]).normalize();
        setBoneModelRotation(pose, boneIndex, newModelRot);
    }

    public void setBoneModelRotation(PoseBuffer pose, int boneIndex, Quaternionf targetModelRot) {
        int parent = binding.parentIndex(boneIndex);
        Quaternionf localRot;
        if (parent < 0) {
            localRot = new Quaternionf(targetModelRot).normalize();
        } else {
            localRot = new Quaternionf(modelRotations[parent]).conjugate().mul(targetModelRot).normalize();
        }
        pose.setRotationQuaternion(boneIndex, localRot);
        recomputeSubtree(pose, boneIndex);
    }

    public static Quaternionf localRotationQuaternion(PoseBuffer pose, int boneIndex) {
        SkeletonBinding.Bone bone = pose.binding().bone(boneIndex);
        Vector3f euler = new Vector3f(bone.bindRotX(), bone.bindRotY(), bone.bindRotZ());
        if (pose.hasRotation(boneIndex)) {
            pose.rotation(boneIndex, euler);
        }
        return new Quaternionf().rotateZYX(euler.z, euler.y, euler.x);
    }
}
