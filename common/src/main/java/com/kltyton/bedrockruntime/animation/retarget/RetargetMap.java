package com.kltyton.bedrockruntime.animation.retarget;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

/**
 * Immutable bone correspondence map between a source {@link SkeletonProfile} and a target {@link SkeletonProfile}.
 */
public final class RetargetMap {
    public enum TranslationMode {
        /** Ignore translation channel (rotation-only retargeting). */
        NONE,
        /** Scale translation by target/source reference height or bone-length ratio. */
        PROPORTIONAL,
        /** Copy translation pixel values verbatim. */
        ABSOLUTE
    }

    public record BoneMapping(
            int sourceBoneIndex,
            int targetBoneIndex,
            TranslationMode translationMode,
            float translationScaleOverride,
            boolean copyScale) {
    }

    private final SkeletonProfile source;
    private final SkeletonProfile target;
    private final Map<Integer, BoneMapping> byTargetBone;

    private RetargetMap(SkeletonProfile source, SkeletonProfile target, Map<Integer, BoneMapping> byTargetBone) {
        this.source = Objects.requireNonNull(source, "source");
        this.target = Objects.requireNonNull(target, "target");
        this.byTargetBone = Collections.unmodifiableMap(new LinkedHashMap<>(byTargetBone));
    }

    public static Builder builder(SkeletonProfile source, SkeletonProfile target) {
        return new Builder(source, target);
    }

    /** Builds an automatic retarget map matching semantic slots first, then identical bone names. */
    public static RetargetMap autoMatch(SkeletonProfile source, SkeletonProfile target) {
        return builder(source, target).matchSemanticSlots().matchIdenticalNames().build();
    }

    public SkeletonProfile source() {
        return source;
    }

    public SkeletonProfile target() {
        return target;
    }

    public Map<Integer, BoneMapping> mappingsByTarget() {
        return byTargetBone;
    }

    public static final class Builder {
        private final SkeletonProfile source;
        private final SkeletonProfile target;
        private final Map<Integer, BoneMapping> mappings = new LinkedHashMap<>();
        private final Set<String> ignoredTargetBones = new LinkedHashSet<>();

        private Builder(SkeletonProfile source, SkeletonProfile target) {
            this.source = Objects.requireNonNull(source, "source");
            this.target = Objects.requireNonNull(target, "target");
        }

        public Builder ignoreTargetBone(String targetBone) {
            ignoredTargetBones.add(Objects.requireNonNull(targetBone, "targetBone"));
            return this;
        }

        public Builder map(String sourceBone, String targetBone, TranslationMode translationMode,
                           float translationScaleOverride, boolean copyScale) {
            if (ignoredTargetBones.contains(targetBone)) {
                return this;
            }
            int srcIdx = source.skeleton().indexOf(sourceBone);
            int dstIdx = target.skeleton().indexOf(targetBone);
            if (srcIdx >= 0 && dstIdx >= 0) {
                mappings.put(dstIdx, new BoneMapping(srcIdx, dstIdx,
                        translationMode == null ? TranslationMode.PROPORTIONAL : translationMode,
                        translationScaleOverride, copyScale));
            }
            return this;
        }

        public Builder map(String sourceBone, String targetBone) {
            return map(sourceBone, targetBone, TranslationMode.PROPORTIONAL, -1.0F, true);
        }

        public Builder matchSemanticSlots() {
            for (Map.Entry<String, String> entry : target.slotToBone().entrySet()) {
                String srcBone = source.boneForSlot(entry.getKey());
                String dstBone = entry.getValue();
                if (srcBone != null && !ignoredTargetBones.contains(dstBone)) {
                    int dstIdx = target.skeleton().indexOf(dstBone);
                    if (!mappings.containsKey(dstIdx)) {
                        map(srcBone, dstBone);
                    }
                }
            }
            return this;
        }

        public Builder matchIdenticalNames() {
            for (var bone : target.skeleton().bones()) {
                if (ignoredTargetBones.contains(bone.name())) continue;
                int dstIdx = target.skeleton().indexOf(bone.name());
                if (mappings.containsKey(dstIdx)) continue;
                if (source.skeleton().indexOf(bone.name()) >= 0) {
                    map(bone.name(), bone.name());
                }
            }
            return this;
        }

        public RetargetMap build() {
            return new RetargetMap(source, target, mappings);
        }
    }
}
