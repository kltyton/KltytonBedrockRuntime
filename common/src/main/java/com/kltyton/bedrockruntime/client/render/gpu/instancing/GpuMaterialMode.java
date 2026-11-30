package com.kltyton.bedrockruntime.client.render.gpu.instancing;

/**
 * Render pipeline blend/depth category for GPU-instanced and GPU-skinned model batches.
 */
public enum GpuMaterialMode {
    SOLID,
    CUTOUT,
    TRANSLUCENT,
    OIT_TRANSLUCENT
}
