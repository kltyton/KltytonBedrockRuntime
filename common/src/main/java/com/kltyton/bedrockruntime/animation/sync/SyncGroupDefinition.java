package com.kltyton.bedrockruntime.animation.sync;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * Immutable sync-group definition mapping clip names to sorted {@link SyncMarker} lists.
 */
public final class SyncGroupDefinition {
    private final String name;
    private final Map<String, List<SyncMarker>> markersByClip;

    private SyncGroupDefinition(String name, Map<String, List<SyncMarker>> markersByClip) {
        if (name == null || name.isBlank()) {
            throw new IllegalArgumentException("SyncGroup name must not be blank");
        }
        this.name = name;
        Map<String, List<SyncMarker>> copy = new LinkedHashMap<>();
        for (Map.Entry<String, List<SyncMarker>> entry : markersByClip.entrySet()) {
            List<SyncMarker> sorted = new ArrayList<>(entry.getValue());
            Collections.sort(sorted);
            copy.put(entry.getKey(), List.copyOf(sorted));
        }
        this.markersByClip = Collections.unmodifiableMap(copy);
    }

    public static Builder builder(String name) {
        return new Builder(name);
    }

    public String name() {
        return name;
    }

    public List<SyncMarker> markers(String clipName) {
        return markersByClip.getOrDefault(clipName, List.of());
    }

    public static final class Builder {
        private final String name;
        private final Map<String, List<SyncMarker>> markers = new LinkedHashMap<>();

        private Builder(String name) {
            this.name = name;
        }

        public Builder marker(String clipName, String markerName, double normalizedTime) {
            Objects.requireNonNull(clipName, "clipName");
            markers.computeIfAbsent(clipName, ignored -> new ArrayList<>())
                    .add(new SyncMarker(markerName, normalizedTime));
            return this;
        }

        public SyncGroupDefinition build() {
            return new SyncGroupDefinition(name, markers);
        }
    }
}
