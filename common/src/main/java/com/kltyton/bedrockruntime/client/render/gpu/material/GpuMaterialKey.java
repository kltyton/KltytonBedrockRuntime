package com.kltyton.bedrockruntime.client.render.gpu.material;

import java.util.Objects;

import com.kltyton.bedrockruntime.client.render.gpu.instancing.GpuMaterialMode;
import com.kltyton.bedrockruntime.client.render.gpu.instancing.InstancedBatchKey;

/**
 * Canonical GPU material batching key sorted to minimize pipeline, texture, and mesh binds across
 * distinct entities and instances (K08).
 */
public record GpuMaterialKey(
        GpuMaterialMode materialMode,
        String textureId,
        boolean doubleSided,
        String meshId,
        long meshGeneration,
        int lodLevel) implements Comparable<GpuMaterialKey> {

    public GpuMaterialKey {
        materialMode = materialMode == null ? GpuMaterialMode.CUTOUT : materialMode;
        Objects.requireNonNull(textureId, "textureId");
        Objects.requireNonNull(meshId, "meshId");
        lodLevel = Math.max(0, lodLevel);
    }

    /** Render-stage ordering: opaque -> cutout -> fullbright emissive -> translucent -> OIT. */
    public static int stageOrder(GpuMaterialMode mode) {
        return switch (mode) {
            case SOLID -> 0;
            case CUTOUT -> 1;
            case EMISSIVE -> 2;
            case TRANSLUCENT -> 3;
            case OIT_TRANSLUCENT -> 4;
        };
    }

    public InstancedBatchKey toInstancedBatchKey() {
        return new InstancedBatchKey(meshId, meshGeneration, textureId, materialMode, doubleSided);
    }

    /** Groups pipeline + texture + cull state for cross-mesh Indirect Multi-Draw batches. */
    public PipelineTextureGroup pipelineTextureGroup() {
        return new PipelineTextureGroup(materialMode, textureId, doubleSided);
    }

    @Override
    public int compareTo(GpuMaterialKey other) {
        int cmp = Integer.compare(stageOrder(this.materialMode), stageOrder(other.materialMode));
        if (cmp != 0) return cmp;
        cmp = this.textureId.compareTo(other.textureId);
        if (cmp != 0) return cmp;
        cmp = Boolean.compare(this.doubleSided, other.doubleSided);
        if (cmp != 0) return cmp;
        cmp = this.meshId.compareTo(other.meshId);
        if (cmp != 0) return cmp;
        cmp = Long.compare(this.meshGeneration, other.meshGeneration);
        if (cmp != 0) return cmp;
        return Integer.compare(this.lodLevel, other.lodLevel);
    }

    public record PipelineTextureGroup(GpuMaterialMode materialMode, String textureId, boolean doubleSided)
            implements Comparable<PipelineTextureGroup> {
        @Override
        public int compareTo(PipelineTextureGroup other) {
            int cmp = Integer.compare(stageOrder(this.materialMode), stageOrder(other.materialMode));
            if (cmp != 0) return cmp;
            cmp = this.textureId.compareTo(other.textureId);
            if (cmp != 0) return cmp;
            return Boolean.compare(this.doubleSided, other.doubleSided);
        }
    }
}
