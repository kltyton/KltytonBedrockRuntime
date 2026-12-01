package com.kltyton.bedrockruntime.animation.playback;

import java.util.HashMap;
import java.util.Map;
import java.util.Objects;

import com.kltyton.bedrockruntime.animation.graph.AnimationSampler;
import com.kltyton.bedrockruntime.animation.pose.PoseBuffer;
import com.kltyton.bedrockruntime.animation.pose.SkeletonBinding;
import com.kltyton.bedrockruntime.model.bedrock.BedrockAnimationClip;
import com.kltyton.bedrockruntime.model.bedrock.BedrockMolangContext;
import com.kltyton.bedrockruntime.model.bedrock.CompiledAnimationClip;

import org.joml.Vector3f;

/**
 * Pure-Java {@link AnimationSampler} backed by precompiled {@link CompiledAnimationClip} buffers (K13).
 *
 * <p>Produces GeckoLib/KBR-compatible pose channels in {@link PoseBuffer} on both server and client:
 * translation in mirrored-X pixels, rotation as absolute {@code bindRot + animRot} in ZYX radians,
 * and scale ratios, with cursor-hinted SoA sampling and zero per-frame bone-name hash lookups.</p>
 */
public final class BedrockAnimationSampler implements AnimationSampler {
    private final Map<String, BedrockAnimationClip> clips;
    private final BedrockMolangContext molangContext;
    private final Map<CompiledKey, CompiledEntry> compiledCache = new HashMap<>();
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

    public CompiledAnimationClip compiledClip(String animation, SkeletonBinding binding) {
        BedrockAnimationClip clip = clips.get(animation);
        if (clip == null || binding == null) {
            return null;
        }
        CompiledEntry entry = compiledCache.computeIfAbsent(new CompiledKey(animation, binding), key -> {
            CompiledAnimationClip compiled = CompiledAnimationClip.compile(clip, binding);
            return new CompiledEntry(compiled, compiled.createCursorArray());
        });
        return entry.clip;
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

        SkeletonBinding binding = target.binding();
        CompiledEntry entry = compiledCache.computeIfAbsent(new CompiledKey(animation, binding), key -> {
            CompiledAnimationClip compiled = CompiledAnimationClip.compile(clip, binding);
            return new CompiledEntry(compiled, compiled.createCursorArray());
        });

        if (!entry.clip.isPureConstant()) {
            molangContext.setAnimTime(localTime);
            molangContext.clearTemporaries();
        }
        entry.clip.sample(localTime, molangContext, entry.cursorHints, target, scratch);
    }

    @Override
    public double duration(String animation) {
        BedrockAnimationClip clip = clips.get(animation);
        return clip == null ? 0.0 : clip.lengthSeconds();
    }

    private record CompiledKey(String animation, SkeletonBinding binding) {
    }

    private record CompiledEntry(CompiledAnimationClip clip, int[] cursorHints) {
    }
}
