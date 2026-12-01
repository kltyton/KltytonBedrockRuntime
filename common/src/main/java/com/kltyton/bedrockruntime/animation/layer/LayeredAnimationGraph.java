package com.kltyton.bedrockruntime.animation.layer;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

import com.kltyton.bedrockruntime.animation.graph.AnimationSampler;
import com.kltyton.bedrockruntime.animation.montage.MontagePlayer;
import com.kltyton.bedrockruntime.animation.pose.BoneMask;
import com.kltyton.bedrockruntime.animation.pose.PoseBlender;
import com.kltyton.bedrockruntime.animation.pose.PoseBuffer;
import com.kltyton.bedrockruntime.animation.pose.SkeletonBinding;

/**
 * Multi-layer animation graph stack compositing named {@link AnimationLayer}s (override & additive,
 * masked per bone/subtree) and optional named {@link MontagePlayer} slots (K40 & K41).
 */
public final class LayeredAnimationGraph {
    private final List<AnimationLayer> layers = new ArrayList<>();
    private final Map<String, AnimationLayer> layersByName = new LinkedHashMap<>();
    private final Map<String, MontagePlayer> montageSlots = new LinkedHashMap<>();

    private SkeletonBinding cachedBinding;
    private PoseBuffer layerScratch;
    private PoseBuffer deltaScratch;
    private PoseBuffer blendScratch;

    public LayeredAnimationGraph addLayer(AnimationLayer layer) {
        Objects.requireNonNull(layer, "layer");
        layersByName.put(layer.name(), layer);
        layers.removeIf(existing -> existing.name().equals(layer.name()));
        layers.add(layer);
        return this;
    }

    public AnimationLayer layer(String name) {
        return layersByName.get(name);
    }

    public List<AnimationLayer> layers() {
        return Collections.unmodifiableList(layers);
    }

    public boolean removeLayer(String name) {
        AnimationLayer removed = layersByName.remove(name);
        if (removed != null) {
            layers.remove(removed);
            return true;
        }
        return false;
    }

    public LayeredAnimationGraph bindMontageSlot(String slotName, MontagePlayer player) {
        Objects.requireNonNull(slotName, "slotName");
        Objects.requireNonNull(player, "player");
        montageSlots.put(slotName, player);
        return this;
    }

    public MontagePlayer montageSlot(String slotName) {
        return montageSlots.get(slotName);
    }

    /**
     * Advances layer weight fades and evaluates all active layers (plus bound montage slots) bottom-up
     * into {@code out}.
     */
    public void evaluate(long frameId, double seconds, double deltaSeconds,
                         SkeletonBinding binding, AnimationSampler sampler, PoseBuffer out) {
        Objects.requireNonNull(binding, "binding");
        Objects.requireNonNull(sampler, "sampler");
        Objects.requireNonNull(out, "out");
        ensureScratch(binding);
        out.resetToBind();

        boolean hasBase = false;
        for (int i = 0; i < layers.size(); i++) {
            AnimationLayer layer = layers.get(i);
            layer.advanceWeight(deltaSeconds);
            float w = layer.weight();
            if (w <= 1.0E-5F) {
                continue;
            }
            layerScratch.resetToBind();
            layer.evaluate(frameId, seconds, binding, sampler, layerScratch);

            if (!hasBase && layer.blendMode() == AnimationLayer.BlendMode.OVERRIDE
                    && layer.boneMask() == null && w >= 0.9999F) {
                out.copyFrom(layerScratch);
                hasBase = true;
            } else {
                compositeLayer(out, layerScratch, layer.blendMode(), layer.boneMask(), w, binding, blendScratch);
                out.copyFrom(blendScratch);
                hasBase = true;
            }

            // Apply any montage slot attached directly after this layer name
            MontagePlayer slotPlayer = montageSlots.get(layer.name());
            if (slotPlayer != null && slotPlayer.isPlaying()) {
                slotPlayer.evaluateAndComposite(deltaSeconds, binding, sampler, out);
            }
        }

        // Apply any montage slots not matched to an explicit layer name on top of the stack
        for (Map.Entry<String, MontagePlayer> entry : montageSlots.entrySet()) {
            if (!layersByName.containsKey(entry.getKey()) && entry.getValue().isPlaying()) {
                entry.getValue().evaluateAndComposite(deltaSeconds, binding, sampler, out);
            }
        }
    }

    private void compositeLayer(PoseBuffer base, PoseBuffer layerPose, AnimationLayer.BlendMode mode,
                                BoneMask mask, float weight, SkeletonBinding binding, PoseBuffer dest) {
        if (mode == AnimationLayer.BlendMode.ADDITIVE) {
            toBindRelativeDelta(layerPose, binding, deltaScratch);
            if (mask == null) {
                PoseBlender.additive(base, deltaScratch, weight, dest);
            } else {
                PoseBlender.additiveMasked(base, deltaScratch, mask, weight, dest);
            }
        } else {
            if (mask == null) {
                PoseBlender.lerp(base, layerPose, weight, dest);
            } else {
                PoseBlender.lerpMasked(base, layerPose, mask, weight, dest);
            }
        }
    }

    private static void toBindRelativeDelta(PoseBuffer abs, SkeletonBinding binding, PoseBuffer delta) {
        int n = delta.size();
        for (int i = 0; i < n; i++) {
            if (abs.hasTranslation(i)) {
                delta.setTranslation(i, abs.translationX(i), abs.translationY(i), abs.translationZ(i));
            } else {
                delta.clearTranslation(i);
            }
            if (abs.hasRotation(i)) {
                SkeletonBinding.Bone b = binding.bone(i);
                delta.setRotation(i, abs.rotationX(i) - b.bindRotX(),
                        abs.rotationY(i) - b.bindRotY(), abs.rotationZ(i) - b.bindRotZ());
            } else {
                delta.clearRotation(i);
            }
            if (abs.hasScale(i)) {
                delta.setScale(i, abs.scaleX(i), abs.scaleY(i), abs.scaleZ(i));
            } else {
                delta.clearScale(i);
            }
        }
    }

    private void ensureScratch(SkeletonBinding binding) {
        if (cachedBinding == binding && layerScratch != null) {
            return;
        }
        cachedBinding = binding;
        layerScratch = new PoseBuffer(binding);
        deltaScratch = new PoseBuffer(binding);
        blendScratch = new PoseBuffer(binding);
    }
}
