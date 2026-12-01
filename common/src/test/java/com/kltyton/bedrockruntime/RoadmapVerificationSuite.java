package com.kltyton.bedrockruntime;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.Set;

import com.kltyton.bedrockruntime.animation.constraint.BoneConstraint;
import com.kltyton.bedrockruntime.animation.constraint.ConstraintPipeline;
import com.kltyton.bedrockruntime.animation.ik.AimIkSolver;
import com.kltyton.bedrockruntime.animation.ik.FabrikSolver;
import com.kltyton.bedrockruntime.animation.ik.SkeletonPoseSpace;
import com.kltyton.bedrockruntime.animation.ik.TwoBoneIkSolver;
import com.kltyton.bedrockruntime.animation.lod.EvaluationLodPolicy;
import com.kltyton.bedrockruntime.animation.lod.EvaluationLodTier;
import com.kltyton.bedrockruntime.animation.playback.AnimationPlaybackClock;
import com.kltyton.bedrockruntime.animation.playback.BedrockAnimationSampler;
import com.kltyton.bedrockruntime.animation.playback.KeyframeCrossingCollector;
import com.kltyton.bedrockruntime.animation.pose.PoseBuffer;
import com.kltyton.bedrockruntime.animation.pose.SkeletonBinding;
import com.kltyton.bedrockruntime.animation.procedural.InertiaLagModifier;
import com.kltyton.bedrockruntime.animation.procedural.ProceduralPosePipeline;
import com.kltyton.bedrockruntime.animation.procedural.SpringDamperBoneChain;
import com.kltyton.bedrockruntime.animation.retarget.PoseRetargeter;
import com.kltyton.bedrockruntime.animation.retarget.RetargetMap;
import com.kltyton.bedrockruntime.animation.retarget.SkeletonProfile;
import com.kltyton.bedrockruntime.animation.statemachine.StateMachineDefinition;
import com.kltyton.bedrockruntime.animation.statemachine.StateMachineJsonParser;
import com.kltyton.bedrockruntime.animation.statemachine.StateMachineRuntime;
import com.kltyton.bedrockruntime.animation.sync.SyncGroupDefinition;
import com.kltyton.bedrockruntime.animation.sync.SyncGroupRuntime;
import com.kltyton.bedrockruntime.api.socket.BoneSocketDefinition;
import com.kltyton.bedrockruntime.client.render.gpu.instancing.GpuInstanceBatcher;
import com.kltyton.bedrockruntime.client.render.gpu.instancing.GpuMaterialMode;
import com.kltyton.bedrockruntime.client.render.gpu.instancing.InstanceData;
import com.kltyton.bedrockruntime.client.render.gpu.instancing.InstancedBatchKey;
import com.kltyton.bedrockruntime.client.render.gpu.skinning.BoneMatrixPaletteBuilder;
import com.kltyton.bedrockruntime.client.render.gpu.skinning.SkinnedMeshCompiler;
import com.kltyton.bedrockruntime.client.render.gpu.skinning.SkinnedMeshData;
import com.kltyton.bedrockruntime.geometry.obb.ObbGeometry;
import com.kltyton.bedrockruntime.geometry.spatial.ObbBvhTree;
import com.kltyton.bedrockruntime.geometry.spatial.SpatialHashGrid;
import com.kltyton.bedrockruntime.model.bedrock.BedrockAnimationClip;
import com.kltyton.bedrockruntime.model.bedrock.BedrockAnimationParser;
import com.kltyton.bedrockruntime.model.bedrock.BedrockGeometryParser;
import com.kltyton.bedrockruntime.model.bedrock.BedrockKeyframeEvent;
import com.kltyton.bedrockruntime.model.bedrock.BedrockModelAsset;
import com.kltyton.bedrockruntime.model.bedrock.BedrockMolangContext;
import com.kltyton.bedrockruntime.model.bedrock.BedrockMolangExpression;
import com.kltyton.bedrockruntime.model.binding.ModelConsumer;
import com.kltyton.bedrockruntime.model.binding.ModelConsumers;
import com.kltyton.bedrockruntime.model.registry.ServerBedrockAssetRegistry;
import com.kltyton.bedrockruntime.physics.ragdoll.RagdollBody;
import com.kltyton.bedrockruntime.physics.ragdoll.RagdollCollisionProbe;
import com.kltyton.bedrockruntime.physics.ragdoll.RagdollDefinition;
import com.kltyton.bedrockruntime.physics.ragdoll.RagdollPoseBlender;
import com.kltyton.bedrockruntime.physics.ragdoll.RagdollXpbdSolver;
import com.kltyton.bedrockruntime.server.pose.ServerSkeletonRuntime;
import com.kltyton.bedrockruntime.socket.runtime.BoneSocketRenderSync;
import com.kltyton.bedrockruntime.socket.runtime.BoneSocketRuntime;

import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;
import org.joml.Matrix4f;
import org.joml.Quaternionf;
import org.joml.Vector3f;

/**
 * Self-contained deterministic verification suite covering M1–M5 pure-Java subsystems without
 * adding external test framework dependencies.
 */
public final class RoadmapVerificationSuite {
    private static int passed = 0;

    public static void main(String[] args) {
        run("SpatialHashGrid & ObbBvhTree exact parity", RoadmapVerificationSuite::testSpatialIndex);
        run("Bedrock Geometry/Animation/Molang/Keyframes/Registry", RoadmapVerificationSuite::testBedrockServerEvalAndKeyframes);
        run("StateMachine + SyncGroup + Mid-Transition Interrupt", RoadmapVerificationSuite::testStateMachineAndSyncGroup);
        run("TwoBoneIK + FABRIK + AimIK + Hinge/SwingTwist Constraints", RoadmapVerificationSuite::testIkAndConstraints);
        run("BoneSocket Transform Inheritance", RoadmapVerificationSuite::testBoneSockets);
        run("Evaluation LOD Tiers & Combat Protection", RoadmapVerificationSuite::testEvaluationLod);
        run("GPU SkinnedMeshCompiler + Palette LBS + Instanced Batcher", RoadmapVerificationSuite::testGpuSkinningAndBatching);
        run("Procedural Spring/Inertia + Retargeter Cross-Rig Scaling", RoadmapVerificationSuite::testProceduralAndRetargeting);
        run("XPBD Ragdoll Gravity, Joints, Floor Contact, Sleep & Impulse", RoadmapVerificationSuite::testXpbdRagdoll);
        run("Regression: JOML 1.10.5 ZYX Euler + Reload Hot-Swap + Socket Sync", RoadmapVerificationSuite::testCrossVerificationRegressions);
        passed += RoadmapNextGenVerificationSuite.runAll();
        System.out.println("ALL " + passed + " ROADMAP VERIFICATION SUITES PASSED");
    }

    private static void run(String name, Runnable test) {
        test.run();
        passed++;
        System.out.println("[PASS] " + name);
    }

    private static void testSpatialIndex() {
        SpatialHashGrid<Integer> grid = new SpatialHashGrid<>(4.0);
        Random rng = new Random(42L);
        AABB[] boxes = new AABB[120];
        for (int i = 0; i < boxes.length; i++) {
            double x = rng.nextDouble() * 40.0 - 20.0;
            double y = rng.nextDouble() * 20.0 - 10.0;
            double z = rng.nextDouble() * 40.0 - 20.0;
            double sx = 0.5 + rng.nextDouble() * 3.0;
            double sy = 0.5 + rng.nextDouble() * 3.0;
            double sz = 0.5 + rng.nextDouble() * 3.0;
            boxes[i] = new AABB(x, y, z, x + sx, y + sy, z + sz);
            grid.upsert(i, boxes[i]);
        }
        // Move entity 5 and verify update
        boxes[5] = new AABB(0.0, 0.0, 0.0, 2.0, 2.0, 2.0);
        grid.upsert(5, boxes[5]);

        AABB query = new AABB(-3.0, -3.0, -3.0, 5.0, 5.0, 5.0);
        Set<Integer> gridHits = new HashSet<>(grid.queryAabb(query));
        Set<Integer> bruteHits = new HashSet<>();
        for (int i = 0; i < boxes.length; i++) {
            if (boxes[i].intersects(query)) bruteHits.add(i);
        }
        assertEq(bruteHits, gridHits, "SpatialHashGrid AABB query must match brute force");

        Vec3 from = new Vec3(-18.0, 1.0, -18.0);
        Vec3 to = new Vec3(18.0, 1.0, 18.0);
        Set<Integer> segGrid = new HashSet<>();
        grid.querySegment(from, to, segGrid::add);
        Set<Integer> segBrute = new HashSet<>();
        for (int i = 0; i < boxes.length; i++) {
            if (SpatialHashGrid.segmentIntersectsAabb(from, to, boxes[i])) segBrute.add(i);
        }
        assertEq(segBrute, segGrid, "SpatialHashGrid segment traversal must match brute force");

        // ObbBvhTree dual overlap + refit test
        List<ObbGeometry> partsA = new java.util.ArrayList<>();
        List<ObbGeometry> partsB = new java.util.ArrayList<>();
        for (int i = 0; i < 24; i++) {
            Matrix4f mA = new Matrix4f().translate(i * 0.8F, 0.0F, 0.0F).rotateY(i * 0.2F);
            Matrix4f mB = new Matrix4f().translate(i * 0.8F + 0.3F, 0.0F, 0.0F).rotateX(i * 0.15F);
            partsA.add(ObbGeometry.fromLocalBounds(new AABB(-0.4, -0.4, -0.4, 0.4, 0.4, 0.4), mA));
            partsB.add(ObbGeometry.fromLocalBounds(new AABB(-0.4, -0.4, -0.4, 0.4, 0.4, 0.4), mB));
        }
        ObbBvhTree bvhA = ObbBvhTree.build(partsA);
        ObbBvhTree bvhB = ObbBvhTree.build(partsB);
        Set<Long> bvhPairs = new HashSet<>();
        bvhA.queryOverlap(bvhB, (a, b) -> bvhPairs.add((((long) a) << 32) | (b & 0xFFFFFFFFL)));
        Set<Long> brutePairs = new HashSet<>();
        for (int a = 0; a < partsA.size(); a++) {
            for (int b = 0; b < partsB.size(); b++) {
                if (partsA.get(a).worldBounds().intersects(partsB.get(b).worldBounds())) {
                    brutePairs.add((((long) a) << 32) | (b & 0xFFFFFFFFL));
                }
            }
        }
        assertEq(brutePairs, bvhPairs, "ObbBvhTree dual overlap must match brute force");
        assertTrue(bvhA.refit(partsA), "BVH refit should succeed when part count unchanged");
    }

    private static void testBedrockServerEvalAndKeyframes() {
        // Out-of-order bones (child declared BEFORE parent) to verify topological sort!
        String geoJson = """
                {
                  "format_version": "1.12.0",
                  "minecraft:geometry": [{
                    "description": { "identifier": "geometry.test_boss", "texture_width": 64, "texture_height": 64 },
                    "bones": [
                      { "name": "hand", "parent": "arm", "pivot": [4, 12, 0],
                        "locators": { "muzzle": [4, 10, -4] },
                        "cubes": [{ "origin": [2, 8, -2], "size": [4, 4, 4] }] },
                      { "name": "arm", "parent": "root", "pivot": [4, 20, 0],
                        "cubes": [{ "origin": [2, 12, -2], "size": [4, 8, 4] }] },
                      { "name": "root", "pivot": [0, 0, 0],
                        "cubes": [{ "origin": [-4, 0, -4], "size": [8, 20, 8] }] }
                    ]
                  }]
                }
                """;
        BedrockModelAsset asset = BedrockGeometryParser.parse("test:geo/boss.geo.json", geoJson, 1L);
        assertEq(3, asset.skeleton().size(), "Expected 3 bones");
        assertEq("root", asset.skeleton().bone(0).name(), "Root must be sorted first");
        assertEq("arm", asset.skeleton().bone(1).name(), "Arm must precede hand");
        assertEq("hand", asset.skeleton().bone(2).name(), "Hand must be last");
        assertTrue(asset.geometry().findBone("hand").get().locators().size() == 1, "Locator must parse");

        // Molang expression evaluation
        BedrockMolangContext ctx = new BedrockMolangContext().setAnimTime(0.5).setQuery("ground_speed", 4.0);
        BedrockMolangExpression expr = BedrockMolangExpression.compile("math.sin(query.anim_time * 180) * 90 + q.ground_speed");
        assertNear(94.0, expr.evaluate(ctx), 1.0E-3, "Molang sin(90)*90 + 4 == 94");

        // Animation parsing + keyframe crossing across startup & loop wrap
        String animJson = """
                {
                  "format_version": "1.8.0",
                  "animations": {
                    "swing": {
                      "loop": true,
                      "animation_length": 1.0,
                      "bones": {
                        "arm": {
                          "rotation": {
                            "0.0": [0, 0, 0],
                            "0.5": ["math.sin(query.anim_time * 180) * 90", 0, 0],
                            "1.0": [0, 0, 0]
                          }
                        }
                      },
                      "sound_effects": { "0.0": { "effect": "minecraft:entity.player.attack.sweep" } },
                      "particle_effects": { "0.4": { "effect": "test:slash", "locator": "muzzle" } },
                      "timeline": { "0.8": "hit_window_open" }
                    }
                  }
                }
                """;
        Map<String, BedrockAnimationClip> clips = BedrockAnimationParser.parse("test:animations/boss.animation.json", animJson);
        BedrockAnimationClip swing = clips.get("swing");
        assertTrue(swing != null && swing.events().size() == 3, "Expected 3 keyframe events");

        AnimationPlaybackClock clock = new AnimationPlaybackClock(swing);
        List<BedrockKeyframeEvent> step1 = KeyframeCrossingCollector.collect(clock.advance(0.2));
        assertEq(1, step1.size(), "Startup t=0 sound must fire on first step");
        assertEq(BedrockKeyframeEvent.Kind.SOUND, step1.get(0).kind(), "First event should be SOUND");

        List<BedrockKeyframeEvent> step2 = KeyframeCrossingCollector.collect(clock.advance(0.3));
        assertEq(1, step2.size(), "Particle at 0.4 must fire during (0.2, 0.5]");
        assertEq(BedrockKeyframeEvent.Kind.PARTICLE, step2.get(0).kind(), "Second event should be PARTICLE");

        // Wrap from 0.5 across 1.0 to 0.1 -> must fire 0.8 instruction AND wrapped 0.0 sound!
        List<BedrockKeyframeEvent> step3 = KeyframeCrossingCollector.collect(clock.advance(0.6));
        assertEq(2, step3.size(), "Wrap (0.5 -> 0.1) must fire 0.8 instruction and wrapped 0.0 sound");
        assertEq(BedrockKeyframeEvent.Kind.INSTRUCTION, step3.get(0).kind(), "0.8 instruction first");
        assertEq(BedrockKeyframeEvent.Kind.SOUND, step3.get(1).kind(), "0.0 sound on wrap");

        // Sampler check
        BedrockAnimationSampler sampler = new BedrockAnimationSampler(clips, ctx);
        PoseBuffer pose = new PoseBuffer(asset.skeleton());
        sampler.sample("swing", 0.5, true, pose);
        Vector3f armRot = pose.rotation(asset.skeleton().indexOf("arm"), new Vector3f());
        assertNear(-Math.PI * 0.5, armRot.x, 1.0E-3, "Arm X rotation at t=0.5 should be -90 deg in radians");

        // Registry 3-layer precedence
        ServerBedrockAssetRegistry.clearAll();
        ServerBedrockAssetRegistry.registerGeometryJson("test:geo/override.geo.json", geoJson);
        assertTrue(ServerBedrockAssetRegistry.model("test:geo/override.geo.json").isPresent(), "Programmatic model present");
        ServerBedrockAssetRegistry.replaceDatapackAssets(Map.of("test:geo/override.geo.json", geoJson), Map.of());
        assertTrue(ServerBedrockAssetRegistry.model("test:geo/override.geo.json").get().generation() > asset.generation(),
                "Datapack model must override programmatic");
        ServerBedrockAssetRegistry.clearAll();
    }

    private static void testStateMachineAndSyncGroup() {
        SkeletonBinding skel = new SkeletonBinding("test:sm", 1L, List.of(
                new SkeletonBinding.Bone("root", null, 0, 0, 0, 0, 0, 0)));
        String smJson = """
                {
                  "initial_state": "idle",
                  "sync_groups": {
                    "locomotion": {
                      "walk": { "left_foot": 0.25, "right_foot": 0.75 },
                      "run":  { "left_foot": 0.20, "right_foot": 0.70 }
                    }
                  },
                  "states": {
                    "idle": { "clip": "idle", "loop": true },
                    "walk": { "clip": "walk", "loop": true, "sync_group": "locomotion" },
                    "run":  { "clip": "run",  "loop": true, "sync_group": "locomotion" },
                    "attack": { "clip": "attack", "loop": false }
                  },
                  "transitions": [
                    { "from": "idle", "to": "walk", "duration": 0.2, "condition": { "parameter": "speed", "op": "gt", "value": 0.1 } },
                    { "from": "walk", "to": "run",  "duration": 0.2, "blend": "hermite", "condition": { "parameter": "speed", "op": "gt", "value": 0.6 } },
                    { "from": "*", "to": "attack", "duration": 0.1, "priority": 10, "condition": { "trigger": "strike" } }
                  ]
                }
                """;
        StateMachineDefinition def = StateMachineJsonParser.parse("test:sm", smJson);
        StateMachineRuntime sm = new StateMachineRuntime(def);
        var dummySampler = new com.kltyton.bedrockruntime.animation.graph.AnimationSampler() {
            @Override public void sample(String anim, double seconds, boolean loop, PoseBuffer target) {
                target.resetToBind();
                target.setTranslation(0, (float) seconds, 0, 0);
            }
            @Override public double duration(String anim) { return "run".equals(anim) ? 0.5 : 1.0; }
        };

        sm.setParameter("speed", 0.3);
        sm.updateAndEvaluate(1, 0.05, skel, dummySampler);
        assertTrue(sm.isTransitioning() && "walk".equals(sm.targetState()), "Should transition idle -> walk");

        // Mid-transition interrupt by high-priority AnyState trigger!
        sm.fireTrigger("strike");
        sm.updateAndEvaluate(2, 0.05, skel, dummySampler);
        assertTrue(sm.isTransitioning() && "attack".equals(sm.targetState()), "AnyState strike must interrupt walk transition");
        sm.updateAndEvaluate(3, 0.15, skel, dummySampler);
        assertEq("attack", sm.currentState(), "Transition to attack should complete");

        // SyncGroup marker alignment check
        SyncGroupDefinition syncDef = SyncGroupDefinition.builder("gait")
                .marker("walk", "left", 0.25).marker("walk", "right", 0.75)
                .marker("run", "left", 0.20).marker("run", "right", 0.70)
                .build();
        SyncGroupRuntime sync = new SyncGroupRuntime(syncDef);
        assertNear(0.20, sync.mapPhase("walk", "run", 0.25), 1.0E-5, "SyncGroup marker 'left' should map 0.25 -> 0.20");
        assertNear(0.45, sync.mapPhase("walk", "run", 0.50), 1.0E-5, "Midpoint between markers should map linearly");
    }

    private static void testIkAndConstraints() {
        // 3-bone arm along +Y: shoulder(0,0,0) -> elbow(0,16,0) -> hand(0,32,0) (each segment = 1.0 block)
        SkeletonBinding armSkel = new SkeletonBinding("test:arm", 1L, List.of(
                new SkeletonBinding.Bone("shoulder", null, 0, 0, 0, 0, 0, 0),
                new SkeletonBinding.Bone("elbow", "shoulder", 0, 16, 0, 0, 0, 0),
                new SkeletonBinding.Bone("hand", "elbow", 0, 32, 0, 0, 0, 0)));
        PoseBuffer pose = new PoseBuffer(armSkel);
        SkeletonPoseSpace space = new SkeletonPoseSpace(armSkel);
        space.computeFromPose(pose);

        Vector3f target = new Vector3f(1.0F, 1.0F, 0.0F);
        Vector3f pole = new Vector3f(0.0F, 1.0F, 1.0F);
        assertTrue(TwoBoneIkSolver.solve(pose, space, new TwoBoneIkSolver.Config("shoulder", "elbow", "hand"), target, pole),
                "TwoBoneIK should solve");
        Vector3f reached = space.pivotModelPosition(2, new Vector3f());
        assertNear(0.0, reached.distance(target), 0.02, "TwoBoneIK end effector should reach target within 0.02 blocks");

        // 4-bone FABRIK chain
        SkeletonBinding tailSkel = new SkeletonBinding("test:tail", 1L, List.of(
                new SkeletonBinding.Bone("t0", null, 0, 0, 0, 0, 0, 0),
                new SkeletonBinding.Bone("t1", "t0", 0, 0, 8, 0, 0, 0),
                new SkeletonBinding.Bone("t2", "t1", 0, 0, 16, 0, 0, 0),
                new SkeletonBinding.Bone("t3", "t2", 0, 0, 24, 0, 0, 0)));
        PoseBuffer tailPose = new PoseBuffer(tailSkel);
        SkeletonPoseSpace tailSpace = new SkeletonPoseSpace(tailSkel);
        tailSpace.computeFromPose(tailPose);
        Vector3f tailTarget = new Vector3f(0.8F, 0.6F, 0.5F);
        assertTrue(FabrikSolver.solve(tailPose, tailSpace,
                new FabrikSolver.Config(List.of("t0", "t1", "t2", "t3")), tailTarget), "FABRIK should solve");
        assertNear(0.0, tailSpace.pivotModelPosition(3, new Vector3f()).distance(tailTarget), 0.03,
                "FABRIK tip should reach target");

        // AimIK + Hinge & SwingTwist constraints
        PoseBuffer cPose = new PoseBuffer(armSkel);
        cPose.setRotation(0, (float) Math.toRadians(120.0), (float) Math.toRadians(90.0), 0.0F);
        ConstraintPipeline pipeline = new ConstraintPipeline()
                .add(new BoneConstraint.SwingTwistConstraint("shoulder", new Vector3f(0, 1, 0),
                        (float) Math.toRadians(45.0), (float) Math.toRadians(-30.0), (float) Math.toRadians(30.0)));
        pipeline.apply(cPose);
        Quaternionf clampedQ = SkeletonPoseSpace.localRotationQuaternion(cPose, 0);
        float totalAngle = 2.0F * (float) Math.acos(Math.min(1.0F, Math.abs(clampedQ.w)));
        assertTrue(totalAngle <= Math.toRadians(60.0), "SwingTwist constraint must reduce 120/90 deg rotation");

        PoseBuffer aimPose = new PoseBuffer(armSkel);
        SkeletonPoseSpace aimSpace = new SkeletonPoseSpace(armSkel);
        aimSpace.computeFromPose(aimPose);
        assertTrue(AimIkSolver.solve(aimPose, aimSpace,
                new AimIkSolver.Config(List.of(new AimIkSolver.BoneWeight("shoulder", 1.0F)),
                        new Vector3f(0, 0, -1), (float) Math.PI, 1.0F),
                new Vector3f(1, 0, 0)), "AimIK should rotate forward axis");
    }

    private static void testBoneSockets() {
        Matrix4f parent = new Matrix4f().translate(10.0F, 2.0F, -4.0F).rotateY((float) (Math.PI * 0.5));
        BoneSocketDefinition full = new BoneSocketDefinition("sword", "hand",
                new Vector3f(0, 0, 1), new Vector3f(), new Vector3f(1, 1, 1), true, true, true);
        Matrix4f worldFull = BoneSocketRuntime.composeSocketWorld(parent, full);
        Vector3f posFull = worldFull.transformPosition(0, 0, 0, new Vector3f());
        assertNear(11.0, posFull.x, 1.0E-4, "90-deg Y-rotated parent should rotate local +Z offset to +X");

        BoneSocketDefinition noRot = new BoneSocketDefinition("upright_halo", "head",
                new Vector3f(0, 0, 1), new Vector3f(), new Vector3f(1, 1, 1), true, false, true);
        Matrix4f worldNoRot = BoneSocketRuntime.composeSocketWorld(parent, noRot);
        Vector3f posNoRot = worldNoRot.transformPosition(0, 0, 0, new Vector3f());
        assertNear(10.0, posNoRot.x, 1.0E-4, "inheritRotation=false must keep local +Z unrotated");
        assertNear(-3.0, posNoRot.z, 1.0E-4, "inheritRotation=false offset Z should be -4 + 1 = -3");
    }

    private static void testEvaluationLod() {
        EvaluationLodPolicy policy = EvaluationLodPolicy.DEFAULT;
        assertEq(EvaluationLodTier.L0_FULL, policy.classify(10 * 10, true, false), "10m visible -> L0");
        assertEq(EvaluationLodTier.L1_INTERPOLATED, policy.classify(10 * 10, false, false), "10m culled -> downgraded L1");
        assertEq(EvaluationLodTier.L0_FULL, policy.classify(60 * 60, false, true), "60m combat-critical -> protected L0");
        assertEq(EvaluationLodTier.L3_DORMANT, policy.classify(100 * 100, true, false), "100m non-combat -> L3");
    }

    private static void testGpuSkinningAndBatching() {
        String geoJson = """
                {
                  "format_version": "1.12.0",
                  "minecraft:geometry": [{
                    "description": { "identifier": "geometry.cube_test", "texture_width": 16, "texture_height": 16 },
                    "bones": [
                      { "name": "b0", "pivot": [0, 0, 0], "cubes": [{ "origin": [-4, 0, -4], "size": [8, 8, 8] }] },
                      { "name": "b1", "parent": "b0", "pivot": [0, 8, 0], "cubes": [{ "origin": [-2, 8, -2], "size": [4, 8, 4] }] }
                    ]
                  }]
                }
                """;
        BedrockModelAsset asset = BedrockGeometryParser.parse("test:geo/cube.geo.json", geoJson, 7L);
        SkinnedMeshData mesh = SkinnedMeshCompiler.compile(asset);
        assertEq(24, mesh.triangleCount(), "Two cubes == 24 triangles");
        assertEq(SkinnedMeshData.VERTEX_STRIDE_BYTES, 56, "Vertex stride must be 56 bytes");
        assertEq(InstanceData.STRIDE_BYTES, 64, "Instance stride must be 64 bytes");

        ByteBuffer instBuf = ByteBuffer.allocate(InstanceData.STRIDE_BYTES).order(ByteOrder.nativeOrder());
        InstanceData.unskinned(new Matrix4f().translate(1, 2, 3), 0xFFFFFFFF, 0, 0x00F000F0).writeTo(instBuf);
        assertEq(64, instBuf.position(), "InstanceData must write exactly 64 bytes");

        // Smooth 50/50 2-bone LBS parity check
        BoneMatrixPaletteBuilder palette = new BoneMatrixPaletteBuilder();
        Matrix4f m0 = new Matrix4f().translate(0.0F, 0.0F, 0.0F);
        Matrix4f m1 = new Matrix4f().translate(2.0F, 4.0F, 0.0F);
        int offset = palette.appendSkinMatrices(new Matrix4f[]{ m0, m1 });
        Vector3f skinned = palette.skinPositionCpu(offset, 0, 1, 0, 0, 0.5F, 0.5F, 0.0F, 0.0F,
                new Vector3f(1.0F, 0.0F, 0.0F), new Vector3f());
        assertNear(2.0, skinned.x, 1.0E-5, "50/50 LBS X == 2.0");
        assertNear(2.0, skinned.y, 1.0E-5, "50/50 LBS Y == 2.0");

        // Batcher fallback verification (when no GPU context is installed in headless test)
        GpuInstanceBatcher.installBackend(null);
        GpuInstanceBatcher batcher = new GpuInstanceBatcher();
        InstancedBatchKey key = new InstancedBatchKey("test:geo/cube.geo.json", 7L, "minecraft:textures/block/stone.png",
                GpuMaterialMode.CUTOUT, false);
        batcher.submitSkinned(key, mesh, new Matrix4f[]{ m0, m1 }, new Matrix4f(), 0xFFFFFFFF, 0, 240);
        batcher.submitSkinned(key, mesh, new Matrix4f[]{ m0, m1 }, new Matrix4f().translate(3, 0, 0), 0xFFFFFFFF, 0, 240);
        int[] fallbackCount = { 0 };
        GpuInstanceBatcher.FlushStats stats = batcher.flush((k, list) -> fallbackCount[0] += list.size());
        assertEq(2, stats.fallbackInstances(), "Headless batcher must cleanly fall back both instances");
        assertEq(2, fallbackCount[0], "Fallback callback must receive both instances");
    }

    private static void testProceduralAndRetargeting() {
        SkeletonBinding skel = new SkeletonBinding("test:proc", 1L, List.of(
                new SkeletonBinding.Bone("body", null, 0, 12, 0, 0, 0, 0),
                new SkeletonBinding.Bone("cape_0", "body", 0, 20, 4, 0, 0, 0),
                new SkeletonBinding.Bone("cape_1", "cape_0", 0, 12, 4, 0, 0, 0)));
        SpringDamperBoneChain cape = new SpringDamperBoneChain(
                SpringDamperBoneChain.Config.defaultChain(List.of("cape_0", "cape_1")));
        ProceduralPosePipeline proc = new ProceduralPosePipeline()
                .addSpringChain(cape)
                .addInertia(new InertiaLagModifier("body", 8.0F, 0.05F, 0.05F, 0.1F, 0.4F));

        ModelConsumers.Builder consumersBuilder = ModelConsumers.builder();
        proc.declareConsumers(consumersBuilder);
        ModelConsumers consumers = consumersBuilder.build();
        assertTrue(consumers.bones(ModelConsumer.PROCEDURAL).contains("cape_0")
                && consumers.bones(ModelConsumer.PROCEDURAL).contains("body"),
                "Procedural pipeline must declare ModelConsumer.PROCEDURAL bones");

        PoseBuffer pose = new PoseBuffer(skel);
        for (int i = 0; i < 10; i++) {
            pose.resetToBind();
            proc.apply(pose, new Matrix4f(), new Vector3f(0.0F, 0.0F, 6.0F), 0.0F, 0.05);
        }
        Vector3f capeRot = pose.rotation(1, new Vector3f());
        assertTrue(Math.abs(capeRot.x) > 0.05F && Float.isFinite(capeRot.x), "Spring chain should deflect under velocity");
        // Teleport spike resilience
        pose.resetToBind();
        proc.apply(pose, new Matrix4f(), new Vector3f(5000.0F, 0.0F, 5000.0F), 180.0F, 0.05);
        assertTrue(Float.isFinite(pose.rotation(1, new Vector3f()).x), "Spring chain must remain finite on teleport spike");

        // Retargeting across heterogeneous heights (16px vs 32px -> 2.0x translation scale)
        SkeletonBinding srcSkel = new SkeletonBinding("test:src", 1L, List.of(
                new SkeletonBinding.Bone("root", null, 0, 0, 0, 0, 0, 0),
                new SkeletonBinding.Bone("head", "root", 0, 16, 0, 0, 0, 0)));
        SkeletonBinding dstSkel = new SkeletonBinding("test:dst", 1L, List.of(
                new SkeletonBinding.Bone("pelvis", null, 0, 0, 0, 0, 0, 0),
                new SkeletonBinding.Bone("skull", "pelvis", 0, 32, 0, 0, 0, 0)));
        SkeletonProfile srcProf = SkeletonProfile.builder(srcSkel).slot("root", "root").slot("head", "head").build();
        SkeletonProfile dstProf = SkeletonProfile.builder(dstSkel).slot("root", "pelvis").slot("head", "skull").build();
        PoseRetargeter retargeter = new PoseRetargeter(RetargetMap.autoMatch(srcProf, dstProf));
        PoseBuffer srcPose = new PoseBuffer(srcSkel);
        srcPose.setTranslation(1, 0.0F, 2.0F, 0.0F);
        srcPose.setRotation(1, 0.0F, (float) Math.toRadians(45.0), 0.0F);
        PoseBuffer dstPose = new PoseBuffer(dstSkel);
        retargeter.retarget(srcPose, dstPose);
        assertNear(4.0, dstPose.translation(1, new Vector3f()).y, 1.0E-4, "Proportional retarget must scale 2px -> 4px");
        assertNear(Math.toRadians(45.0), dstPose.rotation(1, new Vector3f()).y, 1.0E-3, "Retarget rotation must match");
    }

    private static void testXpbdRagdoll() {
        RagdollDefinition def = RagdollDefinition.builder("test:ragdoll")
                .body(new RagdollDefinition.BodySpec("torso", 5.0F, 0.25F, 0.2F, 0.05F, 0.1F, false))
                .body(new RagdollDefinition.BodySpec("upper_leg", 2.0F, 0.15F, 0.2F, 0.05F, 0.1F, false))
                .body(new RagdollDefinition.BodySpec("lower_leg", 1.5F, 0.12F, 0.2F, 0.05F, 0.1F, false))
                .joint(new RagdollDefinition.JointSpec("torso", "upper_leg",
                        new Vector3f(0.0F, -0.4F, 0.0F), new Vector3f(0.0F, 0.2F, 0.0F),
                        RagdollDefinition.JointType.BALL_SOCKET, new Vector3f(0, 1, 0),
                        (float) Math.toRadians(60), (float) Math.toRadians(-30), (float) Math.toRadians(30), 0.0001F))
                .joint(new RagdollDefinition.JointSpec("upper_leg", "lower_leg",
                        new Vector3f(0.0F, -0.25F, 0.0F), new Vector3f(0.0F, 0.25F, 0.0F),
                        RagdollDefinition.JointType.HINGE, new Vector3f(1, 0, 0),
                        (float) Math.toRadians(10), (float) Math.toRadians(-110), 0.0F, 0.0001F))
                .build();

        RagdollXpbdSolver solver = new RagdollXpbdSolver(def);
        solver.body("torso").teleport(new Vector3f(0, 2.5F, 0), new Quaternionf(), new Vector3f(0.5F, 0, 0));
        solver.body("upper_leg").teleport(new Vector3f(0, 1.9F, 0), new Quaternionf(), new Vector3f(0.5F, 0, 0));
        solver.body("lower_leg").teleport(new Vector3f(0, 1.4F, 0), new Quaternionf(), new Vector3f(0.5F, 0, 0));

        RagdollCollisionProbe floor = RagdollCollisionProbe.horizontalPlane(0.0F);
        for (int tick = 0; tick < 160; tick++) {
            solver.step(0.05, floor, null, 0.0F);
            for (RagdollBody body : solver.bodies().values()) {
                Vector3f p = body.position(new Vector3f());
                assertTrue(Float.isFinite(p.x) && Float.isFinite(p.y) && Float.isFinite(p.z), "Ragdoll position must stay finite");
                assertTrue(p.y >= body.spec().radius() - 0.05F, "Ragdoll body must not fall through floor: y=" + p.y);
            }
        }
        // Check joint anchor conservation between torso and upper_leg
        RagdollBody torso = solver.body("torso");
        RagdollBody leg = solver.body("upper_leg");
        Vector3f a1 = torso.position(new Vector3f()).add(torso.orientation(new Quaternionf()).transform(new Vector3f(0, -0.4F, 0)));
        Vector3f a2 = leg.position(new Vector3f()).add(leg.orientation(new Quaternionf()).transform(new Vector3f(0, 0.2F, 0)));
        assertTrue(a1.distance(a2) < 0.06F, "Ball-socket anchor separation too large: " + a1.distance(a2));
        assertTrue(solver.isAllSleeping(), "Settled ragdoll should enter sleep state");

        // Impulse must wake ragdoll
        solver.applyImpulse("torso", new Vector3f(0, 12.0F, 0), torso.position(new Vector3f()));
        assertTrue(!solver.isAllSleeping(), "Impulse must wake sleeping ragdoll");

        // Pose writeback test
        SkeletonBinding ragSkel = new SkeletonBinding("test:rag", 1L, List.of(
                new SkeletonBinding.Bone("torso", null, 0, 20, 0, 0, 0, 0),
                new SkeletonBinding.Bone("upper_leg", "torso", 0, 12, 0, 0, 0, 0),
                new SkeletonBinding.Bone("lower_leg", "upper_leg", 0, 6, 0, 0, 0, 0)));
        PoseBuffer outPose = new PoseBuffer(ragSkel);
        RagdollPoseBlender.applyToPose(solver, outPose, new Matrix4f(), Set.of(), 1.0F);
        assertTrue(outPose.hasRotation(0) && outPose.hasRotation(1), "RagdollPoseBlender must write solved rotations");
    }

    private static void testCrossVerificationRegressions() {
        // 1. JOML-version-independent ZYX Euler round-trip (oblique angles + gimbal lock poles)
        float[][] testAngles = {
                {0.4F, 0.7F, -0.5F},
                {-1.1F, 0.9F, 1.3F},
                {0.25F, (float) (Math.PI * 0.5), 0.65F},
                {-0.35F, (float) (-Math.PI * 0.5), -0.8F},
                {2.4F, -0.45F, -2.1F}
        };
        Vector3f extracted = new Vector3f();
        for (float[] a : testAngles) {
            Quaternionf expected = new Quaternionf().rotationZYX(a[2], a[1], a[0]).normalize();
            PoseBuffer.quaternionToEulerZYX(expected, extracted);
            Quaternionf rebuilt = new Quaternionf().rotationZYX(extracted.z, extracted.y, extracted.x).normalize();
            double dot = Math.abs((double) expected.x * rebuilt.x + (double) expected.y * rebuilt.y
                    + (double) expected.z * rebuilt.z + (double) expected.w * rebuilt.w);
            assertNear(1.0, dot, 1.0E-4, "ZYX Euler round-trip failed for " + java.util.Arrays.toString(a));
        }

        // 2. Animation reload hot-swap on live ServerSkeletonRuntime backed by unchanged Java-registered geometry
        ServerBedrockAssetRegistry.clearAll();
        String geoJson = """
                {
                  "format_version": "1.12.0",
                  "minecraft:geometry": [{
                    "description": {"identifier": "geometry.reload_test", "texture_width": 16, "texture_height": 16},
                    "bones": [{"name": "root", "pivot": [0, 0, 0], "cubes": [{"origin": [-4, 0, -4], "size": [8, 8, 8], "uv": [0, 0]}]}]
                  }]
                }
                """;
        String animV1 = """
                {
                  "format_version": "1.8.0",
                  "animations": {
                    "qa.loop": {
                      "loop": true,
                      "animation_length": 1.0,
                      "timeline": {"0.5": "cross_initial;"}
                    }
                  }
                }
                """;
        String animV2 = """
                {
                  "format_version": "1.8.0",
                  "animations": {
                    "qa.loop": {
                      "loop": true,
                      "animation_length": 1.0,
                      "timeline": {"0.5": "cross_reloaded;"}
                    }
                  }
                }
                """;
        BedrockModelAsset javaModel = ServerBedrockAssetRegistry.registerGeometryJson("qa:java_geo", geoJson);
        ServerBedrockAssetRegistry.replaceDatapackAssets(Map.of(), Map.of("qa:animations/loop.animation.json", animV1));
        long gen1 = ServerBedrockAssetRegistry.animationGeneration();
        ServerSkeletonRuntime runtime = new ServerSkeletonRuntime(
                javaModel, "qa:animations/loop.animation.json", gen1,
                ServerBedrockAssetRegistry.animations("qa:animations/loop.animation.json"), null);
        runtime.play("main", "qa.loop");
        AnimationPlaybackClock.Step s1 = runtime.controller("main").advance(0.6);
        List<BedrockKeyframeEvent> ev1 = KeyframeCrossingCollector.collect(s1);
        assertEq(1, ev1.size(), "Initial clip should fire 1 keyframe");
        assertEq("cross_initial;", ev1.get(0).payload(), "Initial keyframe payload");

        // Reload datapack animations only — Java geometry generation stays unchanged!
        ServerBedrockAssetRegistry.replaceDatapackAssets(Map.of(), Map.of("qa:animations/loop.animation.json", animV2));
        long gen2 = ServerBedrockAssetRegistry.animationGeneration();
        assertTrue(gen2 != gen1, "Animation reload must bump animationGeneration");
        assertEq(javaModel.generation(), ServerBedrockAssetRegistry.model("qa:java_geo").orElseThrow().generation(),
                "Java geometry generation stays unchanged");
        runtime.refreshAnimations("qa:animations/loop.animation.json",
                ServerBedrockAssetRegistry.animations("qa:animations/loop.animation.json"), gen2);
        AnimationPlaybackClock.Step s2 = runtime.controller("main").advance(0.95);
        List<BedrockKeyframeEvent> ev2 = KeyframeCrossingCollector.collect(s2);
        assertEq(1, ev2.size(), "Reloaded clip must fire 1 keyframe on next crossing");
        assertEq("cross_reloaded;", ev2.get(0).payload(), "Reloaded live runtime must execute new instruction");

        // 3. BoneSocketRenderSync client cache + SkinnedMeshData.emitAsQuads
        BoneSocketRenderSync.clearAll();
        BoneSocketRenderSync.VisualEntry itemEntry = new BoneSocketRenderSync.VisualEntry(
                "item1", com.kltyton.bedrockruntime.api.socket.BoneSocketAttachment.Kind.ITEM,
                "minecraft:diamond_sword", new Matrix4f().translation(1, 2, 3));
        BoneSocketRenderSync.VisualEntry subEntry = new BoneSocketRenderSync.VisualEntry(
                "sub1", com.kltyton.bedrockruntime.api.socket.BoneSocketAttachment.Kind.SUB_MODEL,
                "qa:java_geo", new Matrix4f().translation(4, 5, 6));
        BoneSocketRenderSync.applyClientSnapshot(
                new BoneSocketRenderSync.EntitySnapshot(42, "minecraft:overworld", List.of(itemEntry, subEntry)), 100L);
        List<BoneSocketRenderSync.EntitySnapshot> active = BoneSocketRenderSync.activeClientVisuals("minecraft:overworld", 110L);
        assertEq(1, active.size(), "Active socket visuals should be cached");
        assertEq(2, active.get(0).entries().size(), "Both ITEM and SUB_MODEL entries present");
        List<BoneSocketRenderSync.EntitySnapshot> expired = BoneSocketRenderSync.activeClientVisuals("minecraft:overworld", 200L);
        assertEq(0, expired.size(), "Stale socket visuals must evict cleanly");

        SkinnedMeshData subMesh = SkinnedMeshCompiler.compile(javaModel);
        int[] emittedVertices = {0};
        subMesh.emitAsQuads(new Matrix4f(), 0xFFFFFFFF, 0, 0x00F000F0,
                (x, y, z, c, u, v, o, l, nx, ny, nz) -> emittedVertices[0]++);
        assertEq(subMesh.triangleCount() * 4, emittedVertices[0], "emitAsQuads must emit 4 quad vertices per triangle");
        ServerBedrockAssetRegistry.clearAll();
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
