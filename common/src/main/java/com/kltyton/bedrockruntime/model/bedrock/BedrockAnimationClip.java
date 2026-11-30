package com.kltyton.bedrockruntime.model.bedrock;

import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * Immutable parsed Bedrock animation clip ready for both server-side and client-side sampling.
 */
public final class BedrockAnimationClip {
    public enum LoopMode {
        ONCE,
        LOOP,
        HOLD_ON_LAST_FRAME
    }

    public record BoneTimeline(
            String boneName,
            BedrockKeyframeTrack position,
            BedrockKeyframeTrack rotation,
            BedrockKeyframeTrack scale) {
        public BoneTimeline {
            if (boneName == null || boneName.isBlank()) {
                throw new IllegalArgumentException("boneName must not be blank");
            }
        }
    }

    private final String name;
    private final double lengthSeconds;
    private final LoopMode loopMode;
    private final boolean overridePreviousAnimation;
    private final Map<String, BoneTimeline> boneTimelines;
    private final List<BedrockKeyframeEvent> events;

    public BedrockAnimationClip(String name, double lengthSeconds, LoopMode loopMode,
                                boolean overridePreviousAnimation,
                                Map<String, BoneTimeline> boneTimelines,
                                List<BedrockKeyframeEvent> events) {
        if (name == null || name.isBlank()) {
            throw new IllegalArgumentException("animation name must not be blank");
        }
        this.name = name;
        this.lengthSeconds = Double.isFinite(lengthSeconds) && lengthSeconds >= 0.0 ? lengthSeconds : 0.0;
        this.loopMode = loopMode == null ? LoopMode.ONCE : loopMode;
        this.overridePreviousAnimation = overridePreviousAnimation;
        this.boneTimelines = Map.copyOf(Objects.requireNonNull(boneTimelines, "boneTimelines"));
        this.events = Objects.requireNonNull(events, "events").stream()
                .sorted(Comparator.comparingDouble(BedrockKeyframeEvent::timeSeconds))
                .toList();
    }

    public String name() {
        return name;
    }

    public double lengthSeconds() {
        return lengthSeconds;
    }

    public LoopMode loopMode() {
        return loopMode;
    }

    public boolean overridePreviousAnimation() {
        return overridePreviousAnimation;
    }

    public Map<String, BoneTimeline> boneTimelines() {
        return boneTimelines;
    }

    public BoneTimeline boneTimeline(String boneName) {
        return boneTimelines.get(boneName);
    }

    public List<BedrockKeyframeEvent> events() {
        return events;
    }
}
