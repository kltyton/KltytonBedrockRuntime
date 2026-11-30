package com.kltyton.bedrockruntime.animation.playback;

import java.util.Map;
import java.util.Objects;

import com.kltyton.bedrockruntime.animation.graph.AnimationSampler;
import com.kltyton.bedrockruntime.animation.pose.PoseBuffer;
import com.kltyton.bedrockruntime.animation.pose.SkeletonBinding;
import com.kltyton.bedrockruntime.model.bedrock.BedrockAnimationClip;
import com.kltyton.bedrockruntime.model.bedrock.BedrockMolangContext;

import org.joml.Vector3f;

/**
 * Pure-Java {@link AnimationSampler} backed by parsed {@link BedrockAnimationClip} definitions.
 *
 * <p>Produces GeckoLib/KBR-compatible pose channels in {@link PoseBuffer} on both server and client:
 * translation in mirrored-X pixels, rotation as absolute {@code bindRot + animRot} in ZYX radians,
 * and scale ratios.</p>
 */
public final class BedrockAnimationSampler implements AnimationSampler {
    private final Map<String, BedrockAnimationClip> clips;
    private final BedrockMolangContext molangContext;
    private final Vector3f scratch = new Vector3f();

    public BedrockAnimationSampler(Map<String, BedrockAnimationClip> clips, BedrockMolangContext molangContext) {
        this.clips = Map.copyOf(Objects.requireNonNull(clips, "clips"));
        this.molangContext = molangContext == null ? new BedrockMolangContext() : molangContext;
    }

    public BedrockMolangContext molangContext() {
        return molangContext;
    }

    public BedrockAnimationClip clip(String animation) {
        return clips.get(animation);
    }

    @Override
    public void sample(String animation, double seconds, boolean loop, PoseBuffer target) {
        Objects.requireNonNull(animation, "animation");
        Objects.requireNonNull(target, "target");
        BedrockAnimationClip clip = clips.get(animation);
        target.resetToBind();
        if (clip == null) {
            return;
        }
        double length = clip.lengthSeconds();
        double localTime;
        if (length <= 1.0E-9) {
            localTime = 0.0;
        } else if (loop || clip.loopMode() == BedrockAnimationClip.LoopMode.LOOP) {
            localTime = seconds - Math.floor(seconds / length) * length;
        } else {
            localTime = Math.max(0.0, Math.min(length, seconds));
        }

        molangContext.setAnimTime(localTime);
        molangContext.clearTemporaries();
        SkeletonBinding binding = target.binding();
        for (BedrockAnimationClip.BoneTimeline timeline : clip.boneTimelines().values()) {
            int boneIndex = binding.indexOf(timeline.boneName());
            if (boneIndex < 0) {
                continue;
            }
            if (timeline.position() != null) {
                Vector3f pos = timeline.position().sample(localTime, molangContext, scratch);
                target.setTranslation(boneIndex, -pos.x, pos.y, pos.z);
            }
            if (timeline.rotation() != null) {
                Vector3f rotDeg = timeline.rotation().sample(localTime, molangContext, scratch);
                SkeletonBinding.Bone bindBone = binding.bone(boneIndex);
                float rx = bindBone.bindRotX() + (float) Math.toRadians(-rotDeg.x);
                float ry = bindBone.bindRotY() + (float) Math.toRadians(-rotDeg.y);
                float rz = bindBone.bindRotZ() + (float) Math.toRadians(rotDeg.z);
                target.setRotation(boneIndex, rx, ry, rz);
            }
            if (timeline.scale() != null) {
                Vector3f scale = timeline.scale().sample(localTime, molangContext, scratch);
                target.setScale(boneIndex, scale.x, scale.y, scale.z);
            }
        }
    }

    @Override
    public double duration(String animation) {
        BedrockAnimationClip clip = clips.get(animation);
        return clip == null ? 0.0 : clip.lengthSeconds();
    }
}
