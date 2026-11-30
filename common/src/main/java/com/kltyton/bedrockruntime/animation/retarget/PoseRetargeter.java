package com.kltyton.bedrockruntime.animation.retarget;

import java.util.Objects;

import com.kltyton.bedrockruntime.animation.graph.AnimationSampler;
import com.kltyton.bedrockruntime.animation.ik.SkeletonPoseSpace;
import com.kltyton.bedrockruntime.animation.pose.PoseBuffer;
import com.kltyton.bedrockruntime.animation.pose.SkeletonBinding;

import org.joml.Quaternionf;
import org.joml.Vector3f;

/**
 * Cross-skeleton Bedrock animation retargeter converting a source {@link PoseBuffer} into a
 * heterogeneous target {@link SkeletonBinding} using bind-pose alignment compensation and
 * proportional bone/height translation scaling.
 */
public final class PoseRetargeter {
    private final RetargetMap retargetMap;
    private final float heightRatio;

    public PoseRetargeter(RetargetMap retargetMap) {
        this.retargetMap = Objects.requireNonNull(retargetMap, "retargetMap");
        float srcH = retargetMap.source().referenceHeightPixels();
        float dstH = retargetMap.target().referenceHeightPixels();
        this.heightRatio = srcH > 1.0E-5F ? (dstH / srcH) : 1.0F;
    }

    public RetargetMap map() {
        return retargetMap;
    }

    public void retarget(PoseBuffer sourcePose, PoseBuffer targetPose) {
        Objects.requireNonNull(sourcePose, "sourcePose");
        Objects.requireNonNull(targetPose, "targetPose");
        if (!sourcePose.binding().sameSkeleton(retargetMap.source().skeleton())) {
            throw new IllegalArgumentException("sourcePose skeleton does not match RetargetMap source");
        }
        if (!targetPose.binding().sameSkeleton(retargetMap.target().skeleton())) {
            throw new IllegalArgumentException("targetPose skeleton does not match RetargetMap target");
        }

        targetPose.resetToBind();
        SkeletonProfile srcProfile = retargetMap.source();
        SkeletonProfile dstProfile = retargetMap.target();
        SkeletonBinding srcSkel = srcProfile.skeleton();
        SkeletonBinding dstSkel = dstProfile.skeleton();

        Vector3f tmpVec = new Vector3f();
        for (RetargetMap.BoneMapping mapping : retargetMap.mappingsByTarget().values()) {
            int s = mapping.sourceBoneIndex();
            int d = mapping.targetBoneIndex();

            // 1. Retarget rotation with bind-pose model-space basis alignment:
            //    Q_delta_src = Q_bind_src^-1 * Q_src
            //    Q_delta_world = Q_bindModel_src * Q_delta_src * Q_bindModel_src^-1
            //    Q_delta_dst = Q_bindModel_dst^-1 * Q_delta_world * Q_bindModel_dst
            //    Q_dst = Q_bind_dst * Q_delta_dst
            if (sourcePose.hasRotation(s)) {
                SkeletonBinding.Bone srcBone = srcSkel.bone(s);
                SkeletonBinding.Bone dstBone = dstSkel.bone(d);
                Quaternionf qBindSrc = new Quaternionf().rotateZYX(srcBone.bindRotZ(), srcBone.bindRotY(), srcBone.bindRotX());
                Quaternionf qBindDst = new Quaternionf().rotateZYX(dstBone.bindRotZ(), dstBone.bindRotY(), dstBone.bindRotX());
                Quaternionf qSrc = SkeletonPoseSpace.localRotationQuaternion(sourcePose, s);

                Quaternionf qDeltaSrc = new Quaternionf(qBindSrc).conjugate().mul(qSrc).normalize();
                Quaternionf qBindModelSrc = srcProfile.bindModelRotation(s);
                Quaternionf qBindModelDst = dstProfile.bindModelRotation(d);

                // Basis change from source bone bind frame to target bone bind frame.
                Quaternionf qAlign = new Quaternionf(qBindModelDst).conjugate().mul(qBindModelSrc).normalize();
                Quaternionf qDeltaDst = new Quaternionf(qAlign).mul(qDeltaSrc).mul(new Quaternionf(qAlign).conjugate()).normalize();
                Quaternionf qDst = new Quaternionf(qBindDst).mul(qDeltaDst).normalize();
                targetPose.setRotationQuaternion(d, qDst);
            }

            // 2. Retarget translation according to scaling mode.
            if (sourcePose.hasTranslation(s) && mapping.translationMode() != RetargetMap.TranslationMode.NONE) {
                sourcePose.translation(s, tmpVec);
                float scale = 1.0F;
                if (mapping.translationMode() == RetargetMap.TranslationMode.PROPORTIONAL) {
                    if (mapping.translationScaleOverride() > 0.0F) {
                        scale = mapping.translationScaleOverride();
                    } else {
                        float srcLen = srcProfile.boneLengthPixels(s);
                        float dstLen = dstProfile.boneLengthPixels(d);
                        scale = (srcLen > 1.0E-4F && dstLen > 1.0E-4F) ? (dstLen / srcLen) : heightRatio;
                    }
                }
                targetPose.setTranslation(d, tmpVec.x * scale, tmpVec.y * scale, tmpVec.z * scale);
            }

            // 3. Optionally retarget scale.
            if (mapping.copyScale() && sourcePose.hasScale(s)) {
                sourcePose.scale(s, tmpVec);
                targetPose.setScale(d, tmpVec.x, tmpVec.y, tmpVec.z);
            }
        }
    }

    /**
     * Wraps a source-skeleton {@link AnimationSampler} so any target-skeleton {@code GraphRuntime}
     * or {@code StateMachineRuntime} can sample source animations transparently.
     */
    public AnimationSampler adaptSampler(AnimationSampler sourceSampler) {
        Objects.requireNonNull(sourceSampler, "sourceSampler");
        PoseBuffer scratchSource = new PoseBuffer(retargetMap.source().skeleton());
        return new AnimationSampler() {
            @Override
            public void sample(String animation, double seconds, boolean loop, PoseBuffer target) {
                scratchSource.resetToBind();
                sourceSampler.sample(animation, seconds, loop, scratchSource);
                retarget(scratchSource, target);
            }

            @Override
            public double duration(String animation) {
                return sourceSampler.duration(animation);
            }
        };
    }
}
