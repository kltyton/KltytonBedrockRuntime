package com.kltyton.bedrockruntime.model.bedrock;

import java.util.Arrays;
import java.util.List;
import java.util.Objects;

import org.joml.Vector3f;

/**
 * Precompiled flat primitive SoA animation track (K13).
 *
 * <p>Eliminates per-sample list indirection, temporary {@link Vector3f} allocations, and redundant
 * Molang interpreter setup. Constant tracks evaluate directly from primitive float arrays using
 * O(1) cursor-hinted lookup with binary search fallback; mixed dynamic tracks only invoke Molang
 * on channels that are non-constant.</p>
 */
public final class CompiledAnimationTrack {
    public static final byte LERP_LINEAR = 0;
    public static final byte LERP_CATMULLROM = 1;
    public static final byte LERP_STEP = 2;

    private final int keyframeCount;
    private final boolean pureConstant;
    private final double[] times;
    private final byte[] lerpModes;
    private final float[] preX;
    private final float[] preY;
    private final float[] preZ;
    private final float[] postX;
    private final float[] postY;
    private final float[] postZ;
    // Only allocated when !pureConstant
    private final BedrockMolangExpression[] dynPreX;
    private final BedrockMolangExpression[] dynPreY;
    private final BedrockMolangExpression[] dynPreZ;
    private final BedrockMolangExpression[] dynPostX;
    private final BedrockMolangExpression[] dynPostY;
    private final BedrockMolangExpression[] dynPostZ;

    private CompiledAnimationTrack(int keyframeCount, boolean pureConstant,
                                   double[] times, byte[] lerpModes,
                                   float[] preX, float[] preY, float[] preZ,
                                   float[] postX, float[] postY, float[] postZ,
                                   BedrockMolangExpression[] dynPreX, BedrockMolangExpression[] dynPreY, BedrockMolangExpression[] dynPreZ,
                                   BedrockMolangExpression[] dynPostX, BedrockMolangExpression[] dynPostY, BedrockMolangExpression[] dynPostZ) {
        this.keyframeCount = keyframeCount;
        this.pureConstant = pureConstant;
        this.times = times;
        this.lerpModes = lerpModes;
        this.preX = preX;
        this.preY = preY;
        this.preZ = preZ;
        this.postX = postX;
        this.postY = postY;
        this.postZ = postZ;
        this.dynPreX = dynPreX;
        this.dynPreY = dynPreY;
        this.dynPreZ = dynPreZ;
        this.dynPostX = dynPostX;
        this.dynPostY = dynPostY;
        this.dynPostZ = dynPostZ;
    }

    public static CompiledAnimationTrack compile(BedrockKeyframeTrack track) {
        Objects.requireNonNull(track, "track");
        List<BedrockKeyframeTrack.Keyframe> kfs = track.keyframes();
        int n = kfs.size();
        if (n == 0) {
            return new CompiledAnimationTrack(0, true, new double[0], new byte[0],
                    new float[0], new float[0], new float[0], new float[0], new float[0], new float[0],
                    null, null, null, null, null, null);
        }
        boolean allConst = true;
        for (int i = 0; i < n; i++) {
            BedrockKeyframeTrack.Keyframe kf = kfs.get(i);
            if (!isVecConst(kf.pre()) || !isVecConst(kf.post())) {
                allConst = false;
                break;
            }
        }
        double[] times = new double[n];
        byte[] modes = new byte[n];
        float[] preX = new float[n], preY = new float[n], preZ = new float[n];
        float[] postX = new float[n], postY = new float[n], postZ = new float[n];
        BedrockMolangExpression[] dPreX = allConst ? null : new BedrockMolangExpression[n];
        BedrockMolangExpression[] dPreY = allConst ? null : new BedrockMolangExpression[n];
        BedrockMolangExpression[] dPreZ = allConst ? null : new BedrockMolangExpression[n];
        BedrockMolangExpression[] dPostX = allConst ? null : new BedrockMolangExpression[n];
        BedrockMolangExpression[] dPostY = allConst ? null : new BedrockMolangExpression[n];
        BedrockMolangExpression[] dPostZ = allConst ? null : new BedrockMolangExpression[n];

        for (int i = 0; i < n; i++) {
            BedrockKeyframeTrack.Keyframe kf = kfs.get(i);
            times[i] = kf.timeSeconds();
            modes[i] = switch (kf.lerpMode()) {
                case LINEAR -> LERP_LINEAR;
                case CATMULLROM -> LERP_CATMULLROM;
                case STEP -> LERP_STEP;
            };
            BedrockKeyframeTrack.Vec3Expression pre = kf.pre();
            BedrockKeyframeTrack.Vec3Expression post = kf.post();
            preX[i] = pre.x().isConstant() ? (float) pre.x().constantValue() : 0.0F;
            preY[i] = pre.y().isConstant() ? (float) pre.y().constantValue() : 0.0F;
            preZ[i] = pre.z().isConstant() ? (float) pre.z().constantValue() : 0.0F;
            postX[i] = post.x().isConstant() ? (float) post.x().constantValue() : 0.0F;
            postY[i] = post.y().isConstant() ? (float) post.y().constantValue() : 0.0F;
            postZ[i] = post.z().isConstant() ? (float) post.z().constantValue() : 0.0F;
            if (!allConst) {
                dPreX[i] = pre.x().isConstant() ? null : pre.x();
                dPreY[i] = pre.y().isConstant() ? null : pre.y();
                dPreZ[i] = pre.z().isConstant() ? null : pre.z();
                dPostX[i] = post.x().isConstant() ? null : post.x();
                dPostY[i] = post.y().isConstant() ? null : post.y();
                dPostZ[i] = post.z().isConstant() ? null : post.z();
            }
        }
        return new CompiledAnimationTrack(n, allConst, times, modes,
                preX, preY, preZ, postX, postY, postZ,
                dPreX, dPreY, dPreZ, dPostX, dPostY, dPostZ);
    }

    public int keyframeCount() {
        return keyframeCount;
    }

    public boolean isPureConstant() {
        return pureConstant;
    }

    public double[] timesCopy() {
        return Arrays.copyOf(times, keyframeCount);
    }

    public float postX(int idx) { return postX[idx]; }
    public float postY(int idx) { return postY[idx]; }
    public float postZ(int idx) { return postZ[idx]; }
    public float preX(int idx) { return preX[idx]; }
    public float preY(int idx) { return preY[idx]; }
    public float preZ(int idx) { return preZ[idx]; }
    public byte lerpMode(int idx) { return lerpModes[idx]; }

    public Vector3f sample(double timeSeconds, BedrockMolangContext context, Vector3f target) {
        return sample(timeSeconds, context, null, 0, target);
    }

    /**
     * Allocation-free sampling with optional monotonic cursor hint array {@code cursorHints[cursorSlot]}.
     */
    public Vector3f sample(double timeSeconds, BedrockMolangContext context,
                           int[] cursorHints, int cursorSlot, Vector3f target) {
        if (keyframeCount == 0) {
            return target.zero();
        }
        if (keyframeCount == 1 || timeSeconds <= times[0]) {
            return evalPost(0, context, target);
        }
        int last = keyframeCount - 1;
        if (timeSeconds >= times[last]) {
            return evalPost(last, context, target);
        }

        int lo = findSegment(timeSeconds, cursorHints, cursorSlot);
        int hi = lo + 1;
        double span = times[hi] - times[lo];
        byte mode = lerpModes[lo];
        if (span <= 1.0E-9 || mode == LERP_STEP) {
            return evalPost(lo, context, target);
        }
        float t = (float) Math.max(0.0, Math.min(1.0, (timeSeconds - times[lo]) / span));

        float p1x = evalPostX(lo, context);
        float p1y = evalPostY(lo, context);
        float p1z = evalPostZ(lo, context);
        float p2x = evalPreX(hi, context);
        float p2y = evalPreY(hi, context);
        float p2z = evalPreZ(hi, context);

        if (mode == LERP_CATMULLROM) {
            int i0 = Math.max(0, lo - 1);
            int i3 = Math.min(last, hi + 1);
            float p0x = evalPostX(i0, context);
            float p0y = evalPostY(i0, context);
            float p0z = evalPostZ(i0, context);
            float p3x = evalPreX(i3, context);
            float p3y = evalPreY(i3, context);
            float p3z = evalPreZ(i3, context);
            float t2 = t * t;
            float t3 = t2 * t;
            float x = 0.5F * ((2.0F * p1x) + (-p0x + p2x) * t
                    + (2.0F * p0x - 5.0F * p1x + 4.0F * p2x - p3x) * t2
                    + (-p0x + 3.0F * p1x - 3.0F * p2x + p3x) * t3);
            float y = 0.5F * ((2.0F * p1y) + (-p0y + p2y) * t
                    + (2.0F * p0y - 5.0F * p1y + 4.0F * p2y - p3y) * t2
                    + (-p0y + 3.0F * p1y - 3.0F * p2y + p3y) * t3);
            float z = 0.5F * ((2.0F * p1z) + (-p0z + p2z) * t
                    + (2.0F * p0z - 5.0F * p1z + 4.0F * p2z - p3z) * t2
                    + (-p0z + 3.0F * p1z - 3.0F * p2z + p3z) * t3);
            return target.set(x, y, z);
        }
        return target.set(
                p1x + (p2x - p1x) * t,
                p1y + (p2y - p1y) * t,
                p1z + (p2z - p1z) * t);
    }

    private int findSegment(double timeSeconds, int[] cursorHints, int cursorSlot) {
        if (cursorHints != null && cursorSlot >= 0 && cursorSlot < cursorHints.length) {
            int hint = cursorHints[cursorSlot];
            if (hint >= 0 && hint + 1 < keyframeCount) {
                if (times[hint] <= timeSeconds && timeSeconds < times[hint + 1]) {
                    return hint;
                }
                if (hint + 2 < keyframeCount && times[hint + 1] <= timeSeconds && timeSeconds < times[hint + 2]) {
                    cursorHints[cursorSlot] = hint + 1;
                    return hint + 1;
                }
            }
        }
        int lo = 0;
        int hi = keyframeCount - 1;
        while (lo + 1 < hi) {
            int mid = (lo + hi) >>> 1;
            if (times[mid] <= timeSeconds) {
                lo = mid;
            } else {
                hi = mid;
            }
        }
        if (cursorHints != null && cursorSlot >= 0 && cursorSlot < cursorHints.length) {
            cursorHints[cursorSlot] = lo;
        }
        return lo;
    }

    private Vector3f evalPost(int i, BedrockMolangContext ctx, Vector3f target) {
        if (pureConstant) {
            return target.set(postX[i], postY[i], postZ[i]);
        }
        return target.set(evalPostX(i, ctx), evalPostY(i, ctx), evalPostZ(i, ctx));
    }

    private float evalPreX(int i, BedrockMolangContext ctx) {
        return (pureConstant || dynPreX[i] == null) ? preX[i] : (float) dynPreX[i].evaluate(ctx);
    }

    private float evalPreY(int i, BedrockMolangContext ctx) {
        return (pureConstant || dynPreY[i] == null) ? preY[i] : (float) dynPreY[i].evaluate(ctx);
    }

    private float evalPreZ(int i, BedrockMolangContext ctx) {
        return (pureConstant || dynPreZ[i] == null) ? preZ[i] : (float) dynPreZ[i].evaluate(ctx);
    }

    private float evalPostX(int i, BedrockMolangContext ctx) {
        return (pureConstant || dynPostX[i] == null) ? postX[i] : (float) dynPostX[i].evaluate(ctx);
    }

    private float evalPostY(int i, BedrockMolangContext ctx) {
        return (pureConstant || dynPostY[i] == null) ? postY[i] : (float) dynPostY[i].evaluate(ctx);
    }

    private float evalPostZ(int i, BedrockMolangContext ctx) {
        return (pureConstant || dynPostZ[i] == null) ? postZ[i] : (float) dynPostZ[i].evaluate(ctx);
    }

    private static boolean isVecConst(BedrockKeyframeTrack.Vec3Expression v) {
        return v.x().isConstant() && v.y().isConstant() && v.z().isConstant();
    }
}
