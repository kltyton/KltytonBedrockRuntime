package com.kltyton.bedrockruntime.client.render.gpu.skinning;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.Objects;

import com.kltyton.bedrockruntime.client.model.mesh.MeshVertexSink;
import org.joml.Matrix3f;
import org.joml.Matrix4f;
import org.joml.Vector3f;

/**
 * Immutable GPU-ready interleaved skinned mesh buffers.
 *
 * <p>Per-vertex binary layout (56 bytes, 4-byte aligned):
 * <pre>
 *   offset  0..11: Position    (3 x float32, RGB32_FLOAT)
 *   offset 12..23: Normal      (3 x float32, RGB32_FLOAT)
 *   offset 24..31: UV0         (2 x float32, RG32_FLOAT)
 *   offset 32..39: BoneIndices (4 x uint16,  RGBA16_UINT)
 *   offset 40..55: BoneWeights (4 x float32, RGBA32_FLOAT)
 * </pre></p>
 */
public final class SkinnedMeshData {
    public static final int VERTEX_STRIDE_BYTES = 56;
    public static final int OFFSET_POSITION = 0;
    public static final int OFFSET_NORMAL = 12;
    public static final int OFFSET_UV0 = 24;
    public static final int OFFSET_BONE_INDICES = 32;
    public static final int OFFSET_BONE_WEIGHTS = 40;

    private final String meshId;
    private final long generation;
    private final int vertexCount;
    private final int indexCount;
    private final int boneCount;
    private final byte[] vertexBytes;
    private final int[] indices;
    private final Matrix4f[] inverseBindMatrices;

    public SkinnedMeshData(String meshId, long generation, int vertexCount, int boneCount,
                           byte[] vertexBytes, int[] indices, Matrix4f[] inverseBindMatrices) {
        this.meshId = Objects.requireNonNull(meshId, "meshId");
        this.generation = generation;
        if (vertexCount < 0 || vertexBytes.length != vertexCount * VERTEX_STRIDE_BYTES) {
            throw new IllegalArgumentException("Vertex byte buffer size does not match vertexCount * 56");
        }
        this.vertexCount = vertexCount;
        this.indexCount = Objects.requireNonNull(indices, "indices").length;
        this.boneCount = Math.max(0, boneCount);
        this.vertexBytes = vertexBytes.clone();
        this.indices = indices.clone();
        this.inverseBindMatrices = new Matrix4f[Objects.requireNonNull(inverseBindMatrices, "inverseBindMatrices").length];
        for (int i = 0; i < inverseBindMatrices.length; i++) {
            this.inverseBindMatrices[i] = new Matrix4f(inverseBindMatrices[i]);
        }
    }

    public String meshId() {
        return meshId;
    }

    public long generation() {
        return generation;
    }

    public int vertexCount() {
        return vertexCount;
    }

    public int indexCount() {
        return indexCount;
    }

    public int triangleCount() {
        return indexCount / 3;
    }

    public int boneCount() {
        return boneCount;
    }

    public ByteBuffer createVertexBuffer() {
        ByteBuffer buf = ByteBuffer.allocateDirect(vertexBytes.length).order(ByteOrder.nativeOrder());
        buf.put(vertexBytes);
        buf.flip();
        return buf;
    }

    public ByteBuffer createIndexBuffer() {
        ByteBuffer buf = ByteBuffer.allocateDirect(indices.length * Integer.BYTES).order(ByteOrder.nativeOrder());
        for (int i = 0; i < indices.length; i++) {
            buf.putInt(indices[i]);
        }
        buf.flip();
        return buf;
    }

    public byte[] vertexBytesCopy() {
        return vertexBytes.clone();
    }

    public int[] indicesCopy() {
        return indices.clone();
    }

    public Matrix4f inverseBindMatrix(int boneIndex) {
        return new Matrix4f(inverseBindMatrices[boneIndex]);
    }

    public int inverseBindCount() {
        return inverseBindMatrices.length;
    }

    /**
     * Emits all indexed triangles in this mesh as degenerate quads (v0, v1, v2, v2) through a
     * Minecraft quad {@link MeshVertexSink} for CPU/vanilla-pass rendering (such as Bone Socket
     * sub-models or external-shaderpack fallback).
     */
    public void emitAsQuads(Matrix4f pose, int argbColor, int overlay, int light, MeshVertexSink sink) {
        if (indexCount < 3 || vertexCount == 0 || sink == null) {
            return;
        }
        ByteBuffer vb = ByteBuffer.wrap(vertexBytes).order(ByteOrder.nativeOrder());
        Matrix3f normalMat = pose.normal(new Matrix3f());
        Vector3f pos = new Vector3f();
        Vector3f nrm = new Vector3f();
        for (int i = 0; i + 2 < indexCount; i += 3) {
            int i0 = indices[i];
            int i1 = indices[i + 1];
            int i2 = indices[i + 2];
            emitSingleVertex(vb, i0, pose, normalMat, argbColor, overlay, light, sink, pos, nrm);
            emitSingleVertex(vb, i1, pose, normalMat, argbColor, overlay, light, sink, pos, nrm);
            emitSingleVertex(vb, i2, pose, normalMat, argbColor, overlay, light, sink, pos, nrm);
            emitSingleVertex(vb, i2, pose, normalMat, argbColor, overlay, light, sink, pos, nrm);
        }
    }

    private static void emitSingleVertex(ByteBuffer vb, int vertexIndex, Matrix4f pose, Matrix3f normalMat,
                                         int argbColor, int overlay, int light, MeshVertexSink sink,
                                         Vector3f pos, Vector3f nrm) {
        int base = vertexIndex * VERTEX_STRIDE_BYTES;
        float vx = vb.getFloat(base + OFFSET_POSITION);
        float vy = vb.getFloat(base + OFFSET_POSITION + 4);
        float vz = vb.getFloat(base + OFFSET_POSITION + 8);
        float nx = vb.getFloat(base + OFFSET_NORMAL);
        float ny = vb.getFloat(base + OFFSET_NORMAL + 4);
        float nz = vb.getFloat(base + OFFSET_NORMAL + 8);
        float u = vb.getFloat(base + OFFSET_UV0);
        float v = vb.getFloat(base + OFFSET_UV0 + 4);

        pose.transformPosition(vx, vy, vz, pos);
        normalMat.transform(nx, ny, nz, nrm);
        float lenSq = nrm.lengthSquared();
        if (lenSq > 1.0E-8F) {
            nrm.mul((float) (1.0 / Math.sqrt(lenSq)));
        } else {
            nrm.set(0.0F, 1.0F, 0.0F);
        }
        sink.vertex(pos.x, pos.y, pos.z, argbColor, u, v, overlay, light, nrm.x, nrm.y, nrm.z);
    }
}
