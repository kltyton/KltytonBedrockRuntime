package com.kltyton.bedrockruntime.animation.locomotion;

import java.util.Arrays;
import java.util.Objects;

/**
 * Distance-matching animation time solver mapping actual entity displacement to authored clip time
 * along a monotonic cumulative distance curve (K36).
 */
public final class DistanceMatcher {
    private final double[] times;
    private final double[] cumulativeDistances;
    private final double totalDuration;
    private final double totalDistance;

    public DistanceMatcher(double[] times, double[] cumulativeDistances) {
        Objects.requireNonNull(times, "times");
        Objects.requireNonNull(cumulativeDistances, "cumulativeDistances");
        if (times.length < 2 || times.length != cumulativeDistances.length) {
            throw new IllegalArgumentException("Distance curve requires at least 2 matching time/distance samples");
        }
        this.times = Arrays.copyOf(times, times.length);
        this.cumulativeDistances = Arrays.copyOf(cumulativeDistances, cumulativeDistances.length);
        for (int i = 1; i < times.length; i++) {
            if (this.times[i] < this.times[i - 1]) {
                throw new IllegalArgumentException("Distance curve times must be monotonically non-decreasing");
            }
            if (this.cumulativeDistances[i] < this.cumulativeDistances[i - 1]) {
                throw new IllegalArgumentException("Distance curve distances must be monotonically non-decreasing");
            }
        }
        this.totalDuration = this.times[this.times.length - 1] - this.times[0];
        this.totalDistance = this.cumulativeDistances[this.cumulativeDistances.length - 1] - this.cumulativeDistances[0];
    }

    /** Convenience factory for constant-speed authored locomotion clips. */
    public static DistanceMatcher linear(double durationSeconds, double authoredSpeedBlocksPerSec) {
        double dur = Math.max(1.0E-4, durationSeconds);
        double dist = Math.max(1.0E-4, Math.abs(authoredSpeedBlocksPerSec) * dur);
        return new DistanceMatcher(new double[] { 0.0, dur }, new double[] { 0.0, dist });
    }

    public double totalDuration() { return totalDuration; }
    public double totalDistance() { return totalDistance; }

    /** Evaluates cumulative distance at {@code timeSeconds}. */
    public double distanceAtTime(double timeSeconds) {
        if (timeSeconds <= times[0]) return cumulativeDistances[0];
        int last = times.length - 1;
        if (timeSeconds >= times[last]) return cumulativeDistances[last];
        int lo = 0, hi = last;
        while (lo + 1 < hi) {
            int mid = (lo + hi) >>> 1;
            if (times[mid] <= timeSeconds) lo = mid;
            else hi = mid;
        }
        double span = times[hi] - times[lo];
        double alpha = span <= 1.0E-9 ? 0.0 : (timeSeconds - times[lo]) / span;
        return cumulativeDistances[lo] + (cumulativeDistances[hi] - cumulativeDistances[lo]) * alpha;
    }

    /** Inverts the distance curve to find the clip timestamp matching {@code targetDistance}. */
    public double timeForDistance(double targetDistance) {
        if (targetDistance <= cumulativeDistances[0]) return times[0];
        int last = cumulativeDistances.length - 1;
        if (targetDistance >= cumulativeDistances[last]) return times[last];
        int lo = 0, hi = last;
        while (lo + 1 < hi) {
            int mid = (lo + hi) >>> 1;
            if (cumulativeDistances[mid] <= targetDistance) lo = mid;
            else hi = mid;
        }
        double span = cumulativeDistances[hi] - cumulativeDistances[lo];
        double alpha = span <= 1.0E-9 ? 0.0 : (targetDistance - cumulativeDistances[lo]) / span;
        return times[lo] + (times[hi] - times[lo]) * alpha;
    }

    /**
     * Advances a clip's playback time so the animation covers exactly {@code deltaDistance} blocks,
     * optionally wrapping seamlessly on looping locomotion cycles.
     */
    public double advanceTimeByDistance(double currentTime, double deltaDistance, boolean loop) {
        if (totalDistance <= 1.0E-9 || Math.abs(deltaDistance) <= 1.0E-9) {
            return currentTime;
        }
        double curDist = distanceAtTime(currentTime);
        double nextDist = curDist + deltaDistance;
        double d0 = cumulativeDistances[0];
        if (loop) {
            double offset = (nextDist - d0) % totalDistance;
            if (offset < 0.0) offset += totalDistance;
            nextDist = d0 + offset;
        } else {
            nextDist = Math.max(d0, Math.min(d0 + totalDistance, nextDist));
        }
        return timeForDistance(nextDist);
    }
}
