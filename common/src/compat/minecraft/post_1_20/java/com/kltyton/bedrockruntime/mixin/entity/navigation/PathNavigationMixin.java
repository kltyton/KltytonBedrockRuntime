package com.kltyton.bedrockruntime.mixin.entity.navigation;

import java.util.OptionalDouble;

import com.kltyton.bedrockruntime.server.navigation.MovingPlatformNavigationAdapter;

import net.minecraft.core.BlockPos;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.entity.ai.navigation.PathNavigation;
import net.minecraft.world.level.pathfinder.Path;
import net.minecraft.world.phys.Vec3;
import org.jetbrains.annotations.Nullable;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/**
 * Compensates vanilla {@link PathNavigation} / {@code MoveControl} wanted targets and reports
 * moving-platform floor heights and destination stability when a mob traverses a
 * {@code CARRIES_ENTITIES} OBB platform.
 */
@Mixin(PathNavigation.class)
public abstract class PathNavigationMixin {
    @Shadow
    @Final
    protected Mob mob;

    @Shadow
    protected @Nullable Path path;

    @Inject(method = "tick", at = @At("HEAD"))
    private void kltyton_bedrock_runtime$compensateMovingPlatform(CallbackInfo ci) {
        if (this.path != null) {
            MovingPlatformNavigationAdapter.compensateNavigation(this.mob, this.path);
        }
    }

    @Inject(method = "getGroundY", at = @At("RETURN"), cancellable = true)
    private void kltyton_bedrock_runtime$movingPlatformGroundY(Vec3 vec, CallbackInfoReturnable<Double> cir) {
        if (vec == null) {
            return;
        }
        BlockPos pos = BlockPos.containing(vec.x, vec.y, vec.z);
        OptionalDouble platformY = MovingPlatformNavigationAdapter.platformFloorY(
                this.mob, pos.getX(), pos.getY(), pos.getZ());
        if (platformY.isPresent() && platformY.getAsDouble() > cir.getReturnValueD()) {
            cir.setReturnValue(platformY.getAsDouble());
        }
    }

    @Inject(method = "isStableDestination", at = @At("RETURN"), cancellable = true)
    private void kltyton_bedrock_runtime$movingPlatformStableDestination(
            BlockPos pos, CallbackInfoReturnable<Boolean> cir) {
        if (!cir.getReturnValueZ() && pos != null
                && MovingPlatformNavigationAdapter.platformFloorY(
                        this.mob, pos.getX(), pos.getY(), pos.getZ()).isPresent()) {
            cir.setReturnValue(true);
        }
    }
}
