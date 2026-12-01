package com.kltyton.bedrockruntime.server.pose;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Consumer;

/**
 * Per-tick server pose evaluation time-budget scheduler with priority ordering and anti-starvation
 * aging (K20).
 *
 * <p>Combat-critical / {@code mustRun} entities always evaluate unconditionally regardless of tick
 * budget. Non-critical entities are sorted by priority plus deferred-tick aging so no entity starves,
 * and remaining work beyond {@code budgetNanos} is deferred cleanly to the next tick.</p>
 */
public final class TickBudgetScheduler {
    public static final long DEFAULT_BUDGET_NANOS = 2_500_000L; // 2.5 ms/tick

    private long budgetNanos;
    private final Map<UUID, Long> lastExecutedTick = new ConcurrentHashMap<>();

    public TickBudgetScheduler() {
        this(DEFAULT_BUDGET_NANOS);
    }

    public TickBudgetScheduler(long budgetNanos) {
        this.budgetNanos = Math.max(50_000L, budgetNanos);
    }

    public long budgetNanos() {
        return budgetNanos;
    }

    public void setBudgetNanos(long budgetNanos) {
        this.budgetNanos = Math.max(50_000L, budgetNanos);
    }

    public void remove(UUID id) {
        if (id != null) {
            lastExecutedTick.remove(id);
        }
    }

    public void clear() {
        lastExecutedTick.clear();
    }

    /**
     * Executes scheduled work items within {@link #budgetNanos()} using wall-clock {@link System#nanoTime()}.
     */
    public <T> BudgetReport executeTick(long currentTick, List<WorkItem<T>> items, Consumer<T> runner) {
        return executeTick(currentTick, items, runner, System::nanoTime);
    }

    /**
     * Executes scheduled work items using an injectable nanosecond clock (for deterministic testing).
     */
    public <T> BudgetReport executeTick(long currentTick,
                                        List<WorkItem<T>> items,
                                        Consumer<T> runner,
                                        NanoClock clock) {
        Objects.requireNonNull(items, "items");
        Objects.requireNonNull(runner, "runner");
        Objects.requireNonNull(clock, "clock");
        if (items.isEmpty()) {
            return BudgetReport.EMPTY;
        }

        List<WorkItem<T>> mustRun = new ArrayList<>();
        List<WorkItem<T>> optional = new ArrayList<>();
        for (WorkItem<T> item : items) {
            if (item.mustRun()) {
                mustRun.add(item);
            } else {
                optional.add(item);
            }
        }

        // Order optional items by effective score = priority + ageBonus (anti-starvation)
        optional.sort(Comparator.comparingLong((WorkItem<T> w) -> {
            long last = lastExecutedTick.getOrDefault(w.id(), Long.MIN_VALUE);
            long age = last == Long.MIN_VALUE ? 1_000L : Math.max(0L, currentTick - last);
            return -(w.priority() * 10L + age * 25L);
        }));

        long start = clock.nanoTime();
        int evaluated = 0;
        int deferred = 0;
        int mustRunExecuted = 0;

        for (WorkItem<T> item : mustRun) {
            runner.accept(item.payload());
            lastExecutedTick.put(item.id(), currentTick);
            evaluated++;
            mustRunExecuted++;
        }

        boolean budgetExceeded = false;
        for (WorkItem<T> item : optional) {
            long elapsed = clock.nanoTime() - start;
            if (elapsed >= budgetNanos) {
                budgetExceeded = true;
                deferred++;
                continue;
            }
            runner.accept(item.payload());
            lastExecutedTick.put(item.id(), currentTick);
            evaluated++;
        }
        long totalElapsed = Math.max(0L, clock.nanoTime() - start);
        return new BudgetReport(evaluated, mustRunExecuted, deferred, totalElapsed, budgetExceeded);
    }

    @FunctionalInterface
    public interface NanoClock {
        long nanoTime();
    }

    public record WorkItem<T>(UUID id, int priority, boolean mustRun, T payload) {
        public WorkItem {
            Objects.requireNonNull(id, "id");
            Objects.requireNonNull(payload, "payload");
        }
    }

    public record BudgetReport(
            int evaluatedCount,
            int mustRunCount,
            int deferredCount,
            long elapsedNanos,
            boolean budgetExceeded) {
        public static final BudgetReport EMPTY = new BudgetReport(0, 0, 0, 0L, false);
    }
}
