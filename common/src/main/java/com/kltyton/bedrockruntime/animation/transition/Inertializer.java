package com.kltyton.bedrockruntime.animation.transition;

import java.util.Objects;

import com.kltyton.bedrockruntime.animation.pose.PoseBuffer;
import com.kltyton.bedrockruntime.animation.pose.SkeletonBinding;

import org.joml.Quaternionf;
import org.joml.Vector3f;

/**
 * Dead-blending pose inertialization transition solver (K35).
 *
 * <p>Captures the instantaneous translation, shortest-path quaternion axis-angle, and scale
 * differences plus initial velocities at the cut from a source pose to a target pose, then decays
 * those offsets smoothly along a {@code C^2}-continuous quintic polynomial without ever re-evaluating
 * the source animation clip.</p>
 */
public final class Inertializer {
    private final SkeletonBinding binding;
    private final int boneCount;

    // Initial position offsets & velocities (per bone * 3)
    private final float[] posX0, posV0, posT1;
    // Initial rotation axis (unit), angle magnitude, angular speed, duration per bone
    private final float[] rotAxisX, rotAxisY, rotAxisZ;
    private final float[] rotTheta0, rotVel0, rotT1;
    // Initial scale offsets & velocities (per bone * 3)
    private final float[] sclX0, sclV0, sclT1;

    private double elapsedSeconds;
    private double maxDurationSeconds;
    private boolean active;

    public Inertializer(SkeletonBinding binding) {
        this.binding = Objects.requireNonNull(binding, "binding");
        this.boneCount = binding.size();
        this.posX0 = new float[boneCount * 3];
        this.posV0 = new float[boneCount * 3];
        this.posT1 = new float[boneCount * 3];
        this.rotAxisX = new float[boneCount];
        this.rotAxisY = new float[boneCount];
        this.rotAxisZ = new float[boneCount];
        this.rotTheta0 = new float[boneCount];
        this.rotVel0 = new float[boneCount];
        this.rotT1 = new float[boneCount];
        this.sclX0 = new float[boneCount * 3];
        this.sclV0 = new float[boneCount * 3];
        this.sclT1 = new float[boneCount * 3];
    }

    public boolean isActive() {
        return active;
    }

    public double elapsedSeconds() {
        return elapsedSeconds;
    }

    public double durationSeconds() {
        return maxDurationSeconds;
    }

    public void reset() {
        active = false;
        elapsedSeconds = 0.0;
        maxDurationSeconds = 0.0;
    }

    /**
     * Initiates an inertialized transition at a cut from {@code sourcePose} (with optional prior frame
     * {@code sourcePrevPose} separated by {@code previousDt}) to {@code targetPose} over {@code durationSeconds}.
     */
    public void startTransition(PoseBuffer sourcePose,
                                PoseBuffer sourcePrevPose,
                                double previousDt,
                                PoseBuffer targetPose,
                                double durationSeconds) {
        Objects.requireNonNull(sourcePose, "sourcePose");
        Objects.requireNonNull(targetPose, "targetPose");
        if (!sourcePose.binding().sameSkeleton(binding) || !targetPose.binding().sameSkeleton(binding)) {
            throw new IllegalArgumentException("Inertializer skeleton mismatch");
        }
        if (durationSeconds <= 1.0E-5) {
            reset();
            return;
        }
        float dur = (float) durationSeconds;
        float invDt = (sourcePrevPose != null && previousDt > 1.0E-5) ? (float) (1.0 / previousDt) : 0.0F;

        Quaternionf qSrc = new Quaternionf();
        Quaternionf qPrev = new Quaternionf();
        Quaternionf qTgt = new Quaternionf();
        Quaternionf qDiff = new Quaternionf();
        Quaternionf qDiffPrev = new Quaternionf();
        Vector3f axis = new Vector3f();

        for (int i = 0; i < boneCount; i++) {
            // Translation offsets & velocities
            float sx = sourcePose.hasTranslation(i) ? sourcePose.translationX(i) : 0.0F;
            float sy = sourcePose.hasTranslation(i) ? sourcePose.translationY(i) : 0.0F;
            float sz = sourcePose.hasTranslation(i) ? sourcePose.translationZ(i) : 0.0F;
            float tx = targetPose.hasTranslation(i) ? targetPose.translationX(i) : 0.0F;
            float ty = targetPose.hasTranslation(i) ? targetPose.translationY(i) : 0.0F;
            float tz = targetPose.hasTranslation(i) ? targetPose.translationZ(i) : 0.0F;
            float px = (sourcePrevPose != null && sourcePrevPose.hasTranslation(i)) ? sourcePrevPose.translationX(i) : sx;
            float py = (sourcePrevPose != null && sourcePrevPose.hasTranslation(i)) ? sourcePrevPose.translationY(i) : sy;
            float pz = (sourcePrevPose != null && sourcePrevPose.hasTranslation(i)) ? sourcePrevPose.translationZ(i) : sz;

            initScalar(posX0, posV0, posT1, i * 3, sx - tx, (sx - px) * invDt, dur);
            initScalar(posX0, posV0, posT1, i * 3 + 1, sy - ty, (sy - py) * invDt, dur);
            initScalar(posX0, posV0, posT1, i * 3 + 2, sz - tz, (sz - pz) * invDt, dur);

            // Rotation shortest-path quaternion difference qDiff = qSrc * conj(qTgt)
            readQuat(sourcePose, i, qSrc);
            readQuat(targetPose, i, qTgt);
            qDiff.set(qSrc).mul(new Quaternionf(qTgt).conjugate()).normalize();
            if (qDiff.w < 0.0F) {
                qDiff.set(-qDiff.x, -qDiff.y, -qDiff.z, -qDiff.w);
            }
            float sinHalf = (float) Math.sqrt(qDiff.x * qDiff.x + qDiff.y * qDiff.y + qDiff.z * qDiff.z);
            float theta0 = 2.0F * (float) Math.atan2(sinHalf, qDiff.w);
            if (sinHalf > 1.0E-6F) {
                axis.set(qDiff.x / sinHalf, qDiff.y / sinHalf, qDiff.z / sinHalf);
            } else {
                axis.set(0.0F, 1.0F, 0.0F);
                theta0 = 0.0F;
            }
            float omega0 = 0.0F;
            if (invDt > 0.0F && sinHalf > 1.0E-6F) {
                readQuat(sourcePrevPose, i, qPrev);
                qDiffPrev.set(qPrev).mul(new Quaternionf(qTgt).conjugate()).normalize();
                if (qDiffPrev.w < 0.0F) {
                    qDiffPrev.set(-qDiffPrev.x, -qDiffPrev.y, -qDiffPrev.z, -qDiffPrev.w);
                }
                float projSin = qDiffPrev.x * axis.x + qDiffPrev.y * axis.y + qDiffPrev.z * axis.z;
                float thetaPrev = 2.0F * (float) Math.atan2(projSin, qDiffPrev.w);
                omega0 = (theta0 - thetaPrev) * invDt;
            }
            rotAxisX[i] = axis.x;
            rotAxisY[i] = axis.y;
            rotAxisZ[i] = axis.z;
            rotTheta0[i] = theta0;
            rotVel0[i] = sanitizeVelocity(theta0, omega0);
            rotT1[i] = clampOvershootDuration(theta0, rotVel0[i], dur);

            // Scale offsets & velocities
            float ssx = sourcePose.hasScale(i) ? sourcePose.scaleX(i) : 1.0F;
            float ssy = sourcePose.hasScale(i) ? sourcePose.scaleY(i) : 1.0F;
            float ssz = sourcePose.hasScale(i) ? sourcePose.scaleZ(i) : 1.0F;
            float tsx = targetPose.hasScale(i) ? targetPose.scaleX(i) : 1.0F;
            float tsy = targetPose.hasScale(i) ? targetPose.scaleY(i) : 1.0F;
            float tsz = targetPose.hasScale(i) ? targetPose.scaleZ(i) : 1.0F;
            float psx = (sourcePrevPose != null && sourcePrevPose.hasScale(i)) ? sourcePrevPose.scaleX(i) : ssx;
            float psy = (sourcePrevPose != null && sourcePrevPose.hasScale(i)) ? sourcePrevPose.scaleY(i) : ssy;
            float psz = (sourcePrevPose != null && sourcePrevPose.hasScale(i)) ? sourcePrevPose.scaleZ(i) : ssz;

            initScalar(sclX0, sclV0, sclT1, i * 3, ssx - tsx, (ssx - psx) * invDt, dur);
            initScalar(sclX0, sclV0, sclT1, i * 3 + 1, ssy - tsy, (ssy - psy) * invDt, dur);
            initScalar(sclX0, sclV0, sclT1, i * 3 + 2, ssz - tsz, (ssz - psz) * invDt, dur);
        }

        this.elapsedSeconds = 0.0;
        this.maxDurationSeconds = durationSeconds;
        this.active = true;
    }

    /**
     * Advances the inertialization clock by {@code dtSeconds} and writes {@code targetPose + decayingOffset}
     * into {@code out}. Does NOT touch any source animation clip.
     */
    public void apply(PoseBuffer targetPose, double dtSeconds, PoseBuffer out) {
        Objects.requireNonNull(targetPose, "targetPose");
        Objects.requireNonNull(out, "out");
        out.copyFrom(targetPose);
        if (!active) {
            return;
        }
        elapsedSeconds += Math.max(0.0, dtSeconds);
        if (elapsedSeconds >= maxDurationSeconds) {
            active = false;
            return;
        }
        float t = (float) elapsedSeconds;
        Quaternionf qTgt = new Quaternionf();
        Quaternionf qOff = new Quaternionf();
        Vector3f euler = new Vector3f();

        for (int i = 0; i < boneCount; i++) {
            int o = i * 3;
            float dx = evalQuintic(posX0[o], posV0[o], posT1[o], t);
            float dy = evalQuintic(posX0[o + 1], posV0[o + 1], posT1[o + 1], t);
            float dz = evalQuintic(posX0[o + 2], posV0[o + 2], posT1[o + 2], t);
            if (Math.abs(dx) > 1.0E-6F || Math.abs(dy) > 1.0E-6F || Math.abs(dz) > 1.0E-6F) {
                float bx = targetPose.hasTranslation(i) ? targetPose.translationX(i) : 0.0F;
                float by = targetPose.hasTranslation(i) ? targetPose.translationY(i) : 0.0F;
                float bz = targetPose.hasTranslation(i) ? targetPose.translationZ(i) : 0.0F;
                out.setTranslation(i, bx + dx, by + dy, bz + dz);
            }

            float angle = evalQuintic(rotTheta0[i], rotVel0[i], rotT1[i], t);
            if (Math.abs(angle) > 1.0E-6F) {
                readQuat(targetPose, i, qTgt);
                qOff.fromAxisAngleRad(rotAxisX[i], rotAxisY[i], rotAxisZ[i], angle);
                qOff.mul(qTgt).normalize();
                PoseBuffer.quaternionToEulerZYX(qOff, euler);
                out.setRotation(i, euler.x, euler.y, euler.z);
            }

            float dsx = evalQuintic(sclX0[o], sclV0[o], sclT1[o], t);
            float dsy = evalQuintic(sclX0[o + 1], sclV0[o + 1], sclT1[o + 1], t);
            float dsz = evalQuintic(sclX0[o + 2], sclV0[o + 2], sclT1[o + 2], t);
            if (Math.abs(dsx) > 1.0E-6F || Math.abs(dsy) > 1.0E-6F || Math.abs(dsz) > 1.0E-6F) {
                float bsx = targetPose.hasScale(i) ? targetPose.scaleX(i) : 1.0F;
                float bsy = targetPose.hasScale(i) ? targetPose.scaleY(i) : 1.0F;
                float bsz = targetPose.hasScale(i) ? targetPose.scaleZ(i) : 1.0F;
                out.setScale(i, bsx + dsx, bsy + dsy, bsz + dsz);
            }
        }
    }

    private void readQuat(PoseBuffer pose, int idx, Quaternionf out) {
        if (pose.hasRotation(idx)) {
            pose.rotationQuaternion(idx, out);
        } else {
            SkeletonBinding.Bone b = binding.bone(idx);
            out.rotationZYX(b.bindRotZ(), b.bindRotY(), b.bindRotX());
        }
    }

    private static void initScalar(float[] x0Arr, float[] v0Arr, float[] t1Arr, int idx,
                                   float x0, float v0, float dur) {
        float safeV0 = sanitizeVelocity(x0, v0);
        x0Arr[idx] = x0;
        v0Arr[idx] = safeV0;
        t1Arr[idx] = clampOvershootDuration(x0, safeV0, dur);
    }

    private static float sanitizeVelocity(float x0, float v0) {
        // Clamp velocities pointing away from zero to avoid initial overshoot away from target.
        if ((x0 > 0.0F && v0 > 0.0F) || (x0 < 0.0F && v0 < 0.0F)) {
            return 0.0F;
        }
        return v0;
    }

    private static float clampOvershootDuration(float x0, float v0, float requestedDur) {
        if (Math.abs(x0) <= 1.0E-6F || Math.abs(v0) <= 1.0E-6F) {
            return requestedDur;
        }
        // Prevent zero-crossing overshoot: t1 <= -5 * x0 / v0
        float maxT = -5.0F * x0 / v0;
        if (maxT > 1.0E-4F && maxT < requestedDur) {
            return maxT;
        }
        return requestedDur;
    }

    /**
     * Evaluates C^2-continuous quintic inertialization polynomial satisfying:
     * {@code x(0)=x0, x'(0)=v0, x''(0)=a0, x(t1)=0, x'(t1)=0, x''(t1)=0}.
     */
    private static float evalQuintic(float x0, float v0, float t1, float t) {
        if (Math.abs(x0) <= 1.0E-7F || t >= t1 || t1 <= 1.0E-6F) {
            return 0.0F;
        }
        float a0 = (-8.0F * v0 * t1 - 20.0F * x0) / (t1 * t1);
        if ((x0 > 0.0F && a0 > 0.0F) || (x0 < 0.0F && a0 < 0.0F)) {
            a0 = 0.0F;
        }
        float t1_2 = t1 * t1;
        float t1_3 = t1_2 * t1;
        float t1_4 = t1_3 * t1;
        float t1_5 = t1_4 * t1;
        float A = -(a0 * t1_2 + 6.0F * v0 * t1 + 12.0F * x0) / (2.0F * t1_5);
        float B = (3.0F * a0 * t1_2 + 16.0F * v0 * t1 + 30.0F * x0) / (2.0F * t1_4);
        float C = -(3.0F * a0 * t1_2 + 12.0F * v0 * t1 + 20.0F * x0) / (2.0F * t1_3);
        float t2 = t * t;
        float t3 = t2 * t;
        float t4 = t3 * t;
        float t5 = t4 * t;
        return A * t5 + B * t4 + C * t3 + 0.5F * a0 * t2 + v0 * t + x0;
    }
}
