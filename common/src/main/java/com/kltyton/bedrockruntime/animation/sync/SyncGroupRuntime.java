package com.kltyton.bedrockruntime.animation.sync;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * Runtime phase synchronizer keeping blended or transitioning clips phase-locked via leader/follower
 * normalized time or aligned {@link SyncMarker} intervals.
 */
public final class SyncGroupRuntime {
    private final SyncGroupDefinition definition;
    private double normalizedPhase;
    private String lastLeaderClip;
    private final Map<String, Double> activeWeights = new LinkedHashMap<>();
    private final Map<String, Double> activeDurations = new LinkedHashMap<>();

    public SyncGroupRuntime(SyncGroupDefinition definition) {
        this.definition = Objects.requireNonNull(definition, "definition");
    }

    public SyncGroupDefinition definition() {
        return definition;
    }

    public double normalizedPhase() {
        return normalizedPhase;
    }

    public String lastLeaderClip() {
        return lastLeaderClip;
    }

    public void setNormalizedPhase(double phase) {
        this.normalizedPhase = wrap01(phase);
    }

    public void beginFrame() {
        activeWeights.clear();
        activeDurations.clear();
    }

    public void registerMember(String clipName, double weight, double durationSeconds) {
        if (clipName == null || clipName.isBlank() || !Double.isFinite(weight) || weight <= 0.0) {
            return;
        }
        activeWeights.merge(clipName, weight, Double::sum);
        if (Double.isFinite(durationSeconds) && durationSeconds > 1.0E-9) {
            activeDurations.put(clipName, durationSeconds);
        }
    }

    /**
     * Advances the group clock using the highest-weight member as Leader.
     */
    public void advance(double deltaSeconds) {
        if (!Double.isFinite(deltaSeconds) || deltaSeconds <= 0.0 || activeWeights.isEmpty()) {
            return;
        }
        String leader = selectLeader();
        if (leader == null) {
            return;
        }
        lastLeaderClip = leader;
        double duration = activeDurations.getOrDefault(leader, 1.0);
        if (duration <= 1.0E-9) {
            return;
        }
        normalizedPhase = wrap01(normalizedPhase + deltaSeconds / duration);
    }

    /**
     * Maps the leader's current phase to the synchronized local seconds for {@code followerClip}.
     * When both clips share matching {@link SyncMarker} names, interpolates between corresponding markers.
     */
    public double synchronizedTimeSeconds(String followerClip, double followerDurationSeconds) {
        if (!Double.isFinite(followerDurationSeconds) || followerDurationSeconds <= 1.0E-9) {
            return 0.0;
        }
        double mappedPhase = mapPhase(lastLeaderClip, followerClip, normalizedPhase);
        return wrap01(mappedPhase) * followerDurationSeconds;
    }

    public double mapPhase(String leaderClip, String followerClip, double leaderPhase) {
        double phase = wrap01(leaderPhase);
        if (leaderClip == null || followerClip == null || leaderClip.equals(followerClip)) {
            return phase;
        }
        List<SyncMarker> leaderMarkers = definition.markers(leaderClip);
        List<SyncMarker> followerMarkers = definition.markers(followerClip);
        if (leaderMarkers.isEmpty() || followerMarkers.isEmpty()) {
            return phase;
        }

        // Locate surrounding leader markers (wrapping around [0, 1]).
        SyncMarker prev = leaderMarkers.get(leaderMarkers.size() - 1);
        SyncMarker next = leaderMarkers.get(0);
        double prevT = prev.normalizedTime() - 1.0;
        double nextT = next.normalizedTime();
        for (int i = 0; i < leaderMarkers.size(); i++) {
            SyncMarker m = leaderMarkers.get(i);
            if (m.normalizedTime() <= phase) {
                prev = m;
                prevT = m.normalizedTime();
                if (i + 1 < leaderMarkers.size()) {
                    next = leaderMarkers.get(i + 1);
                    nextT = next.normalizedTime();
                } else {
                    next = leaderMarkers.get(0);
                    nextT = next.normalizedTime() + 1.0;
                }
            }
        }
        double span = nextT - prevT;
        double alpha = span <= 1.0E-9 ? 0.0 : (phase - prevT) / span;

        SyncMarker fPrev = findMarker(followerMarkers, prev.name());
        SyncMarker fNext = findMarker(followerMarkers, next.name());
        if (fPrev == null || fNext == null) {
            return phase;
        }
        double fStart = fPrev.normalizedTime();
        double fEnd = fNext.normalizedTime();
        if (fEnd <= fStart) {
            fEnd += 1.0;
        }
        return wrap01(fStart + (fEnd - fStart) * alpha);
    }

    private String selectLeader() {
        String best = null;
        double bestWeight = -1.0;
        for (Map.Entry<String, Double> entry : activeWeights.entrySet()) {
            if (entry.getValue() > bestWeight) {
                bestWeight = entry.getValue();
                best = entry.getKey();
            }
        }
        return best;
    }

    private static SyncMarker findMarker(List<SyncMarker> markers, String name) {
        for (int i = 0; i < markers.size(); i++) {
            if (markers.get(i).name().equals(name)) {
                return markers.get(i);
            }
        }
        return null;
    }

    private static double wrap01(double value) {
        if (!Double.isFinite(value)) {
            return 0.0;
        }
        double r = value - Math.floor(value);
        return r < 0.0 ? r + 1.0 : r;
    }
}
