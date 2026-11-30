package com.kltyton.bedrockruntime.model.bedrock;

import java.util.Comparator;
import java.util.List;
import java.util.Objects;

import org.joml.Vector3f;

/**
 * Single 3-component Bedrock animation channel timeline supporting constant values, numeric/Molang
 * keyframes, discontinuous {@code pre}/{@code post} values, linear, step, and Catmull-Rom interpolation.
 */
public final class BedrockKeyframeTrack {
    public enum LerpMode {
        LINEAR,
        CATMULLROM,
        STEP
    }

    public record Vec3Expression(BedrockMolangExpression x, BedrockMolangExpression y, BedrockMolangExpression z) {
        public Vec3Expression {
            Objects.requireNonNull(x, "x");
            Objects.requireNonNull(y, "y");
            Objects.requireNonNull(z, "z");
        }

        public Vector3f evaluate(BedrockMolangContext context, Vector3f target) {
            return target.set(
                    (float) x.evaluate(context),
                    (float) y.evaluate(context),
                    (float) z.evaluate(context));
        }
    }

    public record Keyframe(double timeSeconds, Vec3Expression pre, Vec3Expression post, LerpMode lerpMode) {
        public Keyframe {
            if (!Double.isFinite(timeSeconds) || timeSeconds < 0.0) {
                throw new IllegalArgumentException("keyframe time must be finite and >= 0");
            }
            Objects.requireNonNull(post, "post");
            pre = pre == null ? post : pre;
            lerpMode = lerpMode == null ? LerpMode.LINEAR : lerpMode;
        }
    }

    private final List<Keyframe> keyframes;

    public BedrockKeyframeTrack(List<Keyframe> keyframes) {
        Objects.requireNonNull(keyframes, "keyframes");
        this.keyframes = keyframes.stream()
                .sorted(Comparator.comparingDouble(Keyframe::timeSeconds))
                .toList();
    }

    public static BedrockKeyframeTrack constant(Vec3Expression value) {
        return new BedrockKeyframeTrack(List.of(new Keyframe(0.0, value, value, LerpMode.LINEAR)));
    }

    public boolean isEmpty() {
        return keyframes.isEmpty();
    }

    public List<Keyframe> keyframes() {
        return keyframes;
    }

    public double maxTimeSeconds() {
        return keyframes.isEmpty() ? 0.0 : keyframes.get(keyframes.size() - 1).timeSeconds();
    }

    public Vector3f sample(double timeSeconds, BedrockMolangContext context, Vector3f target) {
        if (keyframes.isEmpty()) {
            return target.zero();
        }
        int n = keyframes.size();
        if (n == 1 || timeSeconds <= keyframes.get(0).timeSeconds()) {
            return keyframes.get(0).post().evaluate(context, target);
        }
        if (timeSeconds >= keyframes.get(n - 1).timeSeconds()) {
            return keyframes.get(n - 1).post().evaluate(context, target);
        }

        int lo = 0;
        int hi = n - 1;
        while (lo + 1 < hi) {
            int mid = (lo + hi) >>> 1;
            if (keyframes.get(mid).timeSeconds() <= timeSeconds) {
                lo = mid;
            } else {
                hi = mid;
            }
        }
        Keyframe k1 = keyframes.get(lo);
        Keyframe k2 = keyframes.get(hi);
        double span = k2.timeSeconds() - k1.timeSeconds();
        if (span <= 1.0E-9 || k1.lerpMode() == LerpMode.STEP) {
            return k1.post().evaluate(context, target);
        }
        float t = (float) Math.max(0.0, Math.min(1.0, (timeSeconds - k1.timeSeconds()) / span));
        Vector3f p1 = k1.post().evaluate(context, new Vector3f());
        Vector3f p2 = k2.pre().evaluate(context, new Vector3f());

        if (k1.lerpMode() == LerpMode.CATMULLROM) {
            Keyframe k0 = keyframes.get(Math.max(0, lo - 1));
            Keyframe k3 = keyframes.get(Math.min(n - 1, hi + 1));
            Vector3f p0 = k0.post().evaluate(context, new Vector3f());
            Vector3f p3 = k3.pre().evaluate(context, new Vector3f());
            return catmullRom(p0, p1, p2, p3, t, target);
        }
        return target.set(
                p1.x + (p2.x - p1.x) * t,
                p1.y + (p2.y - p1.y) * t,
                p1.z + (p2.z - p1.z) * t);
    }

    private static Vector3f catmullRom(Vector3f p0, Vector3f p1, Vector3f p2, Vector3f p3,
                                       float t, Vector3f out) {
        float t2 = t * t;
        float t3 = t2 * t;
        float x = 0.5F * ((2.0F * p1.x)
                + (-p0.x + p2.x) * t
                + (2.0F * p0.x - 5.0F * p1.x + 4.0F * p2.x - p3.x) * t2
                + (-p0.x + 3.0F * p1.x - 3.0F * p2.x + p3.x) * t3);
        float y = 0.5F * ((2.0F * p1.y)
                + (-p0.y + p2.y) * t
                + (2.0F * p0.y - 5.0F * p1.y + 4.0F * p2.y - p3.y) * t2
                + (-p0.y + 3.0F * p1.y - 3.0F * p2.y + p3.y) * t3);
        float z = 0.5F * ((2.0F * p1.z)
                + (-p0.z + p2.z) * t
                + (2.0F * p0.z - 5.0F * p1.z + 4.0F * p2.z - p3.z) * t2
                + (-p0.z + 3.0F * p1.z - 3.0F * p2.z + p3.z) * t3);
        return out.set(x, y, z);
    }
}
