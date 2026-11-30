package com.kltyton.bedrockruntime.animation.playback;

import java.util.Objects;

import com.kltyton.bedrockruntime.model.bedrock.BedrockAnimationClip;

/**
 * Deterministic animation playback clock tracking local clip time, loop wrapping, and step intervals.
 */
public final class AnimationPlaybackClock {
    private BedrockAnimationClip clip;
    private double timeSeconds;
    private double previousTimeSeconds;
    private double speed = 1.0;
    private boolean started;
    private boolean finished;
    private int loopsCompleted;

    public AnimationPlaybackClock() {
    }

    public AnimationPlaybackClock(BedrockAnimationClip clip) {
        setClip(clip);
    }

    public void setClip(BedrockAnimationClip clip) {
        if (this.clip == clip) {
            return;
        }
        this.clip = clip;
        reset();
    }

    /**
     * Hot-swaps a reloaded clip definition in place while keeping the current playback phase
     * clamped to the new clip length so datapack reloads take effect immediately on live entities.
     */
    public void replaceClipPreservingPhase(BedrockAnimationClip updatedClip) {
        if (this.clip == updatedClip) {
            return;
        }
        this.clip = updatedClip;
        if (updatedClip == null) {
            reset();
            return;
        }
        double length = updatedClip.lengthSeconds();
        if (length <= 1.0E-9) {
            this.timeSeconds = 0.0;
            this.previousTimeSeconds = 0.0;
        } else {
            if (updatedClip.loopMode() == BedrockAnimationClip.LoopMode.LOOP) {
                this.timeSeconds = this.timeSeconds % length;
                if (this.timeSeconds < 0.0) {
                    this.timeSeconds += length;
                }
                this.previousTimeSeconds = Math.min(this.previousTimeSeconds, length);
                this.finished = false;
            } else {
                this.timeSeconds = Math.max(0.0, Math.min(length, this.timeSeconds));
                this.previousTimeSeconds = Math.max(0.0, Math.min(length, this.previousTimeSeconds));
                if (this.timeSeconds < length) {
                    this.finished = false;
                }
            }
        }
    }

    public BedrockAnimationClip clip() {
        return clip;
    }

    public void reset() {
        this.timeSeconds = 0.0;
        this.previousTimeSeconds = 0.0;
        this.started = false;
        this.finished = false;
        this.loopsCompleted = 0;
    }

    public void setSpeed(double speed) {
        if (!Double.isFinite(speed) || speed < 0.0) {
            throw new IllegalArgumentException("Playback speed must be finite and >= 0");
        }
        this.speed = speed;
    }

    public double speed() {
        return speed;
    }

    public double timeSeconds() {
        return timeSeconds;
    }

    public double previousTimeSeconds() {
        return previousTimeSeconds;
    }

    public boolean isStarted() {
        return started;
    }

    public boolean isFinished() {
        return finished;
    }

    public int loopsCompleted() {
        return loopsCompleted;
    }

    public double normalizedPhase() {
        if (clip == null || clip.lengthSeconds() <= 1.0E-9) {
            return 0.0;
        }
        return Math.max(0.0, Math.min(1.0, timeSeconds / clip.lengthSeconds()));
    }

    public void seekNormalized(double phase) {
        if (clip == null || clip.lengthSeconds() <= 1.0E-9) {
            return;
        }
        double clamped = Math.max(0.0, Math.min(1.0, phase));
        double target = clamped * clip.lengthSeconds();
        this.previousTimeSeconds = target;
        this.timeSeconds = target;
        this.started = true;
    }

    public Step advance(double deltaSeconds) {
        if (clip == null) {
            return Step.EMPTY;
        }
        double dt = Double.isFinite(deltaSeconds) && deltaSeconds > 0.0 ? deltaSeconds * speed : 0.0;
        double length = clip.lengthSeconds();
        boolean firstStep = !started;
        started = true;

        if (finished) {
            previousTimeSeconds = timeSeconds;
            return new Step(clip, previousTimeSeconds, timeSeconds, false, false, 0);
        }

        previousTimeSeconds = timeSeconds;
        double rawNext = timeSeconds + dt;
        if (length <= 1.0E-9) {
            timeSeconds = 0.0;
            if (clip.loopMode() == BedrockAnimationClip.LoopMode.ONCE) {
                finished = true;
            }
            return new Step(clip, 0.0, 0.0, firstStep, false, 0);
        }

        if (clip.loopMode() == BedrockAnimationClip.LoopMode.LOOP) {
            int wraps = 0;
            if (rawNext >= length) {
                wraps = (int) Math.floor(rawNext / length);
                rawNext = rawNext - wraps * length;
                loopsCompleted += wraps;
            }
            timeSeconds = rawNext;
            return new Step(clip, previousTimeSeconds, timeSeconds, firstStep, wraps > 0, wraps);
        }

        if (rawNext >= length) {
            timeSeconds = length;
            if (clip.loopMode() == BedrockAnimationClip.LoopMode.ONCE) {
                finished = true;
            }
            return new Step(clip, previousTimeSeconds, timeSeconds, firstStep, false, 0);
        }

        timeSeconds = rawNext;
        return new Step(clip, previousTimeSeconds, timeSeconds, firstStep, false, 0);
    }

    public record Step(
            BedrockAnimationClip clip,
            double previousSeconds,
            double currentSeconds,
            boolean firstStep,
            boolean wrapped,
            int wrapCount) {
        public static final Step EMPTY = new Step(null, 0.0, 0.0, false, false, 0);

        public boolean active() {
            return clip != null;
        }
    }
}
