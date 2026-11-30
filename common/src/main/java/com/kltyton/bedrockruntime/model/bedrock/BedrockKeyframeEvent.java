package com.kltyton.bedrockruntime.model.bedrock;

import java.util.Objects;

/**
 * Authoritative timeline event parsed from Bedrock {@code sound_effects}, {@code particle_effects},
 * or {@code timeline} keyframe blocks.
 */
public record BedrockKeyframeEvent(
        Kind kind,
        double timeSeconds,
        String payload,
        String locator,
        String preEffectScript,
        boolean bindToActor) {

    public enum Kind {
        SOUND,
        PARTICLE,
        INSTRUCTION
    }

    public BedrockKeyframeEvent {
        Objects.requireNonNull(kind, "kind");
        if (!Double.isFinite(timeSeconds) || timeSeconds < 0.0) {
            throw new IllegalArgumentException("event time must be finite and >= 0");
        }
        payload = Objects.requireNonNull(payload, "payload").trim();
        locator = locator == null ? "" : locator.trim();
        preEffectScript = preEffectScript == null ? "" : preEffectScript.trim();
    }
}
