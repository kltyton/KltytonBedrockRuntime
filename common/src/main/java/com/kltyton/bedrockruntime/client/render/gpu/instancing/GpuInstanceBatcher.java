package com.kltyton.bedrockruntime.client.render.gpu.instancing;

import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.function.BiConsumer;

import com.kltyton.bedrockruntime.api.interop.RenderCapability;
import com.kltyton.bedrockruntime.client.render.gpu.skinning.BoneMatrixPaletteBuilder;
import com.kltyton.bedrockruntime.client.render.gpu.skinning.SkinnedMeshData;

import org.joml.Matrix4f;

/**
 * Frame-scoped GPU instancing and skinning batcher.
 *
 * <p>Accumulates static, baked, and skinned model instances grouped by {@link InstancedBatchKey},
 * packs bone skinning matrices into a shared {@link BoneMatrixPaletteBuilder}, and flushes through
 * the active {@link GpuModelRenderBackend} with automatic per-batch CPU fallback on shaderpack conflict.</p>
 */
public final class GpuInstanceBatcher {
    private static volatile GpuModelRenderBackend activeBackend;

    private final Map<InstancedBatchKey, Batch> batches = new LinkedHashMap<>();
    private final BoneMatrixPaletteBuilder paletteBuilder = new BoneMatrixPaletteBuilder();
    private int minInstancesForGpuBatch = 1;

    public static void installBackend(GpuModelRenderBackend backend) {
        GpuModelRenderBackend previous = activeBackend;
        activeBackend = backend;
        if (backend == null) {
            RenderCapability.Holder.reset();
        } else {
            RenderCapability.Holder.install(() -> new RenderCapability.Snapshot(
                    backend.backendName(),
                    false,
                    backend.supportsIndirectMultiDraw(),
                    backend.supportsOit(),
                    backend.supportsHardwareInstancing(),
                    backend.supportsGpuSkinning()));
        }
        if (previous != null && previous != backend) {
            previous.releaseAll();
        }
    }

    public static GpuModelRenderBackend activeBackend() {
        return activeBackend;
    }

    public static void releaseActiveBackend() {
        GpuModelRenderBackend backend = activeBackend;
        if (backend != null) {
            backend.releaseAll();
        }
    }

    public int minInstancesForGpuBatch() {
        return minInstancesForGpuBatch;
    }

    public void setMinInstancesForGpuBatch(int minInstances) {
        this.minInstancesForGpuBatch = Math.max(1, minInstances);
    }

    public void beginFrame() {
        batches.clear();
        paletteBuilder.reset();
    }

    public void submitStatic(InstancedBatchKey key, SkinnedMeshData mesh,
                             Matrix4f modelMatrix, int argbColor, int overlayPacked, int lightPacked) {
        Objects.requireNonNull(key, "key");
        Objects.requireNonNull(mesh, "mesh");
        Batch batch = batches.computeIfAbsent(key, ignored -> new Batch(mesh));
        batch.instances.add(InstanceData.unskinned(modelMatrix, argbColor, overlayPacked, lightPacked));
    }

    public void submitSkinned(InstancedBatchKey key, SkinnedMeshData mesh,
                              Matrix4f[] boneModelMatrices,
                              Matrix4f modelMatrix, int argbColor, int overlayPacked, int lightPacked) {
        Objects.requireNonNull(key, "key");
        Objects.requireNonNull(mesh, "mesh");
        Objects.requireNonNull(boneModelMatrices, "boneModelMatrices");
        int texelOffset = paletteBuilder.appendSkeleton(mesh, boneModelMatrices);
        Batch batch = batches.computeIfAbsent(key, ignored -> new Batch(mesh));
        batch.instances.add(new InstanceData(modelMatrix, argbColor, overlayPacked, lightPacked, texelOffset));
    }

    public int batchCount() {
        return batches.size();
    }

    public int totalInstanceCount() {
        int total = 0;
        for (Batch b : batches.values()) {
            total += b.instances.size();
        }
        return total;
    }

    public FlushStats flush(BiConsumer<InstancedBatchKey, List<InstanceData>> cpuFallback) {
        if (batches.isEmpty()) {
            return FlushStats.EMPTY;
        }
        GpuModelRenderBackend backend = activeBackend;
        boolean gpuUsable = backend != null && backend.isAvailable()
                && !GpuShaderConflictDetector.isExternalShaderPackActive();
        ByteBuffer paletteBuffer = gpuUsable ? paletteBuilder.buildByteBuffer() : null;

        int gpuBatches = 0;
        int gpuInstances = 0;
        int fallbackBatches = 0;
        int fallbackInstances = 0;

        for (Map.Entry<InstancedBatchKey, Batch> entry : batches.entrySet()) {
            InstancedBatchKey key = entry.getKey();
            Batch batch = entry.getValue();
            boolean hasSkinned = batch.instances.stream().anyMatch(InstanceData::isSkinned);
            boolean canDrawGpu = gpuUsable
                    && batch.instances.size() >= minInstancesForGpuBatch
                    && (!hasSkinned || backend.supportsGpuSkinning())
                    && (key.materialMode() != GpuMaterialMode.OIT_TRANSLUCENT || backend.supportsOit());

            if (canDrawGpu && backend.drawInstancedBatch(key, batch.mesh, batch.instances, paletteBuffer)) {
                gpuBatches++;
                gpuInstances += batch.instances.size();
            } else {
                fallbackBatches++;
                fallbackInstances += batch.instances.size();
                if (cpuFallback != null) {
                    cpuFallback.accept(key, batch.instances);
                }
            }
        }
        batches.clear();
        paletteBuilder.reset();
        return new FlushStats(gpuBatches, gpuInstances, fallbackBatches, fallbackInstances);
    }

    public record FlushStats(int gpuBatches, int gpuInstances, int fallbackBatches, int fallbackInstances) {
        public static final FlushStats EMPTY = new FlushStats(0, 0, 0, 0);
    }

    private static final class Batch {
        final SkinnedMeshData mesh;
        final List<InstanceData> instances = new ArrayList<>(8);

        Batch(SkinnedMeshData mesh) {
            this.mesh = mesh;
        }
    }
}
