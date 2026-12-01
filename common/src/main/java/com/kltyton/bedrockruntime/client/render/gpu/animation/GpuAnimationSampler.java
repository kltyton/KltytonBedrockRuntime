package com.kltyton.bedrockruntime.client.render.gpu.animation;

import java.util.List;
import java.util.Objects;

import com.kltyton.bedrockruntime.animation.pose.PoseBuffer;
import com.kltyton.bedrockruntime.animation.pose.SkeletonBinding;
import com.kltyton.bedrockruntime.client.render.gpu.memory.BonePalettePool;
import com.kltyton.bedrockruntime.client.render.gpu.skinning.SkinnedMeshData;
import com.kltyton.bedrockruntime.server.pose.ServerWorldPoseBuilder;

import org.joml.Matrix4f;
import org.joml.Vector3f;

/**
 * Pure-visual batch animation sampler over {@link GpuAnimationTrackBuffer} with bit-exact CPU
 * fallback parity (K45).
 *
 * <p>Evaluates pure-constant animation clips directly from packed GPU texel buffers and writes
 * model-space skinning matrices into a {@link BonePalettePool} for large ambient/crowd visual
 * batches, automatically signaling fallback for dynamic-Molang or gameplay-authoritative entities.</p>
 */
public final class GpuAnimationSampler {
    private GpuAnimationSampler() {
    }

    public record VisualPlaybackRequest(int clipIndex, double timeSeconds, boolean loop) {
    }

    /**
     * Evaluates a single pure-visual clip directly from {@link GpuAnimationTrackBuffer} into {@code outPose}.
     */
    public static boolean samplePose(GpuAnimationTrackBuffer buffer,
                                     int clipIndex,
                                     double timeSeconds,
                                     boolean loop,
                                     PoseBuffer outPose) {
        Objects.requireNonNull(buffer, "buffer");
        Objects.requireNonNull(outPose, "outPose");
        if (clipIndex < 0 || clipIndex >= buffer.clipCount()) {
            return false;
        }
        GpuAnimationTrackBuffer.ClipHeader header = buffer.clipHeader(clipIndex);
        SkeletonBinding binding = outPose.binding();
        if (header.boneCount() != binding.size()) {
            return false;
        }
        outPose.resetToBind();
        double len = header.lengthSeconds();
        double localTime;
        if (len <= 1.0E-9) {
            localTime = 0.0;
        } else if (loop || header.defaultLoop()) {
            localTime = timeSeconds - Math.floor(timeSeconds / len) * len;
        } else {
            localTime = Math.max(0.0, Math.min(len, timeSeconds));
        }

        Vector3f sampled = new Vector3f();
        for (int t = 0; t < header.trackCount(); t++) {
            GpuAnimationTrackBuffer.TrackDescriptor td = buffer.trackDescriptor(header.firstTrack() + t);
            sampleTrackLinear(buffer, td, (float) localTime, sampled);
            int boneIdx = td.boneIndex();
            switch (td.channelType()) {
                case GpuAnimationTrackBuffer.CHANNEL_POSITION ->
                        outPose.setTranslation(boneIdx, -sampled.x, sampled.y, sampled.z);
                case GpuAnimationTrackBuffer.CHANNEL_ROTATION_DEG -> {
                    SkeletonBinding.Bone b = binding.bone(boneIdx);
                    outPose.setRotation(boneIdx,
                            b.bindRotX() + (float) Math.toRadians(-sampled.x),
                            b.bindRotY() + (float) Math.toRadians(-sampled.y),
                            b.bindRotZ() + (float) Math.toRadians(sampled.z));
                }
                case GpuAnimationTrackBuffer.CHANNEL_SCALE ->
                        outPose.setScale(boneIdx, sampled.x, sampled.y, sampled.z);
                default -> { }
            }
        }
        return true;
    }

    /**
     * Batch-evaluates pure-visual crowd instances directly into {@code palettePool}, returning each
     * instance's starting bone palette texel offset ({@code -1} if ineligible).
     */
    public static int[] sampleBatchToPalette(GpuAnimationTrackBuffer buffer,
                                             SkeletonBinding skeleton,
                                             SkinnedMeshData mesh,
                                             List<VisualPlaybackRequest> requests,
                                             BonePalettePool palettePool) {
        Objects.requireNonNull(buffer, "buffer");
        Objects.requireNonNull(skeleton, "skeleton");
        Objects.requireNonNull(mesh, "mesh");
        Objects.requireNonNull(requests, "requests");
        Objects.requireNonNull(palettePool, "palettePool");

        int[] offsets = new int[requests.size()];
        PoseBuffer scratchPose = new PoseBuffer(skeleton);
        Matrix4f[] boneModelMats = new Matrix4f[skeleton.size()];
        Vector3f tmpT = new Vector3f();
        Vector3f tmpR = new Vector3f();
        Vector3f tmpS = new Vector3f();
        Matrix4f identity = new Matrix4f();

        for (int i = 0; i < requests.size(); i++) {
            VisualPlaybackRequest req = requests.get(i);
            if (!samplePose(buffer, req.clipIndex(), req.timeSeconds(), req.loop(), scratchPose)) {
                offsets[i] = -1;
                continue;
            }
            for (int b = 0; b < skeleton.size(); b++) {
                SkeletonBinding.Bone bone = skeleton.bone(b);
                int parentIdx = skeleton.parentIndex(b);
                Matrix4f parentMat = parentIdx < 0 ? identity : boneModelMats[parentIdx];
                Matrix4f local = ServerWorldPoseBuilder.localBoneMatrix(bone, scratchPose, b, tmpT, tmpR, tmpS);
                boneModelMats[b] = new Matrix4f(parentMat).mul(local);
            }
            offsets[i] = palettePool.appendSkeleton(mesh, boneModelMats);
        }
        return offsets;
    }

    private static void sampleTrackLinear(GpuAnimationTrackBuffer buffer,
                                          GpuAnimationTrackBuffer.TrackDescriptor td,
                                          float localTime, Vector3f out) {
        int n = td.keyframeCount();
        int base = td.firstTexel();
        if (n <= 1 || localTime <= buffer.texelTime(base)) {
            out.set(buffer.texelX(base), buffer.texelY(base), buffer.texelZ(base));
            return;
        }
        int last = base + n - 1;
        if (localTime >= buffer.texelTime(last)) {
            out.set(buffer.texelX(last), buffer.texelY(last), buffer.texelZ(last));
            return;
        }
        int lo = 0;
        int hi = n - 1;
        while (lo + 1 < hi) {
            int mid = (lo + hi) >>> 1;
            if (buffer.texelTime(base + mid) <= localTime) lo = mid;
            else hi = mid;
        }
        int i0 = base + lo;
        int i1 = base + hi;
        float t0 = buffer.texelTime(i0);
        float t1 = buffer.texelTime(i1);
        float span = t1 - t0;
        float alpha = span <= 1.0E-6F ? 0.0F : Math.max(0.0F, Math.min(1.0F, (localTime - t0) / span));
        out.set(
                buffer.texelX(i0) + (buffer.texelX(i1) - buffer.texelX(i0)) * alpha,
                buffer.texelY(i0) + (buffer.texelY(i1) - buffer.texelY(i0)) * alpha,
                buffer.texelZ(i0) + (buffer.texelZ(i1) - buffer.texelZ(i0)) * alpha);
    }
}
