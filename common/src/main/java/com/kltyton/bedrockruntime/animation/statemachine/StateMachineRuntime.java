package com.kltyton.bedrockruntime.animation.statemachine;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

import com.kltyton.bedrockruntime.animation.graph.AnimationSampler;
import com.kltyton.bedrockruntime.animation.graph.GraphRuntime;
import com.kltyton.bedrockruntime.animation.pose.PoseBlender;
import com.kltyton.bedrockruntime.animation.pose.PoseBuffer;
import com.kltyton.bedrockruntime.animation.pose.SkeletonBinding;
import com.kltyton.bedrockruntime.animation.sync.SyncGroupDefinition;
import com.kltyton.bedrockruntime.animation.sync.SyncGroupRuntime;
import com.kltyton.bedrockruntime.animation.transition.PoseTransition;

/**
 * Per-instance animation state-machine evaluator with guarded transitions, smooth linear/Hermite
 * crossfading, mid-transition interruption, and {@link SyncGroupRuntime} phase locking.
 */
public final class StateMachineRuntime {
    public interface Listener {
        default void onStateEnter(String stateName) { }
        default void onStateExit(String stateName) { }
        default void onTransitionStart(String fromState, String toState) { }
        default void onTransitionComplete(String toState) { }
    }

    private final StateMachineDefinition definition;
    private final Map<String, Double> parameters = new LinkedHashMap<>();
    private final Set<String> triggers = new HashSet<>();
    private final Map<String, GraphRuntime> stateGraphs = new HashMap<>();
    private final Map<String, SyncGroupRuntime> syncGroups = new HashMap<>();
    private final List<Listener> listeners = new ArrayList<>();

    private String currentState;
    private double currentStateTime;
    private ActiveTransition activeTransition;
    private SkeletonBinding binding;
    private PoseBuffer currentPose;
    private PoseBuffer nextPose;
    private PoseBuffer frozenSourcePose;
    private PoseBuffer outputPose;
    private PoseBuffer zeroVelocityPose;

    public StateMachineRuntime(StateMachineDefinition definition) {
        this.definition = Objects.requireNonNull(definition, "definition");
        this.currentState = definition.initialState();
        for (StateMachineDefinition.StateNode node : definition.states().values()) {
            if (node.graph() != null) {
                stateGraphs.put(node.name(), new GraphRuntime(node.graph()));
            }
        }
        for (SyncGroupDefinition group : definition.syncGroups().values()) {
            syncGroups.put(group.name(), new SyncGroupRuntime(group));
        }
    }

    public StateMachineDefinition definition() {
        return definition;
    }

    public String currentState() {
        return currentState;
    }

    public double currentStateTimeSeconds() {
        return currentStateTime;
    }

    public boolean isTransitioning() {
        return activeTransition != null;
    }

    public String targetState() {
        return activeTransition != null ? activeTransition.rule.toState() : currentState;
    }

    public StateMachineRuntime setParameter(String name, double value) {
        if (name == null || name.isBlank() || !Double.isFinite(value)) {
            throw new IllegalArgumentException("Parameter name must be non-blank and value finite");
        }
        parameters.put(name, value);
        for (GraphRuntime graph : stateGraphs.values()) {
            graph.setParameter(name, value);
        }
        return this;
    }

    public double parameter(String name) {
        return parameters.getOrDefault(name, 0.0);
    }

    public StateMachineRuntime fireTrigger(String triggerName) {
        if (triggerName != null && !triggerName.isBlank()) {
            triggers.add(triggerName);
        }
        return this;
    }

    public void addListener(Listener listener) {
        if (listener != null && !listeners.contains(listener)) {
            listeners.add(listener);
        }
    }

    public void removeListener(Listener listener) {
        listeners.remove(listener);
    }

    public void forceState(String stateName) {
        definition.state(stateName);
        String previous = this.currentState;
        this.activeTransition = null;
        this.currentState = stateName;
        this.currentStateTime = 0.0;
        if (!previous.equals(stateName)) {
            listeners.forEach(l -> l.onStateExit(previous));
            listeners.forEach(l -> l.onStateEnter(stateName));
        }
    }

    public PoseBuffer updateAndEvaluate(long frameId, double deltaSeconds, SkeletonBinding skeleton, AnimationSampler sampler) {
        Objects.requireNonNull(skeleton, "skeleton");
        Objects.requireNonNull(sampler, "sampler");
        ensureBinding(skeleton);
        double dt = Double.isFinite(deltaSeconds) && deltaSeconds > 0.0 ? deltaSeconds : 0.0;

        // 1. Advance active transition or current state timers & sync groups.
        StateMachineDefinition.StateNode curNode = definition.state(currentState);
        double curDuration = stateDuration(curNode, sampler);
        currentStateTime += dt * curNode.speed();

        for (SyncGroupRuntime sync : syncGroups.values()) {
            sync.beginFrame();
        }
        if (activeTransition != null) {
            activeTransition.elapsedSeconds += dt;
            StateMachineDefinition.StateNode destNode = definition.state(activeTransition.rule.toState());
            activeTransition.targetTimeSeconds += dt * destNode.speed();

            double alpha = activeTransition.alpha();
            registerSyncMember(curNode, 1.0 - alpha, curDuration);
            registerSyncMember(destNode, alpha, stateDuration(destNode, sampler));
        } else {
            registerSyncMember(curNode, 1.0, curDuration);
        }
        for (SyncGroupRuntime sync : syncGroups.values()) {
            sync.advance(dt);
        }

        // 2. Check transition completion.
        if (activeTransition != null && activeTransition.isComplete()) {
            String previous = currentState;
            String finishedTarget = activeTransition.rule.toState();
            currentState = finishedTarget;
            currentStateTime = activeTransition.targetTimeSeconds;
            activeTransition = null;
            listeners.forEach(l -> l.onStateExit(previous));
            listeners.forEach(l -> l.onTransitionComplete(finishedTarget));
            listeners.forEach(l -> l.onStateEnter(finishedTarget));
        }

        // 3. Evaluate outgoing transitions (supporting interruption policies).
        StateMachineDefinition.TransitionRule chosen = findTriggeredTransition(sampler);
        if (chosen != null) {
            startTransition(chosen, frameId, sampler);
        }
        triggers.clear();

        // 4. Sample and blend poses.
        if (activeTransition == null) {
            StateMachineDefinition.StateNode node = definition.state(currentState);
            sampleState(node, currentStateTime, frameId, sampler, outputPose);
            return outputPose;
        }

        StateMachineDefinition.StateNode destNode = definition.state(activeTransition.rule.toState());
        double alpha = activeTransition.alpha();
        if (activeTransition.useFrozenSource) {
            sampleState(destNode, activeTransition.targetTimeSeconds, frameId, sampler, nextPose);
            blendPoses(frozenSourcePose, nextPose, activeTransition.rule.durationSeconds(), alpha,
                    activeTransition.rule.blendCurve(), outputPose);
        } else {
            StateMachineDefinition.StateNode srcNode = definition.state(currentState);
            sampleState(srcNode, currentStateTime, frameId, sampler, currentPose);
            sampleState(destNode, activeTransition.targetTimeSeconds, frameId, sampler, nextPose);
            blendPoses(currentPose, nextPose, activeTransition.rule.durationSeconds(), alpha,
                    activeTransition.rule.blendCurve(), outputPose);
        }
        return outputPose;
    }

    private StateMachineDefinition.TransitionRule findTriggeredTransition(AnimationSampler sampler) {
        StateMachineDefinition.StateNode activeNode = definition.state(currentState);
        double duration = stateDuration(activeNode, sampler);
        double normalizedTime = duration > 1.0E-9 ? (currentStateTime / duration) : 1.0;

        for (StateMachineDefinition.TransitionRule rule : definition.transitions()) {
            if (activeTransition != null) {
                StateMachineDefinition.InterruptPolicy policy = activeTransition.rule.interruptPolicy();
                if (policy == StateMachineDefinition.InterruptPolicy.NONE) {
                    continue;
                }
                if (policy == StateMachineDefinition.InterruptPolicy.CURRENT
                        && !rule.fromState().equals(currentState)) {
                    continue;
                }
                if (policy == StateMachineDefinition.InterruptPolicy.NEXT
                        && !rule.fromState().equals(activeTransition.rule.toState())) {
                    continue;
                }
                if (rule.toState().equals(activeTransition.rule.toState()) && !rule.canTransitionToSelf()) {
                    continue;
                }
            } else {
                if (!rule.isAnyState() && !rule.fromState().equals(currentState)) {
                    continue;
                }
                if (rule.toState().equals(currentState) && !rule.canTransitionToSelf()) {
                    continue;
                }
            }
            if (rule.hasExitTime() && normalizedTime < rule.exitTimeNormalized()) {
                continue;
            }
            if (rule.condition().test(parameters, triggers)) {
                return rule;
            }
        }
        return null;
    }

    private void startTransition(StateMachineDefinition.TransitionRule rule, long frameId, AnimationSampler sampler) {
        if (rule.durationSeconds() <= 1.0E-6) {
            String previous = currentState;
            currentState = rule.toState();
            currentStateTime = syncedInitialTime(definition.state(currentState), sampler);
            activeTransition = null;
            listeners.forEach(l -> l.onStateExit(previous));
            listeners.forEach(l -> l.onStateEnter(currentState));
            return;
        }
        boolean interrupt = activeTransition != null;
        if (interrupt) {
            // Freeze current blended pose as smooth starting point for the interrupting transition.
            frozenSourcePose.copyFrom(outputPose);
        }
        double targetStart = syncedInitialTime(definition.state(rule.toState()), sampler);
        activeTransition = new ActiveTransition(rule, targetStart, interrupt);
        listeners.forEach(l -> l.onTransitionStart(currentState, rule.toState()));
    }

    private double syncedInitialTime(StateMachineDefinition.StateNode node, AnimationSampler sampler) {
        if (node.syncGroup() == null || node.clipName() == null) {
            return 0.0;
        }
        SyncGroupRuntime sync = syncGroups.get(node.syncGroup());
        if (sync == null) {
            return 0.0;
        }
        return sync.synchronizedTimeSeconds(node.clipName(), stateDuration(node, sampler));
    }

    private void registerSyncMember(StateMachineDefinition.StateNode node, double weight, double duration) {
        if (node.syncGroup() == null || node.clipName() == null) {
            return;
        }
        SyncGroupRuntime sync = syncGroups.get(node.syncGroup());
        if (sync != null) {
            sync.registerMember(node.clipName(), weight, duration);
        }
    }

    private void sampleState(StateMachineDefinition.StateNode node, double localTime, long frameId,
                             AnimationSampler sampler, PoseBuffer target) {
        double effectiveTime = localTime;
        if (node.syncGroup() != null && node.clipName() != null) {
            SyncGroupRuntime sync = syncGroups.get(node.syncGroup());
            if (sync != null) {
                effectiveTime = sync.synchronizedTimeSeconds(node.clipName(), stateDuration(node, sampler));
            }
        }
        if (node.graph() != null) {
            GraphRuntime runtime = stateGraphs.get(node.name());
            PoseBuffer evaluated = runtime.evaluate(frameId, effectiveTime, binding, sampler);
            target.copyFrom(evaluated);
        } else if (node.clipName() != null) {
            sampler.sample(node.clipName(), effectiveTime, node.loop(), target);
        } else {
            target.resetToBind();
        }
    }

    private void blendPoses(PoseBuffer from, PoseBuffer to, double durationSeconds, double alpha,
                            StateMachineDefinition.BlendCurve curve, PoseBuffer out) {
        if (curve == StateMachineDefinition.BlendCurve.HERMITE) {
            PoseTransition.hermite(from, zeroVelocityPose, to, zeroVelocityPose, durationSeconds, alpha, out);
        } else {
            PoseBlender.lerp(from, to, (float) alpha, out);
        }
    }

    private double stateDuration(StateMachineDefinition.StateNode node, AnimationSampler sampler) {
        if (node.clipName() != null) {
            double d = sampler.duration(node.clipName());
            return Double.isFinite(d) && d > 0.0 ? d : 1.0;
        }
        return 1.0;
    }

    private void ensureBinding(SkeletonBinding skeleton) {
        if (binding != null && binding.sameSkeleton(skeleton)) {
            return;
        }
        this.binding = skeleton;
        this.currentPose = new PoseBuffer(skeleton);
        this.nextPose = new PoseBuffer(skeleton);
        this.frozenSourcePose = new PoseBuffer(skeleton);
        this.outputPose = new PoseBuffer(skeleton);
        this.zeroVelocityPose = new PoseBuffer(skeleton);
        this.zeroVelocityPose.clear();
    }

    private static final class ActiveTransition {
        final StateMachineDefinition.TransitionRule rule;
        final boolean useFrozenSource;
        double elapsedSeconds;
        double targetTimeSeconds;

        ActiveTransition(StateMachineDefinition.TransitionRule rule, double targetStart, boolean useFrozenSource) {
            this.rule = rule;
            this.targetTimeSeconds = targetStart;
            this.useFrozenSource = useFrozenSource;
        }

        double alpha() {
            if (rule.durationSeconds() <= 1.0E-9) {
                return 1.0;
            }
            return Math.max(0.0, Math.min(1.0, elapsedSeconds / rule.durationSeconds()));
        }

        boolean isComplete() {
            return elapsedSeconds >= rule.durationSeconds();
        }
    }
}
