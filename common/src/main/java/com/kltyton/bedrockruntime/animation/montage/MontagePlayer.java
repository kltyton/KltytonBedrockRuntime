package com.kltyton.bedrockruntime.animation.montage;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.CopyOnWriteArrayList;

import com.kltyton.bedrockruntime.animation.graph.AnimationSampler;
import com.kltyton.bedrockruntime.animation.pose.BoneMask;
import com.kltyton.bedrockruntime.animation.pose.PoseBlender;
import com.kltyton.bedrockruntime.animation.pose.PoseBuffer;
import com.kltyton.bedrockruntime.animation.pose.SkeletonBinding;
import com.kltyton.bedrockruntime.animation.transition.Inertializer;

/**
 * Stateful runtime player for {@link AnimationMontage} instances supporting section jumping,
 * dynamic next-section overrides, smooth blend-in/blend-out, inertialized interruption, and
 * lifecycle event notifications (K41).
 */
public final class MontagePlayer {
    public enum EventKind {
        STARTED,
        SECTION_CHANGED,
        BLENDING_OUT,
        COMPLETED,
        INTERRUPTED
    }

    @FunctionalInterface
    public interface Listener {
        void onMontageEvent(EventKind kind, AnimationMontage montage, String sectionName);
    }

    private final List<Listener> listeners = new CopyOnWriteArrayList<>();
    private final Map<String, String> nextSectionOverrides = new HashMap<>();

    private AnimationMontage activeMontage;
    private AnimationMontage.Section currentSection;
    private double sectionElapsed;
    private double totalElapsed;
    private double playbackRate = 1.0;
    private boolean stopping;
    private double stopElapsed;
    private double stopDuration;
    private boolean blendOutNotified;

    private SkeletonBinding cachedBinding;
    private PoseBuffer sampleScratch;
    private PoseBuffer blendedScratch;
    private PoseBuffer lastCompositePose;
    private Inertializer inertializer;
    private boolean pendingInertialize;
    private double pendingInertializeDuration;

    public void addListener(Listener listener) {
        listeners.add(Objects.requireNonNull(listener, "listener"));
    }

    public void removeListener(Listener listener) {
        listeners.remove(listener);
    }

    public boolean isPlaying() {
        return activeMontage != null || (inertializer != null && inertializer.isActive());
    }

    public AnimationMontage activeMontage() {
        return activeMontage;
    }

    public String currentSectionName() {
        return currentSection == null ? null : currentSection.name();
    }

    public double sectionElapsedSeconds() {
        return sectionElapsed;
    }

    /** Starts playing {@code montage}, optionally interrupting an active montage with inertialization. */
    public boolean play(AnimationMontage montage, String startSection, double playbackRate, boolean useInertialization) {
        Objects.requireNonNull(montage, "montage");
        if (activeMontage != null && montage.priority() < activeMontage.priority()) {
            return false;
        }
        AnimationMontage.Section targetSec = montage.section(
                (startSection == null || startSection.isBlank()) ? montage.initialSection() : startSection);
        if (targetSec == null) {
            throw new IllegalArgumentException("Unknown section '" + startSection + "' in montage '" + montage.id() + "'");
        }
        if (activeMontage != null) {
            notifyListeners(EventKind.INTERRUPTED, activeMontage, currentSection == null ? "" : currentSection.name());
            if (useInertialization && lastCompositePose != null) {
                pendingInertialize = true;
                pendingInertializeDuration = Math.max(0.08, montage.blendInSeconds());
            }
        }
        this.activeMontage = montage;
        this.currentSection = targetSec;
        this.sectionElapsed = 0.0;
        this.totalElapsed = 0.0;
        this.playbackRate = Math.max(0.01, playbackRate);
        this.stopping = false;
        this.stopElapsed = 0.0;
        this.stopDuration = 0.0;
        this.blendOutNotified = false;
        this.nextSectionOverrides.clear();
        notifyListeners(EventKind.STARTED, montage, targetSec.name());
        return true;
    }

    public boolean play(AnimationMontage montage) {
        return play(montage, montage.initialSection(), 1.0, true);
    }

    public boolean jumpToSection(String sectionName) {
        if (activeMontage == null || sectionName == null) {
            return false;
        }
        AnimationMontage.Section target = activeMontage.section(sectionName);
        if (target == null) {
            return false;
        }
        this.currentSection = target;
        this.sectionElapsed = 0.0;
        this.stopping = false;
        notifyListeners(EventKind.SECTION_CHANGED, activeMontage, target.name());
        return true;
    }

    public void setNextSection(String fromSection, String toSection) {
        if (fromSection == null) return;
        if (toSection == null || toSection.isBlank()) {
            nextSectionOverrides.remove(fromSection);
        } else {
            nextSectionOverrides.put(fromSection, toSection);
        }
    }

    public void stop(double blendOutSeconds) {
        if (activeMontage == null) {
            return;
        }
        if (blendOutSeconds <= 1.0E-5) {
            AnimationMontage ended = activeMontage;
            String sec = currentSection == null ? "" : currentSection.name();
            clearActive();
            notifyListeners(EventKind.INTERRUPTED, ended, sec);
            return;
        }
        this.stopping = true;
        this.stopElapsed = 0.0;
        this.stopDuration = blendOutSeconds;
        if (!blendOutNotified) {
            blendOutNotified = true;
            notifyListeners(EventKind.BLENDING_OUT, activeMontage, currentSection.name());
        }
    }

    /**
     * Advances the active montage and blends its pose on top of {@code baseInOut}.
     */
    public void evaluateAndComposite(double deltaSeconds, SkeletonBinding binding,
                                     AnimationSampler sampler, PoseBuffer baseInOut) {
        Objects.requireNonNull(binding, "binding");
        Objects.requireNonNull(sampler, "sampler");
        Objects.requireNonNull(baseInOut, "baseInOut");
        ensureScratch(binding);

        if (activeMontage == null) {
            if (inertializer != null && inertializer.isActive()) {
                inertializer.apply(baseInOut, deltaSeconds, blendedScratch);
                baseInOut.copyFrom(blendedScratch);
            }
            return;
        }

        double dt = Math.max(0.0, deltaSeconds) * playbackRate;
        sectionElapsed += dt;
        totalElapsed += dt;

        // Advance across section boundaries
        while (activeMontage != null && currentSection != null && sectionElapsed >= currentSection.duration()) {
            double overflow = sectionElapsed - currentSection.duration();
            if (currentSection.loop() && !nextSectionOverrides.containsKey(currentSection.name())) {
                sectionElapsed = overflow % currentSection.duration();
                break;
            }
            String nextName = nextSectionOverrides.getOrDefault(currentSection.name(), currentSection.nextSection());
            AnimationMontage.Section next = nextName == null ? null : activeMontage.section(nextName);
            if (next != null) {
                currentSection = next;
                sectionElapsed = overflow;
                notifyListeners(EventKind.SECTION_CHANGED, activeMontage, next.name());
            } else {
                AnimationMontage finished = activeMontage;
                String lastSec = currentSection.name();
                clearActive();
                notifyListeners(EventKind.COMPLETED, finished, lastSec);
                return;
            }
        }

        if (stopping) {
            stopElapsed += Math.max(0.0, deltaSeconds);
            if (stopElapsed >= stopDuration) {
                AnimationMontage ended = activeMontage;
                String lastSec = currentSection.name();
                clearActive();
                notifyListeners(EventKind.INTERRUPTED, ended, lastSec);
                return;
            }
        }

        float weight = computeWeight();
        double clipTime = currentSection.startSeconds() + Math.min(currentSection.duration(), sectionElapsed);
        sampleScratch.resetToBind();
        sampler.sample(currentSection.clipName(), clipTime, currentSection.loop(), sampleScratch);

        BoneMask mask = buildMask(activeMontage, binding);
        if (mask != null) {
            PoseBlender.lerpMasked(baseInOut, sampleScratch, mask, weight, blendedScratch);
        } else {
            PoseBlender.lerp(baseInOut, sampleScratch, weight, blendedScratch);
        }

        if (pendingInertialize) {
            pendingInertialize = false;
            inertializer.startTransition(lastCompositePose, null, 0.0, blendedScratch, pendingInertializeDuration);
        }
        if (inertializer.isActive()) {
            inertializer.apply(blendedScratch, deltaSeconds, sampleScratch);
            blendedScratch.copyFrom(sampleScratch);
        }

        lastCompositePose.copyFrom(blendedScratch);
        baseInOut.copyFrom(blendedScratch);
    }

    private float computeWeight() {
        float w = 1.0F;
        if (activeMontage.blendInSeconds() > 1.0E-5 && totalElapsed < activeMontage.blendInSeconds()) {
            w = Math.min(w, (float) (totalElapsed / activeMontage.blendInSeconds()));
        }
        if (stopping && stopDuration > 1.0E-5) {
            w = Math.min(w, (float) Math.max(0.0, 1.0 - stopElapsed / stopDuration));
        } else if (currentSection.nextSection() == null && !currentSection.loop()
                && !nextSectionOverrides.containsKey(currentSection.name())
                && activeMontage.blendOutSeconds() > 1.0E-5) {
            double remaining = Math.max(0.0, currentSection.duration() - sectionElapsed);
            if (remaining < activeMontage.blendOutSeconds()) {
                if (!blendOutNotified) {
                    blendOutNotified = true;
                    notifyListeners(EventKind.BLENDING_OUT, activeMontage, currentSection.name());
                }
                w = Math.min(w, (float) (remaining / activeMontage.blendOutSeconds()));
            }
        }
        return Math.max(0.0F, Math.min(1.0F, w));
    }

    private static BoneMask buildMask(AnimationMontage montage, SkeletonBinding binding) {
        if (montage.maskedSubtrees().isEmpty()) {
            return null;
        }
        BoneMask.Builder builder = BoneMask.builder(binding);
        for (String root : montage.maskedSubtrees()) {
            if (binding.indexOf(root) >= 0) {
                builder.subtree(root, 1.0F);
            }
        }
        return builder.build();
    }

    private void ensureScratch(SkeletonBinding binding) {
        if (cachedBinding == binding && sampleScratch != null) {
            return;
        }
        cachedBinding = binding;
        sampleScratch = new PoseBuffer(binding);
        blendedScratch = new PoseBuffer(binding);
        lastCompositePose = new PoseBuffer(binding);
        inertializer = new Inertializer(binding);
    }

    private void clearActive() {
        activeMontage = null;
        currentSection = null;
        sectionElapsed = 0.0;
        totalElapsed = 0.0;
        stopping = false;
        nextSectionOverrides.clear();
    }

    private void notifyListeners(EventKind kind, AnimationMontage montage, String section) {
        for (Listener l : listeners) {
            l.onMontageEvent(kind, montage, section);
        }
    }
}
