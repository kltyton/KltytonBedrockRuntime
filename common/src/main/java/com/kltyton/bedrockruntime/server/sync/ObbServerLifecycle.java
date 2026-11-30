package com.kltyton.bedrockruntime.server.sync;

import com.kltyton.bedrockruntime.animation.lod.EntityLodScheduler;
import com.kltyton.bedrockruntime.server.collision.movement.ServerObbMovementSolver;
import com.kltyton.bedrockruntime.server.network.ObbReportValidation;
import com.kltyton.bedrockruntime.server.pose.ServerPoseEvaluator;
import com.kltyton.bedrockruntime.server.selection.ServerPartSelectionStore;
import com.kltyton.bedrockruntime.server.skill.keyframe.GeoKeyframeSkillDispatcher;
import com.kltyton.bedrockruntime.server.sync.contact.ServerObbContactStore;
import com.kltyton.bedrockruntime.server.sync.snapshot.ServerObbStore;
import com.kltyton.bedrockruntime.socket.runtime.BoneSocketRuntime;
import net.minecraft.server.MinecraftServer;

public final class ObbServerLifecycle {
    private ObbServerLifecycle() { }

    public static void tick(MinecraftServer server) {
        ServerPoseEvaluator.tick(server);
        BoneSocketRuntime.tick(server);
        ServerObbStore.tick(server);
        ServerObbMovementSolver.tick(server);
        ServerObbContactStore.tick(server);
        GeoKeyframeSkillDispatcher.tick(server);
        ServerPartSelectionStore.tick(server);
        ObbReportValidation.tick(server);
    }

    public static void clear() {
        ServerPoseEvaluator.clear();
        com.kltyton.bedrockruntime.server.physics.ragdoll.ServerRagdollWorld.clear();
        BoneSocketRuntime.clear();
        EntityLodScheduler.clearOverrides();
        GeoKeyframeSkillDispatcher.clear();
        ServerObbMovementSolver.clear();
        ServerObbContactStore.clear();
        ServerObbStore.clear();
        ServerPartSelectionStore.clear();
        ObbReportValidation.clear();
    }
}
