package com.kltyton.bedrockruntime.server.pose;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.atomic.AtomicInteger;

import com.kltyton.bedrockruntime.animation.playback.BedrockAnimationSampler;
import com.kltyton.bedrockruntime.animation.pose.PoseBuffer;
import com.kltyton.bedrockruntime.animation.pose.SkeletonBinding;
import com.kltyton.bedrockruntime.model.bedrock.BedrockAnimationClip;
import com.kltyton.bedrockruntime.model.bedrock.BedrockModelAsset;
import com.kltyton.bedrockruntime.model.bedrock.BedrockMolangContext;
import com.kltyton.bedrockruntime.model.definition.ModelBone;
import com.kltyton.bedrockruntime.model.definition.ModelLocator;

import net.minecraft.world.phys.Vec3;
import org.joml.Matrix4f;
import org.joml.Vector3f;

/**
 * Worker-thread parallel pose evaluator strictly consuming immutable input snapshots and returning
 * ordered, deterministic results for main-thread writeback (K19, C03).
 *
 * <p>Never touches mutable Minecraft {@code Entity}, {@code Level}, or {@code ServerObbStore} state
 * off the server thread. Small batches below {@code parallelThreshold} execute inline to avoid
 * thread dispatch overhead.</p>
 */
public final class ParallelPoseEvaluator {
    private static final float PIXEL_TO_BLOCK = 1.0F / 16.0F;
    private static final int DEFAULT_PARALLEL_THRESHOLD = 4;

    private final ExecutorService executor;
    private final int workerCount;
    private final int parallelThreshold;
    private final boolean ownsExecutor;

    public ParallelPoseEvaluator() {
        this(Math.max(1, Math.min(4, Runtime.getRuntime().availableProcessors() - 1)), DEFAULT_PARALLEL_THRESHOLD);
    }

    public ParallelPoseEvaluator(int workerCount, int parallelThreshold) {
        this.workerCount = Math.max(1, workerCount);
        this.parallelThreshold = Math.max(1, parallelThreshold);
        this.ownsExecutor = true;
        AtomicInteger seq = new AtomicInteger(1);
        this.executor = Executors.newFixedThreadPool(this.workerCount, runnable -> {
            Thread t = new Thread(runnable, "kbr-pose-worker-" + seq.getAndIncrement());
            t.setDaemon(true);
            return t;
        });
    }

    public int workerCount() {
        return workerCount;
    }

    /**
     * Evaluates a batch of immutable pose tasks in parallel (when {@code tasks.size() >= parallelThreshold})
     * and returns results in the exact deterministic order of {@code tasks}.
     */
    public List<PoseOutput> evaluateBatch(List<PoseTask> tasks) {
        Objects.requireNonNull(tasks, "tasks");
        if (tasks.isEmpty()) {
            return List.of();
        }
        if (workerCount <= 1 || tasks.size() < parallelThreshold) {
            List<PoseOutput> results = new ArrayList<>(tasks.size());
            for (PoseTask task : tasks) {
                results.add(evaluateSingle(task));
            }
            return List.copyOf(results);
        }

        int chunkCount = Math.min(workerCount, tasks.size());
        int chunkSize = (tasks.size() + chunkCount - 1) / chunkCount;
        List<Callable<List<PoseOutput>>> callables = new ArrayList<>(chunkCount);
        for (int start = 0; start < tasks.size(); start += chunkSize) {
            int from = start;
            int to = Math.min(tasks.size(), start + chunkSize);
            callables.add(() -> {
                List<PoseOutput> chunkOut = new ArrayList<>(to - from);
                for (int i = from; i < to; i++) {
                    chunkOut.add(evaluateSingle(tasks.get(i)));
                }
                return chunkOut;
            });
        }

        List<PoseOutput> ordered = new ArrayList<>(tasks.size());
        try {
            List<Future<List<PoseOutput>>> futures = executor.invokeAll(callables);
            for (Future<List<PoseOutput>> future : futures) {
                ordered.addAll(future.get());
            }
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            ordered.clear();
            for (PoseTask task : tasks) {
                ordered.add(evaluateSingle(task));
            }
        } catch (ExecutionException execution) {
            throw new IllegalStateException("Parallel pose evaluation failed", execution.getCause());
        }
        return List.copyOf(ordered);
    }

    public static PoseOutput evaluateSingle(PoseTask task) {
        Objects.requireNonNull(task, "task");
        BedrockModelAsset model = task.model();
        SkeletonBinding skeleton = model.skeleton();
        PoseBuffer pose = new PoseBuffer(skeleton);
        pose.resetToBind();

        if (!task.clipSamples().isEmpty()) {
            BedrockMolangContext isolatedCtx = task.molangContext().copy();
            BedrockAnimationSampler sampler = new BedrockAnimationSampler(task.clips(), isolatedCtx);
            PoseBuffer scratch = new PoseBuffer(skeleton);
            Vector3f tmp = new Vector3f();
            for (ClipSample sample : task.clipSamples()) {
                sampler.sample(sample.clipName(), sample.timeSeconds(), sample.loop(), scratch);
                int size = pose.size();
                for (int i = 0; i < size; i++) {
                    if (scratch.hasTranslation(i)) {
                        scratch.translation(i, tmp);
                        pose.setTranslation(i, tmp);
                    }
                    if (scratch.hasRotation(i)) {
                        scratch.rotation(i, tmp);
                        pose.setRotation(i, tmp);
                    }
                    if (scratch.hasScale(i)) {
                        scratch.scale(i, tmp);
                        pose.setScale(i, tmp);
                    }
                }
            }
        }

        int boneCount = skeleton.size();
        Matrix4f[] worldByIndex = new Matrix4f[boneCount];
        Map<String, Matrix4f> boneWorlds = new LinkedHashMap<>(boneCount);
        Map<String, Matrix4f> locatorWorlds = new LinkedHashMap<>();
        Map<String, Vec3> velocities = new LinkedHashMap<>(boneCount);
        Map<String, Vec3> nextBonePositions = new LinkedHashMap<>(boneCount);

        Vector3f tmpT = new Vector3f();
        Vector3f tmpR = new Vector3f();
        Vector3f tmpS = new Vector3f();
        Vector3f tmpPos = new Vector3f();
        double invDt = task.deltaSeconds() > 1.0E-6 ? (1.0 / task.deltaSeconds()) : 20.0;
        Matrix4f root = task.rootWorldTransform();
        BoneDependencyMask mask = task.dependencyMask();

        for (int i = 0; i < boneCount; i++) {
            if (mask != null && !mask.isRequired(i)) {
                continue;
            }
            SkeletonBinding.Bone bone = skeleton.bone(i);
            int parentIndex = skeleton.parentIndex(i);
            Matrix4f parentMat = parentIndex < 0 ? root : worldByIndex[parentIndex];
            Matrix4f local = ServerWorldPoseBuilder.localBoneMatrix(bone, pose, i, tmpT, tmpR, tmpS);
            Matrix4f world = new Matrix4f(parentMat).mul(local);
            worldByIndex[i] = world;
            boneWorlds.put(bone.name(), world);

            float px = bone.pivotX() * PIXEL_TO_BLOCK;
            float py = bone.pivotY() * PIXEL_TO_BLOCK;
            float pz = bone.pivotZ() * PIXEL_TO_BLOCK;
            world.transformPosition(px, py, pz, tmpPos);
            Vec3 curPos = new Vec3(tmpPos.x, tmpPos.y, tmpPos.z);
            nextBonePositions.put(bone.name(), curPos);
            Vec3 prev = task.previousBonePositions().get(bone.name());
            velocities.put(bone.name(), prev == null ? Vec3.ZERO : curPos.subtract(prev).scale(invDt));

            model.geometry().findBone(bone.name()).ifPresent(mb -> emitLocators(mb, world, locatorWorlds));
        }
        return new PoseOutput(task.entityId(), pose, boneWorlds, locatorWorlds, velocities, nextBonePositions);
    }

    private static void emitLocators(ModelBone mb, Matrix4f boneWorld, Map<String, Matrix4f> out) {
        for (ModelLocator locator : mb.locators()) {
            Vector3f lpos = locator.localPosition();
            Vector3f lrot = locator.rotationEuler();
            Matrix4f locMat = new Matrix4f(boneWorld).translate(lpos.x, lpos.y, lpos.z);
            if (lrot.lengthSquared() > 1.0E-12F) {
                locMat.rotateZ(lrot.z).rotateY(lrot.y).rotateX(lrot.x);
            }
            out.put(locator.name(), locMat);
        }
    }

    public void shutdown() {
        if (ownsExecutor) {
            executor.shutdownNow();
        }
    }

    public record ClipSample(String clipName, double timeSeconds, boolean loop) {
    }

    /** Strictly immutable work item safe to evaluate on background worker threads. */
    public record PoseTask(
            UUID entityId,
            BedrockModelAsset model,
            Map<String, BedrockAnimationClip> clips,
            List<ClipSample> clipSamples,
            BedrockMolangContext molangContext,
            Matrix4f rootWorldTransform,
            Map<String, Vec3> previousBonePositions,
            double deltaSeconds,
            BoneDependencyMask dependencyMask) {
        public PoseTask {
            Objects.requireNonNull(entityId, "entityId");
            Objects.requireNonNull(model, "model");
            clips = clips == null ? Map.of() : Map.copyOf(clips);
            clipSamples = clipSamples == null ? List.of() : List.copyOf(clipSamples);
            molangContext = molangContext == null ? new BedrockMolangContext() : molangContext.copy();
            rootWorldTransform = new Matrix4f(Objects.requireNonNull(rootWorldTransform, "rootWorldTransform"));
            previousBonePositions = previousBonePositions == null ? Map.of() : Map.copyOf(previousBonePositions);
        }

        @Override
        public Matrix4f rootWorldTransform() {
            return new Matrix4f(rootWorldTransform);
        }
    }

    public record PoseOutput(
            UUID entityId,
            PoseBuffer localPose,
            Map<String, Matrix4f> boneWorldMatrices,
            Map<String, Matrix4f> locatorWorldMatrices,
            Map<String, Vec3> boneWorldVelocities,
            Map<String, Vec3> currentBonePositions) {
    }
}
