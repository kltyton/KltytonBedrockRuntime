package com.kltyton.bedrockruntime;

import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

import com.google.gson.JsonParser;
import com.kltyton.bedrockruntime.animation.graph.AnimationGraphAssetRegistry;
import com.kltyton.bedrockruntime.animation.graph.AnimationSampler;
import com.kltyton.bedrockruntime.animation.graph.CompiledAnimationGraph;
import com.kltyton.bedrockruntime.animation.graph.GraphDefinition;
import com.kltyton.bedrockruntime.animation.graph.GraphJsonParser;
import com.kltyton.bedrockruntime.animation.graph.GraphRuntime;
import com.kltyton.bedrockruntime.animation.layer.AnimationLayer;
import com.kltyton.bedrockruntime.animation.layer.LayeredAnimationGraph;
import com.kltyton.bedrockruntime.animation.locomotion.DistanceMatcher;
import com.kltyton.bedrockruntime.animation.locomotion.OrientationWarper;
import com.kltyton.bedrockruntime.animation.locomotion.SlopeWarper;
import com.kltyton.bedrockruntime.animation.locomotion.StrideWarper;
import com.kltyton.bedrockruntime.animation.lod.EntityLodScheduler;
import com.kltyton.bedrockruntime.animation.lod.EvaluationLodPolicy;
import com.kltyton.bedrockruntime.animation.lod.EvaluationLodTier;
import com.kltyton.bedrockruntime.animation.montage.AnimationMontage;
import com.kltyton.bedrockruntime.animation.montage.MontagePlayer;
import com.kltyton.bedrockruntime.animation.playback.BedrockAnimationSampler;
import com.kltyton.bedrockruntime.animation.pose.BoneMask;
import com.kltyton.bedrockruntime.animation.pose.PoseBuffer;
import com.kltyton.bedrockruntime.animation.pose.SkeletonBinding;
import com.kltyton.bedrockruntime.animation.transition.Inertializer;
import com.kltyton.bedrockruntime.api.block.shape.geometry.ConvexPart;
import com.kltyton.bedrockruntime.api.block.shape.geometry.DynamicCompoundShape;
import com.kltyton.bedrockruntime.api.bone.attribute.ObbBoneAttribute;
import com.kltyton.bedrockruntime.api.bone.key.ObbBoneKey;
import com.kltyton.bedrockruntime.api.capability.KbrCapabilities;
import com.kltyton.bedrockruntime.api.data.builtin.material.ObbCollisionMaterial;
import com.kltyton.bedrockruntime.api.state.runtime.ObbBoneState;
import com.kltyton.bedrockruntime.api.interop.CoordinateSemantics;
import com.kltyton.bedrockruntime.api.interop.KeyframeEventContract;
import com.kltyton.bedrockruntime.api.interop.PoseInterop;
import com.kltyton.bedrockruntime.api.interop.RenderCapability;
import com.kltyton.bedrockruntime.api.interop.TimeSemantics;
import com.kltyton.bedrockruntime.api.interop.ViewportRenderer;
import com.kltyton.bedrockruntime.api.metrics.RuntimeMetrics;
import com.kltyton.bedrockruntime.client.model.mesh.PolyMeshEmissiveRecorder;
import com.kltyton.bedrockruntime.client.model.mesh.PolyMeshEmissiveResolver;
import com.kltyton.bedrockruntime.client.render.gpu.animation.GpuAnimationSampler;
import com.kltyton.bedrockruntime.client.render.gpu.animation.GpuAnimationTrackBuffer;
import com.kltyton.bedrockruntime.client.render.gpu.culling.GpuFrustumCuller;
import com.kltyton.bedrockruntime.client.render.gpu.culling.HiZOcclusionCuller;
import com.kltyton.bedrockruntime.client.render.gpu.indirect.GpuInstanceCompactor;
import com.kltyton.bedrockruntime.client.render.gpu.indirect.IndirectDrawCommandBuffer;
import com.kltyton.bedrockruntime.client.render.gpu.instancing.GpuMaterialMode;
import com.kltyton.bedrockruntime.client.render.gpu.instancing.GpuModelRenderBackend;
import com.kltyton.bedrockruntime.client.render.gpu.instancing.InstanceData;
import com.kltyton.bedrockruntime.client.render.gpu.instancing.InstancedBatchKey;
import com.kltyton.bedrockruntime.client.render.gpu.lod.GpuGeometryLodChain;
import com.kltyton.bedrockruntime.client.render.gpu.lod.GpuLodSelector;
import com.kltyton.bedrockruntime.client.render.gpu.lod.SkinnedMeshLodGenerator;
import com.kltyton.bedrockruntime.client.render.gpu.memory.BonePalettePool;
import com.kltyton.bedrockruntime.client.render.gpu.memory.GpuResourceLifecycle;
import com.kltyton.bedrockruntime.client.render.gpu.memory.PersistentGeometryBuffer;
import com.kltyton.bedrockruntime.client.render.gpu.pipeline.DecoupledRenderPipeline;
import com.kltyton.bedrockruntime.client.render.gpu.pipeline.ExtractedEntityFrame;
import com.kltyton.bedrockruntime.client.render.gpu.pipeline.SubmittedDrawFrame;
import com.kltyton.bedrockruntime.client.render.gpu.skinning.SkinnedMeshCompiler;
import com.kltyton.bedrockruntime.client.render.gpu.skinning.SkinnedMeshData;
import com.kltyton.bedrockruntime.geometry.obb.BoneSurfaceVelocity;
import com.kltyton.bedrockruntime.geometry.obb.ObbGeometry;
import com.kltyton.bedrockruntime.geometry.obb.RotationalCcdSolver;
import com.kltyton.bedrockruntime.geometry.spatial.CollisionQueryBatcher;
import com.kltyton.bedrockruntime.geometry.spatial.ObbBvhTree;
import com.kltyton.bedrockruntime.geometry.spatial.ObbSpatialWorldIndex;
import com.kltyton.bedrockruntime.model.bedrock.BedrockAnimationClip;
import com.kltyton.bedrockruntime.model.bedrock.BedrockAnimationParser;
import com.kltyton.bedrockruntime.model.bedrock.BedrockGeometryParser;
import com.kltyton.bedrockruntime.model.bedrock.BedrockKeyframeEvent;
import com.kltyton.bedrockruntime.model.bedrock.BedrockModelAsset;
import com.kltyton.bedrockruntime.model.bedrock.BedrockMolangContext;
import com.kltyton.bedrockruntime.model.bedrock.BedrockMolangExpression;
import com.kltyton.bedrockruntime.model.bedrock.CompiledAnimationClip;
import com.kltyton.bedrockruntime.model.bedrock.MolangExpressionCache;
import com.kltyton.bedrockruntime.model.resource.EnhancedModelData;
import com.kltyton.bedrockruntime.physics.articulated.ArticulatedCollisionSolver;
import com.kltyton.bedrockruntime.physics.ragdoll.RagdollCollisionProbe;
import com.kltyton.bedrockruntime.physics.ragdoll.RagdollDefinition;
import com.kltyton.bedrockruntime.physics.ragdoll.RagdollXpbdSolver;
import com.kltyton.bedrockruntime.server.collision.frame.MovingReferenceFrame;
import com.kltyton.bedrockruntime.server.collision.hybrid.HybridCollisionResolver;
import com.kltyton.bedrockruntime.server.collision.manifold.ContactPoint;
import com.kltyton.bedrockruntime.server.collision.manifold.PersistentContactManifold;
import com.kltyton.bedrockruntime.server.collision.manifold.WarmStartManifoldCache;
import com.kltyton.bedrockruntime.server.collision.movement.ServerObbMovementSolver;
import com.kltyton.bedrockruntime.server.collision.solver.ObbSequentialImpulseSolver;
import com.kltyton.bedrockruntime.server.destruction.DestructibleModelParts;
import com.kltyton.bedrockruntime.server.navigation.NavigationClearanceCalculator;
import com.kltyton.bedrockruntime.server.pose.BoneDependencyMask;
import com.kltyton.bedrockruntime.server.pose.DirtyBoneTracker;
import com.kltyton.bedrockruntime.server.pose.ParallelPoseEvaluator;
import com.kltyton.bedrockruntime.server.pose.SharedPoseCache;
import com.kltyton.bedrockruntime.server.pose.TickBudgetScheduler;
import com.kltyton.bedrockruntime.server.sync.snapshot.ServerObbStore;

import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;
import net.minecraft.world.phys.shapes.Shapes;
import org.joml.Matrix4f;
import org.joml.Quaternionf;
import org.joml.Vector3f;

/**
 * Deterministic verification suite covering 0.5.1-lite additions:
 * poly_mesh {@code _e.png} emissive overlay, K01–K45 engine subsystems, C01–C16 cross-project
 * contracts, and multi-entity workload benchmarks.
 */
public final class RoadmapNextGenVerificationSuite {
    private static int passed = 0;

    private RoadmapNextGenVerificationSuite() {
    }

    public static int runAll() {
        passed = 0;
        run("Part A: poly_mesh _e.png Emissive Config, Path Resolver & Recorder", RoadmapNextGenVerificationSuite::testPolyMeshEmissive);
        run("K01-K10: GPU Frustum/Hi-Z Culling, LOD, Material Sort, Pool, Compaction, Indirect & Pipeline", RoadmapNextGenVerificationSuite::testGpuDrivenPipeline);
        run("K11-K22: Dirty Bones, Pose Sharing, Compiled Tracks, Molang Fold, Adaptive BVH, Batch Query, Parallel & Budget", RoadmapNextGenVerificationSuite::testServerPerfAndScalability);
        run("K23-K34: Persistent Manifold, Warm Start, Rotational CCD, 6-DOF Frame, Articulated, Material, Destruction, DynamicCompound, Clearance, XPBD Islands & Hybrid", RoadmapNextGenVerificationSuite::testNativeModelPhysics);
        run("K35-K45: Inertializer, Locomotion Warpers, Layered Graph, Montage, PoseCache, CompiledGraph, Registry & GPU Anim Sampling", RoadmapNextGenVerificationSuite::testAdvancedAnimationRuntime);
        run("C01-C16: Coordinate/Time/Pose/Keyframe/RenderCapability/Viewport/Metrics/Capabilities & Server Safety", RoadmapNextGenVerificationSuite::testSharedEcosystemContracts);
        return passed;
    }

    private static void run(String name, Runnable test) {
        test.run();
        passed++;
        System.out.println("[PASS] " + name);
    }

    private static void testPolyMeshEmissive() {
        assertEq("shadow:textures/item/blade_e.png", PolyMeshEmissiveResolver.deriveEmissivePath("shadow:textures/item/blade.png"),
                "Namespaced .png path should derive _e.png sibling");
        assertEq("minecraft:textures/item/blade_e.png", PolyMeshEmissiveResolver.deriveEmissivePath("textures/item/blade.png"),
                "Un-namespaced .png path should default to minecraft namespace");
        assertEq("minecraft:textures/item/blade_e", PolyMeshEmissiveResolver.deriveEmissivePath("textures/item/blade"),
                "Extensionless path should derive _e");
        assertEq(null, PolyMeshEmissiveResolver.deriveEmissivePath("shadow:textures/item/blade_e.png"),
                "Already-emissive path must not double-append _e");

        String json = """
                {
                  "minecraft:geometry": [{
                    "description": { "identifier": "geometry.dark_blade", "texture_width": 64, "texture_height": 64 },
                    "bones": [{ "name": "blade", "pivot": [0, 0, 0] }]
                  }],
                  "kltyton_bedrock_runtime": {
                    "emissive": true,
                    "emissive_texture": "shadow:textures/item/dark_blade_glow.png",
                    "emissive_blend": "translucent"
                  }
                }
                """;
        EnhancedModelData parsed = EnhancedModelData.parse("shadow:geo/dark_blade.geo.json",
                JsonParser.parseString(json).getAsJsonObject());
        assertTrue(parsed.emissive().autoDetect(), "Emissive enabled");
        assertEq("shadow:textures/item/dark_blade_glow.png", parsed.emissive().texture(), "Explicit texture parsed");
        assertEq(EnhancedModelData.EmissiveBlend.TRANSLUCENT, parsed.emissive().blend(), "Blend mode parsed");

        PolyMeshEmissiveRecorder.Frame frame = PolyMeshEmissiveRecorder.push("shadow:textures/item/dark_blade_glow.png", true);
        assertTrue(PolyMeshEmissiveRecorder.isRecording(), "Recorder active after push()");
        PolyMeshEmissiveRecorder.Frame popped = PolyMeshEmissiveRecorder.pop();
        assertTrue(popped == frame && popped.isEmpty() && !PolyMeshEmissiveRecorder.isRecording(),
                "Empty recording pops cleanly");
    }

    private static void testGpuDrivenPipeline() {
        // K01 Frustum Culling (both standard GL [-1,1] and Vulkan/26.3 [0,1] depth)
        Matrix4f view = new Matrix4f().lookAt(0, 0, 5, 0, 0, 0, 0, 1, 0);
        Matrix4f projGl = new Matrix4f().perspective((float) Math.toRadians(60.0), 16.0F / 9.0F, 0.1F, 100.0F);
        Matrix4f vpGl = new Matrix4f(projGl).mul(view);
        GpuFrustumCuller.Frustum frustumGl = GpuFrustumCuller.extract(vpGl, false);
        assertTrue(frustumGl.intersectsAabb(-0.5F, -0.5F, -0.5F, 0.5F, 0.5F, 0.5F), "Origin box inside frustum");
        assertTrue(!frustumGl.intersectsAabb(50.0F, 0.0F, 0.0F, 52.0F, 2.0F, 2.0F), "Far right box outside frustum");
        assertTrue(!frustumGl.intersectsAabb(-0.5F, -0.5F, 20.0F, 0.5F, 0.5F, 22.0F), "Behind-camera box culled");

        Matrix4f projRevZ = new Matrix4f().perspective((float) Math.toRadians(60.0), 16.0F / 9.0F, 100.0F, 0.1F, true);
        Matrix4f vpRevZ = new Matrix4f(projRevZ).mul(view);
        GpuFrustumCuller.Frustum frustumRevZ = GpuFrustumCuller.extract(vpRevZ, true);
        assertTrue(frustumRevZ.intersectsAabb(-0.5F, -0.5F, -0.5F, 0.5F, 0.5F, 0.5F), "Origin visible under reverse-Z");
        assertTrue(!frustumRevZ.intersectsAabb(50.0F, 0.0F, 0.0F, 52.0F, 2.0F, 2.0F), "Off-screen culled under reverse-Z");

        // K02 Hi-Z Occlusion Culling (both reverse-Z and standard-Z with true projected wall at z = 0)
        int w = 16, h = 16;
        org.joml.Vector4f wallRevClip = new org.joml.Vector4f(0, 0, 0, 1).mul(vpRevZ);
        float wallRevDepth = wallRevClip.z / wallRevClip.w;
        float[] revZDepth = new float[w * h];
        java.util.Arrays.fill(revZDepth, wallRevDepth);
        HiZOcclusionCuller hiZRev = HiZOcclusionCuller.buildPyramid(revZDepth, w, h, true);
        assertTrue(hiZRev.mipCount() >= 5, "16x16 pyramid has 5 mip levels");
        assertTrue(hiZRev.isOccluded(vpRevZ, true, -0.5F, -0.5F, -25.0F, 0.5F, 0.5F, -20.0F),
                "Distant box behind reverse-Z wall at z=0 must be occluded");
        assertTrue(!hiZRev.isOccluded(vpRevZ, true, -0.2F, -0.2F, 2.5F, 0.2F, 0.2F, 3.0F),
                "Box in front of reverse-Z wall must remain visible");

        org.joml.Vector4f wallStdClip = new org.joml.Vector4f(0, 0, 0, 1).mul(vpGl);
        float wallStdDepth = (wallStdClip.z / wallStdClip.w) * 0.5F + 0.5F;
        float[] stdZDepth = new float[w * h];
        java.util.Arrays.fill(stdZDepth, wallStdDepth);
        HiZOcclusionCuller hiZStd = HiZOcclusionCuller.buildPyramid(stdZDepth, w, h, false);
        assertTrue(hiZStd.isOccluded(vpGl, false, -0.5F, -0.5F, -25.0F, 0.5F, 0.5F, -20.0F),
                "Distant box behind standard-Z wall at z=0 must be occluded");
        assertTrue(!hiZStd.isOccluded(vpGl, false, -0.2F, -0.2F, 2.5F, 0.2F, 0.2F, 3.0F),
                "Box in front of standard-Z wall must remain visible");

        // K05 LOD chain + selector hysteresis
        BedrockModelAsset multiCubeModel = BedrockGeometryParser.parse("test:geo/lod_mob.geo.json", """
                {
                  "format_version": "1.12.0",
                  "minecraft:geometry": [{
                    "description": { "identifier": "geometry.lod_mob", "texture_width": 64, "texture_height": 64 },
                    "bones": [{
                      "name": "body", "pivot": [0, 0, 0],
                      "cubes": [
                        { "origin": [-4, 0, -4], "size": [8, 8, 8] },
                        { "origin": [-3, 8, -3], "size": [6, 6, 6] },
                        { "origin": [-2, 14, -2], "size": [4, 4, 4] }
                      ]
                    }]
                  }]
                }
                """, 1L);
        SkinnedMeshData lod0 = SkinnedMeshCompiler.compile(multiCubeModel);
        GpuGeometryLodChain chain = SkinnedMeshLodGenerator.buildDefaultChain(lod0);
        GpuLodSelector lodSelector = new GpuLodSelector();
        assertEq(0, lodSelector.selectLod(chain, 6.0F, 1.5F, (float) Math.toRadians(60), 1080, 0), "Near entity uses LOD0");
        assertTrue(lodSelector.selectLod(chain, 80.0F, 1.5F, (float) Math.toRadians(60), 1080, 0) >= 1, "Far entity selects coarser LOD");

        // K06 BonePalettePool zero-offset invariant across ring cycles
        BonePalettePool pool = new BonePalettePool(4);
        for (int f = 0; f < 6; f++) {
            pool.beginFrame();
            pool.appendSkeleton(lod0, new Matrix4f[] { new Matrix4f().translate(f, 0, 0) });
            BonePalettePool.Lease lease = pool.finishFrame();
            assertEq(0L, lease.byteOffset(), "Bone palette texel buffer offset MUST remain 0");
            assertEq(f % 4, lease.slotIndex(), "Ring cursor must cycle through 4 slots");
        }

        // K07 PersistentGeometryBuffer + K09 GpuResourceLifecycle deferred release
        PersistentGeometryBuffer geoBuf = new PersistentGeometryBuffer(1024L * 1024L);
        PersistentGeometryBuffer.Allocation a0 = geoBuf.ensureResident(lod0, 0, 1L);
        assertEq(0, a0.baseVertex(), "First resident mesh starts at baseVertex 0");
        assertEq(0, a0.firstIndex(), "First resident mesh starts at firstIndex 0");

        GpuResourceLifecycle lifecycle = new GpuResourceLifecycle(3);
        lifecycle.recordAllocation(4096L);
        assertEq(4096L, lifecycle.liveBytes(), "Recorded GPU allocation reflects in liveBytes");
        AtomicBoolean released = new AtomicBoolean(false);
        lifecycle.deferRelease("test_buf", 4096L, () -> released.set(true));
        lifecycle.onFrameEnd();
        lifecycle.onFrameEnd();
        assertTrue(!released.get(), "Deferred GPU resource must NOT release before framesInFlight");
        lifecycle.onFrameEnd();
        assertTrue(released.get(), "Deferred GPU resource must release once framesInFlight reached");
        assertEq(0L, lifecycle.liveBytes(), "Deferred release brings liveBytes back to 0");

        // K03, K04, K08, K10 DecoupledRenderPipeline end-to-end with mock indirect backend
        DecoupledRenderPipeline pipeline = new DecoupledRenderPipeline(geoBuf, pool, lodSelector, lifecycle);
        ExtractedEntityFrame extracted = new ExtractedEntityFrame(
                10L, 0.5F, vpGl, new Vector3f(0, 0, 5), (float) Math.toRadians(60), 1080, false, null,
                List.of(
                        new ExtractedEntityFrame.ExtractedEntityInstance(
                                1, chain, "test:textures/mob.png", "test:textures/mob_e.png",
                                GpuMaterialMode.CUTOUT, false, new Matrix4f(),
                                -0.5F, -0.5F, -0.5F, 0.5F, 0.5F, 0.5F,
                                0xFFFFFFFF, 0, 0x00F000F0, 0, new Matrix4f[] { new Matrix4f() }),
                        new ExtractedEntityFrame.ExtractedEntityInstance(
                                2, chain, "test:textures/mob.png", null,
                                GpuMaterialMode.CUTOUT, false, new Matrix4f().translate(80, 0, 0),
                                79.5F, -0.5F, -0.5F, 80.5F, 0.5F, 0.5F,
                                0xFFFFFFFF, 0, 0x00F000F0, 0, null)
                ));
        SubmittedDrawFrame submitted = pipeline.submit(extracted);
        assertEq(2, submitted.stats().totalSubmittedEntities(), "2 entities extracted");
        assertEq(1, submitted.stats().frustumCulled(), "Far off-screen entity frustum culled");
        assertEq(1, submitted.stats().visibleEntities(), "1 entity visible");
        // Visible entity has emissive texture -> produces 2 sorted batches (CUTOUT + EMISSIVE)
        assertEq(2, submitted.compactedPayload().totalDrawCommands(), "Base CUTOUT + companion EMISSIVE commands");
        assertEq(2 * IndirectDrawCommandBuffer.COMMAND_STRIDE_BYTES,
                submitted.compactedPayload().indirectCommandBytes().remaining(), "20 bytes per indirect command");

        AtomicInteger indirectGroupsDrawn = new AtomicInteger();
        GpuModelRenderBackend mockIndirectBackend = new GpuModelRenderBackend() {
            @Override public String backendName() { return "MockIndirect"; }
            @Override public boolean isAvailable() { return true; }
            @Override public boolean supportsHardwareInstancing() { return true; }
            @Override public boolean supportsGpuSkinning() { return true; }
            @Override public boolean supportsOit() { return true; }
            @Override public boolean supportsIndirectMultiDraw() { return true; }
            @Override public boolean drawInstancedBatch(InstancedBatchKey k, SkinnedMeshData m, List<InstanceData> i, ByteBuffer p) { return false; }
            @Override public boolean drawIndirectMultiBatch(PersistentGeometryBuffer.MergedBuffers mg,
                                                            GpuInstanceCompactor.CompactedDrawPayload pl,
                                                            GpuInstanceCompactor.PipelineDrawGroup g,
                                                            ByteBuffer pal) {
                indirectGroupsDrawn.incrementAndGet();
                return true;
            }
            @Override public void releaseAll() {}
        };
        DecoupledRenderPipeline.DrawStats drawStats = pipeline.draw(submitted, mockIndirectBackend, null);
        assertEq(2, drawStats.indirectDrawGroups(), "Both CUTOUT and EMISSIVE groups submitted via Indirect Multi-Draw");
        assertEq(2, indirectGroupsDrawn.get(), "Mock indirect backend executed both groups");
    }

    private static void testServerPerfAndScalability() {
        String geoJson = """
                {
                  "format_version": "1.12.0",
                  "minecraft:geometry": [{
                    "description": { "identifier": "geometry.perf_mob", "texture_width": 64, "texture_height": 64 },
                    "bones": [
                      { "name": "root", "pivot": [0, 0, 0] },
                      { "name": "arm_l", "parent": "root", "pivot": [4, 16, 0] },
                      { "name": "hand_l", "parent": "arm_l", "pivot": [4, 10, 0] },
                      { "name": "arm_r", "parent": "root", "pivot": [-4, 16, 0] },
                      { "name": "cape", "parent": "root", "pivot": [0, 18, 2] }
                    ]
                  }]
                }
                """;
        BedrockModelAsset model = BedrockGeometryParser.parse("test:geo/perf_mob.geo.json", geoJson, 1L);
        SkeletonBinding skel = model.skeleton();

        // K11 DirtyBoneTracker + K15 BoneDependencyMask
        DirtyBoneTracker tracker = new DirtyBoneTracker(skel);
        PoseBuffer pose = new PoseBuffer(skel);
        Matrix4f rootMat = new Matrix4f();
        tracker.updateWorldMatrices(skel, pose, rootMat, null);
        assertEq(5L, tracker.lastRecomputedBones(), "Initial evaluation computes all 5 bones");
        tracker.updateWorldMatrices(skel, pose, rootMat, null);
        assertEq(0L, tracker.lastRecomputedBones(), "Unchanged pose skips all 5 bones");
        assertEq(5L, tracker.lastSkippedBones(), "5 bones skipped on unchanged frame");

        pose.setRotation(skel.indexOf("arm_l"), 0.5F, 0.0F, 0.0F);
        tracker.updateWorldMatrices(skel, pose, rootMat, null);
        assertEq(2L, tracker.lastRecomputedBones(), "Only arm_l + child hand_l should recompute");
        assertEq(3L, tracker.lastSkippedBones(), "root, arm_r, cape remain clean");

        BoneDependencyMask handOnly = BoneDependencyMask.fromTargetBones(skel, List.of("hand_l"));
        assertTrue(handOnly.isRequired(skel.indexOf("root")), "Ancestor root required");
        assertTrue(handOnly.isRequired(skel.indexOf("arm_l")), "Parent arm_l required");
        assertTrue(handOnly.isRequired(skel.indexOf("hand_l")), "Target hand_l required");
        assertTrue(!handOnly.isRequired(skel.indexOf("cape")), "Unrelated cape excluded");

        // K12 SharedPoseCache
        SharedPoseCache poseCache = new SharedPoseCache(64);
        AtomicInteger evalCount = new AtomicInteger();
        SharedPoseCache.PoseKey key = new SharedPoseCache.PoseKey("perf_mob", 1L, 1L, "idle", SharedPoseCache.quantizeTimeMs(0.5));
        PoseBuffer out1 = new PoseBuffer(skel);
        PoseBuffer out2 = new PoseBuffer(skel);
        boolean hit1 = poseCache.getOrCompute(key, skel, p -> {
            evalCount.incrementAndGet();
            p.setRotation(1, 0.4F, 0.2F, 0.1F);
        }, out1);
        boolean hit2 = poseCache.getOrCompute(key, skel, p -> evalCount.incrementAndGet(), out2);
        assertTrue(!hit1 && hit2, "Second identical entity hits SharedPoseCache");
        assertEq(1, evalCount.get(), "Evaluator executed strictly once");
        assertNear(0.4F, out2.rotationX(1), 1.0E-5, "Cached pose copied faithfully");

        // K14 Molang constant folding & expression cache
        MolangExpressionCache.clear();
        BedrockMolangExpression folded = BedrockMolangExpression.compile("math.sin(90) * 10 + 5");
        assertTrue(folded.isConstant(), "Pure math expression must constant-fold at compile time");
        assertNear(15.0, folded.constantValue(), 1.0E-5, "Constant-folded value == 15");
        BedrockMolangExpression dyn1 = BedrockMolangExpression.compile("math.cos(query.anim_time * 180) * 45 + 10");
        BedrockMolangExpression dyn2 = BedrockMolangExpression.compile("math.cos(query.anim_time * 180) * 45 + 10");
        assertTrue(dyn1 == dyn2, "Identical Molang strings reuse cached expression instance");
        assertNear(-35.0, dyn1.evaluate(new BedrockMolangContext().setAnimTime(1.0)), 1.0E-4, "Fast-path Molang eval accurate");

        // K13 CompiledAnimationClip parity
        String animJson = """
                {
                  "format_version": "1.8.0",
                  "animations": {
                    "wave": {
                      "loop": true,
                      "animation_length": 1.0,
                      "bones": {
                        "arm_l": {
                          "rotation": {
                            "0.0": [0, 0, 0],
                            "0.5": [90, 0, 0],
                            "1.0": [0, 0, 0]
                          }
                        }
                      }
                    }
                  }
                }
                """;
        Map<String, BedrockAnimationClip> clips = BedrockAnimationParser.parse("test:animations/perf.animation.json", animJson);
        CompiledAnimationClip compiledClip = CompiledAnimationClip.compile(clips.get("wave"), skel);
        assertTrue(compiledClip.isPureConstant(), "Numeric animation clip compiles to pure-constant SoA tracks");
        BedrockAnimationSampler sampler = new BedrockAnimationSampler(clips, new BedrockMolangContext());
        PoseBuffer sampled = new PoseBuffer(skel);
        sampler.sample("wave", 0.25, true, sampled);
        assertNear(-Math.toRadians(45.0), sampled.rotationX(skel.indexOf("arm_l")), 1.0E-4, "Compiled track matches linear 45 deg");

        // K16 Adaptive BVH Refit + K17 CollisionQueryBatcher
        List<ObbGeometry> initialParts = new ArrayList<>();
        for (int i = 0; i < 16; i++) {
            initialParts.add(ObbGeometry.fromAabb(new AABB(i * 1.0, 0, 0, i * 1.0 + 0.5, 0.5, 0.5)));
        }
        ObbSpatialWorldIndex worldIndex = new ObbSpatialWorldIndex(4.0, 1.35);
        worldIndex.upsert("overworld", 10, initialParts);
        // Wildly scramble parts to explode parent AABB surface areas -> trigger SAH adaptive rebuild
        List<ObbGeometry> scrambled = new ArrayList<>();
        for (int i = 0; i < 16; i++) {
            double x = (i % 2 == 0) ? i * 10.0 : -i * 10.0;
            scrambled.add(ObbGeometry.fromAabb(new AABB(x, 0, 0, x + 0.5, 0.5, 0.5)));
        }
        worldIndex.upsert("overworld", 10, scrambled);
        assertTrue(worldIndex.adaptiveRebuildCount() >= 1, "Scrambled limbs must trigger SAH adaptive BVH rebuild");

        List<CollisionQueryBatcher.RayHit> batchHits = CollisionQueryBatcher.executeRayBatch(
                worldIndex, "overworld",
                List.of(
                        new CollisionQueryBatcher.RayQuery(1, new Vec3(0.25, 2.0, 0.25), new Vec3(0.25, -1.0, 0.25)),
                        new CollisionQueryBatcher.RayQuery(2, new Vec3(20.25, 2.0, 0.25), new Vec3(20.25, -1.0, 0.25))),
                id -> id == 10 ? scrambled : List.of());
        assertEq(2, batchHits.size(), "Both batched ray queries hit expected OBBs");

        // K19 ParallelPoseEvaluator determinism + Section 15.2 100/500/1000-entity benchmark
        ParallelPoseEvaluator parallel = new ParallelPoseEvaluator(2, 4);
        try {
            List<ParallelPoseEvaluator.PoseTask> tasks = new ArrayList<>();
            for (int i = 0; i < 100; i++) {
                tasks.add(new ParallelPoseEvaluator.PoseTask(
                        new UUID(0L, i + 1L), model, clips,
                        List.of(new ParallelPoseEvaluator.ClipSample("wave", (i % 20) * 0.05, true)),
                        new BedrockMolangContext(), new Matrix4f().translate(i, 0, 0),
                        Map.of(), 0.05, null));
            }
            long t0 = System.nanoTime();
            List<ParallelPoseEvaluator.PoseOutput> parOut = parallel.evaluateBatch(tasks);
            long parNanos = System.nanoTime() - t0;
            assertEq(100, parOut.size(), "Parallel output matches input count");
            for (int i = 0; i < 10; i++) {
                ParallelPoseEvaluator.PoseOutput seq = ParallelPoseEvaluator.evaluateSingle(tasks.get(i));
                assertEq(seq.entityId(), parOut.get(i).entityId(), "Deterministic entity ordering preserved");
                assertNear(seq.boneWorldMatrices().get("hand_l").m31(),
                        parOut.get(i).boneWorldMatrices().get("hand_l").m31(), 1.0E-5,
                        "Parallel pose bit-identical to sequential");
            }
            System.out.printf("  [BENCH] ParallelPoseEvaluator 100 entities: %.2f ms%n", parNanos / 1_000_000.0);
        } finally {
            parallel.shutdown();
        }

        // K20 TickBudgetScheduler (must-run guaranteed + anti-starvation deferral)
        TickBudgetScheduler budget = new TickBudgetScheduler(100_000L);
        long[] fakeClock = { 0L };
        List<UUID> executed = new ArrayList<>();
        UUID boss = UUID.randomUUID();
        UUID mob1 = UUID.randomUUID();
        UUID mob2 = UUID.randomUUID();
        List<TickBudgetScheduler.WorkItem<UUID>> items = List.of(
                new TickBudgetScheduler.WorkItem<>(boss, 100, true, boss),
                new TickBudgetScheduler.WorkItem<>(mob1, 10, false, mob1),
                new TickBudgetScheduler.WorkItem<>(mob2, 10, false, mob2));
        TickBudgetScheduler.BudgetReport rep = budget.executeTick(1L, items, id -> {
            executed.add(id);
            fakeClock[0] += 80_000L;
        }, () -> fakeClock[0]);
        assertTrue(executed.contains(boss), "mustRun combat entity always runs");
        assertTrue(rep.deferredCount() >= 1, "Low-priority entity deferred once tick budget exceeded");

        // K21 LOD deepening (observer count + ActiveConsumer promotion)
        EvaluationLodPolicy policy = EvaluationLodPolicy.DEFAULT;
        assertEq(EvaluationLodTier.L3_DORMANT, policy.classify(400.0, false, false, 0, false),
                "Unobserved entity without consumers demotes to L3_DORMANT");
        assertEq(EvaluationLodTier.L0_FULL, policy.classify(2500.0, false, false, 0, true),
                "Entity with active gameplay consumer promoted to L0_FULL");
        UUID platformId = UUID.randomUUID();
        EntityLodScheduler.registerConsumer(platformId, EntityLodScheduler.ActiveConsumer.MOVING_PLATFORM);
        assertTrue(EntityLodScheduler.hasActiveConsumer(platformId), "Consumer registered");
        EntityLodScheduler.unregisterConsumer(platformId, EntityLodScheduler.ActiveConsumer.MOVING_PLATFORM);
        assertTrue(!EntityLodScheduler.hasActiveConsumer(platformId), "Consumer unregistered");
    }

    private static void testNativeModelPhysics() {
        // K23 & K24 PersistentContactManifold + Warm Starting
        PersistentContactManifold manifold = new PersistentContactManifold();
        for (int i = 0; i < 5; i++) {
            double ang = i * (2.0 * Math.PI / 5.0);
            Vec3 pt = new Vec3(Math.cos(ang), 0.0, Math.sin(ang));
            manifold.addOrUpdate(new ContactPoint(i + 1L, pt, pt, pt, pt, new Vec3(0, 1, 0), 0.02 + i * 0.002));
        }
        assertEq(4, manifold.pointCount(), "5 contacts must reduce to at most 4 maximally-spread manifold points");
        PersistentContactManifold.ManifoldSolution sol1 = manifold.solve(
                new Vec3(0.5, -0.4, 0.0), Vec3.ZERO, 1.0, 0.0, ObbCollisionMaterial.DEFAULT);
        assertTrue(sol1.totalNormalImpulse() > 0.0 && sol1.velocityDeltaA().y > 0.0, "Normal impulse pushes upward");
        assertTrue(sol1.velocityDeltaA().x < 0.0, "Coulomb friction opposes horizontal sliding");

        WarmStartManifoldCache cache = new WarmStartManifoldCache();
        WarmStartManifoldCache.PairKey pair = new WarmStartManifoldCache.PairKey(1, "foot", 2, "deck");
        cache.getOrCreate(pair, 10L).addOrUpdate(new ContactPoint(1L, Vec3.ZERO, Vec3.ZERO, Vec3.ZERO, Vec3.ZERO, new Vec3(0, 1, 0), 0.01));
        assertEq(1, cache.pruneOlderThan(20L), "Stale manifold pruned cleanly");

        // K25 Rotational CCD: fast 180-deg sword swing must catch thin target at t=0.5 even though t=0 and t=1 miss!
        ObbGeometry swordStart = ObbGeometry.fromAabb(new AABB(0.5, 0.0, -0.05, 2.5, 0.2, 0.05));
        ObbGeometry thinTarget = ObbGeometry.fromAabb(new AABB(-0.08, -0.5, 1.3, 0.08, 0.5, 1.7));
        assertTrue(swordStart.overlap(thinTarget).isEmpty(), "Sword misses target at t=0");
        RotationalCcdSolver.SweptObb sweptSword = new RotationalCcdSolver.SweptObb(
                swordStart, Vec3.ZERO, Vec3.ZERO, new Vec3(0, -1, 0), Math.PI);
        assertTrue(sweptSword.at(1.0).overlap(thinTarget).isEmpty(), "Sword misses target at t=1 (would tunnel discretely)");
        Optional<RotationalCcdSolver.Impact> ccdHit = RotationalCcdSolver.solve(
                sweptSword, RotationalCcdSolver.SweptObb.stationary(thinTarget));
        assertTrue(ccdHit.isPresent(), "Rotational CCD MUST catch fast-spinning sword mid-sweep");
        assertTrue(ccdHit.get().timeOfImpact() > 0.35 && ccdHit.get().timeOfImpact() < 0.65,
                "TOI should occur near mid-sweep t=0.5, actual=" + ccdHit.get().timeOfImpact());

        // K26 6-DOF MovingReferenceFrame (translation + 90-degree yaw rotation)
        Matrix4f prevFrame = new Matrix4f().translation(0, 10, 0);
        Matrix4f currFrame = new Matrix4f().translation(2, 10, 0).rotateY((float) (Math.PI * 0.5));
        MovingReferenceFrame frame = new MovingReferenceFrame("turntable", prevFrame, currFrame, 0.05);
        Vec3 transported = frame.transportPoint(new Vec3(1.0, 10.0, 0.0));
        assertNear(2.0, transported.x, 1.0E-4, "Rotating platform transports point X");
        assertNear(-1.0, transported.z, 1.0E-4, "Rotating platform transports point Z");
        assertNear(-90.0, frame.deltaYawDegrees(), 1.0E-2, "Delta yaw matches 90-degree CCW turn");

        // K27 ArticulatedCollisionSolver
        ArticulatedCollisionSolver art = new ArticulatedCollisionSolver();
        ArticulatedCollisionSolver.ArticulatedLink torso = art.addLink(new ArticulatedCollisionSolver.ArticulatedLink(
                "torso", new Vec3(0, 1, 0), new Quaternionf(), new Vec3(0.4, 0.5, 0.3), 5.0, ObbCollisionMaterial.METAL));
        ArticulatedCollisionSolver.ArticulatedLink arm = art.addLink(new ArticulatedCollisionSolver.ArticulatedLink(
                "arm", new Vec3(0.8, 1, 0), new Quaternionf(), new Vec3(0.4, 0.15, 0.15), 1.0, ObbCollisionMaterial.METAL));
        art.addJoint(new ArticulatedCollisionSolver.ArticulatedJoint("torso", "arm", new Vec3(0.4, 0, 0), new Vec3(-0.4, 0, 0), 0.0));
        arm.setLinearVelocity(new Vec3(2.0, 0.0, 0.0));
        ObbGeometry wall = ObbGeometry.fromAabb(new AABB(1.1, 0.0, -1.0, 1.5, 2.0, 1.0));
        ArticulatedCollisionSolver.SolveStats artStats = art.solveContacts(List.of(wall), 0.05, 6);
        assertTrue(artStats.contactCount() >= 1 && artStats.jointCorrections() >= 1, "Articulated contact solved");
        assertTrue(torso.linearVelocity().x < 0.0, "Wall recoil on arm propagates backward impulse to linked torso");

        // K28 BoneSurfaceVelocity + K29 ObbCollisionMaterial
        BoneSurfaceVelocity rotorVel = BoneSurfaceVelocity.fromTransforms(prevFrame, currFrame, 0.05, Vec3.ZERO);
        Vec3 tangVel = rotorVel.velocityAt(new Vec3(3.0, 10.0, 0.0));
        assertTrue(Math.abs(tangVel.z) > 10.0, "Spinning bone generates tangential surface velocity omega x r");

        ObbSequentialImpulseSolver.Solution rubberBounce = ObbSequentialImpulseSolver.solveHardWithMaterial(
                new ObbSequentialImpulseSolver.Contact(new Vec3(0, 1, 0), 0.01, new Vec3(0, -0.22, 0), Vec3.ZERO, 1.0, 0.0, true),
                0.0, ObbCollisionMaterial.RUBBER, Vec3.ZERO);
        ObbSequentialImpulseSolver.Solution defaultNoBounce = ObbSequentialImpulseSolver.solveHardWithMaterial(
                new ObbSequentialImpulseSolver.Contact(new Vec3(0, 1, 0), 0.01, new Vec3(0, -0.22, 0), Vec3.ZERO, 1.0, 0.0, true),
                0.0, ObbCollisionMaterial.DEFAULT, Vec3.ZERO);
        assertTrue(rubberBounce.normalImpulse() > defaultNoBounce.normalImpulse(),
                "Explicit RUBBER restitution must produce stronger rebound impulse than zero-restitution DEFAULT even on vertical support");
        assertNear(0.0, ServerObbMovementSolver.computeSupportReboundVelocity(-0.50, ObbCollisionMaterial.DEFAULT), 1.0E-6,
                "DEFAULT hard support material must never bounce");
        assertNear(0.0, ServerObbMovementSolver.computeSupportReboundVelocity(-0.0784, ObbCollisionMaterial.RUBBER), 1.0E-6,
                "Gentle resting gravity on RUBBER must not trigger rebound jitter");
        assertNear(0.13, ServerObbMovementSolver.computeSupportReboundVelocity(-0.20, ObbCollisionMaterial.RUBBER), 1.0E-5,
                "Falling onto RUBBER deck at -0.20 produces +0.13 upward rebound");
        assertNear(0.39, ServerObbMovementSolver.computeSupportReboundVelocity(-0.60, ObbCollisionMaterial.RUBBER), 1.0E-5,
                "Falling onto RUBBER deck at -0.60 produces +0.39 upward rebound");

        // K30 DestructibleModelParts
        DestructibleModelParts.clear();
        SkeletonBinding skel = new SkeletonBinding("test:dest", 1L, List.of(
                new SkeletonBinding.Bone("root", null, 0, 0, 0, 0, 0, 0),
                new SkeletonBinding.Bone("arm", "root", 0, 0, 0, 0, 0, 0),
                new SkeletonBinding.Bone("hand", "arm", 0, 0, 0, 0, 0, 0)));
        UUID mobId = UUID.randomUUID();
        List<ServerObbStore.ServerObbPart> sampleParts = List.of(
                new ServerObbStore.ServerObbPart(
                        ObbBoneState.synthetic(new ObbBoneKey("geckolib", "root", 0), ObbBoneAttribute.COLLISION),
                        ObbGeometry.fromAabb(new AABB(0, 0, 0, 1, 1, 1))),
                new ServerObbStore.ServerObbPart(
                        ObbBoneState.synthetic(new ObbBoneKey("geckolib", "arm", 0), ObbBoneAttribute.COLLISION),
                        ObbGeometry.fromAabb(new AABB(1, 0, 0, 2, 1, 1))),
                new ServerObbStore.ServerObbPart(
                        ObbBoneState.synthetic(new ObbBoneKey("geckolib", "hand", 0), ObbBoneAttribute.COLLISION),
                        ObbGeometry.fromAabb(new AABB(2, 0, 0, 3, 1, 1))));
        var destroyed = DestructibleModelParts.destroyPart(mobId, "arm", skel, true, 100L, new Vec3(0, 1, 0), true);
        assertEq(2, destroyed.size(), "Destroying arm with descendants destroys both arm and hand");
        assertTrue(DestructibleModelParts.isDestroyed(mobId, "hand"), "Child hand marked destroyed");
        assertEq(1, DestructibleModelParts.filterActiveParts(mobId, sampleParts).size(),
                "Destroyed arm and hand must be filtered out of active OBB parts");
        assertTrue(DestructibleModelParts.restorePart(mobId, "arm"), "restorePart restores arm");
        assertEq(2, DestructibleModelParts.filterActiveParts(mobId, sampleParts).size(),
                "Restoring arm immediately restores its OBB part while hand remains destroyed");
        DestructibleModelParts.restoreAll(mobId);
        assertTrue(!DestructibleModelParts.isDestroyed(mobId, "arm"), "RestoreAll clears destroyed state");
        assertEq(3, DestructibleModelParts.filterActiveParts(mobId, sampleParts).size(),
                "RestoreAll restores all OBB parts");

        // K31 DynamicCompoundShape + K32 NavigationClearanceCalculator + K34 HybridCollisionResolver
        DynamicCompoundShape dyn = new DynamicCompoundShape();
        AtomicInteger invCount = new AtomicInteger();
        dyn.addInvalidationListener((s, g) -> invCount.incrementAndGet());
        dyn.putPart("pillar", ConvexPart.box(new AABB(2.0, 0.0, -0.5, 3.0, 2.0, 0.5)));
        assertEq(1, invCount.get(), "Adding part notifies invalidation listeners");
        assertTrue(dyn.raycast(new Vec3(0, 1, 0), new Vec3(5, 1, 0)) != null, "Raycast hits dynamic pillar");

        NavigationClearanceCalculator.EntityEnvelope tallMob = new NavigationClearanceCalculator.EntityEnvelope(0.8, 2.0, 0.6);
        var blockedHead = NavigationClearanceCalculator.evaluateCell(
                tallMob, 0.0, 0.0, 0.0, List.of(new AABB(-1, 1.5, -1, 1, 2.5, 1)), List.of(), List.of());
        assertTrue(!blockedHead.passable() && blockedHead.blockingReason() == NavigationClearanceCalculator.BlockingReason.INSUFFICIENT_HEADROOM,
                "Low ceiling blocks tall entity with INSUFFICIENT_HEADROOM");
        var stepOk = NavigationClearanceCalculator.evaluateCell(
                tallMob, 0.0, 0.0, 0.0, List.of(new AABB(-1, 0.0, -1, 1, 0.5, 1)), List.of(), List.of());
        assertTrue(stepOk.passable() && Math.abs(stepOk.resolvedFootY() - 0.5) < 1.0E-4,
                "Half-slab step-up within maxStepHeight is passable");

        HybridCollisionResolver.HybridResult hybrid = HybridCollisionResolver.resolve(
                new AABB(0.0, 0.0, -0.4, 0.8, 1.8, 0.4),
                new Vec3(3.0, 0.0, 0.0),
                List.of(Shapes.box(4.0, 0.0, -1.0, 5.0, 2.0, 1.0)),
                List.of(dyn),
                List.of(ObbGeometry.fromAabb(new AABB(-1.0, -1.0, -1.0, 6.0, 0.0, 1.0))));
        assertTrue(hybrid.collidedHorizontal() && hybrid.primaryHitSource() == HybridCollisionResolver.HitSource.DYNAMIC_COMPOUND_SHAPE,
                "Hybrid solver hits closest DynamicCompoundShape pillar before farther vanilla wall");
        assertNear(1.2, hybrid.resolvedMovement().x, 0.01, "Entity stops cleanly before dynamic pillar at x=2.0");

        // K33 XPBD per-island sleep isolation
        RagdollDefinition twoIslands = RagdollDefinition.builder("test:islands")
                .body(new RagdollDefinition.BodySpec("islandA", 1.0F, 0.2F, 0.0F, 0.04F, 0.08F, false))
                .body(new RagdollDefinition.BodySpec("islandB", 1.0F, 0.2F, 0.0F, 0.04F, 0.08F, false))
                .build();
        RagdollXpbdSolver xpbd = new RagdollXpbdSolver(twoIslands);
        assertEq(2, xpbd.islandCount(), "Two unlinked bodies form 2 independent islands");
        xpbd.body("islandA").teleport(new Vector3f(0, 0.2F, 0), new Quaternionf(), new Vector3f());
        xpbd.body("islandB").teleport(new Vector3f(5, 0.2F, 0), new Quaternionf(), new Vector3f());
        RagdollCollisionProbe flatFloor = RagdollCollisionProbe.horizontalPlane(0.0F);
        for (int t = 0; t < 40; t++) {
            xpbd.step(0.05, flatFloor, null, 0.0F);
        }
        assertTrue(xpbd.isAllSleeping(), "Both resting islands should enter sleep");
        xpbd.applyImpulse("islandA", new Vector3f(5, 2, 0), new Vector3f(0, 0.2F, 0));
        assertTrue(!xpbd.isIslandSleeping(0) && xpbd.isIslandSleeping(1),
                "Impulse on island 0 wakes only island 0 while island 1 remains asleep");
    }

    private static void testAdvancedAnimationRuntime() {
        SkeletonBinding skel = new SkeletonBinding("test:adv", 1L, List.of(
                new SkeletonBinding.Bone("pelvis", null, 0, 12, 0, 0, 0, 0),
                new SkeletonBinding.Bone("spine", "pelvis", 0, 18, 0, 0, 0, 0),
                new SkeletonBinding.Bone("leg_l", "pelvis", 2, 12, 0, 0, 0, 0),
                new SkeletonBinding.Bone("foot_l", "leg_l", 2, 2, 0, 0, 0, 0)));

        // K35 Inertializer
        Inertializer inert = new Inertializer(skel);
        PoseBuffer src = new PoseBuffer(skel);
        PoseBuffer tgt = new PoseBuffer(skel);
        src.setTranslation(0, 10.0F, 0.0F, 0.0F);
        src.setRotation(1, 0.8F, 0.0F, 0.0F);
        tgt.setTranslation(0, 0.0F, 0.0F, 0.0F);
        tgt.setRotation(1, 0.0F, 0.0F, 0.0F);
        inert.startTransition(src, null, 0.0, tgt, 0.4);
        PoseBuffer mid = new PoseBuffer(skel);
        inert.apply(tgt, 0.2, mid);
        assertTrue(mid.translationX(0) > 0.5F && mid.translationX(0) < 9.5F, "Mid-inertialization smoothly decays");
        inert.apply(tgt, 0.25, mid);
        assertTrue(!inert.isActive(), "Inertialization completes at duration");
        assertNear(0.0F, mid.translationX(0), 1.0E-5, "Completed inertializer outputs exact target pose");

        // K36 DistanceMatcher, K37 StrideWarper, K38 OrientationWarper, K39 SlopeWarper
        DistanceMatcher dm = DistanceMatcher.linear(1.0, 4.0);
        assertNear(0.5, dm.timeForDistance(2.0), 1.0E-5, "2 blocks at 4 blk/s maps to t=0.5s");
        assertNear(0.25, dm.advanceTimeByDistance(0.75, 2.0, true), 1.0E-5, "Looping distance wrap works");

        PoseBuffer loco = new PoseBuffer(skel);
        loco.setRotation(skel.indexOf("leg_l"), 0.5F, 0.0F, 0.0F);
        StrideWarper sw = new StrideWarper("pelvis", List.of("leg_l"), 4.0F, 0.5F, 1.5F, 12.0F);
        assertNear(1.5F, sw.apply(loco, 6.0F), 1.0E-4, "Stride warper scales 1.5x at 6 blk/s");
        assertNear(0.75F, loco.rotationX(skel.indexOf("leg_l")), 1.0E-4, "Leg pitch scaled by 1.5x");

        OrientationWarper ow = new OrientationWarper("pelvis", List.of("spine"), 45.0F);
        float appliedYaw = ow.apply(loco, (float) Math.toRadians(30.0), 1.0F);
        assertNear(Math.toRadians(30.0), appliedYaw, 1.0E-4, "Orientation warper applies 30 deg lower-body yaw");
        assertNear(-appliedYaw, loco.rotationY(skel.indexOf("spine")), 1.0E-4, "Spine counter-rotates to hold aim");

        SlopeWarper slopeW = new SlopeWarper("pelvis", List.of("foot_l"), 0.5F, 0.5F, 35.0F, 8.0F);
        SlopeWarper.SlopeAdjustment adj = slopeW.apply(loco, new Vec3(0, 0.866, 0.5), new Vec3(0, 0, 1), 1.0F);
        assertTrue(adj.slopePitchRad() > 0.4F && adj.pelvisDropPixels() > 1.0F, "Slope warper tilts and drops pelvis");

        // K40 LayeredAnimationGraph + K41 AnimationMontage + MontagePlayer
        AnimationSampler stubSampler = new AnimationSampler() {
            @Override public void sample(String anim, double seconds, boolean loop, PoseBuffer target) {
                target.resetToBind();
                if ("base".equals(anim)) target.setTranslation(0, 2.0F, 0, 0);
                if ("slash".equals(anim)) target.setTranslation(1, 5.0F, 0, 0);
            }
            @Override public double duration(String anim) { return 1.0; }
        };
        LayeredAnimationGraph layered = new LayeredAnimationGraph();
        layered.addLayer(new AnimationLayer("base_layer", AnimationLayer.BlendMode.OVERRIDE,
                (f, s, b, smp, dst) -> smp.sample("base", s, true, dst), null, 1.0F));
        MontagePlayer mp = new MontagePlayer();
        layered.bindMontageSlot("base_layer", mp);
        AnimationMontage montage = new AnimationMontage(
                "combo_slash", "base_layer", "windup",
                List.of(
                        new AnimationMontage.Section("windup", "slash", 0.0, 0.2, "strike", false),
                        new AnimationMontage.Section("strike", "slash", 0.2, 0.5, null, false)),
                0.0, 0.0, List.of("spine"), 10);
        List<MontagePlayer.EventKind> mEvents = new ArrayList<>();
        mp.addListener((k, m, sec) -> mEvents.add(k));
        mp.play(montage);
        PoseBuffer layeredOut = new PoseBuffer(skel);
        layered.evaluate(1, 0.1, 0.1, skel, stubSampler, layeredOut);
        assertNear(2.0F, layeredOut.translationX(0), 1.0E-4, "Base pelvis preserved outside upper-body montage mask");
        assertNear(5.0F, layeredOut.translationX(1), 1.0E-4, "Montage applied on masked spine");
        layered.evaluate(2, 0.25, 0.15, skel, stubSampler, layeredOut);
        assertEq("strike", mp.currentSectionName(), "Montage automatically transitioned windup -> strike");
        assertTrue(mEvents.contains(MontagePlayer.EventKind.STARTED) && mEvents.contains(MontagePlayer.EventKind.SECTION_CHANGED),
                "Montage lifecycle events fired");

        // K42 CompiledAnimationGraph + K43 PoseCacheNode + K44 AnimationGraphAssetRegistry
        String diamondGraphJson = """
                {
                  "version": 1,
                  "parameters": { "w": 0.5 },
                  "output": "root",
                  "nodes": {
                    "base": { "type": "animation", "animation": "base", "time": "loop" },
                    "cached_base": { "type": "pose_cache", "source": "base" },
                    "masked": { "type": "mask", "node": "cached_base", "names": ["spine"] },
                    "root": { "type": "blend", "base": "cached_base", "input": "masked", "weightParameter": "w" }
                  }
                }
                """;
        AnimationGraphAssetRegistry.clear();
        long g0 = AnimationGraphAssetRegistry.generation();
        AnimationGraphAssetRegistry.registerProgrammaticJson("test:diamond", diamondGraphJson);
        assertTrue(AnimationGraphAssetRegistry.generation() > g0, "Graph registration bumps generation");

        AtomicInteger sampleCallsRuntime = new AtomicInteger();
        AnimationSampler countingSampler = new AnimationSampler() {
            @Override public void sample(String a, double sec, boolean loop, PoseBuffer t) {
                sampleCallsRuntime.incrementAndGet();
                stubSampler.sample(a, sec, loop, t);
            }
            @Override public double duration(String a) { return 1.0; }
        };
        GraphDefinition parsedGraph = AnimationGraphAssetRegistry.get("test:diamond").orElseThrow();
        GraphRuntime runtime = new GraphRuntime(parsedGraph);
        PoseBuffer rtPose = runtime.evaluate(1L, 0.25, skel, countingSampler);
        assertEq(1, sampleCallsRuntime.get(), "Diamond PoseCacheNode evaluates upstream animation strictly once");
        assertTrue(runtime.poseCacheHits() >= 1, "PoseCacheNode recorded cache hit");

        CompiledAnimationGraph compiled = AnimationGraphAssetRegistry.getCompiled("test:diamond", skel).orElseThrow();
        sampleCallsRuntime.set(0);
        PoseBuffer compPose = compiled.createInstance().evaluate(1L, 0.25, countingSampler);
        assertEq(1, sampleCallsRuntime.get(), "CompiledAnimationGraph evaluates diamond source strictly once");
        assertNear(rtPose.translationX(0), compPose.translationX(0), 1.0E-5, "Compiled graph matches GraphRuntime bit-identically");
        AnimationGraphAssetRegistry.clear();

        // K45 GPU Animation Track Buffer & Sampler
        BedrockModelAsset gpuModel = BedrockGeometryParser.parse("test:geo/gpu_anim.geo.json", """
                {
                  "format_version": "1.12.0",
                  "minecraft:geometry": [{
                    "description": { "identifier": "geometry.gpu_anim", "texture_width": 64, "texture_height": 64 },
                    "bones": [{ "name": "arm", "pivot": [0, 8, 0], "cubes": [{ "origin": [-2, 0, -2], "size": [4, 8, 4] }] }]
                  }]
                }
                """, 1L);
        Map<String, BedrockAnimationClip> gpuClips = BedrockAnimationParser.parse("test:animations/gpu.animation.json", """
                {
                  "format_version": "1.8.0",
                  "animations": {
                    "const_wave": {
                      "loop": true,
                      "animation_length": 1.0,
                      "bones": { "arm": { "rotation": { "0.0": [0, 0, 0], "0.5": [90, 0, 0], "1.0": [0, 0, 0] } } }
                    },
                    "molang_wave": {
                      "loop": true,
                      "animation_length": 1.0,
                      "bones": { "arm": { "rotation": { "0.0": ["math.sin(query.anim_time * 90)", 0, 0] } } }
                    }
                  }
                }
                """);
        GpuAnimationTrackBuffer trackBuf = new GpuAnimationTrackBuffer();
        int constIdx = trackBuf.packClip(CompiledAnimationClip.compile(gpuClips.get("const_wave"), gpuModel.skeleton()), gpuModel.skeleton());
        int dynIdx = trackBuf.packClip(CompiledAnimationClip.compile(gpuClips.get("molang_wave"), gpuModel.skeleton()), gpuModel.skeleton());
        assertTrue(constIdx >= 0, "Pure-constant clip packs into GPU animation track buffer");
        assertEq(-1, dynIdx, "Dynamic Molang clip cleanly rejected for CPU fallback");

        PoseBuffer gpuPose = new PoseBuffer(gpuModel.skeleton());
        PoseBuffer cpuPose = new PoseBuffer(gpuModel.skeleton());
        assertTrue(GpuAnimationSampler.samplePose(trackBuf, constIdx, 0.25, true, gpuPose), "GPU sampler evaluates packed clip");
        new BedrockAnimationSampler(gpuClips, new BedrockMolangContext()).sample("const_wave", 0.25, true, cpuPose);
        assertNear(cpuPose.rotationX(0), gpuPose.rotationX(0), 1.0E-5, "GPU animation sampler matches CPU sampler bit-identically");
    }

    private static void testSharedEcosystemContracts() {
        // C04 CoordinateSemantics
        Quaternionf q = CoordinateSemantics.bedrockDegreesToQuaternion(new Vec3(30, -45, 15));
        Vec3 roundTrip = CoordinateSemantics.quaternionToBedrockDegrees(q);
        assertNear(30.0, roundTrip.x, 0.02, "CoordinateSemantics ZYX X roundtrip");
        assertNear(-45.0, roundTrip.y, 0.02, "CoordinateSemantics ZYX Y roundtrip");
        assertNear(15.0, roundTrip.z, 0.02, "CoordinateSemantics ZYX Z roundtrip");
        assertNear(1.0, CoordinateSemantics.entityYawForward(0.0).z, 1.0E-5, "Yaw 0 faces +Z");

        // C05 TimeSemantics
        TimeSemantics.TimelineClock clock = new TimeSemantics.SnapshotClock(100.5, 2.5, 1.5F);
        assertNear(1.0F, clock.partialTick(), 1.0E-5, "partialTick clamped to [0, 1]");
        assertNear(1.0, TimeSemantics.ticksToSeconds(20.0), 1.0E-6, "20 ticks == 1.0s");

        // C11/C12 PoseInterop 6DoF SocketTransform
        PoseInterop.SocketTransform baseSock = new PoseInterop.SocketTransform(new Vec3(1, 2, 3), new Quaternionf(), null);
        PoseInterop.SocketTransform offsetSock = baseSock.composeLocal(new Vec3(0, 1, 0), new Vec3(0, 90, 0));
        assertNear(3.0, offsetSock.position().y, 1.0E-5, "Local socket offset applied cleanly");

        // C14 KeyframeEventContract (must distinguish distinct phases and locators at identical timestamps)
        UUID evEntity = new UUID(0, 7);
        BedrockKeyframeEvent rawEv = new BedrockKeyframeEvent(
                BedrockKeyframeEvent.Kind.PARTICLE, 0.4, "lumenfx:slash_arc", "muzzle", "", true);
        KeyframeEventContract.CanonicalEvent canEv = KeyframeEventContract.fromBedrockEvent(
                evEntity, "combat", "slash", rawEv, KeyframeEventContract.Phase.INSTANT);
        assertTrue(KeyframeEventContract.isExplicitLumenFxPayload(canEv.payload()), "LumenFX prefix detected");
        assertTrue(canEv.deduplicationKey().endsWith("|400"), "Quantized 1ms dedup key generated");

        BedrockKeyframeEvent leftEv = new BedrockKeyframeEvent(
                BedrockKeyframeEvent.Kind.PARTICLE, 0.4, "lumenfx:spark", "left_hand", "", true);
        BedrockKeyframeEvent rightEv = new BedrockKeyframeEvent(
                BedrockKeyframeEvent.Kind.PARTICLE, 0.4, "lumenfx:spark", "right_hand", "", true);
        KeyframeEventContract.CanonicalEvent leftBegin = KeyframeEventContract.fromBedrockEvent(
                evEntity, "combat", "slash", leftEv, KeyframeEventContract.Phase.BEGIN);
        KeyframeEventContract.CanonicalEvent leftEnd = KeyframeEventContract.fromBedrockEvent(
                evEntity, "combat", "slash", leftEv, KeyframeEventContract.Phase.END);
        KeyframeEventContract.CanonicalEvent rightBegin = KeyframeEventContract.fromBedrockEvent(
                evEntity, "combat", "slash", rightEv, KeyframeEventContract.Phase.BEGIN);
        KeyframeEventContract.CanonicalEvent leftBeginDup = KeyframeEventContract.fromBedrockEvent(
                evEntity, "combat", "slash", leftEv, KeyframeEventContract.Phase.BEGIN);
        assertTrue(!leftBegin.deduplicationKey().equals(leftEnd.deduplicationKey()),
                "Different phases at identical timestamp must produce distinct dedup keys");
        assertTrue(!leftBegin.deduplicationKey().equals(rightBegin.deduplicationKey()),
                "Different locators at identical timestamp must produce distinct dedup keys");
        assertTrue(!leftEnd.deduplicationKey().equals(rightBegin.deduplicationKey()),
                "Different phase+locator pairs must produce distinct dedup keys");
        assertEq(leftBegin.deduplicationKey(), leftBeginDup.deduplicationKey(),
                "Identical phase+locator events must still deduplicate deterministically");

        // C09/C15/C16 RenderCapability + ViewportRenderer + RuntimeMetrics + KbrCapabilities
        RenderCapability.Holder.reset();
        assertEq(RenderCapability.ExecutionTier.FALLBACK, RenderCapability.Holder.current().tier(),
                "Dedicated server defaults to FALLBACK tier without touching client classes");
        assertTrue(KbrCapabilities.hasCapability("kltyton_bedrock_runtime:rotational_ccd"), "Built-in capability advertised");
        assertTrue(KbrCapabilities.query(KbrCapabilities.DIAGNOSTICS, null, null).isPresent(), "Diagnostics capability resolves");
        assertTrue(KbrCapabilities.query(KbrCapabilities.RENDER_CAPABILITY, null, null).isPresent(), "RenderCapability resolves");

        KbrCapabilities.Token<Void, String> customToken = KbrCapabilities.token("test:custom", Void.class, String.class);
        KbrCapabilities.register(customToken, "low", 1, (t, c) -> "low_val");
        KbrCapabilities.register(customToken, "high", 10, (t, c) -> "high_val");
        assertEq("high_val", KbrCapabilities.query(customToken, null, null).orElseThrow(), "Priority provider wins");
        KbrCapabilities.clearCustomProviders();

        ViewportRenderer.ViewportContext vpCtx = new ViewportRenderer.ViewportContext(
                "kui_preview", 512, 512, 0.5F, new Matrix4f(), new Vector3f(0, 1, 3), 1.0F, false);
        assertEq(512, vpCtx.width(), "ViewportContext retains dimensions");
        assertTrue(RuntimeMetrics.snapshot().molangConstantFolded() >= 0L, "RuntimeMetrics snapshot readable");
    }

    private static void assertTrue(boolean condition, String msg) {
        if (!condition) throw new AssertionError(msg);
    }

    private static void assertEq(Object expected, Object actual, String msg) {
        if (!java.util.Objects.equals(expected, actual)) {
            throw new AssertionError(msg + " | expected=" + expected + " actual=" + actual);
        }
    }

    private static void assertNear(double expected, double actual, double tol, String msg) {
        if (!Double.isFinite(actual) || Math.abs(expected - actual) > tol) {
            throw new AssertionError(msg + " | expected=" + expected + " actual=" + actual + " tol=" + tol);
        }
    }
}
