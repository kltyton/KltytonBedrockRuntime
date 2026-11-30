package com.kltyton.bedrockruntime.animation.playback;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;

import com.kltyton.bedrockruntime.model.bedrock.BedrockAnimationClip;
import com.kltyton.bedrockruntime.model.bedrock.BedrockKeyframeEvent;

/**
 * Deterministically collects every {@link BedrockKeyframeEvent} crossed during one
 * {@link AnimationPlaybackClock.Step}, handling {@code t == 0} startup markers and loop wrap-around.
 */
public final class KeyframeCrossingCollector {
    private static final double EPSILON = 1.0E-9;

    private KeyframeCrossingCollector() {
    }

    public static List<BedrockKeyframeEvent> collect(AnimationPlaybackClock.Step step) {
        Objects.requireNonNull(step, "step");
        if (!step.active()) {
            return List.of();
        }
        BedrockAnimationClip clip = step.clip();
        List<BedrockKeyframeEvent> events = clip.events();
        if (events.isEmpty()) {
            return List.of();
        }

        List<BedrockKeyframeEvent> crossed = new ArrayList<>();
        if (!step.wrapped()) {
            double start = step.previousSeconds();
            double end = step.currentSeconds();
            for (int i = 0; i < events.size(); i++) {
                BedrockKeyframeEvent event = events.get(i);
                double t = event.timeSeconds();
                boolean hit = step.firstStep()
                        ? (t >= start - EPSILON && t <= end + EPSILON)
                        : (t > start + EPSILON && t <= end + EPSILON);
                if (hit) {
                    crossed.add(event);
                }
            }
            return crossed;
        }

        // Loop wrapped at least once: emit tail (prev, length], full intermediate loops, then head [0, curr].
        double length = clip.lengthSeconds();
        for (int i = 0; i < events.size(); i++) {
            BedrockKeyframeEvent event = events.get(i);
            double t = event.timeSeconds();
            boolean hit = step.firstStep()
                    ? (t >= step.previousSeconds() - EPSILON && t <= length + EPSILON)
                    : (t > step.previousSeconds() + EPSILON && t <= length + EPSILON);
            if (hit) {
                crossed.add(event);
            }
        }
        int fullMiddleLoops = Math.min(Math.max(0, step.wrapCount() - 1), 8);
        for (int loop = 0; loop < fullMiddleLoops; loop++) {
            crossed.addAll(events);
        }
        for (int i = 0; i < events.size(); i++) {
            BedrockKeyframeEvent event = events.get(i);
            double t = event.timeSeconds();
            if (t >= -EPSILON && t <= step.currentSeconds() + EPSILON) {
                crossed.add(event);
            }
        }
        return crossed;
    }
}
