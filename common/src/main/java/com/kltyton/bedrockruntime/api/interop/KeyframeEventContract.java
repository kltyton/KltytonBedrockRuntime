package com.kltyton.bedrockruntime.api.interop;

import java.util.Locale;
import java.util.Objects;
import java.util.UUID;

import com.kltyton.bedrockruntime.model.bedrock.BedrockKeyframeEvent;

/**
 * Standardized cross-project keyframe event contract and deduplication semantics (C14).
 *
 * <p>Unifies Bedrock {@code sound_effects} / {@code particle_effects} / {@code timeline} events,
 * LumenFX {@code lumenfx:} / {@code lumenfx/} particle effect prefixes, and AnimCue / KBR skill
 * window deduplication keys so server and client never double-fire the same authoritative event.</p>
 */
public final class KeyframeEventContract {
    private KeyframeEventContract() {
    }

    public enum Phase {
        INSTANT,
        BEGIN,
        TICK,
        END,
        CANCEL
    }

    public record CanonicalEvent(
            UUID sourceEntityId,
            String controllerName,
            String animationId,
            BedrockKeyframeEvent.Kind kind,
            Phase phase,
            String payload,
            String locator,
            String preEffectScript,
            boolean bindToActor,
            double timeSeconds,
            String deduplicationKey) {

        public CanonicalEvent {
            controllerName = controllerName == null ? "" : controllerName.trim();
            animationId = animationId == null ? "" : animationId.trim();
            Objects.requireNonNull(kind, "kind");
            phase = phase == null ? Phase.INSTANT : phase;
            payload = payload == null ? "" : payload.trim();
            locator = locator == null ? "" : locator.trim();
            preEffectScript = preEffectScript == null ? "" : preEffectScript.trim();
            deduplicationKey = Objects.requireNonNull(deduplicationKey, "deduplicationKey");
        }
    }

    /**
     * Builds a deterministic cross-side deduplication key quantized to 1 ms precision,
     * preserving distinct keys across event phases ({@link Phase}) and socket/bone locators.
     */
    public static String deduplicationKey(UUID entityId,
                                          String controllerName,
                                          String animationId,
                                          BedrockKeyframeEvent.Kind kind,
                                          Phase phase,
                                          String locator,
                                          String payload,
                                          double timeSeconds) {
        long ms = Math.round(Math.max(0.0, Double.isFinite(timeSeconds) ? timeSeconds : 0.0) * 1000.0);
        Phase resolvedPhase = phase == null ? Phase.INSTANT : phase;
        return (entityId == null ? "none" : entityId.toString())
                + "|" + (controllerName == null ? "" : controllerName.trim().toLowerCase(Locale.ROOT))
                + "|" + (animationId == null ? "" : animationId.trim().toLowerCase(Locale.ROOT))
                + "|" + Objects.requireNonNull(kind, "kind").name()
                + "|" + resolvedPhase.name()
                + "|" + (locator == null ? "" : locator.trim().toLowerCase(Locale.ROOT))
                + "|" + (payload == null ? "" : payload.trim().toLowerCase(Locale.ROOT))
                + "|" + ms;
    }

    /**
     * Builds a deterministic cross-side deduplication key for instant, unlocated events.
     */
    public static String deduplicationKey(UUID entityId,
                                          String controllerName,
                                          String animationId,
                                          BedrockKeyframeEvent.Kind kind,
                                          String payload,
                                          double timeSeconds) {
        return deduplicationKey(entityId, controllerName, animationId, kind, Phase.INSTANT, "", payload, timeSeconds);
    }

    public static CanonicalEvent fromBedrockEvent(UUID entityId,
                                                  String controllerName,
                                                  String animationId,
                                                  BedrockKeyframeEvent event,
                                                  Phase phase) {
        Objects.requireNonNull(event, "event");
        Phase resolvedPhase = phase == null ? Phase.INSTANT : phase;
        String dedup = deduplicationKey(entityId, controllerName, animationId,
                event.kind(), resolvedPhase, event.locator(), event.payload(), event.timeSeconds());
        return new CanonicalEvent(
                entityId,
                controllerName,
                animationId,
                event.kind(),
                resolvedPhase,
                event.payload(),
                event.locator(),
                event.preEffectScript(),
                event.bindToActor(),
                event.timeSeconds(),
                dedup);
    }

    /** Returns true when a particle keyframe payload explicitly targets LumenFX ({@code lumenfx:} or {@code lumenfx/}). */
    public static boolean isExplicitLumenFxPayload(String rawPayload) {
        if (rawPayload == null) {
            return false;
        }
        String lower = rawPayload.trim().toLowerCase(Locale.ROOT);
        return lower.startsWith("lumenfx:") || lower.startsWith("lumenfx/");
    }
}
