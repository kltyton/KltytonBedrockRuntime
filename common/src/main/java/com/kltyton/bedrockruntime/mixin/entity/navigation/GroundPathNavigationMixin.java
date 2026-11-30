package com.kltyton.bedrockruntime.mixin.entity.navigation;

import java.util.Optional;

import com.kltyton.bedrockruntime.server.navigation.MovingPlatformNavigationAdapter;

import net.minecraft.core.BlockPos;
import net.minecraft.core.SectionPos;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.entity.ai.navigation.GroundPathNavigation;
import net.minecraft.world.entity.ai.navigation.PathNavigation;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.pathfinder.Path;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/**
 * Integrates {@code CARRIES_ENTITIES} OBB moving platforms with vanilla {@link GroundPathNavigation}
 * target surface normalization and path update eligibility.
 */
@Mixin(GroundPathNavigation.class)
public abstract class GroundPathNavigationMixin extends PathNavigation {
    protected GroundPathNavigationMixin(Mob mob, Level level) {
        super(mob, level);
    }

    @Inject(method = "createPath(Lnet/minecraft/core/BlockPos;I)Lnet/minecraft/world/level/pathfinder/Path;",
            at = @At("HEAD"), cancellable = true)
    private void kltyton_bedrock_runtime$createPathToMovingPlatform(
            BlockPos pos, int accuracy, CallbackInfoReturnable<Path> cir) {
        if (pos == null) {
            return;
        }
        if (this.level.getChunkSource().getChunkNow(
                SectionPos.blockToSectionCoord(pos.getX()),
                SectionPos.blockToSectionCoord(pos.getZ())) == null) {
            return;
        }
        Optional<BlockPos> snapped = MovingPlatformNavigationAdapter.snapTargetToPlatform(this.mob, pos);
        if (snapped.isPresent()) {
            cir.setReturnValue(super.createPath(snapped.get(), accuracy));
        }
    }

    @Inject(method = "canUpdatePath", at = @At("RETURN"), cancellable = true)
    private void kltyton_bedrock_runtime$allowUpdateOnMovingPlatform(CallbackInfoReturnable<Boolean> cir) {
        if (!cir.getReturnValueZ() && MovingPlatformNavigationAdapter.isStandingOnPlatform(this.mob)) {
            cir.setReturnValue(true);
        }
    }
}
