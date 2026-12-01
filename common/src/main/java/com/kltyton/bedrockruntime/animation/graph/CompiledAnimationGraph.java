package com.kltyton.bedrockruntime.animation.graph;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

import com.kltyton.bedrockruntime.animation.blend.BlendSpace1D;
import com.kltyton.bedrockruntime.animation.blend.BlendSpace2D;
import com.kltyton.bedrockruntime.animation.pose.BoneMask;
import com.kltyton.bedrockruntime.animation.pose.PoseBlender;
import com.kltyton.bedrockruntime.animation.pose.PoseBuffer;
import com.kltyton.bedrockruntime.animation.pose.SkeletonBinding;
import com.kltyton.bedrockruntime.animation.transition.PoseTransition;

/**
 * Compiled flat execution plan for an animation {@link GraphDefinition} bound to a
 * {@link SkeletonBinding} (K42 & K43).
 *
 * <p>Compiles the reachable subgraph from {@code definition.output()} into a topologically sorted
 * linear instruction array referencing pre-allocated pose registers, pre-resolved parameter slots,
 * pre-built blend spaces, and pre-built bone masks. Dead/unreachable nodes are pruned at compile
 * time, shared subgraphs (including {@link GraphDefinition.PoseCacheNode}) evaluate strictly once
 * per frame, and runtime evaluation runs with zero recursion and zero hash-map lookups.</p>
 */
public final class CompiledAnimationGraph {
    private final GraphDefinition definition;
    private final SkeletonBinding binding;
    private final Op[] instructions;
    private final int registerCount;
    private final int outputRegister;
    private final Map<String, Integer> parameterSlots;
    private final double[] defaultParameters;
    private final Map<String, Integer> velocitySlots;

    private CompiledAnimationGraph(GraphDefinition definition,
                                   SkeletonBinding binding,
                                   Op[] instructions,
                                   int registerCount,
                                   int outputRegister,
                                   Map<String, Integer> parameterSlots,
                                   double[] defaultParameters,
                                   Map<String, Integer> velocitySlots) {
        this.definition = definition;
        this.binding = binding;
        this.instructions = instructions;
        this.registerCount = registerCount;
        this.outputRegister = outputRegister;
        this.parameterSlots = parameterSlots;
        this.defaultParameters = defaultParameters;
        this.velocitySlots = velocitySlots;
    }

    public static CompiledAnimationGraph compile(GraphDefinition definition, SkeletonBinding binding) {
        Objects.requireNonNull(definition, "definition");
        Objects.requireNonNull(binding, "binding");

        // 1. Collect reachable nodes in topological post-order (dependencies before consumers).
        List<String> topoOrder = new ArrayList<>();
        Set<String> visited = new HashSet<>();
        dfsTopo(definition.output(), definition, visited, topoOrder);

        // 2. Assign linear register index to each reachable node and build parameter/velocity tables.
        Map<String, Integer> nodeReg = new HashMap<>(topoOrder.size());
        for (int i = 0; i < topoOrder.size(); i++) {
            nodeReg.put(topoOrder.get(i), i);
        }

        Map<String, Integer> paramSlots = new LinkedHashMap<>();
        List<Double> paramDefaults = new ArrayList<>();
        for (Map.Entry<String, Double> e : definition.defaultParameters().entrySet()) {
            paramSlots.put(e.getKey(), paramDefaults.size());
            paramDefaults.add(e.getValue());
        }

        Map<String, Integer> velSlots = new LinkedHashMap<>();
        Op[] ops = new Op[topoOrder.size()];

        for (int i = 0; i < topoOrder.size(); i++) {
            String id = topoOrder.get(i);
            GraphDefinition.Node node = definition.node(id);
            ops[i] = compileOp(i, node, definition, binding, nodeReg, paramSlots, paramDefaults, velSlots);
        }

        double[] defaults = new double[paramDefaults.size()];
        for (int i = 0; i < defaults.length; i++) {
            defaults[i] = paramDefaults.get(i);
        }
        int outReg = nodeReg.get(definition.output());
        return new CompiledAnimationGraph(
                definition, binding, ops, topoOrder.size(), outReg,
                Map.copyOf(paramSlots), defaults, Map.copyOf(velSlots));
    }

    public GraphDefinition definition() { return definition; }
    public SkeletonBinding binding() { return binding; }
    public int instructionCount() { return instructions.length; }
    public int registerCount() { return registerCount; }

    public int parameterSlot(String name) {
        Integer slot = parameterSlots.get(name);
        return slot == null ? -1 : slot;
    }

    public int velocitySlot(String inputKey) {
        Integer slot = velocitySlots.get(inputKey);
        return slot == null ? -1 : slot;
    }

    public Instance createInstance() {
        return new Instance(this);
    }

    /**
     * Per-entity stateful execution instance owning pre-allocated pose registers and parameter array.
     */
    public static final class Instance {
        private final CompiledAnimationGraph plan;
        private final PoseBuffer[] registers;
        private final PoseBuffer emptyPose;
        private final PoseBuffer additiveScratch;
        private final double[] parameters;
        private final PoseBuffer[] velocityInputs;
        private final float[][] weightScratch;
        private final PoseBuffer[][] poseArrayScratch;
        private long lastFrameId = Long.MIN_VALUE;
        private long lastSecondsBits = Long.MIN_VALUE;
        private boolean hasCache;

        private Instance(CompiledAnimationGraph plan) {
            this.plan = plan;
            this.registers = new PoseBuffer[plan.registerCount];
            for (int i = 0; i < plan.registerCount; i++) {
                this.registers[i] = new PoseBuffer(plan.binding);
            }
            this.emptyPose = new PoseBuffer(plan.binding);
            this.emptyPose.clear();
            this.additiveScratch = new PoseBuffer(plan.binding);
            this.parameters = plan.defaultParameters.clone();
            this.velocityInputs = new PoseBuffer[plan.velocitySlots.size()];
            this.weightScratch = new float[plan.instructions.length][];
            this.poseArrayScratch = new PoseBuffer[plan.instructions.length][];
            for (int i = 0; i < plan.instructions.length; i++) {
                Op op = plan.instructions[i];
                if (op instanceof Blend1DOp b1) {
                    weightScratch[i] = new float[b1.childRegs.length];
                    poseArrayScratch[i] = new PoseBuffer[b1.childRegs.length];
                    for (int k = 0; k < b1.childRegs.length; k++) {
                        poseArrayScratch[i][k] = registers[b1.childRegs[k]];
                    }
                } else if (op instanceof Blend2DOp b2) {
                    weightScratch[i] = new float[b2.childRegs.length];
                    poseArrayScratch[i] = new PoseBuffer[b2.childRegs.length];
                    for (int k = 0; k < b2.childRegs.length; k++) {
                        poseArrayScratch[i][k] = registers[b2.childRegs[k]];
                    }
                }
            }
        }

        public CompiledAnimationGraph plan() { return plan; }

        public Instance setParameter(String name, double value) {
            int slot = plan.parameterSlot(name);
            if (slot >= 0) {
                setParameterBySlot(slot, value);
            }
            return this;
        }

        public Instance setParameterBySlot(int slot, double value) {
            if (slot >= 0 && slot < parameters.length && Double.isFinite(value)) {
                parameters[slot] = value;
                hasCache = false;
            }
            return this;
        }

        public Instance setVelocityInput(String key, PoseBuffer pose) {
            int slot = plan.velocitySlot(key);
            if (slot >= 0 && pose != null) {
                if (velocityInputs[slot] == null) {
                    velocityInputs[slot] = new PoseBuffer(plan.binding);
                }
                velocityInputs[slot].copyFrom(pose);
                hasCache = false;
            }
            return this;
        }

        /**
         * Evaluates the compiled linear instruction stream in one cache-friendly loop with zero
         * recursion and zero map lookups.
         */
        public PoseBuffer evaluate(long frameId, double seconds, AnimationSampler sampler) {
            Objects.requireNonNull(sampler, "sampler");
            long secBits = Double.doubleToLongBits(seconds);
            if (hasCache && frameId == lastFrameId && secBits == lastSecondsBits) {
                return registers[plan.outputRegister];
            }
            Op[] ops = plan.instructions;
            for (int i = 0; i < ops.length; i++) {
                Op op = ops[i];
                PoseBuffer out = registers[op.destReg()];
                if (op instanceof AnimOp a) {
                    out.resetToBind();
                    double clipDur = 0.0;
                    if (a.node.timeMode() == GraphDefinition.TimeMode.PHASE) {
                        double sd = sampler.duration(a.node.animation());
                        if (Double.isFinite(sd) && sd > 0.0) clipDur = sd;
                    }
                    double localSec = a.node.localSeconds(seconds, clipDur);
                    sampler.sample(a.node.animation(), localSec, a.node.loop(), out);
                } else if (op instanceof VelocityOp v) {
                    PoseBuffer src = velocityInputs[v.velSlot];
                    if (src == null) out.clear();
                    else out.copyFrom(src);
                } else if (op instanceof CacheOp c) {
                    out.copyFrom(registers[c.srcReg]);
                } else if (op instanceof MaskOp m) {
                    PoseBlender.mask(registers[m.srcReg], m.mask, out);
                } else if (op instanceof Blend1DOp b1) {
                    float[] w = weightScratch[i];
                    b1.space.evaluate((float) parameters[b1.paramSlot], w);
                    PoseBlender.blendWeighted(poseArrayScratch[i], w, w.length, out);
                } else if (op instanceof Blend2DOp b2) {
                    float[] w = weightScratch[i];
                    b2.space.evaluate((float) parameters[b2.paramSlotX], (float) parameters[b2.paramSlotY], w);
                    PoseBlender.blendWeighted(poseArrayScratch[i], w, w.length, out);
                } else if (op instanceof BlendOp b) {
                    float w = (float) (b.weightParamSlot >= 0 ? parameters[b.weightParamSlot] : b.constWeight);
                    if (b.mask == null) {
                        PoseBlender.lerp(registers[b.baseReg], registers[b.inputReg], w, out);
                    } else {
                        PoseBlender.lerpMasked(registers[b.baseReg], registers[b.inputReg], b.mask, w, out);
                    }
                } else if (op instanceof AdditiveOp add) {
                    absoluteToBindDelta(registers[add.addReg], plan.binding, additiveScratch);
                    float w = (float) (add.weightParamSlot >= 0 ? parameters[add.weightParamSlot] : add.constWeight);
                    if (add.mask == null) {
                        PoseBlender.additive(registers[add.baseReg], additiveScratch, w, out);
                    } else {
                        PoseBlender.additiveMasked(registers[add.baseReg], additiveScratch, add.mask, w, out);
                    }
                } else if (op instanceof HermiteOp h) {
                    PoseBuffer fv = h.fromVelReg >= 0 ? registers[h.fromVelReg] : emptyPose;
                    PoseBuffer tv = h.toVelReg >= 0 ? registers[h.toVelReg] : emptyPose;
                    double phase = h.phaseParamSlot >= 0 ? parameters[h.phaseParamSlot] : h.constPhase;
                    PoseTransition.hermite(registers[h.fromReg], fv, registers[h.toReg], tv, h.duration, phase, out);
                }
            }
            lastFrameId = frameId;
            lastSecondsBits = secBits;
            hasCache = true;
            return registers[plan.outputRegister];
        }
    }

    private static void dfsTopo(String id, GraphDefinition def, Set<String> visited, List<String> order) {
        if (!visited.add(id)) {
            return;
        }
        GraphDefinition.Node node = def.node(id);
        for (String ref : node.references()) {
            dfsTopo(ref, def, visited, order);
        }
        order.add(id);
    }

    private static int internParam(String name, GraphDefinition def,
                                   Map<String, Integer> slots, List<Double> defaults) {
        if (name == null) {
            return -1;
        }
        Integer existing = slots.get(name);
        if (existing != null) {
            return existing;
        }
        int idx = defaults.size();
        slots.put(name, idx);
        defaults.add(def.defaultParameter(name));
        return idx;
    }

    private static Op compileOp(int destReg, GraphDefinition.Node node, GraphDefinition def,
                                SkeletonBinding binding, Map<String, Integer> nodeReg,
                                Map<String, Integer> paramSlots, List<Double> paramDefaults,
                                Map<String, Integer> velSlots) {
        if (node instanceof GraphDefinition.AnimationNode anim) {
            return new AnimOp(destReg, anim);
        }
        if (node instanceof GraphDefinition.VelocityInputNode vel) {
            int slot = velSlots.computeIfAbsent(vel.inputKey(), ignored -> velSlots.size());
            return new VelocityOp(destReg, slot);
        }
        if (node instanceof GraphDefinition.PoseCacheNode cache) {
            return new CacheOp(destReg, nodeReg.get(cache.source()));
        }
        if (node instanceof GraphDefinition.MaskNode mask) {
            return new MaskOp(destReg, nodeReg.get(mask.node()), buildMask(mask, binding));
        }
        if (node instanceof GraphDefinition.Blend1DNode b1) {
            int pSlot = internParam(b1.parameter(), def, paramSlots, paramDefaults);
            float[] pos = new float[b1.entries().size()];
            int[] children = new int[b1.entries().size()];
            for (int i = 0; i < pos.length; i++) {
                pos[i] = b1.entries().get(i).position();
                children[i] = nodeReg.get(b1.entries().get(i).node());
            }
            return new Blend1DOp(destReg, pSlot, new BlendSpace1D(pos), children);
        }
        if (node instanceof GraphDefinition.Blend2DNode b2) {
            int px = internParam(b2.parameterX(), def, paramSlots, paramDefaults);
            int py = internParam(b2.parameterY(), def, paramSlots, paramDefaults);
            float[] xs = new float[b2.entries().size()];
            float[] ys = new float[b2.entries().size()];
            int[] children = new int[b2.entries().size()];
            for (int i = 0; i < xs.length; i++) {
                GraphDefinition.Blend2DEntry e = b2.entries().get(i);
                xs[i] = e.x();
                ys[i] = e.y();
                children[i] = nodeReg.get(e.node());
            }
            return new Blend2DOp(destReg, px, py, new BlendSpace2D(xs, ys), children);
        }
        if (node instanceof GraphDefinition.BlendNode b) {
            int baseReg = nodeReg.get(b.base());
            GraphDefinition.Node inputNode = def.node(b.input());
            BoneMask mask = null;
            int inputReg;
            if (inputNode instanceof GraphDefinition.MaskNode m) {
                mask = buildMask(m, binding);
                inputReg = nodeReg.get(m.node());
            } else {
                inputReg = nodeReg.get(b.input());
            }
            int wSlot = internParam(b.weightParameter(), def, paramSlots, paramDefaults);
            return new BlendOp(destReg, baseReg, inputReg, b.weight(), wSlot, mask);
        }
        if (node instanceof GraphDefinition.AdditiveNode a) {
            int baseReg = nodeReg.get(a.base());
            GraphDefinition.Node addNode = def.node(a.additive());
            BoneMask mask = null;
            int addReg;
            if (addNode instanceof GraphDefinition.MaskNode m) {
                mask = buildMask(m, binding);
                addReg = nodeReg.get(m.node());
            } else {
                addReg = nodeReg.get(a.additive());
            }
            int wSlot = internParam(a.weightParameter(), def, paramSlots, paramDefaults);
            return new AdditiveOp(destReg, baseReg, addReg, a.weight(), wSlot, mask);
        }
        if (node instanceof GraphDefinition.HermiteNode h) {
            int fReg = nodeReg.get(h.from());
            int tReg = nodeReg.get(h.to());
            int fvReg = h.fromVelocity() == null ? -1 : nodeReg.get(h.fromVelocity());
            int tvReg = h.toVelocity() == null ? -1 : nodeReg.get(h.toVelocity());
            int pSlot = internParam(h.phaseParameter(), def, paramSlots, paramDefaults);
            return new HermiteOp(destReg, fReg, tReg, fvReg, tvReg, h.duration(), h.phase(), pSlot);
        }
        throw new IllegalStateException("Unsupported node type: " + node.getClass().getName());
    }

    private static BoneMask buildMask(GraphDefinition.MaskNode node, SkeletonBinding binding) {
        BoneMask.Builder builder = BoneMask.builder(binding);
        float weight = node.weight();
        for (String name : node.names()) builder.set(name, weight);
        for (Integer idx : node.indices()) builder.set(idx, weight);
        for (String sub : node.subtrees()) builder.subtree(sub, weight);
        return builder.build();
    }

    private static void absoluteToBindDelta(PoseBuffer absolute, SkeletonBinding binding, PoseBuffer delta) {
        int size = delta.size();
        for (int i = 0; i < size; i++) {
            if (absolute.hasTranslation(i)) {
                delta.setTranslation(i, absolute.translationX(i), absolute.translationY(i), absolute.translationZ(i));
            } else {
                delta.clearTranslation(i);
            }
            if (absolute.hasRotation(i)) {
                SkeletonBinding.Bone bone = binding.bone(i);
                delta.setRotation(i,
                        absolute.rotationX(i) - bone.bindRotX(),
                        absolute.rotationY(i) - bone.bindRotY(),
                        absolute.rotationZ(i) - bone.bindRotZ());
            } else {
                delta.clearRotation(i);
            }
            if (absolute.hasScale(i)) {
                delta.setScale(i, absolute.scaleX(i), absolute.scaleY(i), absolute.scaleZ(i));
            } else {
                delta.clearScale(i);
            }
        }
    }

    private sealed interface Op permits AnimOp, VelocityOp, CacheOp, MaskOp, Blend1DOp, Blend2DOp,
            BlendOp, AdditiveOp, HermiteOp {
        int destReg();
    }

    private record AnimOp(int destReg, GraphDefinition.AnimationNode node) implements Op {}
    private record VelocityOp(int destReg, int velSlot) implements Op {}
    private record CacheOp(int destReg, int srcReg) implements Op {}
    private record MaskOp(int destReg, int srcReg, BoneMask mask) implements Op {}
    private record Blend1DOp(int destReg, int paramSlot, BlendSpace1D space, int[] childRegs) implements Op {}
    private record Blend2DOp(int destReg, int paramSlotX, int paramSlotY, BlendSpace2D space, int[] childRegs) implements Op {}
    private record BlendOp(int destReg, int baseReg, int inputReg, double constWeight, int weightParamSlot, BoneMask mask) implements Op {}
    private record AdditiveOp(int destReg, int baseReg, int addReg, double constWeight, int weightParamSlot, BoneMask mask) implements Op {}
    private record HermiteOp(int destReg, int fromReg, int toReg, int fromVelReg, int toVelReg,
                             double duration, double constPhase, int phaseParamSlot) implements Op {}
}
