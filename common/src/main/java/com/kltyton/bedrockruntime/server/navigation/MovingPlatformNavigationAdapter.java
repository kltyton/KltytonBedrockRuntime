package com.kltyton.bedrockruntime.server.navigation;

import java.util.List;
import java.util.Optional;
import java.util.OptionalDouble;

import com.kltyton.bedrockruntime.api.bone.attribute.ObbBoneAttribute;
import com.kltyton.bedrockruntime.api.bone.collision.ObbCollisionMode;
import com.kltyton.bedrockruntime.api.data.builtin.key.ObbBuiltinDataKeys;
import com.kltyton.bedrockruntime.geometry.obb.ObbGeometry;
import com.kltyton.bedrockruntime.server.sync.snapshot.ServerObbStore;

import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.entity.ai.control.MoveControl;
import net.minecraft.world.level.pathfinder.Path;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;

/**
 * Integrates KBR {@code CARRIES_ENTITIES} OBB moving platforms with vanilla {@code WalkNodeEvaluator}
 * and {@code PathNavigation}, enabling mobs to walk across and stay path-locked on moving decks.
 */
public final class MovingPlatformNavigationAdapter {
    private static final double MIN_DECK_NORMAL_Y = 0.55;
    private static final int MAX_TARGET_SNAP_DROP = 16;
    private static final double STANDING_Y_TOLERANCE = 0.35;
    private static final double[][] SAMPLE_OFFSETS = {
            {0.5, 0.5},
            {0.22, 0.22},
            {0.78, 0.22},
            {0.22, 0.78},
            {0.78, 0.78}
    };

    private MovingPlatformNavigationAdapter() {
    }

    /**
     * Queries whether any carrying OBB deck provides walkable support inside or immediately beneath
     * the pathfinding cell {@code (x, y, z)}, returning the highest deck surface Y if present.
     */
    public static OptionalDouble platformFloorY(Mob mob, int x, int y, int z) {
        if (mob == null || !(mob.level() instanceof ServerLevel level)) {
            return OptionalDouble.empty();
        }
        double minFloorY = y - 0.5;
        double maxFloorY = y + 0.65;
        AABB probeBox = new AABB(x, minFloorY - 0.25, z, x + 1.0, maxFloorY + 0.15, z + 1.0);
        List<Integer> candidateIds = ServerObbStore.queryEntitiesAabb(level, probeBox);
        if (candidateIds.isEmpty()) {
            return OptionalDouble.empty();
        }

        double highestY = Double.NEGATIVE_INFINITY;
        for (int i = 0; i < candidateIds.size(); i++) {
            int entityId = candidateIds.get(i);
            if (entityId == mob.getId()) {
                continue;
            }
            Entity carrier = level.getEntity(entityId);
            if (carrier == null || carrier.isRemoved()) {
                continue;
            }
            List<ServerObbStore.ServerObbPart> parts = ServerObbStore.parts(carrier);
            for (int p = 0; p < parts.size(); p++) {
                ServerObbStore.ServerObbPart part = parts.get(p);
                if (!isCarryingDeck(part)) {
                    continue;
                }
                ObbGeometry obb = part.geometry();
                if (!obb.worldBounds().intersects(probeBox) || !hasWalkableUpAxis(obb)) {
                    continue;
                }
                double rayTop = Math.max(maxFloorY + 0.15, obb.worldBounds().maxY + 0.05);
                double rayBottom = minFloorY - 0.1;
                for (double[] offset : SAMPLE_OFFSETS) {
                    Vec3 rayFrom = new Vec3(x + offset[0], rayTop, z + offset[1]);
                    Vec3 rayTo = new Vec3(x + offset[0], rayBottom, z + offset[1]);
                    double distSqr = obb.clipDistanceSqr(rayFrom, rayTo);
                    if (!Double.isFinite(distSqr)) {
                        continue;
                    }
                    double hitY = rayFrom.y - Math.sqrt(distSqr);
                    if (hitY >= minFloorY && hitY <= maxFloorY && hitY > highestY) {
                        highestY = hitY;
                    }
                }
            }
        }
        return Double.isFinite(highestY) ? OptionalDouble.of(highestY) : OptionalDouble.empty();
    }

    /**
     * Resolves a ground-navigation target onto a carrying OBB deck when the cell (or an air column
     * directly above the deck) has no vanilla solid block beneath it. Prevents vanilla
     * {@code GroundPathNavigation} surface normalization from dropping elevated OBB-supported
     * targets into pits or void beneath the platform.
     */
    public static Optional<BlockPos> snapTargetToPlatform(Mob mob, BlockPos target) {
        if (mob == null || target == null || !(mob.level() instanceof ServerLevel level)) {
            return Optional.empty();
        }
        int x = target.getX();
        int y = target.getY();
        int z = target.getZ();
        if (!level.isOutsideBuildHeight(y)) {
            if (!level.getBlockState(target).isAir()) {
                return Optional.empty();
            }
            if (platformFloorY(mob, x, y, z).isPresent()) {
                return Optional.of(target);
            }
        }
        BlockPos.MutableBlockPos cursor = new BlockPos.MutableBlockPos(x, y, z);
        for (int dy = 1; dy <= MAX_TARGET_SNAP_DROP; dy++) {
            int scanY = y - dy;
            if (level.isOutsideBuildHeight(scanY)) {
                break;
            }
            cursor.setY(scanY);
            if (!level.getBlockState(cursor).isAir()) {
                return Optional.empty();
            }
            if (platformFloorY(mob, x, scanY, z).isPresent()) {
                return Optional.of(cursor.immutable());
            }
        }
        return Optional.empty();
    }

    /**
     * Returns true when {@code mob}'s feet are directly supported by a {@code CARRIES_ENTITIES}
     * OBB deck, allowing ground navigation to keep updating paths while riding a moving platform.
     */
    public static boolean isStandingOnPlatform(Mob mob) {
        if (mob == null || !(mob.level() instanceof ServerLevel)) {
            return false;
        }
        int bx = mob.getBlockX();
        int by = mob.getBlockY();
        int bz = mob.getBlockZ();
        double mobY = mob.getY();
        OptionalDouble sameCell = platformFloorY(mob, bx, by, bz);
        if (sameCell.isPresent() && Math.abs(sameCell.getAsDouble() - mobY) <= STANDING_Y_TOLERANCE) {
            return true;
        }
        OptionalDouble aboveCell = platformFloorY(mob, bx, by + 1, bz);
        return aboveCell.isPresent() && Math.abs(aboveCell.getAsDouble() - mobY) <= STANDING_Y_TOLERANCE;
    }

    /**
     * When {@code mob} stands on a moving {@code CARRIES_ENTITIES} OBB platform, shifts the active
     * {@link MoveControl} wanted point by the carrier's single-tick frame motion so the mob tracks
     * the moving deck smoothly instead of oscillating or stepping off.
     */
    public static void compensateNavigation(Mob mob, Path activePath) {
        if (mob == null || activePath == null || activePath.isDone()
                || !(mob.level() instanceof ServerLevel level)) {
            return;
        }
        Vec3 foot = mob.position();
        AABB footBox = new AABB(foot.x - 0.5, foot.y - 0.6, foot.z - 0.5,
                foot.x + 0.5, foot.y + 0.25, foot.z + 0.5);
        List<Integer> candidateIds = ServerObbStore.queryEntitiesAabb(level, footBox);
        if (candidateIds.isEmpty()) {
            return;
        }
        Vec3 rayFrom = foot.add(0.0, 0.25, 0.0);
        Vec3 rayTo = foot.add(0.0, -0.65, 0.0);
        for (int i = 0; i < candidateIds.size(); i++) {
            int entityId = candidateIds.get(i);
            if (entityId == mob.getId()) {
                continue;
            }
            Entity carrier = level.getEntity(entityId);
            if (carrier == null || carrier.isRemoved()) {
                continue;
            }
            for (ServerObbStore.ServerObbPart part : ServerObbStore.parts(carrier)) {
                if (!isCarryingDeck(part)) {
                    continue;
                }
                double distSqr = part.geometry().clipDistanceSqr(rayFrom, rayTo);
                if (!Double.isFinite(distSqr)) {
                    continue;
                }
                Optional<ServerObbStore.PartMotion> motionOpt = ServerObbStore.partMotion(carrier, part.bone().key(), foot);
                if (motionOpt.isEmpty()) {
                    return;
                }
                Vec3 delta = motionOpt.get().movement();
                if (delta.lengthSqr() <= 1.0E-8 || delta.lengthSqr() > 16.0) {
                    return;
                }
                MoveControl control = mob.getMoveControl();
                if (control.hasWanted()) {
                    control.setWantedPosition(
                            control.getWantedX() + delta.x,
                            control.getWantedY() + delta.y,
                            control.getWantedZ() + delta.z,
                            control.getSpeedModifier());
                }
                return;
            }
        }
    }

    private static boolean isCarryingDeck(ServerObbStore.ServerObbPart part) {
        return part.bone().hasAttribute(ObbBoneAttribute.COLLISION)
                && part.bone().collisionMode() == ObbCollisionMode.HARD
                && part.bone().getData(ObbBuiltinDataKeys.CARRIES_ENTITIES).orElse(false);
    }

    private static boolean hasWalkableUpAxis(ObbGeometry obb) {
        for (Vec3 axis : obb.worldAxes()) {
            if (Math.abs(axis.y) >= MIN_DECK_NORMAL_Y) {
                return true;
            }
        }
        return false;
    }
}
