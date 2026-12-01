package com.kltyton.bedrockruntime.client.render.gpu.indirect;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;

import com.kltyton.bedrockruntime.client.render.gpu.instancing.InstanceData;
import com.kltyton.bedrockruntime.client.render.gpu.material.GpuMaterialKey;
import com.kltyton.bedrockruntime.client.render.gpu.material.MaterialBatchSorter;
import com.kltyton.bedrockruntime.client.render.gpu.memory.PersistentGeometryBuffer;

/**
 * Stream-compacts visible entity instances into dense contiguous GPU buffers and generates
 * {@link IndirectDrawCommandBuffer} commands grouped by pipeline + texture state (K03 & K04).
 */
public final class GpuInstanceCompactor {
    private GpuInstanceCompactor() {
    }

    /**
     * Compacts sorted visible material batches into:
     * <ul>
     *   <li>a single dense {@link InstanceData} byte buffer (64 bytes per visible instance, zero gaps),</li>
     *   <li>a packed 20-byte {@link IndirectDrawCommandBuffer} referencing {@link PersistentGeometryBuffer}
     *       {@code (firstIndex, baseVertex)} offsets, and</li>
     *   <li>ordered {@link PipelineDrawGroup} ranges that can be submitted with one multi-draw indirect
     *       call per pipeline/texture state.</li>
     * </ul>
     */
    public static CompactedDrawPayload compact(List<MaterialBatchSorter.SortedBatch> sortedBatches,
                                               PersistentGeometryBuffer geometryBuffer,
                                               long frameIndex) {
        Objects.requireNonNull(sortedBatches, "sortedBatches");
        Objects.requireNonNull(geometryBuffer, "geometryBuffer");
        if (sortedBatches.isEmpty()) {
            return CompactedDrawPayload.EMPTY;
        }

        int totalVisible = 0;
        for (MaterialBatchSorter.SortedBatch batch : sortedBatches) {
            totalVisible += batch.instances().size();
        }
        if (totalVisible == 0) {
            return CompactedDrawPayload.EMPTY;
        }

        // Ensure all referenced LOD meshes are resident before computing final offsets
        for (MaterialBatchSorter.SortedBatch batch : sortedBatches) {
            geometryBuffer.ensureResident(batch.mesh(), batch.key().lodLevel(), frameIndex);
        }

        ByteBuffer packedInstances = ByteBuffer.allocateDirect(totalVisible * InstanceData.STRIDE_BYTES)
                .order(ByteOrder.nativeOrder());
        List<InstanceData> denseInstances = new ArrayList<>(totalVisible);
        IndirectDrawCommandBuffer commandBuffer = new IndirectDrawCommandBuffer();
        List<PipelineDrawGroup> groups = new ArrayList<>();

        GpuMaterialKey.PipelineTextureGroup currentGroupKey = null;
        int groupStartCommand = 0;
        int groupCommandCount = 0;
        int groupFirstInstance = 0;
        int groupInstanceCount = 0;
        List<MaterialBatchSorter.SortedBatch> groupBatches = new ArrayList<>();

        int runningFirstInstance = 0;
        for (MaterialBatchSorter.SortedBatch batch : sortedBatches) {
            List<InstanceData> instances = batch.instances();
            if (instances.isEmpty()) {
                continue;
            }
            PersistentGeometryBuffer.Allocation alloc = geometryBuffer.get(
                    batch.mesh().meshId(), batch.mesh().generation(), batch.key().lodLevel());
            if (alloc == null || alloc.indexCount() <= 0) {
                continue;
            }

            GpuMaterialKey.PipelineTextureGroup groupKey = batch.key().pipelineTextureGroup();
            if (currentGroupKey != null && !currentGroupKey.equals(groupKey)) {
                groups.add(new PipelineDrawGroup(
                        currentGroupKey, groupStartCommand, groupCommandCount,
                        groupFirstInstance, groupInstanceCount, List.copyOf(groupBatches)));
                groupBatches.clear();
                groupStartCommand = commandBuffer.commandCount();
                groupCommandCount = 0;
                groupFirstInstance = runningFirstInstance;
                groupInstanceCount = 0;
            }
            if (currentGroupKey == null) {
                groupStartCommand = commandBuffer.commandCount();
                groupFirstInstance = runningFirstInstance;
            }
            currentGroupKey = groupKey;

            for (int i = 0; i < instances.size(); i++) {
                InstanceData inst = instances.get(i);
                inst.writeTo(packedInstances);
                denseInstances.add(inst);
            }
            commandBuffer.append(
                    alloc.indexCount(),
                    instances.size(),
                    alloc.firstIndex(),
                    alloc.baseVertex(),
                    runningFirstInstance);

            runningFirstInstance += instances.size();
            groupCommandCount++;
            groupInstanceCount += instances.size();
            groupBatches.add(batch);
        }

        if (currentGroupKey != null && groupCommandCount > 0) {
            groups.add(new PipelineDrawGroup(
                    currentGroupKey, groupStartCommand, groupCommandCount,
                    groupFirstInstance, groupInstanceCount, List.copyOf(groupBatches)));
        }
        packedInstances.flip();

        return new CompactedDrawPayload(
                List.copyOf(denseInstances),
                packedInstances.asReadOnlyBuffer().order(ByteOrder.nativeOrder()),
                commandBuffer.commands(),
                commandBuffer.buildByteBuffer().asReadOnlyBuffer().order(ByteOrder.nativeOrder()),
                List.copyOf(groups),
                geometryBuffer.bufferGeneration());
    }

    /**
     * Contiguous slice of indirect draw commands sharing identical pipeline, texture, and cull state.
     */
    public record PipelineDrawGroup(
            GpuMaterialKey.PipelineTextureGroup pipelineGroup,
            int commandOffset,
            int commandCount,
            int firstInstance,
            int instanceCount,
            List<MaterialBatchSorter.SortedBatch> batches) {
    }

    /**
     * Immutable compacted output ready for GPU Indirect Multi-Draw or per-batch fallback drawing.
     */
    public record CompactedDrawPayload(
            List<InstanceData> denseInstances,
            ByteBuffer instanceByteBuffer,
            List<IndirectDrawCommandBuffer.Command> indirectCommands,
            ByteBuffer indirectCommandBytes,
            List<PipelineDrawGroup> drawGroups,
            long geometryBufferGeneration) {

        public static final CompactedDrawPayload EMPTY = new CompactedDrawPayload(
                List.of(),
                ByteBuffer.allocateDirect(0).order(ByteOrder.nativeOrder()).asReadOnlyBuffer(),
                List.of(),
                ByteBuffer.allocateDirect(0).order(ByteOrder.nativeOrder()).asReadOnlyBuffer(),
                List.of(),
                0L);

        public int totalVisibleInstances() {
            return denseInstances.size();
        }

        public int totalDrawCommands() {
            return indirectCommands.size();
        }

        public boolean isEmpty() {
            return denseInstances.isEmpty() || indirectCommands.isEmpty();
        }
    }
}
