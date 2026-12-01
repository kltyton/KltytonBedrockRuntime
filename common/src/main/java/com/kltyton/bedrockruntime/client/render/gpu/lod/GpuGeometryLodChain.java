package com.kltyton.bedrockruntime.client.render.gpu.lod;

import java.util.List;
import java.util.Objects;

import com.kltyton.bedrockruntime.client.render.gpu.skinning.SkinnedMeshData;

/**
 * Immutable multi-level GPU geometry LOD chain (K05).
 *
 * <p>Index {@code 0} is the highest-detail mesh; increasing indices represent progressively coarser
 * geometry with corresponding distance and screen-space pixel coverage transition thresholds.</p>
 */
public final class GpuGeometryLodChain {
    private final List<SkinnedMeshData> levels;
    private final float[] distanceThresholds;
    private final float[] minScreenPixelHeight;

    public GpuGeometryLodChain(List<SkinnedMeshData> levels,
                               float[] distanceThresholds,
                               float[] minScreenPixelHeight) {
        Objects.requireNonNull(levels, "levels");
        if (levels.isEmpty()) {
            throw new IllegalArgumentException("LOD chain must contain at least LOD0");
        }
        this.levels = List.copyOf(levels);
        int transitions = Math.max(0, this.levels.size() - 1);
        this.distanceThresholds = new float[transitions];
        this.minScreenPixelHeight = new float[transitions];
        for (int i = 0; i < transitions; i++) {
            this.distanceThresholds[i] = (distanceThresholds != null && i < distanceThresholds.length)
                    ? Math.max(1.0F, distanceThresholds[i])
                    : (24.0F * (i + 1));
            this.minScreenPixelHeight[i] = (minScreenPixelHeight != null && i < minScreenPixelHeight.length)
                    ? Math.max(1.0F, minScreenPixelHeight[i])
                    : (96.0F / (i + 1));
        }
    }

    public static GpuGeometryLodChain single(SkinnedMeshData lod0) {
        return new GpuGeometryLodChain(List.of(lod0), new float[0], new float[0]);
    }

    public int levelCount() {
        return levels.size();
    }

    public SkinnedMeshData level(int lodIndex) {
        int clamped = Math.max(0, Math.min(levels.size() - 1, lodIndex));
        return levels.get(clamped);
    }

    public float distanceThreshold(int transitionIndex) {
        return distanceThresholds[transitionIndex];
    }

    public float minScreenPixelHeight(int transitionIndex) {
        return minScreenPixelHeight[transitionIndex];
    }
}
