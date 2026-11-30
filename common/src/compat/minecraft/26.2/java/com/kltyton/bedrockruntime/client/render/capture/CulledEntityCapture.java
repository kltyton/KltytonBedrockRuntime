package com.kltyton.bedrockruntime.client.render.capture;

import com.kltyton.bedrockruntime.animation.lod.EntityLodScheduler;
import com.kltyton.bedrockruntime.animation.lod.EvaluationLodTier;
import com.kltyton.bedrockruntime.api.entity.BoneHitboxEntity;
import com.kltyton.bedrockruntime.client.selection.model.VisualPartId;
import com.mojang.blaze3d.vertex.PoseStack;

import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.renderer.SubmitNodeStorage;
import net.minecraft.client.renderer.culling.Frustum;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;

/** Samples nearby culled models without sending their deferred draw tasks to the renderer, gated by LOD tier. */
public final class CulledEntityCapture {
    private CulledEntityCapture() { }

    public static AABB extendCullingBounds(AABB original, Entity entity, Frustum frustum,
            double cameraX, double cameraY, double cameraZ) {
        if (!(entity instanceof BoneHitboxEntity)
                || original.hasNaN() || original.getSize() == 0.0 || frustum.isVisible(original)) {
            return original;
        }
        EvaluationLodTier tier = EntityLodScheduler.clientTier(entity, cameraX, cameraY, cameraZ, false);
        if (tier == EvaluationLodTier.L3_DORMANT) {
            return original;
        }
        if (tier.tickInterval() > 1 && ((entity.tickCount + Math.abs(entity.getId())) % tier.tickInterval()) != 0) {
            return original;
        }

        AABB modelBounds = sampleIfNearby(entity, cameraX, cameraY, cameraZ);
        return modelBounds == null ? original : original.minmax(modelBounds.inflate(0.5));
    }

    /** Shares the same per-tick sample between frustum expansion and extraction rejection. */
    public static AABB sampleIfNearby(Entity entity, double cameraX, double cameraY, double cameraZ) {
        Minecraft minecraft = Minecraft.getInstance();
        ClientLevel level = minecraft.level;
        if (!(entity instanceof BoneHitboxEntity) || entity.isRemoved()
                || level == null || entity.level() != level) {
            return null;
        }
        EvaluationLodTier tier = EntityLodScheduler.clientTier(entity, cameraX, cameraY, cameraZ, false);
        if (tier == EvaluationLodTier.L3_DORMANT) {
            return null;
        }
        return ModelBoundsCapture.getOrSample(level, entity,
                () -> sample(minecraft, entity, new Vec3(cameraX, cameraY, cameraZ)));
    }

    public static void record(VisualPartId part, AABB renderBounds) {
        ModelBoundsCapture.record(part, renderBounds);
    }

    public static void clear() {
        ModelBoundsCapture.clear();
    }

    private static AABB sample(Minecraft minecraft, Entity entity, Vec3 camera) {
        var dispatcher = minecraft.getEntityRenderDispatcher();
        float partialTick = minecraft.getDeltaTracker().getGameTimeDeltaPartialTick(false);
        var state = dispatcher.extractEntity(entity, partialTick);
        return ModelBoundsCapture.capture(entity, camera, () -> {
            // Native collectors defer drawing; model/layer callbacks still produce the real collision geometry.
            dispatcher.submit(state, minecraft.gameRenderer.gameRenderState().levelRenderState.cameraRenderState,
                    state.x - camera.x, state.y - camera.y, state.z - camera.z,
                    new PoseStack(), new SubmitNodeStorage());
        });
    }
}
