package com.kltyton.bedrockruntime.client.render.gpu.pipeline;

import java.nio.ByteBuffer;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.function.BiConsumer;

import com.kltyton.bedrockruntime.client.render.gpu.culling.GpuFrustumCuller;
import com.kltyton.bedrockruntime.client.render.gpu.culling.HiZOcclusionCuller;
import com.kltyton.bedrockruntime.client.render.gpu.indirect.GpuInstanceCompactor;
import com.kltyton.bedrockruntime.client.render.gpu.instancing.GpuInstanceBatcher;
import com.kltyton.bedrockruntime.client.render.gpu.instancing.GpuMaterialMode;
import com.kltyton.bedrockruntime.client.render.gpu.instancing.GpuModelRenderBackend;
import com.kltyton.bedrockruntime.client.render.gpu.instancing.GpuShaderConflictDetector;
import com.kltyton.bedrockruntime.client.render.gpu.instancing.InstanceData;
import com.kltyton.bedrockruntime.client.render.gpu.instancing.InstancedBatchKey;
import com.kltyton.bedrockruntime.client.render.gpu.lod.GpuLodSelector;
import com.kltyton.bedrockruntime.client.render.gpu.material.GpuMaterialKey;
import com.kltyton.bedrockruntime.client.render.gpu.material.MaterialBatchSorter;
import com.kltyton.bedrockruntime.client.render.gpu.memory.BonePalettePool;
import com.kltyton.bedrockruntime.client.render.gpu.memory.GpuResourceLifecycle;
import com.kltyton.bedrockruntime.client.render.gpu.memory.PersistentGeometryBuffer;
import com.kltyton.bedrockruntime.client.render.gpu.skinning.SkinnedMeshData;

import org.joml.Matrix4f;
import org.joml.Vector3f;

/**
 * Full 3-stage GPU-driven entity rendering pipeline:
 * <b>Extraction -&gt; Submission -&gt; Drawing</b> (K01–K10, C01–C03).
 *
 * <p>Executes:
 * <ol>
 *   <li>Frustum Culling (K01)</li>
 *   <li>Hi-Z Occlusion Culling (K02)</li>
 *   <li>Distance &amp; Screen-Coverage Geometry LOD Selection (K05)</li>
 *   <li>Cross-Entity Material Batching &amp; Emissive Layer Expansion (K08)</li>
 *   <li>Zero-Offset Pooled Bone Palette Packing (K06)</li>
 *   <li>Persistent Resident Geometry Registration (K07)</li>
 *   <li>Visible Instance Stream Compaction &amp; 20-byte Indirect Draw Command Packing (K03 &amp; K04)</li>
 *   <li>Render-Thread Indirect Multi-Draw / Instanced / CPU Fallback Dispatch + Deferred Lifecycle (K09 &amp; K10)</li>
 * </ol></p>
 */
public final class DecoupledRenderPipeline {
    private final PersistentGeometryBuffer geometryBuffer;
    private final BonePalettePool bonePalettePool;
    private final GpuLodSelector lodSelector;
    private final GpuResourceLifecycle resourceLifecycle;

    public DecoupledRenderPipeline() {
        this(new PersistentGeometryBuffer(), new BonePalettePool(), new GpuLodSelector(), GpuResourceLifecycle.global());
    }

    public DecoupledRenderPipeline(PersistentGeometryBuffer geometryBuffer,
                                   BonePalettePool bonePalettePool,
                                   GpuLodSelector lodSelector,
                                   GpuResourceLifecycle resourceLifecycle) {
        this.geometryBuffer = Objects.requireNonNull(geometryBuffer, "geometryBuffer");
        this.bonePalettePool = Objects.requireNonNull(bonePalettePool, "bonePalettePool");
        this.lodSelector = Objects.requireNonNull(lodSelector, "lodSelector");
        this.resourceLifecycle = Objects.requireNonNull(resourceLifecycle, "resourceLifecycle");
    }

    public PersistentGeometryBuffer geometryBuffer() {
        return geometryBuffer;
    }

    public BonePalettePool bonePalettePool() {
        return bonePalettePool;
    }

    public GpuResourceLifecycle resourceLifecycle() {
        return resourceLifecycle;
    }

    /**
     * Stage 2 — Pure CPU/worker-safe Submission phase (zero GL/Vulkan API calls).
     */
    public SubmittedDrawFrame submit(ExtractedEntityFrame extracted) {
        Objects.requireNonNull(extracted, "extracted");
        long startNanos = System.nanoTime();
        List<ExtractedEntityFrame.ExtractedEntityInstance> items = extracted.instances();
        if (items.isEmpty()) {
            return new SubmittedDrawFrame(
                    extracted.frameIndex(),
                    GpuInstanceCompactor.CompactedDrawPayload.EMPTY,
                    null,
                    Map.of(),
                    SubmittedDrawFrame.SubmissionStats.EMPTY);
        }

        Matrix4f viewProj = extracted.viewProjection();
        Vector3f cam = extracted.cameraPosition();
        GpuFrustumCuller.Frustum frustum = GpuFrustumCuller.extract(viewProj, extracted.zeroToOneDepth());
        HiZOcclusionCuller hiZ = extracted.hiZPyramid();

        MaterialBatchSorter sorter = new MaterialBatchSorter();
        Map<Integer, Integer> selectedLods = new HashMap<>(items.size());
        int frustumCulled = 0;
        int hiZCulled = 0;
        int visible = 0;

        synchronized (bonePalettePool) {
            bonePalettePool.beginFrame();
            for (int i = 0; i < items.size(); i++) {
                ExtractedEntityFrame.ExtractedEntityInstance item = items.get(i);
                if (!frustum.intersectsAabb(item.minX(), item.minY(), item.minZ(),
                        item.maxX(), item.maxY(), item.maxZ())) {
                    frustumCulled++;
                    continue;
                }
                if (hiZ != null && hiZ.isOccluded(viewProj, extracted.zeroToOneDepth(),
                        item.minX(), item.minY(), item.minZ(),
                        item.maxX(), item.maxY(), item.maxZ())) {
                    hiZCulled++;
                    continue;
                }
                visible++;

                float dx = item.centerX() - cam.x;
                float dy = item.centerY() - cam.y;
                float dz = item.centerZ() - cam.z;
                float distance = (float) Math.sqrt(dx * dx + dy * dy + dz * dz);
                int lod = lodSelector.selectLod(
                        item.lodChain(), distance, item.boundingRadius(),
                        extracted.fovYRadians(), extracted.viewportHeightPx(), item.previousLod());
                selectedLods.put(item.entityId(), lod);
                SkinnedMeshData lodMesh = item.lodChain().level(lod);

                InstanceData instanceData;
                if (item.isSkinned()) {
                    Matrix4f[] bones = item.boneModelMatricesCopy();
                    int texelOffset = bonePalettePool.appendSkeleton(lodMesh, bones);
                    instanceData = new InstanceData(item.modelMatrix(), item.argbColor(),
                            item.overlayPacked(), item.lightPacked(), texelOffset);
                } else {
                    instanceData = InstanceData.unskinned(item.modelMatrix(), item.argbColor(),
                            item.overlayPacked(), item.lightPacked());
                }

                GpuMaterialKey matKey = new GpuMaterialKey(
                        item.materialMode(),
                        item.textureId(),
                        item.doubleSided(),
                        lodMesh.meshId(),
                        lodMesh.generation(),
                        lod);
                sorter.submit(matKey, lodMesh, instanceData, item.emissiveTextureId());
            }

            List<MaterialBatchSorter.SortedBatch> sortedBatches = sorter.buildSortedBatches();
            GpuInstanceCompactor.CompactedDrawPayload compacted = GpuInstanceCompactor.compact(
                    sortedBatches, geometryBuffer, extracted.frameIndex());
            BonePalettePool.Lease paletteLease = compacted.isEmpty() ? null : bonePalettePool.finishFrame();
            long elapsedNanos = System.nanoTime() - startNanos;
            SubmittedDrawFrame.SubmissionStats stats = new SubmittedDrawFrame.SubmissionStats(
                    items.size(),
                    frustumCulled,
                    hiZCulled,
                    visible,
                    compacted.totalDrawCommands(),
                    compacted.drawGroups().size(),
                    paletteLease == null ? 0 : paletteLease.boneCount(),
                    elapsedNanos);
            return new SubmittedDrawFrame(extracted.frameIndex(), compacted, paletteLease, selectedLods, stats);
        }
    }

    /**
     * Stage 3 — Render-thread Drawing phase.
     *
     * <p>Prefers native Indirect Multi-Draw ({@link GpuModelRenderBackend#drawIndirectMultiBatch})
     * when supported by the active backend; transparently falls back to per-batch instanced GPU draw
     * or caller-supplied CPU fallback when external shaderpacks are active or unsupported.</p>
     */
    public DrawStats draw(SubmittedDrawFrame submitted,
                          GpuModelRenderBackend overrideBackend,
                          BiConsumer<InstancedBatchKey, List<InstanceData>> cpuFallback) {
        Objects.requireNonNull(submitted, "submitted");
        if (submitted.isEmpty()) {
            resourceLifecycle.onFrameEnd();
            return DrawStats.EMPTY;
        }
        GpuModelRenderBackend backend = overrideBackend != null ? overrideBackend : GpuInstanceBatcher.activeBackend();
        boolean gpuUsable = backend != null && backend.isAvailable()
                && !GpuShaderConflictDetector.isExternalShaderPackActive();
        ByteBuffer paletteBuffer = submitted.bonePaletteLease() == null
                ? null
                : submitted.bonePaletteLease().buffer().duplicate();

        GpuInstanceCompactor.CompactedDrawPayload payload = submitted.compactedPayload();
        int indirectGroups = 0;
        int instancedBatches = 0;
        int gpuInstances = 0;
        int fallbackBatches = 0;
        int fallbackInstances = 0;

        if (gpuUsable && backend.supportsIndirectMultiDraw()) {
            PersistentGeometryBuffer.MergedBuffers merged = geometryBuffer.buildMergedBuffers();
            for (GpuInstanceCompactor.PipelineDrawGroup group : payload.drawGroups()) {
                GpuMaterialMode mode = group.pipelineGroup().materialMode();
                boolean canOit = mode != GpuMaterialMode.OIT_TRANSLUCENT || backend.supportsOit();
                boolean drawn = canOit && backend.drawIndirectMultiBatch(merged, payload, group, paletteBuffer);
                if (drawn) {
                    indirectGroups++;
                    gpuInstances += group.instanceCount();
                } else {
                    for (MaterialBatchSorter.SortedBatch batch : group.batches()) {
                        if (canOit && backend.drawInstancedBatch(batch.key().toInstancedBatchKey(),
                                batch.mesh(), batch.instances(), paletteBuffer)) {
                            instancedBatches++;
                            gpuInstances += batch.instances().size();
                        } else {
                            fallbackBatches++;
                            fallbackInstances += batch.instances().size();
                            if (cpuFallback != null) {
                                cpuFallback.accept(batch.key().toInstancedBatchKey(), batch.instances());
                            }
                        }
                    }
                }
            }
        } else {
            for (GpuInstanceCompactor.PipelineDrawGroup group : payload.drawGroups()) {
                GpuMaterialMode mode = group.pipelineGroup().materialMode();
                boolean canOit = mode != GpuMaterialMode.OIT_TRANSLUCENT || (backend != null && backend.supportsOit());
                for (MaterialBatchSorter.SortedBatch batch : group.batches()) {
                    boolean hasSkinned = batch.instances().stream().anyMatch(InstanceData::isSkinned);
                    boolean canDraw = gpuUsable && canOit && (!hasSkinned || backend.supportsGpuSkinning());
                    if (canDraw && backend.drawInstancedBatch(batch.key().toInstancedBatchKey(),
                            batch.mesh(), batch.instances(), paletteBuffer)) {
                        instancedBatches++;
                        gpuInstances += batch.instances().size();
                    } else {
                        fallbackBatches++;
                        fallbackInstances += batch.instances().size();
                        if (cpuFallback != null) {
                            cpuFallback.accept(batch.key().toInstancedBatchKey(), batch.instances());
                        }
                    }
                }
            }
        }

        resourceLifecycle.onFrameEnd();
        SubmittedDrawFrame.SubmissionStats s = submitted.stats();
        com.kltyton.bedrockruntime.api.metrics.RuntimeMetrics.recordGpuFrame(
                s.totalSubmittedEntities(), s.frustumCulled(), s.hiZCulled(),
                indirectGroups, instancedBatches, fallbackBatches, s.submissionNanos());
        return new DrawStats(indirectGroups, instancedBatches, gpuInstances, fallbackBatches, fallbackInstances);
    }

    public record DrawStats(
            int indirectDrawGroups,
            int instancedGpuBatches,
            int gpuInstances,
            int fallbackBatches,
            int fallbackInstances) {
        public static final DrawStats EMPTY = new DrawStats(0, 0, 0, 0, 0);
    }
}
