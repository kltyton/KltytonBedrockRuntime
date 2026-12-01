package com.kltyton.bedrockruntime.server.pose;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Consumer;

import com.kltyton.bedrockruntime.animation.pose.PoseBuffer;
import com.kltyton.bedrockruntime.animation.pose.SkeletonBinding;

import org.joml.Vector3f;

/**
 * Thread-safe LRU cache sharing evaluated local skeletal poses across identical-state entities (K12).
 *
 * <p>Multiple entities sharing the same model, animation asset generation, playback state signature,
 * and quantized time bucket copy an immutable cached pose instead of re-evaluating animation tracks,
 * graphs, and Molang expressions.</p>
 */
public final class SharedPoseCache {
    public static final int DEFAULT_MAX_ENTRIES = 1024;
    public static final long DEFAULT_QUANTIZE_MS = 25L;

    private static final SharedPoseCache GLOBAL = new SharedPoseCache(DEFAULT_MAX_ENTRIES);

    private final int maxEntries;
    private final Map<PoseKey, FrozenPose> lru;
    private final AtomicLong hits = new AtomicLong();
    private final AtomicLong misses = new AtomicLong();
    private final AtomicLong evictions = new AtomicLong();

    public SharedPoseCache(int maxEntries) {
        this.maxEntries = Math.max(16, maxEntries);
        this.lru = new LinkedHashMap<>(64, 0.75F, true) {
            @Override
            protected boolean removeEldestEntry(Map.Entry<PoseKey, FrozenPose> eldest) {
                if (size() > SharedPoseCache.this.maxEntries) {
                    evictions.incrementAndGet();
                    return true;
                }
                return false;
            }
        };
    }

    public static SharedPoseCache global() {
        return GLOBAL;
    }

    public static long quantizeTimeMs(double seconds) {
        return quantizeTimeMs(seconds, DEFAULT_QUANTIZE_MS);
    }

    public static long quantizeTimeMs(double seconds, long bucketMs) {
        long safeBucket = Math.max(1L, bucketMs);
        long ms = Math.round(Math.max(0.0, seconds) * 1000.0);
        return (ms / safeBucket) * safeBucket;
    }

    /**
     * Copies a shared cached pose into {@code target} on cache hit, or runs {@code evaluator} and
     * caches the immutable result on cache miss.
     *
     * @return {@code true} on cache hit; {@code false} when evaluated freshly.
     */
    public boolean getOrCompute(PoseKey key, SkeletonBinding skeleton,
                                Consumer<PoseBuffer> evaluator, PoseBuffer target) {
        Objects.requireNonNull(key, "key");
        Objects.requireNonNull(skeleton, "skeleton");
        Objects.requireNonNull(evaluator, "evaluator");
        Objects.requireNonNull(target, "target");

        FrozenPose cached;
        synchronized (lru) {
            cached = lru.get(key);
        }
        if (cached != null && cached.boneCount == skeleton.size()) {
            hits.incrementAndGet();
            cached.writeTo(target);
            return true;
        }
        misses.incrementAndGet();
        target.resetToBind();
        evaluator.accept(target);
        FrozenPose frozen = FrozenPose.capture(target);
        synchronized (lru) {
            lru.put(key, frozen);
        }
        return false;
    }

    public synchronized void clear() {
        synchronized (lru) {
            lru.clear();
        }
    }

    public int size() {
        synchronized (lru) {
            return lru.size();
        }
    }

    public long hits() { return hits.get(); }
    public long misses() { return misses.get(); }
    public long evictions() { return evictions.get(); }

    public record PoseKey(
            String modelId,
            long modelGeneration,
            long animationGeneration,
            String stateSignature,
            long quantizedTimeMs) {
        public PoseKey {
            Objects.requireNonNull(modelId, "modelId");
            Objects.requireNonNull(stateSignature, "stateSignature");
        }
    }

    private static final class FrozenPose {
        final int boneCount;
        final boolean[] hasT, hasR, hasS;
        final float[] tx, ty, tz;
        final float[] rx, ry, rz;
        final float[] sx, sy, sz;

        private FrozenPose(int boneCount) {
            this.boneCount = boneCount;
            this.hasT = new boolean[boneCount];
            this.hasR = new boolean[boneCount];
            this.hasS = new boolean[boneCount];
            this.tx = new float[boneCount]; this.ty = new float[boneCount]; this.tz = new float[boneCount];
            this.rx = new float[boneCount]; this.ry = new float[boneCount]; this.rz = new float[boneCount];
            this.sx = new float[boneCount]; this.sy = new float[boneCount]; this.sz = new float[boneCount];
        }

        static FrozenPose capture(PoseBuffer pose) {
            int n = pose.size();
            FrozenPose frozen = new FrozenPose(n);
            Vector3f tmp = new Vector3f();
            for (int i = 0; i < n; i++) {
                if (pose.hasTranslation(i)) {
                    frozen.hasT[i] = true;
                    pose.translation(i, tmp);
                    frozen.tx[i] = tmp.x; frozen.ty[i] = tmp.y; frozen.tz[i] = tmp.z;
                }
                if (pose.hasRotation(i)) {
                    frozen.hasR[i] = true;
                    pose.rotation(i, tmp);
                    frozen.rx[i] = tmp.x; frozen.ry[i] = tmp.y; frozen.rz[i] = tmp.z;
                }
                if (pose.hasScale(i)) {
                    frozen.hasS[i] = true;
                    pose.scale(i, tmp);
                    frozen.sx[i] = tmp.x; frozen.sy[i] = tmp.y; frozen.sz[i] = tmp.z;
                }
            }
            return frozen;
        }

        void writeTo(PoseBuffer target) {
            target.resetToBind();
            for (int i = 0; i < boneCount; i++) {
                if (hasT[i]) target.setTranslation(i, tx[i], ty[i], tz[i]);
                if (hasR[i]) target.setRotation(i, rx[i], ry[i], rz[i]);
                if (hasS[i]) target.setScale(i, sx[i], sy[i], sz[i]);
            }
        }
    }
}
