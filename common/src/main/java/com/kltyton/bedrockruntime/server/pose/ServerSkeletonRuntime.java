package com.kltyton.bedrockruntime.server.pose;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

import com.kltyton.bedrockruntime.animation.graph.GraphDefinition;
import com.kltyton.bedrockruntime.animation.graph.GraphRuntime;
import com.kltyton.bedrockruntime.animation.playback.AnimationPlaybackClock;
import com.kltyton.bedrockruntime.animation.playback.BedrockAnimationSampler;
import com.kltyton.bedrockruntime.animation.pose.PoseBuffer;
import com.kltyton.bedrockruntime.animation.statemachine.StateMachineDefinition;
import com.kltyton.bedrockruntime.animation.statemachine.StateMachineRuntime;
import com.kltyton.bedrockruntime.api.geckolib.state.GeoObbAnimationState;
import com.kltyton.bedrockruntime.model.bedrock.BedrockAnimationClip;
import com.kltyton.bedrockruntime.model.bedrock.BedrockModelAsset;
import com.kltyton.bedrockruntime.model.bedrock.BedrockMolangContext;

import net.minecraft.world.entity.Entity;
import net.minecraft.world.phys.Vec3;
import org.joml.Matrix4f;

/**
 * Per-entity server-side skeletal evaluation state owning controller playback clocks, optional
 * {@link GraphRuntime}, Molang context, pose buffer, post-pose processors, and velocity history.
 */
public final class ServerSkeletonRuntime {
    @FunctionalInterface
    public interface PosePostProcessor {
        void apply(Entity entity, BedrockModelAsset asset, PoseBuffer pose, Matrix4f rootWorldTransform,
                   double deltaSeconds, long serverTick);
    }

    private final BedrockModelAsset model;
    private Map<String, BedrockAnimationClip> clips;
    private String animationResourceId = "";
    private long animationGeneration = -1L;
    private final BedrockMolangContext molangContext = new BedrockMolangContext();
    private BedrockAnimationSampler sampler;
    private final Map<String, AnimationPlaybackClock> controllers = new LinkedHashMap<>();
    private final PoseBuffer poseBuffer;
    private final PoseBuffer scratchPose;
    private final DirtyBoneTracker dirtyBoneTracker;
    private BoneDependencyMask dependencyMask;
    private final List<PosePostProcessor> postProcessors = new ArrayList<>();
    private final Map<String, Vec3> previousBonePositions = new LinkedHashMap<>();
    private GraphRuntime graphRuntime;
    private StateMachineRuntime stateMachineRuntime;
    private double graphSeconds;
    private long lastEvaluatedTick = Long.MIN_VALUE;

    public ServerSkeletonRuntime(BedrockModelAsset model, Map<String, BedrockAnimationClip> clips,
                                 GraphDefinition graphDefinition) {
        this(model, "", -1L, clips, graphDefinition);
    }

    public ServerSkeletonRuntime(BedrockModelAsset model, String animationResourceId, long animationGeneration,
                                 Map<String, BedrockAnimationClip> clips, GraphDefinition graphDefinition) {
        this.model = Objects.requireNonNull(model, "model");
        this.animationResourceId = animationResourceId == null ? "" : animationResourceId;
        this.animationGeneration = animationGeneration;
        this.clips = clips == null ? Map.of() : Map.copyOf(clips);
        this.sampler = new BedrockAnimationSampler(this.clips, this.molangContext);
        this.poseBuffer = new PoseBuffer(model.skeleton());
        this.scratchPose = new PoseBuffer(model.skeleton());
        this.dirtyBoneTracker = new DirtyBoneTracker(model.skeleton());
        if (graphDefinition != null) {
            this.graphRuntime = new GraphRuntime(graphDefinition);
        }
    }

    public DirtyBoneTracker dirtyBoneTracker() {
        return dirtyBoneTracker;
    }

    public BoneDependencyMask dependencyMask() {
        return dependencyMask;
    }

    public void setDependencyMask(BoneDependencyMask dependencyMask) {
        this.dependencyMask = dependencyMask;
        this.dirtyBoneTracker.invalidateAll();
    }

    public String animationResourceId() {
        return animationResourceId;
    }

    public long animationGeneration() {
        return animationGeneration;
    }

    /**
     * Hot-reloads the animation clip table and rebinds active playback clocks by clip name so
     * existing entities immediately execute updated keyframes and bone tracks after {@code /reload}.
     */
    public void refreshAnimations(String newAnimationResourceId, Map<String, BedrockAnimationClip> newClips,
                                  long newAnimationGeneration) {
        this.animationResourceId = newAnimationResourceId == null ? "" : newAnimationResourceId;
        this.animationGeneration = newAnimationGeneration;
        this.clips = newClips == null ? Map.of() : Map.copyOf(newClips);
        this.sampler = new BedrockAnimationSampler(this.clips, this.molangContext);
        for (AnimationPlaybackClock clock : controllers.values()) {
            BedrockAnimationClip current = clock.clip();
            if (current != null) {
                clock.replaceClipPreservingPhase(this.clips.get(current.name()));
            }
        }
        this.dirtyBoneTracker.invalidateAll();
    }

    public BedrockModelAsset model() {
        return model;
    }

    public Map<String, BedrockAnimationClip> clips() {
        return clips;
    }

    public BedrockMolangContext molangContext() {
        return molangContext;
    }

    public BedrockAnimationSampler sampler() {
        return sampler;
    }

    public PoseBuffer poseBuffer() {
        return poseBuffer;
    }

    public GraphRuntime graphRuntime() {
        return graphRuntime;
    }

    public void setGraphDefinition(GraphDefinition definition) {
        if (definition == null) {
            this.graphRuntime = null;
        } else if (this.graphRuntime == null || this.graphRuntime.definition() != definition) {
            this.graphRuntime = new GraphRuntime(definition);
        }
    }

    public StateMachineRuntime stateMachineRuntime() {
        return stateMachineRuntime;
    }

    public void setStateMachineDefinition(StateMachineDefinition definition) {
        if (definition == null) {
            this.stateMachineRuntime = null;
        } else if (this.stateMachineRuntime == null || this.stateMachineRuntime.definition() != definition) {
            this.stateMachineRuntime = new StateMachineRuntime(definition);
        }
    }

    public AnimationPlaybackClock play(String controllerName, String clipName) {
        return play(controllerName, clipName, 1.0);
    }

    public AnimationPlaybackClock play(String controllerName, String clipName, double speed) {
        Objects.requireNonNull(controllerName, "controllerName");
        BedrockAnimationClip clip = clipName == null ? null : clips.get(clipName);
        AnimationPlaybackClock clock = controllers.computeIfAbsent(controllerName, ignored -> new AnimationPlaybackClock());
        clock.setSpeed(speed);
        clock.setClip(clip);
        return clock;
    }

    public void stop(String controllerName) {
        controllers.remove(controllerName);
    }

    public AnimationPlaybackClock controller(String controllerName) {
        return controllers.get(controllerName);
    }

    public Map<String, AnimationPlaybackClock> controllers() {
        return Collections.unmodifiableMap(controllers);
    }

    public void addPostProcessor(PosePostProcessor processor) {
        Objects.requireNonNull(processor, "processor");
        if (!postProcessors.contains(processor)) {
            postProcessors.add(processor);
        }
    }

    public void removePostProcessor(PosePostProcessor processor) {
        postProcessors.remove(processor);
    }

    public List<PosePostProcessor> postProcessors() {
        return Collections.unmodifiableList(postProcessors);
    }

    public long lastEvaluatedTick() {
        return lastEvaluatedTick;
    }

    void markEvaluatedTick(long tick) {
        this.lastEvaluatedTick = tick;
    }

    double advanceGraphSeconds(double deltaSeconds) {
        this.graphSeconds += Math.max(0.0, deltaSeconds);
        return this.graphSeconds;
    }

    PoseBuffer scratchPose() {
        return scratchPose;
    }

    Map<String, Vec3> previousBonePositions() {
        return previousBonePositions;
    }

    public List<GeoObbAnimationState> animationStates() {
        if (controllers.isEmpty()) {
            return List.of();
        }
        List<GeoObbAnimationState> states = new ArrayList<>(controllers.size());
        for (Map.Entry<String, AnimationPlaybackClock> entry : controllers.entrySet()) {
            AnimationPlaybackClock clock = entry.getValue();
            BedrockAnimationClip clip = clock.clip();
            if (clip == null) {
                continue;
            }
            states.add(new GeoObbAnimationState(
                    entry.getKey(),
                    clip.name(),
                    clock.timeSeconds(),
                    clock.timeSeconds(),
                    clock.isStarted() && !clock.isFinished(),
                    false,
                    clock.isFinished()));
        }
        return List.copyOf(states);
    }
}
