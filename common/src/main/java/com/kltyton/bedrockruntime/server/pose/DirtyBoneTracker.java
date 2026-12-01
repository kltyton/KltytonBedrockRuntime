package com.kltyton.bedrockruntime.server.pose;

import java.util.BitSet;
import java.util.Objects;

import com.kltyton.bedrockruntime.animation.pose.PoseBuffer;
import com.kltyton.bedrockruntime.animation.pose.SkeletonBinding;

import org.joml.Matrix4f;
import org.joml.Vector3f;

/**
 * Topological dirty-bone propagation tracker (K11).
 *
 * <p>Caches per-bone local and world matrices across evaluation ticks. Only bones whose local TRS
 * changed beyond {@code EPSILON} or whose ancestor became dirty (or whose entity root transform
 * moved) recompute their world {@link Matrix4f}; unchanged subtrees reuse cached world matrices
 * with zero matrix multiplications.</p>
 */
public final class DirtyBoneTracker {
    private static final float EPSILON = 1.0E-5F;

    private final int boneCount;
    private final Matrix4f cachedRoot = new Matrix4f();
    private final float[] prevTx, prevTy, prevTz;
    private final float[] prevRx, prevRy, prevRz;
    private final float[] prevSx, prevSy, prevSz;
    private final Matrix4f[] cachedLocal;
    private final Matrix4f[] cachedWorld;
    private final BitSet dirty = new BitSet();
    private boolean initialized;
    private long lastSkippedBones;
    private long lastRecomputedBones;

    public DirtyBoneTracker(SkeletonBinding skeleton) {
        Objects.requireNonNull(skeleton, "skeleton");
        this.boneCount = skeleton.size();
        this.prevTx = new float[boneCount];
        this.prevTy = new float[boneCount];
        this.prevTz = new float[boneCount];
        this.prevRx = new float[boneCount];
        this.prevRy = new float[boneCount];
        this.prevRz = new float[boneCount];
        this.prevSx = new float[boneCount];
        this.prevSy = new float[boneCount];
        this.prevSz = new float[boneCount];
        this.cachedLocal = new Matrix4f[boneCount];
        this.cachedWorld = new Matrix4f[boneCount];
        for (int i = 0; i < boneCount; i++) {
            this.cachedLocal[i] = new Matrix4f();
            this.cachedWorld[i] = new Matrix4f();
            this.prevSx[i] = 1.0F;
            this.prevSy[i] = 1.0F;
            this.prevSz[i] = 1.0F;
        }
    }

    public int boneCount() {
        return boneCount;
    }

    public void invalidateAll() {
        initialized = false;
        dirty.set(0, boneCount);
    }

    public boolean isBoneDirty(int boneIndex) {
        return dirty.get(boneIndex);
    }

    public long lastSkippedBones() {
        return lastSkippedBones;
    }

    public long lastRecomputedBones() {
        return lastRecomputedBones;
    }

    /**
     * Evaluates topological FK updates into {@link #worldMatrix(int)} using dirty propagation and
     * optional {@link BoneDependencyMask}.
     */
    public void updateWorldMatrices(SkeletonBinding skeleton,
                                    PoseBuffer pose,
                                    Matrix4f rootWorldTransform,
                                    BoneDependencyMask dependencyMask) {
        boolean rootDirty = !initialized || !matrixEquals(cachedRoot, rootWorldTransform);
        if (rootDirty) {
            cachedRoot.set(rootWorldTransform);
        }

        dirty.clear();
        Vector3f tmpT = new Vector3f();
        Vector3f tmpR = new Vector3f();
        Vector3f tmpS = new Vector3f();
        long skipped = 0L;
        long recomputed = 0L;

        for (int i = 0; i < boneCount; i++) {
            if (dependencyMask != null && !dependencyMask.isRequired(i)) {
                skipped++;
                continue;
            }
            SkeletonBinding.Bone bone = skeleton.bone(i);
            int parentIndex = skeleton.parentIndex(i);
            boolean parentDirty = parentIndex < 0 ? rootDirty : dirty.get(parentIndex);

            float tx = 0.0F, ty = 0.0F, tz = 0.0F;
            if (pose.hasTranslation(i)) {
                pose.translation(i, tmpT);
                tx = tmpT.x;
                ty = tmpT.y;
                tz = tmpT.z;
            }
            float rx = bone.bindRotX(), ry = bone.bindRotY(), rz = bone.bindRotZ();
            if (pose.hasRotation(i)) {
                pose.rotation(i, tmpR);
                rx = tmpR.x;
                ry = tmpR.y;
                rz = tmpR.z;
            }
            float sx = 1.0F, sy = 1.0F, sz = 1.0F;
            if (pose.hasScale(i)) {
                pose.scale(i, tmpS);
                sx = tmpS.x;
                sy = tmpS.y;
                sz = tmpS.z;
            }

            boolean localChanged = !initialized
                    || diff(tx, prevTx[i]) || diff(ty, prevTy[i]) || diff(tz, prevTz[i])
                    || diff(rx, prevRx[i]) || diff(ry, prevRy[i]) || diff(rz, prevRz[i])
                    || diff(sx, prevSx[i]) || diff(sy, prevSy[i]) || diff(sz, prevSz[i]);

            if (localChanged) {
                prevTx[i] = tx; prevTy[i] = ty; prevTz[i] = tz;
                prevRx[i] = rx; prevRy[i] = ry; prevRz[i] = rz;
                prevSx[i] = sx; prevSy[i] = sy; prevSz[i] = sz;
                cachedLocal[i].set(ServerWorldPoseBuilder.localBoneMatrix(bone, pose, i, tmpT, tmpR, tmpS));
            }

            if (localChanged || parentDirty) {
                Matrix4f parentMat = parentIndex < 0 ? rootWorldTransform : cachedWorld[parentIndex];
                parentMat.mul(cachedLocal[i], cachedWorld[i]);
                dirty.set(i);
                recomputed++;
            } else {
                skipped++;
            }
        }
        initialized = true;
        lastSkippedBones = skipped;
        lastRecomputedBones = recomputed;
    }

    public Matrix4f worldMatrix(int boneIndex) {
        return cachedWorld[boneIndex];
    }

    private static boolean diff(float a, float b) {
        return Math.abs(a - b) > EPSILON;
    }

    private static boolean matrixEquals(Matrix4f a, Matrix4f b) {
        return !diff(a.m00(), b.m00()) && !diff(a.m01(), b.m01()) && !diff(a.m02(), b.m02()) && !diff(a.m03(), b.m03())
                && !diff(a.m10(), b.m10()) && !diff(a.m11(), b.m11()) && !diff(a.m12(), b.m12()) && !diff(a.m13(), b.m13())
                && !diff(a.m20(), b.m20()) && !diff(a.m21(), b.m21()) && !diff(a.m22(), b.m22()) && !diff(a.m23(), b.m23())
                && !diff(a.m30(), b.m30()) && !diff(a.m31(), b.m31()) && !diff(a.m32(), b.m32()) && !diff(a.m33(), b.m33());
    }
}
