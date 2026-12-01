package com.kltyton.bedrockruntime.client.render.gpu.memory;

import java.util.ArrayDeque;
import java.util.List;
import java.util.Objects;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicLong;

import com.kltyton.bedrockruntime.Constants;
import com.kltyton.bedrockruntime.client.render.gpu.instancing.GpuInstanceBatcher;

/**
 * Frame-fenced GPU resource lifecycle coordinator (K09).
 *
 * <p>Defers destruction of replaced Renderpearl/Blaze3D/OpenGL buffers and textures until
 * {@code framesInFlight} frames have elapsed so in-flight GPU command queues never read freed memory.
 * Also tracks live/peak estimated GPU memory bytes and broadcasts resource-reload invalidations.</p>
 */
public final class GpuResourceLifecycle {
    public static final int DEFAULT_FRAMES_IN_FLIGHT = 4;

    private static final GpuResourceLifecycle GLOBAL = new GpuResourceLifecycle(DEFAULT_FRAMES_IN_FLIGHT);

    private final int framesInFlight;
    private final ArrayDeque<DeferredRelease> pendingReleases = new ArrayDeque<>();
    private final List<Runnable> reloadListeners = new CopyOnWriteArrayList<>();
    private final AtomicLong currentFrame = new AtomicLong();
    private final AtomicLong reloadGeneration = new AtomicLong();
    private final AtomicLong liveBytes = new AtomicLong();
    private final AtomicLong peakBytes = new AtomicLong();
    private final AtomicLong totalReleasedResources = new AtomicLong();

    public GpuResourceLifecycle(int framesInFlight) {
        this.framesInFlight = Math.max(1, framesInFlight);
    }

    public static GpuResourceLifecycle global() {
        return GLOBAL;
    }

    public int framesInFlight() {
        return framesInFlight;
    }

    public long currentFrame() {
        return currentFrame.get();
    }

    public long reloadGeneration() {
        return reloadGeneration.get();
    }

    public long liveBytes() {
        return liveBytes.get();
    }

    public long peakBytes() {
        return peakBytes.get();
    }

    public long totalReleasedResources() {
        return totalReleasedResources.get();
    }

    public synchronized int pendingReleaseCount() {
        return pendingReleases.size();
    }

    public void recordAllocation(long bytes) {
        if (bytes <= 0L) {
            return;
        }
        long now = liveBytes.addAndGet(bytes);
        peakBytes.accumulateAndGet(now, Math::max);
    }

    public void recordImmediateRelease(long bytes) {
        if (bytes <= 0L) {
            return;
        }
        liveBytes.updateAndGet(cur -> Math.max(0L, cur - bytes));
        totalReleasedResources.incrementAndGet();
    }

    /**
     * Schedules {@code releaser} to execute after {@link #framesInFlight()} frame boundaries have elapsed.
     */
    public synchronized void deferRelease(String label, long estimatedBytes, Runnable releaser) {
        Objects.requireNonNull(releaser, "releaser");
        long retireAt = currentFrame.get() + framesInFlight;
        pendingReleases.addLast(new DeferredRelease(
                label == null ? "gpu_resource" : label,
                Math.max(0L, estimatedBytes),
                retireAt,
                releaser));
    }

    /**
     * Advances the frame counter by one and executes all deferred releases whose fence frame has been reached.
     * Must be called on the render thread at frame end.
     */
    public int onFrameEnd() {
        long frame = currentFrame.incrementAndGet();
        return drainDue(frame);
    }

    public int drainDue(long frame) {
        ArrayDeque<DeferredRelease> due = null;
        synchronized (this) {
            while (!pendingReleases.isEmpty() && pendingReleases.peekFirst().retireFrame <= frame) {
                if (due == null) {
                    due = new ArrayDeque<>();
                }
                due.addLast(pendingReleases.removeFirst());
            }
        }
        if (due == null) {
            return 0;
        }
        int released = 0;
        while (!due.isEmpty()) {
            DeferredRelease entry = due.removeFirst();
            executeRelease(entry);
            released++;
        }
        return released;
    }

    /**
     * Flushes all pending releases immediately (used on resource reload or context shutdown).
     */
    public int flushAllPending() {
        ArrayDeque<DeferredRelease> all;
        synchronized (this) {
            if (pendingReleases.isEmpty()) {
                return 0;
            }
            all = new ArrayDeque<>(pendingReleases);
            pendingReleases.clear();
        }
        int released = 0;
        while (!all.isEmpty()) {
            executeRelease(all.removeFirst());
            released++;
        }
        return released;
    }

    public void addReloadListener(Runnable listener) {
        reloadListeners.add(Objects.requireNonNull(listener, "listener"));
    }

    public void removeReloadListener(Runnable listener) {
        reloadListeners.remove(listener);
    }

    /**
     * Invoked during Minecraft client resource reload to retire stale meshes, shaders, and pools cleanly.
     */
    public void onResourceReload() {
        reloadGeneration.incrementAndGet();
        for (Runnable listener : reloadListeners) {
            try {
                listener.run();
            } catch (RuntimeException exception) {
                Constants.LOG.warn("GPU reload listener failed: {}", exception.getMessage());
            }
        }
        GpuInstanceBatcher.releaseActiveBackend();
        flushAllPending();
    }

    public void shutdown() {
        GpuInstanceBatcher.releaseActiveBackend();
        flushAllPending();
    }

    public Stats snapshot() {
        return new Stats(
                currentFrame.get(),
                reloadGeneration.get(),
                liveBytes.get(),
                peakBytes.get(),
                pendingReleaseCount(),
                totalReleasedResources.get());
    }

    private void executeRelease(DeferredRelease entry) {
        try {
            entry.releaser.run();
        } catch (RuntimeException exception) {
            Constants.LOG.warn("Deferred GPU release '{}' failed: {}", entry.label, exception.getMessage());
        } finally {
            if (entry.estimatedBytes > 0L) {
                liveBytes.updateAndGet(cur -> Math.max(0L, cur - entry.estimatedBytes));
            }
            totalReleasedResources.incrementAndGet();
        }
    }

    private record DeferredRelease(String label, long estimatedBytes, long retireFrame, Runnable releaser) {
    }

    public record Stats(
            long currentFrame,
            long reloadGeneration,
            long liveBytes,
            long peakBytes,
            int pendingReleaseCount,
            long totalReleasedResources) {
    }
}
