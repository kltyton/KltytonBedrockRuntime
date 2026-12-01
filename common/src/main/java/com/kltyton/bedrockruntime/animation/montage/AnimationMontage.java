package com.kltyton.bedrockruntime.animation.montage;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * Immutable sectioned action animation montage definition supporting named sections, looping
 * branches, blend-in/out times, slot targeting, and bone-masked playback (K41).
 */
public final class AnimationMontage {
    public record Section(
            String name,
            String clipName,
            double startSeconds,
            double endSeconds,
            String nextSection,
            boolean loop) {
        public Section {
            if (name == null || name.isBlank()) throw new IllegalArgumentException("Section name must not be blank");
            if (clipName == null || clipName.isBlank()) throw new IllegalArgumentException("Section clipName must not be blank");
            if (!Double.isFinite(startSeconds) || startSeconds < 0.0) throw new IllegalArgumentException("startSeconds must be >= 0");
            if (!Double.isFinite(endSeconds) || endSeconds <= startSeconds) throw new IllegalArgumentException("endSeconds must be > startSeconds");
            nextSection = (nextSection == null || nextSection.isBlank()) ? null : nextSection;
        }

        public double duration() {
            return endSeconds - startSeconds;
        }
    }

    private final String id;
    private final String slotName;
    private final String initialSection;
    private final Map<String, Section> sections;
    private final double blendInSeconds;
    private final double blendOutSeconds;
    private final List<String> maskedSubtrees;
    private final int priority;

    public AnimationMontage(String id,
                            String slotName,
                            String initialSection,
                            List<Section> sections,
                            double blendInSeconds,
                            double blendOutSeconds,
                            List<String> maskedSubtrees,
                            int priority) {
        if (id == null || id.isBlank()) throw new IllegalArgumentException("Montage id must not be blank");
        this.id = id;
        this.slotName = (slotName == null || slotName.isBlank()) ? "default" : slotName;
        Objects.requireNonNull(sections, "sections");
        if (sections.isEmpty()) {
            throw new IllegalArgumentException("Montage requires at least one section");
        }
        Map<String, Section> map = new LinkedHashMap<>(sections.size());
        for (Section s : sections) {
            map.put(s.name(), s);
        }
        this.sections = Collections.unmodifiableMap(map);
        this.initialSection = (initialSection == null || initialSection.isBlank())
                ? sections.get(0).name() : initialSection;
        if (!this.sections.containsKey(this.initialSection)) {
            throw new IllegalArgumentException("Unknown initial section: " + this.initialSection);
        }
        this.blendInSeconds = Math.max(0.0, blendInSeconds);
        this.blendOutSeconds = Math.max(0.0, blendOutSeconds);
        this.maskedSubtrees = maskedSubtrees == null ? List.of() : List.copyOf(maskedSubtrees);
        this.priority = priority;
    }

    public String id() { return id; }
    public String slotName() { return slotName; }
    public String initialSection() { return initialSection; }
    public Map<String, Section> sections() { return sections; }
    public Section section(String name) { return sections.get(name); }
    public double blendInSeconds() { return blendInSeconds; }
    public double blendOutSeconds() { return blendOutSeconds; }
    public List<String> maskedSubtrees() { return maskedSubtrees; }
    public int priority() { return priority; }
}
