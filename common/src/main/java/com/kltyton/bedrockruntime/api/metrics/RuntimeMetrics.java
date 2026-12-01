package com.kltyton.bedrockruntime.api.metrics;

import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;

import com.kltyton.bedrockruntime.model.bedrock.MolangExpressionCache;
import com.kltyton.bedrockruntime.server.pose.SharedPoseCache;

/**
 * Lock-free unified performance statistics and debug inspection interface for KBR Lite (C15).
 *
 * <p>Dedicated-server safe, zero-allocation atomic counters aligned with AnimCue
 * {@code SceneDiagnostics} and LumenFX {@code LumenFxDiagnostics}, covering GPU-driven rendering,
 * server skeletal pose evaluation, dirty-bone skipping, pose sharing, BVH refits/rebuilds, physics
 * manifolds/CCD/XPBD, and Molang expression caching.</p>
 */
public final class RuntimeMetrics {
    private static final AtomicLong GPU_SUBMITTED_ENTITIES = new AtomicLong();
    private static final AtomicLong GPU_FRUSTUM_CULLED = new AtomicLong();
    private static final AtomicLong GPU_HIZ_CULLED = new AtomicLong();
    private static final AtomicLong GPU_INDIRECT_DRAW_CALLS = new AtomicLong();
    private static final AtomicLong GPU_INSTANCED_DRAW_CALLS = new AtomicLong();
    private static final AtomicLong GPU_FALLBACK_DRAW_CALLS = new AtomicLong();
    private static final AtomicLong LAST_GPU_SUBMISSION_NANOS = new AtomicLong();

    private static final AtomicInteger SERVER_ACTIVE_SKELETONS = new AtomicInteger();
    private static final AtomicLong SERVER_BONES_EVALUATED = new AtomicLong();
    private static final AtomicLong SERVER_BONES_SKIPPED_DIRTY = new AtomicLong();
    private static final AtomicLong SERVER_BUDGET_DEFERRED = new AtomicLong();
    private static final AtomicLong LAST_SERVER_POSE_TICK_NANOS = new AtomicLong();

    private static final AtomicLong BVH_REFITS = new AtomicLong();
    private static final AtomicLong BVH_ADAPTIVE_REBUILDS = new AtomicLong();
    private static final AtomicLong PHYSICS_MANIFOLD_CONTACTS = new AtomicLong();
    private static final AtomicLong PHYSICS_CCD_HITS = new AtomicLong();
    private static final AtomicLong PHYSICS_XPBD_STEPS = new AtomicLong();

    private RuntimeMetrics() {
    }

    public record Snapshot(
            long gpuSubmittedEntities,
            long gpuFrustumCulled,
            long gpuHiZCulled,
            long gpuIndirectDrawCalls,
            long gpuInstancedDrawCalls,
            long gpuFallbackDrawCalls,
            double lastGpuSubmissionMillis,
            int serverActiveSkeletons,
            long serverBonesEvaluated,
            long serverBonesSkippedDirty,
            long serverBudgetDeferred,
            double lastServerPoseTickMillis,
            long sharedPoseCacheHits,
            long sharedPoseCacheMisses,
            long molangCacheHits,
            long molangCacheMisses,
            long molangConstantFolded,
            long bvhRefits,
            long bvhAdaptiveRebuilds,
            long physicsManifoldContacts,
            long physicsCcdHits,
            long physicsXpbdSteps) {

        public double dirtyBoneSkipRatio() {
            long total = serverBonesEvaluated + serverBonesSkippedDirty;
            return total == 0L ? 0.0 : (double) serverBonesSkippedDirty / total;
        }

        public double sharedPoseHitRatio() {
            long total = sharedPoseCacheHits + sharedPoseCacheMisses;
            return total == 0L ? 0.0 : (double) sharedPoseCacheHits / total;
        }

        public double gpuCullingRatio() {
            return gpuSubmittedEntities == 0L ? 0.0
                    : (double) (gpuFrustumCulled + gpuHiZCulled) / gpuSubmittedEntities;
        }
    }

    public static Snapshot snapshot() {
        return new Snapshot(
                GPU_SUBMITTED_ENTITIES.get(),
                GPU_FRUSTUM_CULLED.get(),
                GPU_HIZ_CULLED.get(),
                GPU_INDIRECT_DRAW_CALLS.get(),
                GPU_INSTANCED_DRAW_CALLS.get(),
                GPU_FALLBACK_DRAW_CALLS.get(),
                LAST_GPU_SUBMISSION_NANOS.get() / 1_000_000.0,
                SERVER_ACTIVE_SKELETONS.get(),
                SERVER_BONES_EVALUATED.get(),
                SERVER_BONES_SKIPPED_DIRTY.get(),
                SERVER_BUDGET_DEFERRED.get(),
                LAST_SERVER_POSE_TICK_NANOS.get() / 1_000_000.0,
                SharedPoseCache.global().hits(),
                SharedPoseCache.global().misses(),
                MolangExpressionCache.hits(),
                MolangExpressionCache.misses(),
                MolangExpressionCache.constantFoldedCount(),
                BVH_REFITS.get(),
                BVH_ADAPTIVE_REBUILDS.get(),
                PHYSICS_MANIFOLD_CONTACTS.get(),
                PHYSICS_CCD_HITS.get(),
                PHYSICS_XPBD_STEPS.get());
    }

    public static void recordGpuFrame(int submitted, int frustumCulled, int hiZCulled,
                                      int indirectDraws, int instancedDraws, int fallbackDraws,
                                      long submissionNanos) {
        GPU_SUBMITTED_ENTITIES.addAndGet(Math.max(0, submitted));
        GPU_FRUSTUM_CULLED.addAndGet(Math.max(0, frustumCulled));
        GPU_HIZ_CULLED.addAndGet(Math.max(0, hiZCulled));
        GPU_INDIRECT_DRAW_CALLS.addAndGet(Math.max(0, indirectDraws));
        GPU_INSTANCED_DRAW_CALLS.addAndGet(Math.max(0, instancedDraws));
        GPU_FALLBACK_DRAW_CALLS.addAndGet(Math.max(0, fallbackDraws));
        LAST_GPU_SUBMISSION_NANOS.set(Math.max(0L, submissionNanos));
    }

    public static void recordServerPoseTick(int activeSkeletons, long bonesEvaluated, long bonesSkippedDirty,
                                            long budgetDeferred, long elapsedNanos) {
        SERVER_ACTIVE_SKELETONS.set(Math.max(0, activeSkeletons));
        SERVER_BONES_EVALUATED.addAndGet(Math.max(0L, bonesEvaluated));
        SERVER_BONES_SKIPPED_DIRTY.addAndGet(Math.max(0L, bonesSkippedDirty));
        SERVER_BUDGET_DEFERRED.addAndGet(Math.max(0L, budgetDeferred));
        LAST_SERVER_POSE_TICK_NANOS.set(Math.max(0L, elapsedNanos));
    }

    public static void recordBvhUpdate(boolean rebuiltAdaptive) {
        if (rebuiltAdaptive) BVH_ADAPTIVE_REBUILDS.incrementAndGet();
        else BVH_REFITS.incrementAndGet();
    }

    public static void recordPhysicsContacts(int contacts) {
        PHYSICS_MANIFOLD_CONTACTS.addAndGet(Math.max(0, contacts));
    }

    public static void recordCcdHit() {
        PHYSICS_CCD_HITS.incrementAndGet();
    }

    public static void recordXpbdStep() {
        PHYSICS_XPBD_STEPS.incrementAndGet();
    }

    public static void resetCounters() {
        GPU_SUBMITTED_ENTITIES.set(0);
        GPU_FRUSTUM_CULLED.set(0);
        GPU_HIZ_CULLED.set(0);
        GPU_INDIRECT_DRAW_CALLS.set(0);
        GPU_INSTANCED_DRAW_CALLS.set(0);
        GPU_FALLBACK_DRAW_CALLS.set(0);
        LAST_GPU_SUBMISSION_NANOS.set(0);
        SERVER_ACTIVE_SKELETONS.set(0);
        SERVER_BONES_EVALUATED.set(0);
        SERVER_BONES_SKIPPED_DIRTY.set(0);
        SERVER_BUDGET_DEFERRED.set(0);
        LAST_SERVER_POSE_TICK_NANOS.set(0);
        BVH_REFITS.set(0);
        BVH_ADAPTIVE_REBUILDS.set(0);
        PHYSICS_MANIFOLD_CONTACTS.set(0);
        PHYSICS_CCD_HITS.set(0);
        PHYSICS_XPBD_STEPS.set(0);
    }
}
