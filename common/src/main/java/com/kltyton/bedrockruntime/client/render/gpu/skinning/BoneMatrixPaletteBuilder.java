package com.kltyton.bedrockruntime.client.render.gpu.skinning;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.Arrays;
import java.util.Objects;

import org.joml.Matrix4f;
import org.joml.Vector3f;

/**
 * Packs skeletal skinning matrices ({@code currentBoneModelMatrix * inverseBindMatrix}) into a
 * flat {@code RGBA32_FLOAT} texel stream (3 texels = 12 floats = 48 bytes per bone, row-major 3x4 affine).
 *
 * <p>Also exposes {@link #skinPositionCpu} and {@link #skinNormalCpu} using identical LBS math for
 * fallback paths and deterministic unit tests.</p>
 */
public final class BoneMatrixPaletteBuilder {
    public static final int TEXELS_PER_BONE = 3;
    public static final int FLOATS_PER_BONE = 12;
    public static final int BYTES_PER_BONE = 48;

    private float[] data = new float[64 * FLOATS_PER_BONE];
    private int boneCount;

    public void reset() {
        boneCount = 0;
    }

    public int boneCount() {
        return boneCount;
    }

    public int texelCount() {
        return boneCount * TEXELS_PER_BONE;
    }

    /**
     * Appends one skeleton's skinning matrices ({@code modelMatrices[i] * mesh.inverseBindMatrix(i)})
     * and returns the starting texel offset into the {@code BonePalette} texel buffer.
     */
    public int appendSkeleton(SkinnedMeshData mesh, Matrix4f[] boneModelMatrices) {
        Objects.requireNonNull(mesh, "mesh");
        Objects.requireNonNull(boneModelMatrices, "boneModelMatrices");
        int startTexel = boneCount * TEXELS_PER_BONE;
        int n = Math.min(mesh.inverseBindCount(), boneModelMatrices.length);
        ensureCapacity(boneCount + n);
        Matrix4f skin = new Matrix4f();
        for (int i = 0; i < n; i++) {
            Matrix4f current = boneModelMatrices[i];
            if (current != null) {
                current.mul(mesh.inverseBindMatrix(i), skin);
            } else {
                skin.identity();
            }
            writeAffine3x4(skin, boneCount + i);
        }
        boneCount += n;
        return startTexel;
    }

    /**
     * Appends already-multiplied skinning matrices directly and returns the starting texel offset.
     */
    public int appendSkinMatrices(Matrix4f[] skinMatrices) {
        Objects.requireNonNull(skinMatrices, "skinMatrices");
        int startTexel = boneCount * TEXELS_PER_BONE;
        ensureCapacity(boneCount + skinMatrices.length);
        for (int i = 0; i < skinMatrices.length; i++) {
            writeAffine3x4(skinMatrices[i] == null ? new Matrix4f() : skinMatrices[i], boneCount + i);
        }
        boneCount += skinMatrices.length;
        return startTexel;
    }

    public ByteBuffer buildByteBuffer() {
        int floats = Math.max(FLOATS_PER_BONE, boneCount * FLOATS_PER_BONE);
        ByteBuffer buf = ByteBuffer.allocateDirect(floats * Float.BYTES).order(ByteOrder.nativeOrder());
        if (boneCount == 0) {
            // Write one identity matrix so samplers always bind a non-empty valid buffer.
            buf.putFloat(1).putFloat(0).putFloat(0).putFloat(0);
            buf.putFloat(0).putFloat(1).putFloat(0).putFloat(0);
            buf.putFloat(0).putFloat(0).putFloat(1).putFloat(0);
        } else {
            for (int i = 0; i < boneCount * FLOATS_PER_BONE; i++) {
                buf.putFloat(data[i]);
            }
        }
        buf.flip();
        return buf;
    }

    /** CPU Linear Blend Skinning equivalent of the vertex shader math (for fallback & verification). */
    public Vector3f skinPositionCpu(int startTexel, int b0, int b1, int b2, int b3,
                                    float w0, float w1, float w2, float w3,
                                    Vector3f bindPos, Vector3f target) {
        float x = 0.0F, y = 0.0F, z = 0.0F;
        int[] bones = { b0, b1, b2, b3 };
        float[] weights = { w0, w1, w2, w3 };
        for (int k = 0; k < 4; k++) {
            float w = weights[k];
            if (w <= 0.0F) continue;
            int base = (startTexel / TEXELS_PER_BONE + bones[k]) * FLOATS_PER_BONE;
            if (base < 0 || base + 11 >= boneCount * FLOATS_PER_BONE) continue;
            x += w * (data[base] * bindPos.x + data[base + 1] * bindPos.y + data[base + 2] * bindPos.z + data[base + 3]);
            y += w * (data[base + 4] * bindPos.x + data[base + 5] * bindPos.y + data[base + 6] * bindPos.z + data[base + 7]);
            z += w * (data[base + 8] * bindPos.x + data[base + 9] * bindPos.y + data[base + 10] * bindPos.z + data[base + 11]);
        }
        return target.set(x, y, z);
    }

    public Vector3f skinNormalCpu(int startTexel, int b0, int b1, int b2, int b3,
                                  float w0, float w1, float w2, float w3,
                                  Vector3f bindNormal, Vector3f target) {
        float x = 0.0F, y = 0.0F, z = 0.0F;
        int[] bones = { b0, b1, b2, b3 };
        float[] weights = { w0, w1, w2, w3 };
        for (int k = 0; k < 4; k++) {
            float w = weights[k];
            if (w <= 0.0F) continue;
            int base = (startTexel / TEXELS_PER_BONE + bones[k]) * FLOATS_PER_BONE;
            if (base < 0 || base + 11 >= boneCount * FLOATS_PER_BONE) continue;
            x += w * (data[base] * bindNormal.x + data[base + 1] * bindNormal.y + data[base + 2] * bindNormal.z);
            y += w * (data[base + 4] * bindNormal.x + data[base + 5] * bindNormal.y + data[base + 6] * bindNormal.z);
            z += w * (data[base + 8] * bindNormal.x + data[base + 9] * bindNormal.y + data[base + 10] * bindNormal.z);
        }
        target.set(x, y, z);
        return target.lengthSquared() > 1.0E-12F ? target.normalize() : target.set(0.0F, 1.0F, 0.0F);
    }

    private void writeAffine3x4(Matrix4f m, int boneSlot) {
        int o = boneSlot * FLOATS_PER_BONE;
        // Row 0: m00, m10, m20, m30
        data[o] = safe(m.m00());
        data[o + 1] = safe(m.m10());
        data[o + 2] = safe(m.m20());
        data[o + 3] = safe(m.m30());
        // Row 1: m01, m11, m21, m31
        data[o + 4] = safe(m.m01());
        data[o + 5] = safe(m.m11());
        data[o + 6] = safe(m.m21());
        data[o + 7] = safe(m.m31());
        // Row 2: m02, m12, m22, m32
        data[o + 8] = safe(m.m02());
        data[o + 9] = safe(m.m12());
        data[o + 10] = safe(m.m22());
        data[o + 11] = safe(m.m32());
    }

    private void ensureCapacity(int requiredBones) {
        int neededFloats = requiredBones * FLOATS_PER_BONE;
        if (neededFloats <= data.length) {
            return;
        }
        int next = Math.max(neededFloats, data.length * 2);
        data = Arrays.copyOf(data, next);
    }

    private static float safe(float v) {
        return Float.isFinite(v) ? v : 0.0F;
    }
}
