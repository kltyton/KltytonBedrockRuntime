package com.kltyton.bedrockruntime.client.render.gpu.animation;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

import com.kltyton.bedrockruntime.animation.pose.SkeletonBinding;
import com.kltyton.bedrockruntime.model.bedrock.CompiledAnimationClip;
import com.kltyton.bedrockruntime.model.bedrock.CompiledAnimationTrack;

/**
 * GPU-friendly flat float32 animation track buffer packing pure-constant {@link CompiledAnimationClip}s
 * into contiguous {@code RGBA32_FLOAT} texels {@code [timeSeconds, x, y, z]} for optional pure-visual
 * GPU animation sampling (K45).
 *
 * <p>Clips containing dynamic Molang expressions are explicitly marked ineligible so callers route
 * them through CPU evaluation without losing Molang correctness.</p>
 */
public final class GpuAnimationTrackBuffer {
    public static final int CHANNEL_POSITION = 0;
    public static final int CHANNEL_ROTATION_DEG = 1;
    public static final int CHANNEL_SCALE = 2;

    private final List<ClipHeader> clipHeaders = new ArrayList<>();
    private final Map<String, Integer> clipNameToIndex = new LinkedHashMap<>();
    private final List<TrackDescriptor> trackDescriptors = new ArrayList<>();
    private float[] keyframeTexels = new float[256 * 4]; // [time, x, y, z] per texel
    private int texelCount;

    /**
     * Packs a pure-constant {@link CompiledAnimationClip} into this GPU track buffer.
     *
     * @return clip index {@code >= 0}, or {@code -1} if the clip contains dynamic Molang expressions.
     */
    public int packClip(CompiledAnimationClip clip, SkeletonBinding skeleton) {
        Objects.requireNonNull(clip, "clip");
        Objects.requireNonNull(skeleton, "skeleton");
        if (!clip.isPureConstant()) {
            return -1;
        }
        Integer existing = clipNameToIndex.get(clip.name());
        if (existing != null) {
            return existing;
        }
        int firstTrack = trackDescriptors.size();
        for (int ch = 0; ch < clip.channelCount(); ch++) {
            int boneIdx = clip.boneIndex(ch);
            appendTrack(boneIdx, CHANNEL_POSITION, clip.positionTrack(ch));
            appendTrack(boneIdx, CHANNEL_ROTATION_DEG, clip.rotationTrack(ch));
            appendTrack(boneIdx, CHANNEL_SCALE, clip.scaleTrack(ch));
        }
        int trackCount = trackDescriptors.size() - firstTrack;
        int clipIdx = clipHeaders.size();
        clipHeaders.add(new ClipHeader(
                clip.name(),
                clip.lengthSeconds(),
                clip.loopMode() == com.kltyton.bedrockruntime.model.bedrock.BedrockAnimationClip.LoopMode.LOOP,
                firstTrack,
                trackCount,
                skeleton.size()));
        clipNameToIndex.put(clip.name(), clipIdx);
        return clipIdx;
    }

    private void appendTrack(int boneIndex, int channelType, CompiledAnimationTrack track) {
        if (track == null || track.keyframeCount() == 0) {
            return;
        }
        int n = track.keyframeCount();
        double[] times = track.timesCopy();
        int firstTexel = texelCount;
        ensureTexelCapacity(texelCount + n);
        for (int i = 0; i < n; i++) {
            int o = (texelCount + i) * 4;
            keyframeTexels[o] = (float) times[i];
            keyframeTexels[o + 1] = track.postX(i);
            keyframeTexels[o + 2] = track.postY(i);
            keyframeTexels[o + 3] = track.postZ(i);
        }
        texelCount += n;
        trackDescriptors.add(new TrackDescriptor(boneIndex, channelType, firstTexel, n));
    }

    public int clipCount() { return clipHeaders.size(); }
    public int trackCount() { return trackDescriptors.size(); }
    public int keyframeTexelCount() { return texelCount; }

    public int clipIndex(String clipName) {
        Integer idx = clipNameToIndex.get(clipName);
        return idx == null ? -1 : idx;
    }

    public ClipHeader clipHeader(int clipIndex) {
        return clipHeaders.get(clipIndex);
    }

    public TrackDescriptor trackDescriptor(int trackIndex) {
        return trackDescriptors.get(trackIndex);
    }

    public float texelTime(int texelIdx) { return keyframeTexels[texelIdx * 4]; }
    public float texelX(int texelIdx) { return keyframeTexels[texelIdx * 4 + 1]; }
    public float texelY(int texelIdx) { return keyframeTexels[texelIdx * 4 + 2]; }
    public float texelZ(int texelIdx) { return keyframeTexels[texelIdx * 4 + 3]; }

    /** Produces a direct little-endian {@code RGBA32_FLOAT} buffer ready for GPU texel-buffer upload. */
    public ByteBuffer buildKeyframeByteBuffer() {
        int floats = Math.max(4, texelCount * 4);
        ByteBuffer buf = ByteBuffer.allocateDirect(floats * Float.BYTES).order(ByteOrder.nativeOrder());
        if (texelCount == 0) {
            buf.putFloat(0).putFloat(0).putFloat(0).putFloat(0);
        } else {
            for (int i = 0; i < texelCount * 4; i++) {
                buf.putFloat(keyframeTexels[i]);
            }
        }
        buf.flip();
        return buf;
    }

    /** Produces a packed 16-byte-per-track descriptor buffer {@code [boneIdx, channelType, firstTexel, count]}. */
    public ByteBuffer buildTrackDescriptorByteBuffer() {
        int ints = Math.max(4, trackDescriptors.size() * 4);
        ByteBuffer buf = ByteBuffer.allocateDirect(ints * Integer.BYTES).order(ByteOrder.nativeOrder());
        if (trackDescriptors.isEmpty()) {
            buf.putInt(0).putInt(0).putInt(0).putInt(0);
        } else {
            for (TrackDescriptor td : trackDescriptors) {
                buf.putInt(td.boneIndex());
                buf.putInt(td.channelType());
                buf.putInt(td.firstTexel());
                buf.putInt(td.keyframeCount());
            }
        }
        buf.flip();
        return buf;
    }

    private void ensureTexelCapacity(int requiredTexels) {
        int requiredFloats = requiredTexels * 4;
        if (requiredFloats <= keyframeTexels.length) {
            return;
        }
        int next = Math.max(requiredFloats, keyframeTexels.length * 2);
        keyframeTexels = java.util.Arrays.copyOf(keyframeTexels, next);
    }

    public record ClipHeader(
            String clipName,
            double lengthSeconds,
            boolean defaultLoop,
            int firstTrack,
            int trackCount,
            int boneCount) {
    }

    public record TrackDescriptor(
            int boneIndex,
            int channelType,
            int firstTexel,
            int keyframeCount) {
    }
}
