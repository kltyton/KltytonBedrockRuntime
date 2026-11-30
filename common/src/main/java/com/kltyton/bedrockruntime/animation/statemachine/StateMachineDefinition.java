package com.kltyton.bedrockruntime.animation.statemachine;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

import com.kltyton.bedrockruntime.animation.graph.GraphDefinition;
import com.kltyton.bedrockruntime.animation.sync.SyncGroupDefinition;

import org.jetbrains.annotations.Nullable;

/**
 * Immutable animation state-machine definition supporting clip states, embedded {@link GraphDefinition}
 * blend-tree states, sync-group phase locking, guarded transitions, exit times, and interrupt policies.
 */
public final class StateMachineDefinition {
    public static final String ANY_STATE = "*";

    public enum BlendCurve {
        LINEAR,
        HERMITE
    }

    public enum InterruptPolicy {
        /** Active transition cannot be interrupted until finished. */
        NONE,
        /** Only higher-priority transitions originating from the source state may interrupt. */
        CURRENT,
        /** Transitions originating from the destination state may interrupt. */
        NEXT,
        /** Any valid transition (including AnyState) may interrupt with smooth snapshot blending. */
        ANY
    }

    public record StateNode(
            String name,
            @Nullable String clipName,
            @Nullable GraphDefinition graph,
            boolean loop,
            double speed,
            @Nullable String syncGroup) {
        public StateNode {
            if (name == null || name.isBlank() || ANY_STATE.equals(name)) {
                throw new IllegalArgumentException("Invalid state name: " + name);
            }
            if ((clipName == null || clipName.isBlank()) && graph == null) {
                throw new IllegalArgumentException("State '" + name + "' must declare either a clipName or a graph");
            }
            if (!Double.isFinite(speed) || speed < 0.0) {
                throw new IllegalArgumentException("State '" + name + "' speed must be finite and >= 0");
            }
            syncGroup = (syncGroup == null || syncGroup.isBlank()) ? null : syncGroup;
        }
    }

    public record TransitionRule(
            String fromState,
            String toState,
            TransitionCondition condition,
            double exitTimeNormalized,
            double durationSeconds,
            BlendCurve blendCurve,
            InterruptPolicy interruptPolicy,
            int priority,
            boolean canTransitionToSelf) {
        public TransitionRule {
            Objects.requireNonNull(fromState, "fromState");
            Objects.requireNonNull(toState, "toState");
            condition = condition == null ? TransitionCondition.Always.INSTANCE : condition;
            if (!Double.isFinite(exitTimeNormalized) || exitTimeNormalized < -1.0 || exitTimeNormalized > 1.0) {
                throw new IllegalArgumentException("exitTimeNormalized must be -1 (disabled) or within [0, 1]");
            }
            if (!Double.isFinite(durationSeconds) || durationSeconds < 0.0) {
                throw new IllegalArgumentException("durationSeconds must be finite and >= 0");
            }
            blendCurve = blendCurve == null ? BlendCurve.LINEAR : blendCurve;
            interruptPolicy = interruptPolicy == null ? InterruptPolicy.ANY : interruptPolicy;
        }

        public boolean hasExitTime() {
            return exitTimeNormalized >= 0.0;
        }

        public boolean isAnyState() {
            return ANY_STATE.equals(fromState);
        }
    }

    private final String id;
    private final String initialState;
    private final Map<String, StateNode> states;
    private final List<TransitionRule> transitions;
    private final Map<String, SyncGroupDefinition> syncGroups;

    private StateMachineDefinition(String id, String initialState,
                                   Map<String, StateNode> states,
                                   List<TransitionRule> transitions,
                                   Map<String, SyncGroupDefinition> syncGroups) {
        this.id = Objects.requireNonNull(id, "id");
        this.states = Collections.unmodifiableMap(new LinkedHashMap<>(states));
        if (!this.states.containsKey(initialState)) {
            throw new IllegalArgumentException("Initial state '" + initialState + "' is not defined in state machine '" + id + "'");
        }
        this.initialState = initialState;
        for (TransitionRule rule : transitions) {
            if (!rule.isAnyState() && !this.states.containsKey(rule.fromState())) {
                throw new IllegalArgumentException("Transition references unknown fromState '" + rule.fromState() + "'");
            }
            if (!this.states.containsKey(rule.toState())) {
                throw new IllegalArgumentException("Transition references unknown toState '" + rule.toState() + "'");
            }
        }
        List<TransitionRule> sorted = new ArrayList<>(transitions);
        sorted.sort(Comparator.comparingInt(TransitionRule::priority).reversed());
        this.transitions = List.copyOf(sorted);
        this.syncGroups = Collections.unmodifiableMap(new LinkedHashMap<>(syncGroups));
    }

    public static Builder builder(String id, String initialState) {
        return new Builder(id, initialState);
    }

    public String id() {
        return id;
    }

    public String initialState() {
        return initialState;
    }

    public Map<String, StateNode> states() {
        return states;
    }

    public StateNode state(String name) {
        StateNode node = states.get(name);
        if (node == null) {
            throw new IllegalArgumentException("Unknown state '" + name + "' in state machine '" + id + "'");
        }
        return node;
    }

    public List<TransitionRule> transitions() {
        return transitions;
    }

    public Map<String, SyncGroupDefinition> syncGroups() {
        return syncGroups;
    }

    public static final class Builder {
        private final String id;
        private final String initialState;
        private final Map<String, StateNode> states = new LinkedHashMap<>();
        private final List<TransitionRule> transitions = new ArrayList<>();
        private final Map<String, SyncGroupDefinition> syncGroups = new LinkedHashMap<>();

        private Builder(String id, String initialState) {
            this.id = Objects.requireNonNull(id, "id");
            this.initialState = Objects.requireNonNull(initialState, "initialState");
        }

        public Builder clipState(String name, String clipName, boolean loop, double speed, @Nullable String syncGroup) {
            return addState(new StateNode(name, clipName, null, loop, speed, syncGroup));
        }

        public Builder clipState(String name, String clipName, boolean loop) {
            return clipState(name, clipName, loop, 1.0, null);
        }

        public Builder graphState(String name, GraphDefinition graph, boolean loop, double speed, @Nullable String syncGroup) {
            return addState(new StateNode(name, null, graph, loop, speed, syncGroup));
        }

        public Builder addState(StateNode state) {
            Objects.requireNonNull(state, "state");
            if (states.put(state.name(), state) != null) {
                throw new IllegalArgumentException("Duplicate state '" + state.name() + "'");
            }
            return this;
        }

        public Builder syncGroup(SyncGroupDefinition group) {
            Objects.requireNonNull(group, "group");
            syncGroups.put(group.name(), group);
            return this;
        }

        public Builder transition(String fromState, String toState, TransitionCondition condition,
                                  double durationSeconds) {
            return transition(new TransitionRule(fromState, toState, condition, -1.0, durationSeconds,
                    BlendCurve.LINEAR, InterruptPolicy.ANY, 0, false));
        }

        public Builder transition(TransitionRule rule) {
            transitions.add(Objects.requireNonNull(rule, "rule"));
            return this;
        }

        public StateMachineDefinition build() {
            return new StateMachineDefinition(id, initialState, states, transitions, syncGroups);
        }
    }
}
