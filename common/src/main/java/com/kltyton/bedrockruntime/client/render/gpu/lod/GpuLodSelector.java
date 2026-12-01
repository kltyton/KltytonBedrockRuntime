package com.kltyton.bedrockruntime.client.render.gpu.lod;

import java.util.Objects;

/**
 * Selects a geometry LOD index from camera distance and projected screen-space coverage with
 * anti-flicker hysteresis (K05).
 */
public final class GpuLodSelector {
    public static final float DEFAULT_HYSTERESIS = 0.12F;

    private final float hysteresis;

    public GpuLodSelector() {
        this(DEFAULT_HYSTERESIS);
    }

    public GpuLodSelector(float hysteresis) {
        this.hysteresis = Math.max(0.0F, Math.min(0.45F, hysteresis));
    }

    /**
     * Projects an entity's bounding-sphere diameter into approximate viewport pixel height.
     */
    public static float projectedPixelHeight(float boundingRadius, float distance,
                                             float fovYRadians, float viewportHeightPx) {
        float safeDist = Math.max(0.05F, distance);
        float tanHalfFov = (float) Math.tan(Math.max(0.05F, fovYRadians) * 0.5F);
        float diameter = Math.max(0.05F, boundingRadius * 2.0F);
        return (diameter / (2.0F * safeDist * tanHalfFov)) * Math.max(1.0F, viewportHeightPx);
    }

    /**
     * Selects the target LOD index using BOTH distance thresholds and projected pixel coverage,
     * choosing the finer detail only when both criteria are satisfied (with hysteresis relative to
     * {@code previousLod}).
     */
    public int selectLod(GpuGeometryLodChain chain,
                         float distance,
                         float boundingRadius,
                         float fovYRadians,
                         float viewportHeightPx,
                         int previousLod) {
        Objects.requireNonNull(chain, "chain");
        int maxLod = chain.levelCount() - 1;
        if (maxLod <= 0) {
            return 0;
        }
        float projectedPx = projectedPixelHeight(boundingRadius, distance, fovYRadians, viewportHeightPx);
        int selected = 0;
        for (int t = 0; t < maxLod; t++) {
            float distThreshold = chain.distanceThreshold(t);
            float pxThreshold = chain.minScreenPixelHeight(t);
            // Apply hysteresis band around the previous LOD boundary to prevent popping.
            boolean currentlyCoarser = previousLod > t;
            float effectiveDist = currentlyCoarser ? distThreshold * (1.0F - hysteresis) : distThreshold * (1.0F + hysteresis);
            float effectivePx = currentlyCoarser ? pxThreshold * (1.0F + hysteresis) : pxThreshold * (1.0F - hysteresis);

            if (distance > effectiveDist || projectedPx < effectivePx) {
                selected = t + 1;
            } else {
                break;
            }
        }
        return Math.max(0, Math.min(maxLod, selected));
    }
}
