package com.kltyton.bedrockruntime.api.interop;

/**
 * Shared game tick, animation timeline, and render interpolation semantics (C05).
 *
 * <p>Provides the canonical {@link TimelineClock} contract plus deterministic tick/second conversion,
 * partial-tick clamping, and looping phase wrapping aligned across all five runtime libraries.</p>
 */
public final class TimeSemantics {
    public static final double TICKS_PER_SECOND = 20.0;
    public static final double SECONDS_PER_TICK = 1.0 / TICKS_PER_SECOND;

    /** Unified timeline clock interface for game, animation, and render interpolation consumers. */
    public interface TimelineClock {
        /** Continuous game time in ticks ({@code gameTick + partialTick}). */
        double gameTime();

        /** Monotonic or clip-local animation time in seconds. */
        double animationTime();

        /** Frame interpolation fraction clamped to {@code [0.0, 1.0]}. */
        float partialTick();
    }

    public record SnapshotClock(double gameTime, double animationTime, float partialTick) implements TimelineClock {
        public SnapshotClock {
            gameTime = Double.isFinite(gameTime) ? gameTime : 0.0;
            animationTime = Double.isFinite(animationTime) ? animationTime : 0.0;
            partialTick = clampPartialTick(partialTick);
        }
    }

    private TimeSemantics() {
    }

    public static float clampPartialTick(float partialTick) {
        if (!Float.isFinite(partialTick)) {
            return 0.0F;
        }
        return Math.max(0.0F, Math.min(1.0F, partialTick));
    }

    public static double ticksToSeconds(double ticks) {
        return Double.isFinite(ticks) ? ticks * SECONDS_PER_TICK : 0.0;
    }

    public static double secondsToTicks(double seconds) {
        return Double.isFinite(seconds) ? seconds * TICKS_PER_SECOND : 0.0;
    }

    public static double continuousGameTime(long gameTick, float partialTick) {
        return gameTick + clampPartialTick(partialTick);
    }

    public static double wrapAnimationTime(double seconds, double lengthSeconds, boolean loop) {
        if (!Double.isFinite(seconds) || !Double.isFinite(lengthSeconds) || lengthSeconds <= 1.0E-9) {
            return 0.0;
        }
        if (loop) {
            return seconds - Math.floor(seconds / lengthSeconds) * lengthSeconds;
        }
        return Math.max(0.0, Math.min(lengthSeconds, seconds));
    }
}
