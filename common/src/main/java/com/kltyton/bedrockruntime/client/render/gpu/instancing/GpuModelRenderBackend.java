package com.kltyton.bedrockruntime.client.render.gpu.instancing;

import java.nio.ByteBuffer;
import java.util.List;

import com.kltyton.bedrockruntime.client.render.gpu.skinning.SkinnedMeshData;

/**
 * Version-specific GPU rendering backend contract (implemented by 26.3 Renderpearl, 26.2/26.1.2 Blaze3D,
 * and 1.21.1/1.20.1 OpenGL 3.3).
 */
public interface GpuModelRenderBackend {
    String backendName();

    boolean isAvailable();

    boolean supportsHardwareInstancing();

    boolean supportsGpuSkinning();

    boolean supportsOit();

    /**
     * Submits one hardware-instanced (and optionally GPU-skinned) batch sharing a single static mesh.
     *
     * @return true if rendered via GPU; false to trigger caller CPU fallback for this batch.
     */
    boolean drawInstancedBatch(InstancedBatchKey key, SkinnedMeshData mesh,
                               List<InstanceData> instances, ByteBuffer bonePaletteBuffer);

    /** Releases all cached GPU vertex/index buffers and pipeline resources. */
    void releaseAll();
}
