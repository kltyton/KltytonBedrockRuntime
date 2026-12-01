package com.kltyton.bedrockruntime.client.render.gpu.instancing;

import java.nio.ByteBuffer;
import java.util.List;

import com.kltyton.bedrockruntime.client.render.gpu.indirect.GpuInstanceCompactor;
import com.kltyton.bedrockruntime.client.render.gpu.memory.PersistentGeometryBuffer;
import com.kltyton.bedrockruntime.client.render.gpu.skinning.SkinnedMeshData;

/**
 * Version-specific GPU rendering backend contract (implemented by 26.3 Renderpearl, 26.2/26.1.2 Blaze3D,
 * and 1.21.1/1.20.1 OpenGL 3.2/3.3/4.3).
 */
public interface GpuModelRenderBackend {
    String backendName();

    boolean isAvailable();

    boolean supportsHardwareInstancing();

    boolean supportsGpuSkinning();

    boolean supportsOit();

    /** Returns true if this backend natively executes packed 20-byte Indirect Multi-Draw commands (K04). */
    default boolean supportsIndirectMultiDraw() {
        return false;
    }

    /**
     * Submits one hardware-instanced (and optionally GPU-skinned) batch sharing a single static mesh.
     *
     * @return true if rendered via GPU; false to trigger caller CPU fallback for this batch.
     */
    boolean drawInstancedBatch(InstancedBatchKey key, SkinnedMeshData mesh,
                               List<InstanceData> instances, ByteBuffer bonePaletteBuffer);

    /**
     * Submits one compacted Indirect Multi-Draw pipeline/texture group referencing a merged
     * {@link PersistentGeometryBuffer} and 20-byte {@code DrawIndexedIndirectCommand} slice (K04).
     *
     * @return true if executed via native indirect multi-draw; false to fall back to per-batch instanced draw.
     */
    default boolean drawIndirectMultiBatch(PersistentGeometryBuffer.MergedBuffers mergedGeometry,
                                           GpuInstanceCompactor.CompactedDrawPayload payload,
                                           GpuInstanceCompactor.PipelineDrawGroup drawGroup,
                                           ByteBuffer bonePaletteBuffer) {
        return false;
    }

    /** Releases all cached GPU vertex/index buffers and pipeline resources. */
    void releaseAll();
}
