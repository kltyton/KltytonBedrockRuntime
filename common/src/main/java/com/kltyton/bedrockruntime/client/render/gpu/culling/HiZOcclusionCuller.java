package com.kltyton.bedrockruntime.client.render.gpu.culling;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;

import org.joml.Matrix4fc;
import org.joml.Vector4f;

/**
 * Conservative hierarchical-Z (Hi-Z) depth pyramid builder and AABB occlusion culler (K02).
 *
 * <p>Supports both reverse-Z depth ({@code near = 1.0, far = 0.0}, used by MC 26.3+ Renderpearl)
 * using conservative MIN reduction and standard-Z depth ({@code near = 0.0, far = 1.0}, used by
 * pre-26.3 OpenGL) using conservative MAX reduction. Correctly handles odd mip dimensions with
 * 3x3 border folding and conservatively keeps any box intersecting the camera near plane.</p>
 */
public final class HiZOcclusionCuller {
    private static final float DEFAULT_DEPTH_BIAS = 1.0E-4F;

    private final List<MipLevel> mips;
    private final boolean reverseZ;
    private final float depthBias;

    private HiZOcclusionCuller(List<MipLevel> mips, boolean reverseZ, float depthBias) {
        this.mips = mips;
        this.reverseZ = reverseZ;
        this.depthBias = depthBias;
    }

    public static HiZOcclusionCuller buildPyramid(float[] baseDepth, int width, int height, boolean reverseZ) {
        return buildPyramid(baseDepth, width, height, reverseZ, DEFAULT_DEPTH_BIAS);
    }

    public static HiZOcclusionCuller buildPyramid(float[] baseDepth, int width, int height,
                                                  boolean reverseZ, float depthBias) {
        Objects.requireNonNull(baseDepth, "baseDepth");
        if (width <= 0 || height <= 0 || baseDepth.length < width * height) {
            throw new IllegalArgumentException("Invalid base depth buffer dimensions");
        }
        List<MipLevel> levels = new ArrayList<>();
        float[] level0 = new float[width * height];
        System.arraycopy(baseDepth, 0, level0, 0, level0.length);
        levels.add(new MipLevel(width, height, level0));

        int prevW = width;
        int prevH = height;
        float[] prev = level0;
        while (prevW > 1 || prevH > 1) {
            int nextW = Math.max(1, prevW >> 1);
            int nextH = Math.max(1, prevH >> 1);
            float[] next = new float[nextW * nextH];
            boolean oddW = (prevW & 1) != 0 && prevW > 1;
            boolean oddH = (prevH & 1) != 0 && prevH > 1;

            for (int y = 0; y < nextH; y++) {
                int sy = y << 1;
                int sy1 = Math.min(prevH - 1, sy + 1);
                boolean extraY = oddH && (y == nextH - 1);
                int sy2 = extraY ? Math.min(prevH - 1, sy + 2) : sy1;

                for (int x = 0; x < nextW; x++) {
                    int sx = x << 1;
                    int sx1 = Math.min(prevW - 1, sx + 1);
                    boolean extraX = oddW && (x == nextW - 1);
                    int sx2 = extraX ? Math.min(prevW - 1, sx + 2) : sx1;

                    float acc = prev[sy * prevW + sx];
                    acc = combine(acc, prev[sy * prevW + sx1], reverseZ);
                    acc = combine(acc, prev[sy1 * prevW + sx], reverseZ);
                    acc = combine(acc, prev[sy1 * prevW + sx1], reverseZ);
                    if (extraX) {
                        acc = combine(acc, prev[sy * prevW + sx2], reverseZ);
                        acc = combine(acc, prev[sy1 * prevW + sx2], reverseZ);
                    }
                    if (extraY) {
                        acc = combine(acc, prev[sy2 * prevW + sx], reverseZ);
                        acc = combine(acc, prev[sy2 * prevW + sx1], reverseZ);
                        if (extraX) {
                            acc = combine(acc, prev[sy2 * prevW + sx2], reverseZ);
                        }
                    }
                    next[y * nextW + x] = acc;
                }
            }
            levels.add(new MipLevel(nextW, nextH, next));
            prev = next;
            prevW = nextW;
            prevH = nextH;
        }
        return new HiZOcclusionCuller(List.copyOf(levels), reverseZ, Math.max(0.0F, depthBias));
    }

    public int mipCount() {
        return mips.size();
    }

    public int baseWidth() {
        return mips.get(0).width;
    }

    public int baseHeight() {
        return mips.get(0).height;
    }

    public boolean isReverseZ() {
        return reverseZ;
    }

    public float sampleMip(int mipLevel, int x, int y) {
        MipLevel mip = mips.get(Math.max(0, Math.min(mips.size() - 1, mipLevel)));
        int cx = Math.max(0, Math.min(mip.width - 1, x));
        int cy = Math.max(0, Math.min(mip.height - 1, y));
        return mip.data[cy * mip.width + cx];
    }

    /**
     * Conservatively tests whether the world-space AABB is completely occluded by the Hi-Z depth pyramid.
     *
     * @return {@code true} only when provably occluded behind existing geometry; {@code false} if visible or uncertain.
     */
    public boolean isOccluded(Matrix4fc viewProj, boolean zeroToOneDepth,
                              float minX, float minY, float minZ,
                              float maxX, float maxY, float maxZ) {
        Objects.requireNonNull(viewProj, "viewProj");
        float minU = Float.POSITIVE_INFINITY;
        float maxU = Float.NEGATIVE_INFINITY;
        float minV = Float.POSITIVE_INFINITY;
        float maxV = Float.NEGATIVE_INFINITY;
        float nearestDepth = reverseZ ? Float.NEGATIVE_INFINITY : Float.POSITIVE_INFINITY;

        Vector4f corner = new Vector4f();
        for (int i = 0; i < 8; i++) {
            float x = (i & 1) == 0 ? minX : maxX;
            float y = (i & 2) == 0 ? minY : maxY;
            float z = (i & 4) == 0 ? minZ : maxZ;
            corner.set(x, y, z, 1.0F).mul(viewProj);
            if (corner.w <= 1.0E-4F) {
                // Intersects or crosses camera plane -> never cull.
                return false;
            }
            float invW = 1.0F / corner.w;
            float ndcX = corner.x * invW;
            float ndcY = corner.y * invW;
            float ndcZ = corner.z * invW;
            float depth01 = zeroToOneDepth ? ndcZ : (ndcZ * 0.5F + 0.5F);
            if (!Float.isFinite(ndcX) || !Float.isFinite(ndcY) || !Float.isFinite(depth01)) {
                return false;
            }
            if (depth01 < 0.0F || depth01 > 1.0F) {
                // Straddles near/far clip plane -> conservatively keep visible.
                return false;
            }
            float u = ndcX * 0.5F + 0.5F;
            float v = ndcY * 0.5F + 0.5F;
            if (u < minU) minU = u;
            if (u > maxU) maxU = u;
            if (v < minV) minV = v;
            if (v > maxV) maxV = v;
            if (reverseZ) {
                if (depth01 > nearestDepth) nearestDepth = depth01;
            } else {
                if (depth01 < nearestDepth) nearestDepth = depth01;
            }
        }

        if (maxU < 0.0F || minU > 1.0F || maxV < 0.0F || minV > 1.0F) {
            return false; // Let frustum culler own off-screen rejection
        }
        minU = Math.max(0.0F, Math.min(1.0F, minU));
        maxU = Math.max(0.0F, Math.min(1.0F, maxU));
        minV = Math.max(0.0F, Math.min(1.0F, minV));
        maxV = Math.max(0.0F, Math.min(1.0F, maxV));

        int baseW = baseWidth();
        int baseH = baseHeight();
        float spanPx = Math.max((maxU - minU) * baseW, (maxV - minV) * baseH);
        int mipIdx = spanPx <= 1.0F ? 0 : (int) Math.ceil(Math.log(spanPx) / Math.log(2.0));
        mipIdx = Math.max(0, Math.min(mips.size() - 1, mipIdx));
        MipLevel mip = mips.get(mipIdx);

        int x0 = Math.max(0, Math.min(mip.width - 1, (int) Math.floor(minU * mip.width)));
        int x1 = Math.max(0, Math.min(mip.width - 1, (int) Math.floor(Math.min(0.999999F, maxU) * mip.width)));
        int y0 = Math.max(0, Math.min(mip.height - 1, (int) Math.floor(minV * mip.height)));
        int y1 = Math.max(0, Math.min(mip.height - 1, (int) Math.floor(Math.min(0.999999F, maxV) * mip.height)));

        // Conservative farthest depth across covered texels
        float farthestOccluder = reverseZ ? Float.POSITIVE_INFINITY : Float.NEGATIVE_INFINITY;
        for (int y = y0; y <= y1; y++) {
            int row = y * mip.width;
            for (int x = x0; x <= x1; x++) {
                farthestOccluder = combine(farthestOccluder, mip.data[row + x], reverseZ);
            }
        }
        return reverseZ
                ? (nearestDepth < farthestOccluder - depthBias)
                : (nearestDepth > farthestOccluder + depthBias);
    }

    private static float combine(float a, float b, boolean reverseZ) {
        return reverseZ ? Math.min(a, b) : Math.max(a, b);
    }

    /** Optional provider hook supplying the current frame's Hi-Z pyramid from the active graphics backend. */
    @FunctionalInterface
    public interface DepthProvider {
        HiZOcclusionCuller currentPyramid();
    }

    private record MipLevel(int width, int height, float[] data) {
    }
}
