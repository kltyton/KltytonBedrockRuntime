package com.kltyton.bedrockruntime.client.render.gpu.memory;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

import com.kltyton.bedrockruntime.client.render.gpu.skinning.SkinnedMeshData;

/**
 * Persistent resident geometry buffer pool (K07).
 *
 * <p>Keeps static and skinned model meshes resident in a merged logical vertex/index address space
 * keyed by {@code (meshId, generation, lodLevel)} so Indirect Multi-Draw ({@code K04}) can issue
 * multiple meshes from a single shared vertex/index buffer using {@code baseVertex} and
 * {@code firstIndex}. Supports reference counting and LRU byte-budget eviction.</p>
 */
public final class PersistentGeometryBuffer {
    public static final long DEFAULT_MAX_BUDGET_BYTES = 64L * 1024L * 1024L;

    private final long maxBudgetBytes;
    private final Map<ResidentKey, Entry> entries = new LinkedHashMap<>();
    private long residentBytes;
    private long bufferGeneration;
    private long evictionCount;

    public PersistentGeometryBuffer() {
        this(DEFAULT_MAX_BUDGET_BYTES);
    }

    public PersistentGeometryBuffer(long maxBudgetBytes) {
        this.maxBudgetBytes = Math.max(64L * 1024L, maxBudgetBytes);
    }

    public synchronized Allocation ensureResident(SkinnedMeshData mesh, int lodLevel, long frameIndex) {
        Objects.requireNonNull(mesh, "mesh");
        ResidentKey key = new ResidentKey(mesh.meshId(), mesh.generation(), Math.max(0, lodLevel));
        Entry existing = entries.get(key);
        if (existing != null) {
            existing.lastUsedFrame = frameIndex;
            return existing.allocation;
        }
        long byteSize = (long) mesh.vertexCount() * SkinnedMeshData.VERTEX_STRIDE_BYTES
                + (long) mesh.indexCount() * Integer.BYTES;
        if (residentBytes + byteSize > maxBudgetBytes) {
            evictToFit(byteSize, frameIndex);
        }
        Entry created = new Entry(key, mesh, byteSize, frameIndex);
        entries.put(key, created);
        residentBytes += byteSize;
        rebuildOffsets();
        return created.allocation;
    }

    public synchronized Allocation get(String meshId, long generation, int lodLevel) {
        Entry entry = entries.get(new ResidentKey(meshId, generation, Math.max(0, lodLevel)));
        return entry == null ? null : entry.allocation;
    }

    public synchronized void retain(ResidentKey key) {
        Entry entry = entries.get(key);
        if (entry != null) {
            entry.refCount++;
        }
    }

    public synchronized void release(ResidentKey key) {
        Entry entry = entries.get(key);
        if (entry != null && entry.refCount > 0) {
            entry.refCount--;
        }
    }

    /**
     * Evicts unreferenced entries whose {@code lastUsedFrame} is older than {@code frameThreshold}.
     */
    public synchronized int evictOlderThan(long frameThreshold) {
        List<ResidentKey> toRemove = new ArrayList<>();
        for (Entry entry : entries.values()) {
            if (entry.refCount <= 0 && entry.lastUsedFrame < frameThreshold) {
                toRemove.add(entry.key);
            }
        }
        if (toRemove.isEmpty()) {
            return 0;
        }
        for (ResidentKey key : toRemove) {
            Entry removed = entries.remove(key);
            if (removed != null) {
                residentBytes = Math.max(0L, residentBytes - removed.byteSize);
                evictionCount++;
            }
        }
        rebuildOffsets();
        return toRemove.size();
    }

    public synchronized MergedBuffers buildMergedBuffers() {
        int totalVertices = 0;
        int totalIndices = 0;
        for (Entry entry : entries.values()) {
            totalVertices += entry.mesh.vertexCount();
            totalIndices += entry.mesh.indexCount();
        }
        ByteBuffer vb = ByteBuffer.allocateDirect(Math.max(SkinnedMeshData.VERTEX_STRIDE_BYTES,
                totalVertices * SkinnedMeshData.VERTEX_STRIDE_BYTES)).order(ByteOrder.nativeOrder());
        ByteBuffer ib = ByteBuffer.allocateDirect(Math.max(Integer.BYTES,
                totalIndices * Integer.BYTES)).order(ByteOrder.nativeOrder());
        for (Entry entry : entries.values()) {
            vb.put(entry.mesh.vertexBytesCopy());
            int[] indices = entry.mesh.indicesCopy();
            for (int idx : indices) {
                ib.putInt(idx);
            }
        }
        if (totalVertices == 0) {
            vb.position(SkinnedMeshData.VERTEX_STRIDE_BYTES);
        }
        if (totalIndices == 0) {
            ib.putInt(0);
        }
        vb.flip();
        ib.flip();
        return new MergedBuffers(bufferGeneration, totalVertices, totalIndices, vb, ib);
    }

    public synchronized long bufferGeneration() {
        return bufferGeneration;
    }

    public synchronized int residentMeshCount() {
        return entries.size();
    }

    public synchronized long residentBytes() {
        return residentBytes;
    }

    public synchronized long evictionCount() {
        return evictionCount;
    }

    public synchronized void clear() {
        if (!entries.isEmpty()) {
            entries.clear();
            residentBytes = 0L;
            bufferGeneration++;
        }
    }

    private void evictToFit(long incomingBytes, long currentFrame) {
        List<Entry> candidates = new ArrayList<>();
        for (Entry entry : entries.values()) {
            if (entry.refCount <= 0 && entry.lastUsedFrame < currentFrame) {
                candidates.add(entry);
            }
        }
        candidates.sort(Comparator.comparingLong(e -> e.lastUsedFrame));
        for (Entry candidate : candidates) {
            if (residentBytes + incomingBytes <= maxBudgetBytes) {
                break;
            }
            entries.remove(candidate.key);
            residentBytes = Math.max(0L, residentBytes - candidate.byteSize);
            evictionCount++;
        }
    }

    private void rebuildOffsets() {
        int baseVertex = 0;
        int firstIndex = 0;
        for (Entry entry : entries.values()) {
            int vc = entry.mesh.vertexCount();
            int ic = entry.mesh.indexCount();
            entry.allocation = new Allocation(entry.key, baseVertex, firstIndex, vc, ic, entry.byteSize);
            baseVertex += vc;
            firstIndex += ic;
        }
        bufferGeneration++;
    }

    public record ResidentKey(String meshId, long generation, int lodLevel) {
        public ResidentKey {
            Objects.requireNonNull(meshId, "meshId");
        }
    }

    public record Allocation(
            ResidentKey key,
            int baseVertex,
            int firstIndex,
            int vertexCount,
            int indexCount,
            long byteSize) {
    }

    public record MergedBuffers(
            long generation,
            int totalVertices,
            int totalIndices,
            ByteBuffer vertexBuffer,
            ByteBuffer indexBuffer) {
    }

    private static final class Entry {
        final ResidentKey key;
        final SkinnedMeshData mesh;
        final long byteSize;
        long lastUsedFrame;
        int refCount;
        Allocation allocation;

        Entry(ResidentKey key, SkinnedMeshData mesh, long byteSize, long lastUsedFrame) {
            this.key = key;
            this.mesh = mesh;
            this.byteSize = byteSize;
            this.lastUsedFrame = lastUsedFrame;
        }
    }
}
