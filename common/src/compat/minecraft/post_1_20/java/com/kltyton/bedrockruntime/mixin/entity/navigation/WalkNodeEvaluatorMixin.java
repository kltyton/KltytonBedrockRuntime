package com.kltyton.bedrockruntime.mixin.entity.navigation;

import java.util.OptionalDouble;

import com.kltyton.bedrockruntime.server.navigation.AutoShapePathClassifier;
import com.kltyton.bedrockruntime.server.navigation.MovingPlatformNavigationAdapter;

import net.minecraft.core.BlockPos;
import net.minecraft.world.level.BlockGetter;
import net.minecraft.world.level.pathfinder.NodeEvaluator;
import net.minecraft.world.level.pathfinder.PathType;
import net.minecraft.world.level.pathfinder.PathfindingContext;
import net.minecraft.world.level.pathfinder.WalkNodeEvaluator;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/**
 * Integrates KBR {@code CompoundShape} ramps/blocks and {@code CARRIES_ENTITIES} moving OBB decks
 * into vanilla {@link WalkNodeEvaluator} floor height and node passability checks.
 */
@Mixin(WalkNodeEvaluator.class)
public abstract class WalkNodeEvaluatorMixin extends NodeEvaluator {

    @Inject(method = "getFloorLevel(Lnet/minecraft/world/level/BlockGetter;Lnet/minecraft/core/BlockPos;)D",
            at = @At("RETURN"), cancellable = true)
    private static void kltyton_bedrock_runtime$compoundFloorLevel(
            BlockGetter level, BlockPos pos, CallbackInfoReturnable<Double> cir) {
        OptionalDouble exact = AutoShapePathClassifier.exactFloorY(level, pos.below());
        if (exact.isPresent()) {
            cir.setReturnValue(exact.getAsDouble());
        }
    }

    @Inject(method = "getFloorLevel(Lnet/minecraft/core/BlockPos;)D",
            at = @At("RETURN"), cancellable = true)
    private void kltyton_bedrock_runtime$movingPlatformFloorLevel(
            BlockPos pos, CallbackInfoReturnable<Double> cir) {
        OptionalDouble platformY = MovingPlatformNavigationAdapter.platformFloorY(
                this.mob, pos.getX(), pos.getY(), pos.getZ());
        if (platformY.isPresent() && platformY.getAsDouble() > cir.getReturnValueD()) {
            cir.setReturnValue(platformY.getAsDouble());
        }
    }

    @Inject(method = "getPathType(Lnet/minecraft/world/level/pathfinder/PathfindingContext;III)Lnet/minecraft/world/level/pathfinder/PathType;",
            at = @At("RETURN"), cancellable = true)
    private void kltyton_bedrock_runtime$kbrWalkableNode(
            PathfindingContext context, int x, int y, int z, CallbackInfoReturnable<PathType> cir) {
        PathType vanilla = cir.getReturnValue();
        if (vanilla == PathType.OPEN || vanilla == PathType.WATER) {
            OptionalDouble platformY = MovingPlatformNavigationAdapter.platformFloorY(this.mob, x, y, z);
            if (platformY.isPresent()) {
                cir.setReturnValue(PathType.WALKABLE);
                return;
            }
        }
        if (vanilla == PathType.BLOCKED && context != null) {
            BlockPos pos = new BlockPos(x, y, z);
            if (AutoShapePathClassifier.isWalkableSlopeOrStep(context.level(), pos)) {
                cir.setReturnValue(PathType.WALKABLE);
            }
        }
    }
}
