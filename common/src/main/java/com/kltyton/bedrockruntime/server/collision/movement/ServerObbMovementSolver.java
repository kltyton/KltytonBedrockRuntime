package com.kltyton.bedrockruntime.server.collision.movement;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

import com.kltyton.bedrockruntime.api.bone.attribute.ObbBoneAttribute;
import com.kltyton.bedrockruntime.api.bone.collision.ObbCollisionMode;
import com.kltyton.bedrockruntime.api.bone.key.ObbBoneKey;
import com.kltyton.bedrockruntime.api.data.builtin.key.ObbBuiltinDataKeys;
import com.kltyton.bedrockruntime.api.data.builtin.material.ObbCollisionMaterial;
import com.kltyton.bedrockruntime.api.state.runtime.ObbBoneState;
import com.kltyton.bedrockruntime.geometry.obb.ObbGeometry;
import com.kltyton.bedrockruntime.server.destruction.DestructibleModelParts;
import com.kltyton.bedrockruntime.server.sync.contact.ServerObbGroundCompat;
import com.kltyton.bedrockruntime.server.sync.snapshot.ServerObbStore;

import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.MoverType;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.entity.projectile.Projectile;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;
import org.joml.Matrix4f;

/**
 * CN: 逻辑服务端非玩家实体的连续 OBB 硬表面支撑、台阶踏上、碰撞裁剪与移动平台承载求解器。
 * EN: Server-authoritative continuous OBB support, step-up, hard collision clipping, and moving-platform
 * carrying solver for non-player entities inside {@link Entity#move}.
 */
public final class ServerObbMovementSolver {
    private static final double HARD_SUPPORT_NORMAL_Y = 0.70;
    private static final double SUPPORT_RAY_MARGIN = 0.05;
    private static final double SUPPORT_SKIN = 0.03;
    private static final double SUPPORT_SNAP_DOWN = 0.12;
    private static final double MAX_STEP_UP = 0.60;
    private static final double SUPPORT_JUMP_VELOCITY = 0.10;
    private static final double SUPPORT_SAMPLE_EPSILON = 1.0E-8;
    private static final double HARD_CONTACT_OFFSET = 1.0E-4;
    private static final int HARD_SWEEP_ITERATIONS = 4;
    private static final double MAX_CARRY_CORRECTION = 4.0;
    private static final long SUPPORT_TIMEOUT_TICKS = 4L;

    private static final double RESTITUTION_IMPACT_THRESHOLD = 0.15;
    private static final double MAX_REBOUND_SPEED = 1.5;

    private static final Map<EntityKey, ActiveSupport> ACTIVE_SUPPORTS = new ConcurrentHashMap<>();
    private static final ThreadLocal<Map<Integer, PendingSupport>> PENDING_SUPPORTS =
            ThreadLocal.withInitial(HashMap::new);
    private static final ThreadLocal<CarryContext> ACTIVE_CARRY = new ThreadLocal<>();

    private ServerObbMovementSolver() {
    }

    /**
     * Resolves a server-side non-player entity's {@code Entity.collide} displacement against nearby
     * {@code HARD} OBB surfaces stored in {@link ServerObbStore}.
     */
    public static Vec3 resolveMovement(Entity entity, Vec3 requestedMovement, Vec3 vanillaMovement) {
        if (entity == null
                || !(entity.level() instanceof ServerLevel level)
                || entity instanceof Player
                || entity instanceof Projectile
                || entity.noPhysics
                || entity.isRemoved()
                || entity.isPassenger()) {
            return vanillaMovement;
        }

        PENDING_SUPPORTS.get().remove(entity.getId());
        CarryContext carry = ACTIVE_CARRY.get();
        boolean beingCarried = carry != null && carry.passengerEntityId() == entity.getId();
        Integer ignoredCarrierId = beingCarried ? carry.carrierEntityId() : null;

        EntityKey entityKey = EntityKey.of(level, entity.getId());
        ActiveSupport previousSupport = ACTIVE_SUPPORTS.get(entityKey);
        if (!beingCarried && requestedMovement.y() > SUPPORT_JUMP_VELOCITY) {
            ACTIVE_SUPPORTS.remove(entityKey);
            previousSupport = null;
        }

        double maxStep = Math.max(SUPPORT_SKIN, Math.min(MAX_STEP_UP, entity.maxUpStep()));
        AABB currentBox = entity.getBoundingBox();
        AABB movedBox = currentBox.move(vanillaMovement);
        AABB queryBox = currentBox.minmax(movedBox).inflate(0.35, Math.max(0.75, maxStep + 0.25), 0.35);

        List<Integer> candidateIds = ServerObbStore.queryEntitiesAabb(level, queryBox);
        if (candidateIds.isEmpty()) {
            if (!beingCarried) {
                ACTIVE_SUPPORTS.remove(entityKey);
            }
            return vanillaMovement;
        }

        List<HardSurface> surfaces = collectHardSurfaces(level, entity, candidateIds, queryBox, ignoredCarrierId);
        if (surfaces.isEmpty()) {
            if (!beingCarried) {
                ACTIVE_SUPPORTS.remove(entityKey);
            }
            return vanillaMovement;
        }

        Vec3 resolved = vanillaMovement;
        SupportCandidate acceptedSupport = null;
        double currentY = entity.getY();

        if (!beingCarried && requestedMovement.y() <= SUPPORT_JUMP_VELOCITY) {
            boolean followingSupport = previousSupport != null;
            double allowedStepUp = (entity.onGround() || followingSupport) ? maxStep : SUPPORT_SKIN;
            double minimumY = Math.min(currentY, currentY + resolved.y())
                    - (followingSupport ? SUPPORT_SNAP_DOWN : SUPPORT_SKIN);
            double maximumY = currentY + allowedStepUp;
            double targetX = entity.getX() + resolved.x();
            double targetZ = entity.getZ() + resolved.z();

            SupportCandidate candidate = findSupport(
                    entity, surfaces, targetX, targetZ, minimumY, maximumY,
                    followingSupport ? previousSupport.carrierEntityId() : null);
            if (candidate != null) {
                double surfaceMovement = candidate.height() - currentY;
                boolean crossesSurface = resolved.y() <= 0.0
                        && currentY + resolved.y() <= candidate.height() + SUPPORT_SKIN
                        && currentY >= candidate.height() - allowedStepUp;
                boolean followsCurrentCarrier = followingSupport
                        && candidate.carrierEntityId() == previousSupport.carrierEntityId()
                        && surfaceMovement >= -SUPPORT_SNAP_DOWN
                        && surfaceMovement <= allowedStepUp;
                if (crossesSurface || followsCurrentCarrier) {
                    boolean headroomClear = surfaceMovement <= SUPPORT_SKIN
                            || !level.getBlockCollisions(
                                    entity, currentBox.move(resolved.x(), surfaceMovement, resolved.z()))
                                    .iterator().hasNext();
                    if (headroomClear) {
                        double preImpactVy = Math.min(requestedMovement.y(), entity.getDeltaMovement().y());
                        resolved = new Vec3(resolved.x(), surfaceMovement, resolved.z());
                        acceptedSupport = candidate;
                        PENDING_SUPPORTS.get().put(entity.getId(), new PendingSupport(candidate, preImpactVy));
                    }
                }
            }
            if (acceptedSupport == null) {
                ACTIVE_SUPPORTS.remove(entityKey);
            }
        }

        return clipHardMovement(entity, resolved, surfaces, acceptedSupport, currentY);
    }

    /**
     * Computes upward rebound vertical velocity (blocks/tick) when an entity impacts a hard support
     * OBB configured with an explicit {@link ObbCollisionMaterial} restitution (K29).
     *
     * <p>Returns {@code 0.0} for default zero-restitution materials or gentle resting contact below
     * the impact threshold so standard platforms never exhibit trampoline bouncing.</p>
     */
    public static double computeSupportReboundVelocity(double preImpactVy, ObbCollisionMaterial material) {
        if (material == null
                || material.restitution() <= 1.0E-4
                || !Double.isFinite(preImpactVy)
                || preImpactVy >= -RESTITUTION_IMPACT_THRESHOLD) {
            return 0.0;
        }
        return Math.min(MAX_REBOUND_SPEED, -preImpactVy * material.restitution());
    }

    /**
     * Completes grounded flags, explicit material rebound, and active-support tracking after vanilla
     * {@link Entity#move} applies the OBB-resolved displacement.
     */
    public static void finishMovement(Entity entity, Vec3 requestedMovement) {
        if (entity == null) {
            return;
        }
        PendingSupport pending = PENDING_SUPPORTS.get().remove(entity.getId());
        if (pending == null || !(entity.level() instanceof ServerLevel level)) {
            return;
        }
        SupportCandidate support = pending.candidate();
        ObbCollisionMaterial material = support.surface().bone()
                .getData(ObbBuiltinDataKeys.COLLISION_MATERIAL)
                .orElse(ObbCollisionMaterial.DEFAULT);
        double preImpactVy = Math.min(pending.preImpactVy(),
                requestedMovement == null ? 0.0 : requestedMovement.y());
        double reboundVy = computeSupportReboundVelocity(preImpactVy, material);

        EntityKey key = EntityKey.of(level, entity.getId());
        if (reboundVy > 0.0) {
            Vec3 velocity = entity.getDeltaMovement();
            entity.setDeltaMovement(velocity.x(), reboundVy, velocity.z());
            entity.setOnGround(false);
            entity.verticalCollision = true;
            entity.verticalCollisionBelow = false;
            entity.resetFallDistance();
            ACTIVE_SUPPORTS.remove(key);
            return;
        }

        entity.verticalCollision = true;
        entity.verticalCollisionBelow = true;
        ServerObbGroundCompat.setOnGround(entity, requestedMovement);
        entity.resetFallDistance();
        Vec3 velocity = entity.getDeltaMovement();
        if (velocity.y() < 0.0) {
            entity.setDeltaMovement(velocity.x(), 0.0, velocity.z());
        }

        ActiveSupport previous = ACTIVE_SUPPORTS.get(key);
        long carriedSnapshot = previous != null
                && previous.carrierEntityId() == support.carrierEntityId()
                && previous.boneKey().equals(support.surface().bone().key())
                ? previous.lastCarriedSnapshotGameTime()
                : Long.MIN_VALUE;
        ACTIVE_SUPPORTS.put(key, new ActiveSupport(
                support.carrierEntityId(),
                support.surface().carrierUuid(),
                support.surface().bone().key(),
                support.surface().bone().carriesEntities(),
                support.height(),
                level.getServer().getTickCount(),
                carriedSnapshot));
    }

    /**
     * Applies root-motion carrying for server entities standing on moving {@code CARRIES_ENTITIES}
     * OBB decks and prunes expired support entries.
     */
    public static void tick(MinecraftServer server) {
        if (ACTIVE_SUPPORTS.isEmpty()) {
            return;
        }
        long serverTick = server.getTickCount();
        Map<String, ServerLevel> levelsById = new HashMap<>();
        for (ServerLevel level : server.getAllLevels()) {
            levelsById.put(level.dimension().toString(), level);
        }

        Iterator<Map.Entry<EntityKey, ActiveSupport>> iterator = ACTIVE_SUPPORTS.entrySet().iterator();
        while (iterator.hasNext()) {
            Map.Entry<EntityKey, ActiveSupport> entry = iterator.next();
            EntityKey key = entry.getKey();
            ActiveSupport support = entry.getValue();
            ServerLevel level = levelsById.get(key.levelId());
            if (level == null || serverTick - support.lastServerTick() > SUPPORT_TIMEOUT_TICKS) {
                iterator.remove();
                continue;
            }
            Entity passenger = level.getEntity(key.entityId());
            Entity carrier = level.getEntity(support.carrierEntityId());
            if (passenger == null || passenger.isRemoved() || passenger instanceof Player
                    || passenger.isPassenger() || carrier == null || carrier.isRemoved()
                    || passenger.isPassengerOfSameVehicle(carrier)
                    || DestructibleModelParts.isDestroyed(carrier.getUUID(), support.boneKey().name())) {
                iterator.remove();
                continue;
            }
            if (!support.carriesEntities()) {
                continue;
            }

            Optional<ServerObbStore.PartMotion> motionResult = ServerObbStore.partMotion(
                    carrier, support.boneKey(), passenger.position());
            if (motionResult.isEmpty()) {
                continue;
            }
            ServerObbStore.PartMotion motion = motionResult.get();
            if (motion.snapshotGameTime() <= support.lastCarriedSnapshotGameTime()) {
                continue;
            }
            entry.setValue(support.withCarriedSnapshot(motion.snapshotGameTime()));

            Vec3 delta = clampFinite(motion.movement(), MAX_CARRY_CORRECTION);
            if (delta.lengthSqr() <= 1.0E-10) {
                continue;
            }
            CarryContext previousCarry = ACTIVE_CARRY.get();
            ACTIVE_CARRY.set(new CarryContext(passenger.getId(), carrier.getId()));
            try {
                passenger.move(MoverType.SHULKER_BOX, delta);
                ServerObbGroundCompat.setOnGround(passenger, delta);
                passenger.resetFallDistance();
            } finally {
                if (previousCarry == null) {
                    ACTIVE_CARRY.remove();
                } else {
                    ACTIVE_CARRY.set(previousCarry);
                }
            }
        }
    }

    /**
     * Returns true when this solver is actively supporting {@code passenger} on {@code carrier},
     * allowing {@link com.kltyton.bedrockruntime.server.sync.contact.ServerObbContactStore} to skip
     * redundant weak vertical impulses.
     */
    public static boolean isSupportedBy(Entity passenger, Entity carrier) {
        if (passenger == null || carrier == null || !(passenger.level() instanceof ServerLevel level)) {
            return false;
        }
        ActiveSupport support = ACTIVE_SUPPORTS.get(EntityKey.of(level, passenger.getId()));
        return support != null && support.carrierEntityId() == carrier.getId();
    }

    /**
     * Returns true when this solver already carried {@code passenger} with {@code carrier}'s
     * snapshot at or after {@code snapshotGameTime}.
     */
    public static boolean wasCarriedAt(Entity passenger, Entity carrier, long snapshotGameTime) {
        if (passenger == null || carrier == null || !(passenger.level() instanceof ServerLevel level)) {
            return false;
        }
        ActiveSupport support = ACTIVE_SUPPORTS.get(EntityKey.of(level, passenger.getId()));
        return support != null
                && support.carrierEntityId() == carrier.getId()
                && support.lastCarriedSnapshotGameTime() >= snapshotGameTime;
    }

    /** Evicts any cached active support entries backed by a destroyed bone on {@code carrierEntityId}. */
    public static void onDestructiblePartsChanged(UUID carrierEntityId) {
        if (carrierEntityId == null || ACTIVE_SUPPORTS.isEmpty()) {
            return;
        }
        ACTIVE_SUPPORTS.entrySet().removeIf(entry -> {
            ActiveSupport support = entry.getValue();
            return carrierEntityId.equals(support.carrierUuid())
                    && DestructibleModelParts.isDestroyed(carrierEntityId, support.boneKey().name());
        });
    }

    public static void clear() {
        ACTIVE_SUPPORTS.clear();
        PENDING_SUPPORTS.get().clear();
        ACTIVE_CARRY.remove();
    }

    private static List<HardSurface> collectHardSurfaces(ServerLevel level, Entity movingEntity,
            List<Integer> candidateIds, AABB queryBox, Integer ignoredCarrierId) {
        List<HardSurface> surfaces = new ArrayList<>();
        for (int i = 0; i < candidateIds.size(); i++) {
            int carrierId = candidateIds.get(i);
            if (carrierId == movingEntity.getId()
                    || (ignoredCarrierId != null && carrierId == ignoredCarrierId)) {
                continue;
            }
            Entity carrier = level.getEntity(carrierId);
            if (carrier == null || carrier.isRemoved() || movingEntity.isPassengerOfSameVehicle(carrier)) {
                continue;
            }
            List<ServerObbStore.ServerObbPart> parts = ServerObbStore.parts(carrier);
            if (parts.isEmpty()) {
                continue;
            }
            Vec3 rootOffset = ServerObbStore.currentRootOffset(carrier);
            boolean hasOffset = rootOffset.lengthSqr() > 1.0E-10;
            for (int p = 0; p < parts.size(); p++) {
                ServerObbStore.ServerObbPart part = parts.get(p);
                ObbBoneState bone = part.bone();
                if (!bone.hasAttribute(ObbBoneAttribute.COLLISION)
                        || bone.collisionMode() != ObbCollisionMode.HARD) {
                    continue;
                }
                ObbGeometry geometry = hasOffset ? part.geometry().translated(rootOffset) : part.geometry();
                if (!geometry.worldBounds().inflate(0.1).intersects(queryBox)) {
                    continue;
                }
                surfaces.add(new HardSurface(carrierId, carrier.getUUID(), bone, geometry));
            }
        }
        return surfaces;
    }

    private static SupportCandidate findSupport(Entity entity, List<HardSurface> surfaces,
            double centerX, double centerZ, double minimumY, double maximumY,
            Integer preferredCarrierEntityId) {
        if (surfaces.isEmpty() || minimumY > maximumY) {
            return null;
        }
        double radius = Math.max(0.05, entity.getBbWidth() * 0.5);
        double[][] sampleOffsets = {
                { 0.0, 0.0 },
                { radius, 0.0 },
                { -radius, 0.0 },
                { 0.0, radius },
                { 0.0, -radius },
                { radius, radius },
                { radius, -radius },
                { -radius, radius },
                { -radius, -radius }
        };

        SupportCandidate best = null;
        for (int s = 0; s < surfaces.size(); s++) {
            HardSurface surface = surfaces.get(s);
            ObbGeometry geometry = surface.geometry();
            AABB bounds = geometry.worldBounds();
            if (centerX + radius < bounds.minX || centerX - radius > bounds.maxX
                    || centerZ + radius < bounds.minZ || centerZ - radius > bounds.maxZ
                    || maximumY < bounds.minY - SUPPORT_RAY_MARGIN
                    || minimumY > bounds.maxY + SUPPORT_RAY_MARGIN) {
                continue;
            }
            double rayFromY = Math.max(maximumY, bounds.maxY) + SUPPORT_RAY_MARGIN;
            double rayToY = Math.min(minimumY, bounds.minY) - SUPPORT_RAY_MARGIN;

            SupportCandidate surfaceCandidate = supportCandidateAt(
                    surface, geometry, centerX, centerZ, centerX, centerZ,
                    rayFromY, rayToY, minimumY, maximumY, 0.0);
            if (surfaceCandidate == null) {
                for (int i = 1; i < sampleOffsets.length; i++) {
                    double[] offset = sampleOffsets[i];
                    double sampleDistSqr = offset[0] * offset[0] + offset[1] * offset[1];
                    SupportCandidate candidate = supportCandidateAt(
                            surface, geometry, centerX, centerZ,
                            centerX + offset[0], centerZ + offset[1],
                            rayFromY, rayToY, minimumY, maximumY, sampleDistSqr);
                    if (candidate != null && (surfaceCandidate == null
                            || candidate.sampleDistanceSqr() < surfaceCandidate.sampleDistanceSqr() - SUPPORT_SAMPLE_EPSILON
                            || Math.abs(candidate.sampleDistanceSqr() - surfaceCandidate.sampleDistanceSqr())
                                    <= SUPPORT_SAMPLE_EPSILON
                                    && Math.abs(candidate.height() - entity.getY())
                                            < Math.abs(surfaceCandidate.height() - entity.getY()))) {
                        surfaceCandidate = candidate;
                    }
                }
            }
            if (surfaceCandidate != null && (best == null
                    || surfaceCandidate.height() > best.height() + 1.0E-5
                    || Math.abs(surfaceCandidate.height() - best.height()) <= 1.0E-5
                            && preferredCarrierEntityId != null
                            && surfaceCandidate.carrierEntityId() == preferredCarrierEntityId
                            && best.carrierEntityId() != preferredCarrierEntityId)) {
                best = surfaceCandidate;
            }
        }
        return best;
    }

    private static SupportCandidate supportCandidateAt(HardSurface surface, ObbGeometry geometry,
            double centerX, double centerZ, double sampleX, double sampleZ,
            double rayFromY, double rayToY, double minimumY, double maximumY,
            double sampleDistanceSqr) {
        ObbGeometry.SurfaceHit hit = geometry
                .verticalSurfaceAt(sampleX, sampleZ, rayFromY, rayToY)
                .orElse(null);
        if (hit == null || hit.normal().y() < HARD_SUPPORT_NORMAL_Y) {
            return null;
        }
        double height = supportPlaneHeightAt(hit, centerX, centerZ);
        if (!Double.isFinite(height)
                || height < minimumY - SUPPORT_SKIN
                || height > maximumY + SUPPORT_SKIN) {
            return null;
        }
        return new SupportCandidate(surface, height, hit.normal(), sampleDistanceSqr);
    }

    private static double supportPlaneHeightAt(ObbGeometry.SurfaceHit hit, double x, double z) {
        Vec3 normal = hit.normal();
        if (normal.y() <= 1.0E-8) {
            return Double.NaN;
        }
        Vec3 point = hit.position();
        return point.y() - (normal.x() * (x - point.x()) + normal.z() * (z - point.z())) / normal.y();
    }

    private static Vec3 clipHardMovement(Entity entity, Vec3 movement, List<HardSurface> surfaces,
            SupportCandidate acceptedSupport, double currentY) {
        AABB entityBox = entity.getBoundingBox();
        if (acceptedSupport != null) {
            double targetFootY = Math.max(currentY, acceptedSupport.height());
            double lift = targetFootY - currentY + HARD_CONTACT_OFFSET;
            AABB liftedBox = entityBox.move(0.0, lift, 0.0);
            Vec3 horizontal = new Vec3(movement.x(), 0.0, movement.z());
            if (horizontal.lengthSqr() <= 1.0E-12) {
                return finiteMovement(movement, movement);
            }
            ObbGeometry entityObb = ObbGeometry.fromLocalBounds(liftedBox, new Matrix4f());
            List<HardSurface> blocking = new ArrayList<>(surfaces.size());
            for (int i = 0; i < surfaces.size(); i++) {
                HardSurface surface = surfaces.get(i);
                if (surface == acceptedSupport.surface()
                        || surface.geometry().worldBounds().maxY <= targetFootY + SUPPORT_SKIN) {
                    continue;
                }
                blocking.add(surface);
            }
            if (blocking.isEmpty()) {
                return finiteMovement(movement, movement);
            }
            Vec3 clippedHorizontal = sweepAndSlide(entityObb, horizontal, blocking);
            Vec3 combined = new Vec3(clippedHorizontal.x(), movement.y(), clippedHorizontal.z());
            return finiteMovement(constrainResolvedDirection(combined, movement, true), movement);
        }

        if (movement.lengthSqr() <= 1.0E-12) {
            return movement;
        }
        ObbGeometry entityObb = ObbGeometry.fromLocalBounds(entityBox, new Matrix4f());
        Vec3 clipped = sweepAndSlide(entityObb, movement, surfaces);
        return finiteMovement(constrainResolvedDirection(clipped, movement, false), movement);
    }

    private static Vec3 sweepAndSlide(ObbGeometry initialEntityObb, Vec3 movement, List<HardSurface> surfaces) {
        Vec3 remaining = removeInwardMovementFromInitialOverlaps(initialEntityObb, movement, surfaces);
        Vec3 resolved = Vec3.ZERO;
        for (int iteration = 0; iteration < HARD_SWEEP_ITERATIONS && remaining.lengthSqr() > 1.0E-12; iteration++) {
            ObbGeometry currentObb = initialEntityObb.translated(resolved);
            ObbGeometry.SweepHit earliest = null;
            for (int i = 0; i < surfaces.size(); i++) {
                ObbGeometry.SweepHit hit = currentObb.sweepAgainst(surfaces.get(i).geometry(), remaining).orElse(null);
                if (hit != null && (earliest == null || hit.time() < earliest.time())) {
                    earliest = hit;
                }
            }
            if (earliest == null) {
                resolved = resolved.add(remaining);
                break;
            }

            double safeTime = earliest.time();
            double movementLength = remaining.length();
            if (movementLength > HARD_CONTACT_OFFSET) {
                safeTime = Math.max(0.0, safeTime - HARD_CONTACT_OFFSET / movementLength);
            }
            Vec3 step = remaining.scale(safeTime);
            resolved = resolved.add(step);
            Vec3 leftover = remaining.scale(1.0 - safeTime);
            Vec3 normal = earliest.normal();
            if (normal.lengthSqr() > 1.0E-12) {
                Vec3 unitNormal = normal.normalize();
                double inward = leftover.dot(unitNormal);
                if (inward < 0.0) {
                    leftover = leftover.subtract(unitNormal.scale(inward));
                }
            }
            if (step.lengthSqr() <= 1.0E-14 && leftover.distanceToSqr(remaining) <= 1.0E-14) {
                break;
            }
            remaining = leftover;
        }
        return resolved;
    }

    private static Vec3 removeInwardMovementFromInitialOverlaps(ObbGeometry entityObb, Vec3 movement,
            List<HardSurface> surfaces) {
        Vec3 resolved = movement;
        for (int i = 0; i < surfaces.size(); i++) {
            ObbGeometry.Overlap overlap = entityObb.overlap(surfaces.get(i).geometry()).orElse(null);
            if (overlap == null || overlap.depth() <= HARD_CONTACT_OFFSET) {
                continue;
            }
            Vec3 normal = overlap.normal();
            if (normal.lengthSqr() <= 1.0E-12) {
                continue;
            }
            Vec3 unitNormal = normal.normalize();
            double inward = resolved.dot(unitNormal);
            if (inward < 0.0) {
                resolved = resolved.subtract(unitNormal.scale(inward));
            }
        }
        return resolved;
    }

    private static Vec3 constrainResolvedDirection(Vec3 resolved, Vec3 requested, boolean hasSupport) {
        Vec3 requestedHorizontal = new Vec3(requested.x(), 0.0, requested.z());
        Vec3 resolvedHorizontal = new Vec3(resolved.x(), 0.0, resolved.z());
        double requestedLength = requestedHorizontal.length();
        if (requestedLength <= 1.0E-12) {
            resolvedHorizontal = Vec3.ZERO;
        } else {
            Vec3 requestedDirection = requestedHorizontal.scale(1.0 / requestedLength);
            double projection = resolvedHorizontal.dot(requestedDirection);
            if (projection < 0.0) {
                resolvedHorizontal = resolvedHorizontal.subtract(requestedDirection.scale(projection));
            }
            double resolvedLength = resolvedHorizontal.length();
            if (resolvedLength > requestedLength) {
                resolvedHorizontal = resolvedHorizontal.scale(requestedLength / resolvedLength);
            }
        }
        double y = resolved.y();
        if (!hasSupport && (requested.y() == 0.0 || Math.signum(y) != Math.signum(requested.y()))) {
            y = 0.0;
        }
        return new Vec3(resolvedHorizontal.x(), y, resolvedHorizontal.z());
    }

    private static Vec3 clampFinite(Vec3 value, double maxLength) {
        if (value == null || !Double.isFinite(value.x()) || !Double.isFinite(value.y()) || !Double.isFinite(value.z())) {
            return Vec3.ZERO;
        }
        double length = value.length();
        return length > maxLength ? value.scale(maxLength / length) : value;
    }

    private static Vec3 finiteMovement(Vec3 value, Vec3 fallback) {
        return Double.isFinite(value.x()) && Double.isFinite(value.y()) && Double.isFinite(value.z())
                ? value
                : fallback;
    }

    private record EntityKey(String levelId, int entityId) {
        static EntityKey of(ServerLevel level, int entityId) {
            return new EntityKey(level.dimension().toString(), entityId);
        }
    }

    private record HardSurface(int carrierEntityId, UUID carrierUuid, ObbBoneState bone, ObbGeometry geometry) {
    }

    private record SupportCandidate(HardSurface surface, double height, Vec3 normal, double sampleDistanceSqr) {
        int carrierEntityId() {
            return surface.carrierEntityId();
        }
    }

    private record PendingSupport(SupportCandidate candidate, double preImpactVy) {
    }

    private record ActiveSupport(int carrierEntityId, UUID carrierUuid, ObbBoneKey boneKey, boolean carriesEntities,
            double height, long lastServerTick, long lastCarriedSnapshotGameTime) {
        ActiveSupport withCarriedSnapshot(long snapshotGameTime) {
            return new ActiveSupport(carrierEntityId, carrierUuid, boneKey, carriesEntities, height,
                    lastServerTick, snapshotGameTime);
        }
    }

    private record CarryContext(int passengerEntityId, int carrierEntityId) {
    }
}
