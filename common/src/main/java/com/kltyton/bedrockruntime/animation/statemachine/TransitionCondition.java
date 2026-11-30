package com.kltyton.bedrockruntime.animation.statemachine;

import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

/**
 * Composable parameter/trigger predicate guarding a {@link StateMachineDefinition.TransitionRule}.
 */
public sealed interface TransitionCondition permits
        TransitionCondition.Always,
        TransitionCondition.Compare,
        TransitionCondition.Trigger,
        TransitionCondition.And,
        TransitionCondition.Or,
        TransitionCondition.Not {

    boolean test(Map<String, Double> parameters, Set<String> activeTriggers);

    enum Operator {
        EQ, NEQ, LT, LTE, GT, GTE
    }

    record Always() implements TransitionCondition {
        public static final Always INSTANCE = new Always();

        @Override
        public boolean test(Map<String, Double> parameters, Set<String> activeTriggers) {
            return true;
        }
    }

    record Compare(String parameter, Operator operator, double threshold) implements TransitionCondition {
        public Compare {
            if (parameter == null || parameter.isBlank()) {
                throw new IllegalArgumentException("parameter must not be blank");
            }
            Objects.requireNonNull(operator, "operator");
            if (!Double.isFinite(threshold)) {
                throw new IllegalArgumentException("threshold must be finite");
            }
        }

        @Override
        public boolean test(Map<String, Double> parameters, Set<String> activeTriggers) {
            double value = parameters.getOrDefault(parameter, 0.0);
            return switch (operator) {
                case EQ -> Math.abs(value - threshold) <= 1.0E-6;
                case NEQ -> Math.abs(value - threshold) > 1.0E-6;
                case LT -> value < threshold;
                case LTE -> value <= threshold;
                case GT -> value > threshold;
                case GTE -> value >= threshold;
            };
        }
    }

    record Trigger(String triggerName) implements TransitionCondition {
        public Trigger {
            if (triggerName == null || triggerName.isBlank()) {
                throw new IllegalArgumentException("triggerName must not be blank");
            }
        }

        @Override
        public boolean test(Map<String, Double> parameters, Set<String> activeTriggers) {
            return activeTriggers.contains(triggerName);
        }
    }

    record And(List<TransitionCondition> children) implements TransitionCondition {
        public And {
            children = List.copyOf(Objects.requireNonNull(children, "children"));
        }

        @Override
        public boolean test(Map<String, Double> parameters, Set<String> activeTriggers) {
            for (int i = 0; i < children.size(); i++) {
                if (!children.get(i).test(parameters, activeTriggers)) {
                    return false;
                }
            }
            return true;
        }
    }

    record Or(List<TransitionCondition> children) implements TransitionCondition {
        public Or {
            children = List.copyOf(Objects.requireNonNull(children, "children"));
        }

        @Override
        public boolean test(Map<String, Double> parameters, Set<String> activeTriggers) {
            for (int i = 0; i < children.size(); i++) {
                if (children.get(i).test(parameters, activeTriggers)) {
                    return true;
                }
            }
            return false;
        }
    }

    record Not(TransitionCondition child) implements TransitionCondition {
        public Not {
            Objects.requireNonNull(child, "child");
        }

        @Override
        public boolean test(Map<String, Double> parameters, Set<String> activeTriggers) {
            return !child.test(parameters, activeTriggers);
        }
    }
}
