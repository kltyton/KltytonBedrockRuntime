package com.kltyton.bedrockruntime.animation.sync;

import java.util.Objects;

/**
 * Named normalized phase marker inside an animation clip (for example {@code left_foot_down} at {@code 0.25}).
 */
public record SyncMarker(String name, double normalizedTime) implements Comparable<SyncMarker> {
    public SyncMarker {
        if (name == null || name.isBlank()) {
            throw new IllegalArgumentException("SyncMarker name must not be blank");
        }
        if (!Double.isFinite(normalizedTime) || normalizedTime < 0.0 || normalizedTime > 1.0) {
            throw new IllegalArgumentException("SyncMarker normalizedTime must be within [0, 1]");
        }
    }

    @Override
    public int compareTo(SyncMarker other) {
        int cmp = Double.compare(this.normalizedTime, other.normalizedTime);
        return cmp != 0 ? cmp : this.name.compareTo(other.name);
    }
}
