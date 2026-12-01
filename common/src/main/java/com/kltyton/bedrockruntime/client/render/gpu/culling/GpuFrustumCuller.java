package com.kltyton.bedrockruntime.client.render.gpu.culling;

import java.util.Objects;

import org.joml.Matrix4fc;

/**
 * Gribb-Hartmann 6-plane frustum extractor and batch AABB/sphere culler (K01).
 *
 * <p>Supports both standard OpenGL clip depth ({@code [-1, 1]}) and Vulkan / MC 26.3 reverse-Z
 * clip depth ({@code [0, 1]}), executing allocation-free SoA visibility tests for GPU-driven entity
 * submission.</p>
 */
public final class GpuFrustumCuller {
    private GpuFrustumCuller() {
    }

    /**
     * Extracts 6 inward-pointing normalized frustum planes from a combined {@code Projection * View} matrix.
     *
     * @param viewProj combined projection * view matrix
     * @param zeroToOneDepth true for {@code [0, 1]} clip depth (Vulkan / MC 26.3 reverse-Z); false for OpenGL {@code [-1, 1]}
     */
    public static Frustum extract(Matrix4fc viewProj, boolean zeroToOneDepth) {
        Objects.requireNonNull(viewProj, "viewProj");
        // Row vectors of viewProj: r_k = (m0k, m1k, m2k, m3k)
        float r0x = viewProj.m00(), r0y = viewProj.m10(), r0z = viewProj.m20(), r0w = viewProj.m30();
        float r1x = viewProj.m01(), r1y = viewProj.m11(), r1z = viewProj.m21(), r1w = viewProj.m31();
        float r2x = viewProj.m02(), r2y = viewProj.m12(), r2z = viewProj.m22(), r2w = viewProj.m32();
        float r3x = viewProj.m03(), r3y = viewProj.m13(), r3z = viewProj.m23(), r3w = viewProj.m33();

        float[] planes = new float[24];
        // Left: r3 + r0 >= 0
        setNormalizedPlane(planes, 0, r3x + r0x, r3y + r0y, r3z + r0z, r3w + r0w);
        // Right: r3 - r0 >= 0
        setNormalizedPlane(planes, 4, r3x - r0x, r3y - r0y, r3z - r0z, r3w - r0w);
        // Bottom: r3 + r1 >= 0
        setNormalizedPlane(planes, 8, r3x + r1x, r3y + r1y, r3z + r1z, r3w + r1w);
        // Top: r3 - r1 >= 0
        setNormalizedPlane(planes, 12, r3x - r1x, r3y - r1y, r3z - r1z, r3w - r1w);
        // Near & Far
        if (zeroToOneDepth) {
            // 0 <= z_clip <= w_clip -> z >= 0 and w - z >= 0
            setNormalizedPlane(planes, 16, r2x, r2y, r2z, r2w);
            setNormalizedPlane(planes, 20, r3x - r2x, r3y - r2y, r3z - r2z, r3w - r2w);
        } else {
            // -w_clip <= z_clip <= w_clip
            setNormalizedPlane(planes, 16, r3x + r2x, r3y + r2y, r3z + r2z, r3w + r2w);
            setNormalizedPlane(planes, 20, r3x - r2x, r3y - r2y, r3z - r2z, r3w - r2w);
        }
        return new Frustum(planes);
    }

    /**
     * Batch-tests SoA AABBs {@code [minX, minY, minZ, maxX, maxY, maxZ]} (6 floats per entry)
     * and writes per-entity visibility into {@code visibleOut}.
     */
    public static CullingStats cullAabbs(Frustum frustum, float[] aabbBounds6, int count, boolean[] visibleOut) {
        Objects.requireNonNull(frustum, "frustum");
        Objects.requireNonNull(aabbBounds6, "aabbBounds6");
        Objects.requireNonNull(visibleOut, "visibleOut");
        int visible = 0;
        for (int i = 0; i < count; i++) {
            int o = i * 6;
            boolean vis = frustum.intersectsAabb(
                    aabbBounds6[o], aabbBounds6[o + 1], aabbBounds6[o + 2],
                    aabbBounds6[o + 3], aabbBounds6[o + 4], aabbBounds6[o + 5]);
            visibleOut[i] = vis;
            if (vis) {
                visible++;
            }
        }
        return new CullingStats(count, visible, count - visible);
    }

    /**
     * Batch-tests SoA bounding spheres {@code [cx, cy, cz, radius]} (4 floats per entry).
     */
    public static CullingStats cullSpheres(Frustum frustum, float[] spheres4, int count, boolean[] visibleOut) {
        Objects.requireNonNull(frustum, "frustum");
        Objects.requireNonNull(spheres4, "spheres4");
        Objects.requireNonNull(visibleOut, "visibleOut");
        int visible = 0;
        for (int i = 0; i < count; i++) {
            int o = i * 4;
            boolean vis = frustum.intersectsSphere(
                    spheres4[o], spheres4[o + 1], spheres4[o + 2], spheres4[o + 3]);
            visibleOut[i] = vis;
            if (vis) {
                visible++;
            }
        }
        return new CullingStats(count, visible, count - visible);
    }

    private static void setNormalizedPlane(float[] out, int offset, float a, float b, float c, float d) {
        float len = (float) Math.sqrt(a * a + b * b + c * c);
        if (len > 1.0E-8F && Float.isFinite(len)) {
            float inv = 1.0F / len;
            out[offset] = a * inv;
            out[offset + 1] = b * inv;
            out[offset + 2] = c * inv;
            out[offset + 3] = d * inv;
        } else {
            out[offset] = 0.0F;
            out[offset + 1] = 0.0F;
            out[offset + 2] = 0.0F;
            out[offset + 3] = 1.0F; // degenerate plane -> always accept conservatively
        }
    }

    public static final class Frustum {
        private final float[] planes;

        Frustum(float[] planes) {
            this.planes = planes;
        }

        public boolean intersectsSphere(float cx, float cy, float cz, float radius) {
            float r = Math.max(0.0F, radius);
            for (int i = 0; i < 24; i += 4) {
                float dist = planes[i] * cx + planes[i + 1] * cy + planes[i + 2] * cz + planes[i + 3];
                if (dist < -r) {
                    return false;
                }
            }
            return true;
        }

        public boolean intersectsAabb(float minX, float minY, float minZ, float maxX, float maxY, float maxZ) {
            for (int i = 0; i < 24; i += 4) {
                float a = planes[i];
                float b = planes[i + 1];
                float c = planes[i + 2];
                float d = planes[i + 3];
                float px = a >= 0.0F ? maxX : minX;
                float py = b >= 0.0F ? maxY : minY;
                float pz = c >= 0.0F ? maxZ : minZ;
                if (a * px + b * py + c * pz + d < 0.0F) {
                    return false;
                }
            }
            return true;
        }
    }

    public record CullingStats(int tested, int visible, int culled) {
    }
}
