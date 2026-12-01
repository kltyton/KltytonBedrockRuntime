package com.kltyton.bedrockruntime.client.render.gpu.lod;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

import com.kltyton.bedrockruntime.client.render.gpu.skinning.SkinnedMeshData;

import org.joml.Matrix4f;

/**
 * Deterministic vertex-grid quantization LOD generator for {@link SkinnedMeshData} (K05).
 *
 * <p>Clusters nearby vertices inside spatial grid cells while preserving the dominant bone-index
 * binding (highest weight) per cluster, normalizes averaged normals, and drops degenerate triangles
 * whose vertices collapse onto the same representative cluster. Guarantees non-empty fallback to the
 * source mesh if decimation would collapse all triangles.</p>
 */
public final class SkinnedMeshLodGenerator {
    private SkinnedMeshLodGenerator() {
    }

    /**
     * Generates a simplified LOD mesh using vertex clustering with grid resolution {@code gridDivisions}
     * along the mesh's longest bounding-box axis.
     */
    public static SkinnedMeshData decimate(SkinnedMeshData source, int lodLevel, int gridDivisions) {
        Objects.requireNonNull(source, "source");
        if (lodLevel <= 0 || source.triangleCount() <= 4 || gridDivisions <= 1) {
            return source;
        }
        int vc = source.vertexCount();
        byte[] srcBytes = source.vertexBytesCopy();
        int[] srcIndices = source.indicesCopy();
        ByteBuffer vb = ByteBuffer.wrap(srcBytes).order(ByteOrder.nativeOrder());

        float minX = Float.POSITIVE_INFINITY, minY = Float.POSITIVE_INFINITY, minZ = Float.POSITIVE_INFINITY;
        float maxX = Float.NEGATIVE_INFINITY, maxY = Float.NEGATIVE_INFINITY, maxZ = Float.NEGATIVE_INFINITY;
        for (int i = 0; i < vc; i++) {
            int base = i * SkinnedMeshData.VERTEX_STRIDE_BYTES;
            float x = vb.getFloat(base + SkinnedMeshData.OFFSET_POSITION);
            float y = vb.getFloat(base + SkinnedMeshData.OFFSET_POSITION + 4);
            float z = vb.getFloat(base + SkinnedMeshData.OFFSET_POSITION + 8);
            if (x < minX) minX = x;
            if (y < minY) minY = y;
            if (z < minZ) minZ = z;
            if (x > maxX) maxX = x;
            if (y > maxY) maxY = y;
            if (z > maxZ) maxZ = z;
        }
        float extent = Math.max(1.0E-4F, Math.max(maxX - minX, Math.max(maxY - minY, maxZ - minZ)));
        float invCell = gridDivisions / extent;

        Map<Long, Cluster> clusters = new LinkedHashMap<>();
        int[] vertexToCluster = new int[vc];
        List<Cluster> orderedClusters = new ArrayList<>();

        for (int i = 0; i < vc; i++) {
            int base = i * SkinnedMeshData.VERTEX_STRIDE_BYTES;
            float x = vb.getFloat(base + SkinnedMeshData.OFFSET_POSITION);
            float y = vb.getFloat(base + SkinnedMeshData.OFFSET_POSITION + 4);
            float z = vb.getFloat(base + SkinnedMeshData.OFFSET_POSITION + 8);
            float nx = vb.getFloat(base + SkinnedMeshData.OFFSET_NORMAL);
            float ny = vb.getFloat(base + SkinnedMeshData.OFFSET_NORMAL + 4);
            float nz = vb.getFloat(base + SkinnedMeshData.OFFSET_NORMAL + 8);
            float u = vb.getFloat(base + SkinnedMeshData.OFFSET_UV0);
            float v = vb.getFloat(base + SkinnedMeshData.OFFSET_UV0 + 4);
            int b0 = vb.getShort(base + SkinnedMeshData.OFFSET_BONE_INDICES) & 0xFFFF;
            int b1 = vb.getShort(base + SkinnedMeshData.OFFSET_BONE_INDICES + 2) & 0xFFFF;
            int b2 = vb.getShort(base + SkinnedMeshData.OFFSET_BONE_INDICES + 4) & 0xFFFF;
            int b3 = vb.getShort(base + SkinnedMeshData.OFFSET_BONE_INDICES + 6) & 0xFFFF;
            float w0 = vb.getFloat(base + SkinnedMeshData.OFFSET_BONE_WEIGHTS);
            float w1 = vb.getFloat(base + SkinnedMeshData.OFFSET_BONE_WEIGHTS + 4);
            float w2 = vb.getFloat(base + SkinnedMeshData.OFFSET_BONE_WEIGHTS + 8);
            float w3 = vb.getFloat(base + SkinnedMeshData.OFFSET_BONE_WEIGHTS + 12);

            int gx = Math.min(0xFFFFF, Math.max(0, (int) Math.floor((x - minX) * invCell)));
            int gy = Math.min(0xFFFFF, Math.max(0, (int) Math.floor((y - minY) * invCell)));
            int gz = Math.min(0xFFFFF, Math.max(0, (int) Math.floor((z - minZ) * invCell)));
            // Keep dominant bone separate so rigid seams between adjacent bones don't weld across joints.
            int dominantBone = dominantBone(b0, b1, b2, b3, w0, w1, w2, w3);
            long cellKey = (((long) (gx & 0x7FFF)) << 45)
                    | (((long) (gy & 0x7FFF)) << 30)
                    | (((long) (gz & 0x7FFF)) << 15)
                    | (dominantBone & 0x7FFFL);

            Cluster cluster = clusters.get(cellKey);
            if (cluster == null) {
                cluster = new Cluster(orderedClusters.size(), b0, b1, b2, b3, w0, w1, w2, w3);
                clusters.put(cellKey, cluster);
                orderedClusters.add(cluster);
            }
            cluster.add(x, y, z, nx, ny, nz, u, v);
            vertexToCluster[i] = cluster.index;
        }

        int[] newIndicesScratch = new int[srcIndices.length];
        int outIdxCount = 0;
        for (int i = 0; i + 2 < srcIndices.length; i += 3) {
            int c0 = vertexToCluster[srcIndices[i]];
            int c1 = vertexToCluster[srcIndices[i + 1]];
            int c2 = vertexToCluster[srcIndices[i + 2]];
            if (c0 != c1 && c1 != c2 && c0 != c2) {
                newIndicesScratch[outIdxCount++] = c0;
                newIndicesScratch[outIdxCount++] = c1;
                newIndicesScratch[outIdxCount++] = c2;
            }
        }

        if (outIdxCount < 3 || outIdxCount >= srcIndices.length) {
            return source;
        }

        int[] trimmedIndices = new int[outIdxCount];
        System.arraycopy(newIndicesScratch, 0, trimmedIndices, 0, outIdxCount);

        byte[] outBytes = new byte[orderedClusters.size() * SkinnedMeshData.VERTEX_STRIDE_BYTES];
        ByteBuffer outBuf = ByteBuffer.wrap(outBytes).order(ByteOrder.nativeOrder());
        for (Cluster c : orderedClusters) {
            float invN = 1.0F / c.count;
            float px = c.sumX * invN;
            float py = c.sumY * invN;
            float pz = c.sumZ * invN;
            float nx = c.sumNx;
            float ny = c.sumNy;
            float nz = c.sumNz;
            float nLen = (float) Math.sqrt(nx * nx + ny * ny + nz * nz);
            if (nLen > 1.0E-6F) {
                nx /= nLen;
                ny /= nLen;
                nz /= nLen;
            } else {
                nx = 0.0F;
                ny = 1.0F;
                nz = 0.0F;
            }
            outBuf.putFloat(px).putFloat(py).putFloat(pz);
            outBuf.putFloat(nx).putFloat(ny).putFloat(nz);
            outBuf.putFloat(c.sumU * invN).putFloat(c.sumV * invN);
            outBuf.putShort((short) c.b0).putShort((short) c.b1).putShort((short) c.b2).putShort((short) c.b3);
            outBuf.putFloat(c.w0).putFloat(c.w1).putFloat(c.w2).putFloat(c.w3);
        }

        Matrix4f[] ibm = new Matrix4f[source.inverseBindCount()];
        for (int i = 0; i < ibm.length; i++) {
            ibm[i] = source.inverseBindMatrix(i);
        }
        return new SkinnedMeshData(
                source.meshId() + "#lod" + lodLevel,
                source.generation(),
                orderedClusters.size(),
                source.boneCount(),
                outBytes,
                trimmedIndices,
                ibm);
    }

    /** Builds a default 3-level LOD chain (LOD0 full, LOD1 medium, LOD2 coarse). */
    public static GpuGeometryLodChain buildDefaultChain(SkinnedMeshData lod0) {
        Objects.requireNonNull(lod0, "lod0");
        SkinnedMeshData lod1 = decimate(lod0, 1, 12);
        SkinnedMeshData lod2 = decimate(lod1, 2, 5);
        return new GpuGeometryLodChain(
                List.of(lod0, lod1, lod2),
                new float[] { 24.0F, 56.0F },
                new float[] { 96.0F, 32.0F });
    }

    private static int dominantBone(int b0, int b1, int b2, int b3, float w0, float w1, float w2, float w3) {
        int bestB = b0;
        float bestW = w0;
        if (w1 > bestW) { bestW = w1; bestB = b1; }
        if (w2 > bestW) { bestW = w2; bestB = b2; }
        if (w3 > bestW) { bestB = b3; }
        return bestB;
    }

    private static final class Cluster {
        final int index;
        final int b0, b1, b2, b3;
        final float w0, w1, w2, w3;
        float sumX, sumY, sumZ;
        float sumNx, sumNy, sumNz;
        float sumU, sumV;
        int count;

        Cluster(int index, int b0, int b1, int b2, int b3, float w0, float w1, float w2, float w3) {
            this.index = index;
            this.b0 = b0;
            this.b1 = b1;
            this.b2 = b2;
            this.b3 = b3;
            float wSum = w0 + w1 + w2 + w3;
            if (wSum > 1.0E-6F) {
                this.w0 = w0 / wSum;
                this.w1 = w1 / wSum;
                this.w2 = w2 / wSum;
                this.w3 = w3 / wSum;
            } else {
                this.w0 = 1.0F;
                this.w1 = 0.0F;
                this.w2 = 0.0F;
                this.w3 = 0.0F;
            }
        }

        void add(float x, float y, float z, float nx, float ny, float nz, float u, float v) {
            sumX += x;
            sumY += y;
            sumZ += z;
            sumNx += nx;
            sumNy += ny;
            sumNz += nz;
            sumU += u;
            sumV += v;
            count++;
        }
    }
}
