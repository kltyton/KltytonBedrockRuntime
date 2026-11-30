package com.kltyton.bedrockruntime.mixin.entity.collision;

import com.kltyton.bedrockruntime.server.collision.movement.ServerObbMovementSolver;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;

import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.MoverType;
import net.minecraft.world.phys.Vec3;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * CN: 在逻辑服务端 Entity.move 的原版 collide 结果上追加连续 OBB 支撑与硬碰撞求解，使原版生物可踏上并停留在 OBB 平台上。
 * EN: Adds server-side continuous OBB support and hard collision resolution to vanilla collide inside Entity.move
 * so vanilla mobs can step onto and stand on OBB platforms.
 */
@Mixin(Entity.class)
public abstract class ServerEntityObbMovementMixin {
    @WrapOperation(
            method = "move",
            at = @At(
                    value = "INVOKE",
                    target = "Lnet/minecraft/world/entity/Entity;collide(Lnet/minecraft/world/phys/Vec3;)Lnet/minecraft/world/phys/Vec3;"))
    private Vec3 kltyton_bedrock_runtime$resolveServerEntityMovementAgainstObbs(Entity entity, Vec3 requestedMovement,
            Operation<Vec3> original) {
        Vec3 movement = original.call(entity, requestedMovement);
        return ServerObbMovementSolver.resolveMovement(entity, requestedMovement, movement);
    }

    @Inject(method = "move", at = @At("RETURN"))
    private void kltyton_bedrock_runtime$finishServerObbSupportedMovement(MoverType moverType, Vec3 movement,
            CallbackInfo callbackInfo) {
        ServerObbMovementSolver.finishMovement((Entity) (Object) this, movement);
    }
}
