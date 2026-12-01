package com.kltyton.bedrockruntime.server.pose;

import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

import com.kltyton.bedrockruntime.Constants;
import com.kltyton.bedrockruntime.animation.graph.GraphDefinition;
import com.kltyton.bedrockruntime.animation.graph.GraphRuntime;
import com.kltyton.bedrockruntime.animation.lod.EntityLodScheduler;
import com.kltyton.bedrockruntime.animation.playback.AnimationPlaybackClock;
import com.kltyton.bedrockruntime.animation.playback.KeyframeCrossingCollector;
import com.kltyton.bedrockruntime.animation.pose.PoseBuffer;
import com.kltyton.bedrockruntime.animation.statemachine.StateMachineRuntime;
import com.kltyton.bedrockruntime.api.geckolib.entity.GeoBoneHitboxEntity;
import com.kltyton.bedrockruntime.api.geckolib.skill.entity.GeoKeyframeSkillEntity;
import com.kltyton.bedrockruntime.api.geckolib.state.GeoObbAnimationState;
import com.kltyton.bedrockruntime.api.geometry.snapshot.ModelPoseSnapshot;
import com.kltyton.bedrockruntime.api.geometry.snapshot.PoseAuthoritySource;
import com.kltyton.bedrockruntime.api.server.pose.ServerAnimatedEntity;
import com.kltyton.bedrockruntime.api.server.pose.ServerPoseAuthorityMode;
import com.kltyton.bedrockruntime.model.bedrock.BedrockAnimationClip;
import com.kltyton.bedrockruntime.model.bedrock.BedrockKeyframeEvent;
import com.kltyton.bedrockruntime.model.bedrock.BedrockModelAsset;
import com.kltyton.bedrockruntime.model.bedrock.BedrockMolangContext;
import com.kltyton.bedrockruntime.model.registry.ServerBedrockAssetRegistry;
import com.kltyton.bedrockruntime.server.skill.keyframe.GeoKeyframeSkillDispatcher;
import com.kltyton.bedrockruntime.server.sync.snapshot.ServerObbStore;

import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.phys.Vec3;
import org.joml.Matrix4f;
import org.joml.Vector3f;

/**
 * Authoritative server-side skeletal pose evaluator and keyframe dispatcher.
 *
 * <p>Evaluates opted-in {@link ServerAnimatedEntity} instances on server ticks, pushes unified
 * snapshots into {@link ServerObbStore} and its spatial index, and fires authoritative skill,
 * sound, particle, and instruction keyframes without requiring any client presence.</p>
 */
public final class ServerPoseEvaluator {
    private static final double FIXED_TICK_SECONDS = 0.05;
    private static final Map<UUID, TrackedEntity> TRACKED = new ConcurrentHashMap<>();
    private static final Map<UUID, ModelPoseSnapshot> SNAPSHOTS = new ConcurrentHashMap<>();
    private static final TickBudgetScheduler TICK_BUDGET = new TickBudgetScheduler();
    private static volatile LodIntervalProvider lodIntervalProvider = EntityLodScheduler::serverEvaluationStep;

    public static TickBudgetScheduler tickBudgetScheduler() {
        return TICK_BUDGET;
    }

    @FunctionalInterface
    public interface LodIntervalProvider {
        /** Returns tick step interval (>= 1) for this entity, or 0 to skip evaluation this tick. */
        int evaluationStepTicks(ServerLevel level, Entity entity, long serverTick);
    }

    private ServerPoseEvaluator() {
    }

    public static void installLodIntervalProvider(LodIntervalProvider provider) {
        lodIntervalProvider = provider;
    }

    public static Optional<ServerSkeletonRuntime> runtime(Entity entity) {
        if (entity == null) {
            return Optional.empty();
        }
        TrackedEntity tracked = TRACKED.get(entity.getUUID());
        return tracked == null || tracked.entity != entity ? Optional.empty() : Optional.of(tracked.runtime);
    }

    public static Optional<ModelPoseSnapshot> poseSnapshot(Entity entity) {
        if (entity == null) {
            return Optional.empty();
        }
        ModelPoseSnapshot snapshot = SNAPSHOTS.get(entity.getUUID());
        if (snapshot == null || snapshot.entity() != entity || entity.isRemoved()) {
            return Optional.empty();
        }
        return Optional.of(snapshot);
    }

    public static boolean isServerAuthoritative(Entity entity) {
        if (!(entity instanceof ServerAnimatedEntity animated)) {
            return false;
        }
        ServerPoseAuthorityMode mode = animated.kltyton_bedrock_runtime$serverPoseAuthorityMode();
        if (mode == ServerPoseAuthorityMode.CLIENT_ASSISTED) {
            return false;
        }
        if (mode == ServerPoseAuthorityMode.SERVER_AUTHORITATIVE) {
            return true;
        }
        return ServerBedrockAssetRegistry.model(animated.kltyton_bedrock_runtime$serverModelId()).isPresent();
    }

    public static void tick(MinecraftServer server) {
        long serverTick = server.getTickCount();
        List<TickBudgetScheduler.WorkItem<PendingEval>> pending = new java.util.ArrayList<>();
        for (ServerLevel level : server.getAllLevels()) {
            for (Entity entity : level.getAllEntities()) {
                if (entity == null || entity.isRemoved() || !(entity instanceof ServerAnimatedEntity animated)) {
                    continue;
                }
                if (!isServerAuthoritative(entity)) {
                    continue;
                }
                boolean combatOrConsumer = EntityLodScheduler.isCombatCritical(entity)
                        || EntityLodScheduler.hasActiveConsumer(entity.getUUID());
                int priority = combatOrConsumer ? 100 : 10;
                pending.add(new TickBudgetScheduler.WorkItem<>(
                        entity.getUUID(), priority, combatOrConsumer, new PendingEval(level, entity, animated)));
            }
        }
        if (!pending.isEmpty()) {
            TICK_BUDGET.executeTick(serverTick, pending,
                    item -> evaluateEntity(item.level(), item.entity(), item.animated(), serverTick));
        }
        Iterator<Map.Entry<UUID, TrackedEntity>> it = TRACKED.entrySet().iterator();
        while (it.hasNext()) {
            Map.Entry<UUID, TrackedEntity> entry = it.next();
            Entity entity = entry.getValue().entity;
            if (entity.isRemoved() || entry.getValue().lastSeenServerTick < serverTick - 40L) {
                it.remove();
                SNAPSHOTS.remove(entry.getKey());
                PoseHistoryBuffer.global().remove(entry.getKey());
                TICK_BUDGET.remove(entry.getKey());
            }
        }
    }

    private record PendingEval(ServerLevel level, Entity entity, ServerAnimatedEntity animated) {
    }

    /** Evaluates one entity immediately on the server (also usable in tests or on-demand queries). */
    public static Optional<ModelPoseSnapshot> evaluateEntity(ServerLevel level, Entity entity,
                                                             ServerAnimatedEntity animated, long serverTick) {
        Optional<BedrockModelAsset> modelOpt = ServerBedrockAssetRegistry.model(animated.kltyton_bedrock_runtime$serverModelId());
        if (modelOpt.isEmpty()) {
            return Optional.empty();
        }
        BedrockModelAsset model = modelOpt.get();
        String animId = animated.kltyton_bedrock_runtime$serverAnimationId();
        String normalizedAnimId = animId == null || animId.isBlank()
                ? ""
                : ServerBedrockAssetRegistry.normalizeResourceId(animId);
        long animGen = ServerBedrockAssetRegistry.animationGeneration();
        Map<String, BedrockAnimationClip> clips = normalizedAnimId.isEmpty()
                ? Map.of()
                : ServerBedrockAssetRegistry.animations(normalizedAnimId);

        TrackedEntity tracked = TRACKED.compute(entity.getUUID(), (uuid, existing) -> {
            if (existing != null && existing.entity == entity
                    && existing.runtime.model().generation() == model.generation()
                    && existing.runtime.model().resourceId().equals(model.resourceId())) {
                return existing;
            }
            return new TrackedEntity(entity, new ServerSkeletonRuntime(
                    model, normalizedAnimId, animGen, clips, animated.kltyton_bedrock_runtime$serverAnimationGraph()));
        });
        tracked.lastSeenServerTick = serverTick;

        ServerSkeletonRuntime runtime = tracked.runtime;
        if (runtime.animationGeneration() != animGen
                || !Objects.equals(runtime.animationResourceId(), normalizedAnimId)) {
            runtime.refreshAnimations(normalizedAnimId, clips, animGen);
        }
        LodIntervalProvider lod = lodIntervalProvider;
        if (lod != null && runtime.lastEvaluatedTick() != Long.MIN_VALUE) {
            int stepTicks = lod.evaluationStepTicks(level, entity, serverTick);
            if (stepTicks <= 0) {
                return Optional.ofNullable(SNAPSHOTS.get(entity.getUUID()));
            }
            if (stepTicks > 1 && (serverTick - runtime.lastEvaluatedTick()) < stepTicks) {
                return Optional.ofNullable(SNAPSHOTS.get(entity.getUUID()));
            }
        }

        double deltaSeconds = runtime.lastEvaluatedTick() == Long.MIN_VALUE
                ? FIXED_TICK_SECONDS
                : Math.max(FIXED_TICK_SECONDS, Math.min(1.0, (serverTick - runtime.lastEvaluatedTick()) * FIXED_TICK_SECONDS));
        runtime.markEvaluatedTick(serverTick);

        // 1. Update Molang entity context & entity animation selection.
        populateStandardMolang(entity, runtime.molangContext(), serverTick);
        try {
            animated.kltyton_bedrock_runtime$populateServerMolang(runtime.molangContext(), serverTick);
            animated.kltyton_bedrock_runtime$updateServerAnimations(runtime, serverTick);
        } catch (RuntimeException exception) {
            Constants.LOG.error("Server animation update failed for {}", entity.getScoreboardName(), exception);
        }

        // 2. Advance controller clocks and collect crossed authoritative keyframes.
        List<CrossedEvent> crossedEvents = new java.util.ArrayList<>();
        for (Map.Entry<String, AnimationPlaybackClock> entry : runtime.controllers().entrySet()) {
            AnimationPlaybackClock clock = entry.getValue();
            AnimationPlaybackClock.Step step = clock.advance(deltaSeconds);
            if (!step.active()) {
                continue;
            }
            List<BedrockKeyframeEvent> events = KeyframeCrossingCollector.collect(step);
            for (BedrockKeyframeEvent event : events) {
                crossedEvents.add(new CrossedEvent(entry.getKey(), step.clip().name(), clock.speed(), event));
            }
        }

        // 3. Evaluate PoseBuffer via StateMachineRuntime, GraphRuntime, or active controller clip stack.
        PoseBuffer pose = runtime.poseBuffer();
        pose.resetToBind();
        StateMachineRuntime smRuntime = runtime.stateMachineRuntime();
        GraphDefinition graphDef = animated.kltyton_bedrock_runtime$serverAnimationGraph();
        runtime.setGraphDefinition(graphDef);
        GraphRuntime graphRuntime = runtime.graphRuntime();
        if (smRuntime != null) {
            try {
                PoseBuffer evaluated = smRuntime.updateAndEvaluate(serverTick, deltaSeconds, model.skeleton(), runtime.sampler());
                pose.copyFrom(evaluated);
            } catch (RuntimeException exception) {
                Constants.LOG.error("Server state machine evaluation failed for {}", entity.getScoreboardName(), exception);
            }
        } else if (graphRuntime != null) {
            try {
                animated.kltyton_bedrock_runtime$captureServerGraphParameters(graphRuntime, serverTick);
                double graphTime = runtime.advanceGraphSeconds(deltaSeconds);
                PoseBuffer evaluated = graphRuntime.evaluate(serverTick, graphTime, model.skeleton(), runtime.sampler());
                pose.copyFrom(evaluated);
            } catch (RuntimeException exception) {
                Constants.LOG.error("Server animation graph evaluation failed for {}", entity.getScoreboardName(), exception);
            }
        } else if (!runtime.controllers().isEmpty()) {
            PoseBuffer scratch = runtime.scratchPose();
            for (AnimationPlaybackClock clock : runtime.controllers().values()) {
                BedrockAnimationClip clip = clock.clip();
                if (clip == null) {
                    continue;
                }
                boolean loop = clip.loopMode() == BedrockAnimationClip.LoopMode.LOOP;
                runtime.sampler().sample(clip.name(), clock.timeSeconds(), loop, scratch);
                overlayPose(scratch, pose);
            }
        }

        // 4. Run registered post-pose processors (IK, constraints, procedural, Ragdoll).
        Matrix4f rootWorld = ServerWorldPoseBuilder.entityRootTransform(entity, animated.kltyton_bedrock_runtime$serverModelScale());
        for (ServerSkeletonRuntime.PosePostProcessor processor : runtime.postProcessors()) {
            try {
                processor.apply(entity, model, pose, rootWorld, deltaSeconds, serverTick);
            } catch (RuntimeException exception) {
                Constants.LOG.error("Server pose post-processor failed for {}", entity.getScoreboardName(), exception);
            }
        }
        if (entity instanceof com.kltyton.bedrockruntime.api.ragdoll.RagdollEntity) {
            try {
                com.kltyton.bedrockruntime.server.physics.ragdoll.ServerRagdollWorld.INSTANCE
                        .apply(entity, model, pose, rootWorld, deltaSeconds, serverTick);
            } catch (RuntimeException exception) {
                Constants.LOG.error("Server ragdoll physics failed for {}", entity.getScoreboardName(), exception);
            }
        }

        // 5. Evaluate FK world matrices, locators, velocities, and OBB geometries (with dirty-bone & dependency pruning).
        ServerWorldPoseBuilder.Result fk = ServerWorldPoseBuilder.evaluateIncremental(
                entity, model, pose, rootWorld, runtime.previousBonePositions(), deltaSeconds,
                runtime.dirtyBoneTracker(), runtime.dependencyMask());
        List<GeoObbAnimationState> animStates = runtime.animationStates();
        GeoObbAnimationState primaryAnim = animStates.isEmpty() ? GeoObbAnimationState.NONE : animStates.get(0);

        // 6. Push authoritative snapshot into ServerObbStore, spatial index, and pose history buffer.
        List<ServerObbStore.ServerObbPart> activeObbParts =
                com.kltyton.bedrockruntime.server.destruction.DestructibleModelParts.filterActiveParts(
                        entity.getUUID(), fk.obbParts());
        ServerObbStore.updateFromServer(level, entity, primaryAnim, animStates, activeObbParts);
        if (entity instanceof GeoBoneHitboxEntity geo) {
            geo.kltyton_bedrock_runtime$geoUpdateAnimationStates(animStates);
        }

        ModelPoseSnapshot snapshot = new ModelPoseSnapshot(
                entity,
                model.resourceId(),
                PoseAuthoritySource.SERVER_EVALUATED,
                level.getGameTime(),
                fk.boneWorldMatrices(),
                fk.locatorWorldMatrices(),
                fk.boneWorldVelocities(),
                ServerObbStore.snapshot(entity).orElse(null));
        SNAPSHOTS.put(entity.getUUID(), snapshot);
        PoseHistoryBuffer.global().record(snapshot);

        // 7. Dispatch authoritative keyframe events using exact post-FK locator/bone positions.
        for (CrossedEvent crossed : crossedEvents) {
            dispatchAuthoritativeEvent(level, entity, animated, snapshot, animStates, crossed);
        }
        return Optional.of(snapshot);
    }

    public static void clear() {
        TRACKED.clear();
        SNAPSHOTS.clear();
        PoseHistoryBuffer.global().clear();
        SharedPoseCache.global().clear();
        TICK_BUDGET.clear();
    }

    private static void dispatchAuthoritativeEvent(ServerLevel level, Entity entity, ServerAnimatedEntity animated,
                                                   ModelPoseSnapshot snapshot, List<GeoObbAnimationState> animStates,
                                                   CrossedEvent crossed) {
        BedrockKeyframeEvent event = crossed.event();
        Vec3 worldPos = resolveEventPosition(entity, snapshot, event.locator());
        switch (event.kind()) {
            case SOUND -> ServerKeyframeEffectBridge.playSound(level, entity, event.payload(), worldPos);
            case PARTICLE -> ServerKeyframeEffectBridge.spawnParticle(level, entity, event.payload(), worldPos);
            case INSTRUCTION -> {
                GeoObbAnimationState state = animStates.stream()
                        .filter(s -> s.controllerName().equals(crossed.controllerName()))
                        .findFirst()
                        .orElse(new GeoObbAnimationState(crossed.controllerName(), crossed.animationName(),
                                event.timeSeconds(), event.timeSeconds(), true, false, false));
                if (entity instanceof GeoKeyframeSkillEntity skillEntity) {
                    GeoKeyframeSkillDispatcher.dispatchAuthoritative(
                            level, skillEntity, event.payload(), state, event.timeSeconds(), crossed.speed());
                }
                animated.kltyton_bedrock_runtime$onAuthoritativeInstruction(
                        level, crossed.controllerName(), crossed.animationName(), event);
            }
        }
    }

    private static Vec3 resolveEventPosition(Entity entity, ModelPoseSnapshot snapshot, String locator) {
        if (locator != null && !locator.isBlank()) {
            Optional<Vec3> locPos = snapshot.locatorWorldPosition(locator);
            if (locPos.isPresent()) {
                return locPos.get();
            }
            Optional<Vec3> bonePos = snapshot.boneWorldPosition(locator);
            if (bonePos.isPresent()) {
                return bonePos.get();
            }
        }
        return entity.position();
    }

    private static void populateStandardMolang(Entity entity, BedrockMolangContext ctx, long serverTick) {
        Vec3 vel = entity.getDeltaMovement();
        double groundSpeed = Math.hypot(vel.x, vel.z) * 20.0;
        ctx.setLifeTime(entity.tickCount * FIXED_TICK_SECONDS);
        ctx.setQuery("ground_speed", groundSpeed);
        ctx.setQuery("is_moving", groundSpeed > 0.05 ? 1.0 : 0.0);
        ctx.setQuery("is_on_ground", entity.onGround() ? 1.0 : 0.0);
        ctx.setQuery("is_in_water", entity.isInWater() ? 1.0 : 0.0);
        ctx.setQuery("is_sprinting", entity.isSprinting() ? 1.0 : 0.0);
        ctx.setQuery("is_sneaking", entity.isShiftKeyDown() ? 1.0 : 0.0);
        ctx.setQuery("is_swimming", entity.isSwimming() ? 1.0 : 0.0);
        ctx.setQuery("is_riding", entity.isPassenger() ? 1.0 : 0.0);
        ctx.setQuery("vertical_speed", vel.y * 20.0);
        if (entity instanceof LivingEntity living) {
            ctx.setQuery("health", living.getHealth());
            ctx.setQuery("max_health", living.getMaxHealth());
            ctx.setQuery("hurt_time", living.hurtTime);
            ctx.setQuery("is_baby", living.isBaby() ? 1.0 : 0.0);
            ctx.setQuery("head_x_rotation", living.getXRot());
            ctx.setQuery("head_y_rotation", living.yHeadRot - living.yBodyRot);
            ctx.setQuery("modified_move_speed", living.walkAnimation.speed());
            ctx.setQuery("modified_distance_moved", living.walkAnimation.position());
        }
        ctx.setQuery("server_tick", serverTick);
    }

    private static void overlayPose(PoseBuffer source, PoseBuffer target) {
        Vector3f tmp = new Vector3f();
        int size = target.size();
        for (int i = 0; i < size; i++) {
            if (source.hasTranslation(i)) {
                source.translation(i, tmp);
                target.setTranslation(i, tmp);
            }
            if (source.hasRotation(i)) {
                source.rotation(i, tmp);
                target.setRotation(i, tmp);
            }
            if (source.hasScale(i)) {
                source.scale(i, tmp);
                target.setScale(i, tmp);
            }
        }
    }

    private record CrossedEvent(String controllerName, String animationName, double speed, BedrockKeyframeEvent event) {
    }

    private static final class TrackedEntity {
        final Entity entity;
        final ServerSkeletonRuntime runtime;
        long lastSeenServerTick;

        TrackedEntity(Entity entity, ServerSkeletonRuntime runtime) {
            this.entity = Objects.requireNonNull(entity, "entity");
            this.runtime = Objects.requireNonNull(runtime, "runtime");
        }
    }
}
