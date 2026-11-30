package com.kltyton.bedrockruntime.client.render.gpu.instancing;

import java.util.Objects;

/**
 * Grouping key for GPU instancing batches sharing the same static mesh, texture, and pipeline state.
 */
public record InstancedBatchKey(
        String meshId,
        long meshGeneration,
        String textureId,
        GpuMaterialMode materialMode,
        boolean doubleSided) {
    public InstancedBatchKey {
        Objects.requireNonNull(meshId, "meshId");
        Objects.requireNonNull(textureId, "textureId");
        materialMode = materialMode == null ? GpuMaterialMode.CUTOUT : materialMode;
    }
}
