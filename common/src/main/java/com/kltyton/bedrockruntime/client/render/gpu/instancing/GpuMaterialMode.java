package com.kltyton.bedrockruntime.client.render.gpu.instancing;

/**
 * Render pipeline blend/depth category for GPU-instanced, GPU-skinned, and indirect-drawn model batches.
 */
public enum GpuMaterialMode {
    SOLID,
    CUTOUT,
    EMISSIVE,
    TRANSLUCENT,
    OIT_TRANSLUCENT
}
