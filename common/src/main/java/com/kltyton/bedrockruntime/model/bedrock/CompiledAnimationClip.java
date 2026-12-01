package com.kltyton.bedrockruntime.model.bedrock;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;

import com.kltyton.bedrockruntime.animation.pose.PoseBuffer;
import com.kltyton.bedrockruntime.animation.pose.SkeletonBinding;

import org.joml.Vector3f;

/**
 * Precompiled skeleton-bound Bedrock animation clip storing contiguous bone index arrays and
 * {@link CompiledAnimationTrack} channels (K13).
 *
 * <p>Avoids per-frame map traversal and bone-name hash lookups while preserving bit-exact Bedrock
 * coordinate/rotation semantics.</p>
 */
public final class CompiledAnimationClip {
    private final String name;
    private final double lengthSeconds;
    private final BedrockAnimationClip.LoopMode loopMode;
    private final int channelCount;
    private final int[] boneIndices;
    private final float[] bindRotX;
    private final float[] bindRotY;
    private final float[] bindRotZ;
    private final CompiledAnimationTrack[] positionTracks;
    private final CompiledAnimationTrack[] rotationTracks;
    private final CompiledAnimationTrack[] scaleTracks;
    private final boolean pureConstant;

    private CompiledAnimationClip(String name, double lengthSeconds, BedrockAnimationClip.LoopMode loopMode,
                                  int[] boneIndices, float[] bindRotX, float[] bindRotY, float[] bindRotZ,
                                  CompiledAnimationTrack[] positionTracks,
                                  CompiledAnimationTrack[] rotationTracks,
                                  CompiledAnimationTrack[] scaleTracks,
                                  boolean pureConstant) {
        this.name = name;
        this.lengthSeconds = lengthSeconds;
        this.loopMode = loopMode;
        this.channelCount = boneIndices.length;
        this.boneIndices = boneIndices;
        this.bindRotX = bindRotX;
        this.bindRotY = bindRotY;
        this.bindRotZ = bindRotZ;
        this.positionTracks = positionTracks;
        this.rotationTracks = rotationTracks;
        this.scaleTracks = scaleTracks;
        this.pureConstant = pureConstant;
    }

    public static CompiledAnimationClip compile(BedrockAnimationClip clip, SkeletonBinding binding) {
        Objects.requireNonNull(clip, "clip");
        Objects.requireNonNull(binding, "binding");

        List<BedrockAnimationClip.BoneTimeline> bound = new ArrayList<>();
        List<Integer> indices = new ArrayList<>();
        for (BedrockAnimationClip.BoneTimeline timeline : clip.boneTimelines().values()) {
            int boneIdx = binding.indexOf(timeline.boneName());
            if (boneIdx >= 0) {
                bound.add(timeline);
                indices.add(boneIdx);
            }
        }
        int n = bound.size();
        int[] boneIndices = new int[n];
        float[] brx = new float[n];
        float[] bry = new float[n];
        float[] brz = new float[n];
        CompiledAnimationTrack[] pos = new CompiledAnimationTrack[n];
        CompiledAnimationTrack[] rot = new CompiledAnimationTrack[n];
        CompiledAnimationTrack[] scl = new CompiledAnimationTrack[n];
        boolean allConst = true;

        for (int i = 0; i < n; i++) {
            int bi = indices.get(i);
            boneIndices[i] = bi;
            SkeletonBinding.Bone bone = binding.bone(bi);
            brx[i] = bone.bindRotX();
            bry[i] = bone.bindRotY();
            brz[i] = bone.bindRotZ();
            BedrockAnimationClip.BoneTimeline tl = bound.get(i);
            if (tl.position() != null) {
                pos[i] = CompiledAnimationTrack.compile(tl.position());
                allConst &= pos[i].isPureConstant();
            }
            if (tl.rotation() != null) {
                rot[i] = CompiledAnimationTrack.compile(tl.rotation());
                allConst &= rot[i].isPureConstant();
            }
            if (tl.scale() != null) {
                scl[i] = CompiledAnimationTrack.compile(tl.scale());
                allConst &= scl[i].isPureConstant();
            }
        }
        return new CompiledAnimationClip(clip.name(), clip.lengthSeconds(), clip.loopMode(),
                boneIndices, brx, bry, brz, pos, rot, scl, allConst);
    }

    public String name() { return name; }
    public double lengthSeconds() { return lengthSeconds; }
    public BedrockAnimationClip.LoopMode loopMode() { return loopMode; }
    public int channelCount() { return channelCount; }
    public boolean isPureConstant() { return pureConstant; }
    public int boneIndex(int channel) { return boneIndices[channel]; }
    public CompiledAnimationTrack positionTrack(int channel) { return positionTracks[channel]; }
    public CompiledAnimationTrack rotationTrack(int channel) { return rotationTracks[channel]; }
    public CompiledAnimationTrack scaleTrack(int channel) { return scaleTracks[channel]; }

    public int[] createCursorArray() {
        return new int[channelCount * 3];
    }

    public void sample(double localTimeSeconds, BedrockMolangContext molangContext,
                       int[] cursorHints, PoseBuffer target, Vector3f scratch) {
        for (int i = 0; i < channelCount; i++) {
            int boneIdx = boneIndices[i];
            int cursorBase = i * 3;
            CompiledAnimationTrack posTrack = positionTracks[i];
            if (posTrack != null) {
                posTrack.sample(localTimeSeconds, molangContext, cursorHints, cursorBase, scratch);
                target.setTranslation(boneIdx, -scratch.x, scratch.y, scratch.z);
            }
            CompiledAnimationTrack rotTrack = rotationTracks[i];
            if (rotTrack != null) {
                rotTrack.sample(localTimeSeconds, molangContext, cursorHints, cursorBase + 1, scratch);
                float rx = bindRotX[i] + (float) Math.toRadians(-scratch.x);
                float ry = bindRotY[i] + (float) Math.toRadians(-scratch.y);
                float rz = bindRotZ[i] + (float) Math.toRadians(scratch.z);
                target.setRotation(boneIdx, rx, ry, rz);
            }
            CompiledAnimationTrack scaleTrack = scaleTracks[i];
            if (scaleTrack != null) {
                scaleTrack.sample(localTimeSeconds, molangContext, cursorHints, cursorBase + 2, scratch);
                target.setScale(boneIdx, scratch.x, scratch.y, scratch.z);
            }
        }
    }
}
