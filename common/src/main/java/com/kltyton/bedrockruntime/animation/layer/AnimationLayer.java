package com.kltyton.bedrockruntime.animation.layer;

import java.util.Objects;

import com.kltyton.bedrockruntime.animation.graph.AnimationSampler;
import com.kltyton.bedrockruntime.animation.graph.GraphRuntime;
import com.kltyton.bedrockruntime.animation.pose.BoneMask;
import com.kltyton.bedrockruntime.animation.pose.PoseBuffer;
import com.kltyton.bedrockruntime.animation.pose.SkeletonBinding;

/**
 * Single named layer within a {@link LayeredAnimationGraph} supporting independent override/additive
 * blend modes, per-layer {@link BoneMask}, and smooth weight fading (K40).
 */
public final class AnimationLayer {
    public enum BlendMode {
        OVERRIDE,
        ADDITIVE
    }

    @FunctionalInterface
    public interface PoseSource {
        void evaluate(long frameId, double seconds, SkeletonBinding binding, AnimationSampler sampler, PoseBuffer target);
    }

    private final String name;
    private final BlendMode blendMode;
    private final PoseSource source;
    private BoneMask boneMask;
    private float currentWeight;
    private float targetWeight;
    private float fadeRatePerSecond;

    public AnimationLayer(String name, BlendMode blendMode, PoseSource source, BoneMask boneMask, float initialWeight) {
        if (name == null || name.isBlank()) {
            throw new IllegalArgumentException("Layer name must not be blank");
        }
        this.name = name;
        this.blendMode = Objects.requireNonNull(blendMode, "blendMode");
        this.source = Objects.requireNonNull(source, "source");
        this.boneMask = boneMask;
        this.currentWeight = clamp01(initialWeight);
        this.targetWeight = this.currentWeight;
        this.fadeRatePerSecond = 0.0F;
    }

    public static AnimationLayer fromGraph(String name, BlendMode blendMode, GraphRuntime graphRuntime,
                                           BoneMask boneMask, float initialWeight) {
        Objects.requireNonNull(graphRuntime, "graphRuntime");
        return new AnimationLayer(name, blendMode, (frameId, seconds, binding, sampler, target) -> {
            PoseBuffer evaluated = graphRuntime.evaluate(frameId, seconds, binding, sampler);
            target.copyFrom(evaluated);
        }, boneMask, initialWeight);
    }

    public String name() { return name; }
    public BlendMode blendMode() { return blendMode; }
    public BoneMask boneMask() { return boneMask; }
    public float weight() { return currentWeight; }
    public float targetWeight() { return targetWeight; }

    public void setBoneMask(BoneMask boneMask) {
        this.boneMask = boneMask;
    }

    public void setWeightImmediate(float weight) {
        this.currentWeight = clamp01(weight);
        this.targetWeight = this.currentWeight;
        this.fadeRatePerSecond = 0.0F;
    }

    public void fadeTo(float targetWeight, double durationSeconds) {
        this.targetWeight = clamp01(targetWeight);
        if (durationSeconds <= 1.0E-5) {
            this.currentWeight = this.targetWeight;
            this.fadeRatePerSecond = 0.0F;
        } else {
            this.fadeRatePerSecond = (float) (Math.abs(this.targetWeight - this.currentWeight) / durationSeconds);
        }
    }

    void advanceWeight(double deltaSeconds) {
        if (Math.abs(targetWeight - currentWeight) <= 1.0E-5F || deltaSeconds <= 0.0) {
            currentWeight = targetWeight;
            return;
        }
        float step = (float) (Math.max(1.0E-4F, fadeRatePerSecond) * deltaSeconds);
        if (currentWeight < targetWeight) {
            currentWeight = Math.min(targetWeight, currentWeight + step);
        } else {
            currentWeight = Math.max(targetWeight, currentWeight - step);
        }
    }

    void evaluate(long frameId, double seconds, SkeletonBinding binding, AnimationSampler sampler, PoseBuffer target) {
        source.evaluate(frameId, seconds, binding, sampler, target);
    }

    private static float clamp01(float v) {
        return Float.isFinite(v) ? Math.max(0.0F, Math.min(1.0F, v)) : 0.0F;
    }
}
