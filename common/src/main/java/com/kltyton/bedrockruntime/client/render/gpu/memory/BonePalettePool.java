package com.kltyton.bedrockruntime.client.render.gpu.memory;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.Objects;

import com.kltyton.bedrockruntime.client.render.gpu.skinning.BoneMatrixPaletteBuilder;
import com.kltyton.bedrockruntime.client.render.gpu.skinning.SkinnedMeshData;

import org.joml.Matrix4f;

/**
 * Multi-frame-in-flight zero-offset bone matrix palette buffer pool (K06).
 *
 * <p>Reuses direct staging slabs across frames in a ring of {@code slotCount} buffers (default 4),
 * guaranteeing zero-offset texel buffer bindings on OpenGL 26.2/26.3 backends (where {@code glTexBuffer}
 * ignores slice byte offsets) while avoiding per-frame direct {@link ByteBuffer} allocation churn.</p>
 */
public final class BonePalettePool {
    public static final int DEFAULT_RING_SLOTS = 4;
    public static final int MIN_SLAB_BYTES = 4096;

    private final int slotCount;
    private final ByteBuffer[] stagingSlabs;
    private final int[] slabCapacities;
    private final BoneMatrixPaletteBuilder builder = new BoneMatrixPaletteBuilder();
    private int cursor;
    private long totalUploads;
    private long slabGrowthCount;

    public BonePalettePool() {
        this(DEFAULT_RING_SLOTS);
    }

    public BonePalettePool(int slotCount) {
        this.slotCount = Math.max(2, slotCount);
        this.stagingSlabs = new ByteBuffer[this.slotCount];
        this.slabCapacities = new int[this.slotCount];
    }

    public int slotCount() {
        return slotCount;
    }

    public void beginFrame() {
        builder.reset();
    }

    public int appendSkeleton(SkinnedMeshData mesh, Matrix4f[] boneModelMatrices) {
        return builder.appendSkeleton(mesh, boneModelMatrices);
    }

    public int appendSkinMatrices(Matrix4f[] skinMatrices) {
        return builder.appendSkinMatrices(skinMatrices);
    }

    public int boneCount() {
        return builder.boneCount();
    }

    public int texelCount() {
        return builder.texelCount();
    }

    /**
     * Packs the current frame's accumulated bone matrices into the next zero-offset ring slab.
     * Returned {@link Lease#buffer()} has {@code position() == 0} and exact {@code limit() == usedBytes}.
     */
    public synchronized Lease finishFrame() {
        int usedBytes = Math.max(BoneMatrixPaletteBuilder.BYTES_PER_BONE,
                builder.boneCount() * BoneMatrixPaletteBuilder.BYTES_PER_BONE);
        int slot = cursor;
        cursor = (cursor + 1) % slotCount;

        ByteBuffer slab = ensureSlot(slot, usedBytes);
        slab.clear();
        ByteBuffer built = builder.buildByteBuffer();
        slab.put(built);
        slab.flip();
        totalUploads++;
        return new Lease(slot, slab.asReadOnlyBuffer().order(ByteOrder.nativeOrder()), slab.limit(),
                builder.boneCount(), 0L);
    }

    /**
     * Copies an externally constructed bone palette into the next zero-offset ring slab.
     */
    public synchronized Lease acquireFrom(ByteBuffer source) {
        Objects.requireNonNull(source, "source");
        ByteBuffer dup = source.duplicate();
        int usedBytes = Math.max(BoneMatrixPaletteBuilder.BYTES_PER_BONE, dup.remaining());
        int slot = cursor;
        cursor = (cursor + 1) % slotCount;

        ByteBuffer slab = ensureSlot(slot, usedBytes);
        slab.clear();
        if (dup.remaining() == 0) {
            slab.putFloat(1).putFloat(0).putFloat(0).putFloat(0);
            slab.putFloat(0).putFloat(1).putFloat(0).putFloat(0);
            slab.putFloat(0).putFloat(0).putFloat(1).putFloat(0);
        } else {
            slab.put(dup);
        }
        slab.flip();
        totalUploads++;
        return new Lease(slot, slab.asReadOnlyBuffer().order(ByteOrder.nativeOrder()), slab.limit(),
                slab.limit() / BoneMatrixPaletteBuilder.BYTES_PER_BONE, 0L);
    }

    public synchronized void releaseAll() {
        for (int i = 0; i < slotCount; i++) {
            stagingSlabs[i] = null;
            slabCapacities[i] = 0;
        }
        builder.reset();
        cursor = 0;
    }

    public synchronized Stats stats() {
        long allocated = 0L;
        for (int cap : slabCapacities) {
            allocated += cap;
        }
        return new Stats(slotCount, allocated, totalUploads, slabGrowthCount);
    }

    private ByteBuffer ensureSlot(int slot, int requiredBytes) {
        ByteBuffer current = stagingSlabs[slot];
        if (current != null && slabCapacities[slot] >= requiredBytes) {
            return current;
        }
        int capacity = Math.max(MIN_SLAB_BYTES, slabCapacities[slot]);
        while (capacity < requiredBytes) {
            capacity <<= 1;
        }
        ByteBuffer grown = ByteBuffer.allocateDirect(capacity).order(ByteOrder.nativeOrder());
        stagingSlabs[slot] = grown;
        slabCapacities[slot] = capacity;
        slabGrowthCount++;
        return grown;
    }

    /**
     * Immutable zero-offset lease over one pooled bone palette slab.
     */
    public record Lease(int slotIndex, ByteBuffer buffer, int usedBytes, int boneCount, long byteOffset) {
        public Lease {
            if (byteOffset != 0L) {
                throw new IllegalArgumentException("Bone palette texel buffer bindings must use zero byte offset");
            }
        }
    }

    public record Stats(int slotCount, long totalAllocatedBytes, long totalUploads, long slabGrowthCount) {
    }
}
