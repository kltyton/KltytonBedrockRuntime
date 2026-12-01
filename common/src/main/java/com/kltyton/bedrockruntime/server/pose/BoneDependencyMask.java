package com.kltyton.bedrockruntime.server.pose;

import java.util.BitSet;
import java.util.Collection;
import java.util.Objects;

import com.kltyton.bedrockruntime.animation.pose.SkeletonBinding;

/**
 * Dependency-aware bone evaluation mask computing the minimal parent-closed bone subset needed by
 * active hitboxes, sockets, locators, and IK chains (K15).
 */
public final class BoneDependencyMask {
    private final int boneCount;
    private final BitSet required;
    private final int requiredCount;

    private BoneDependencyMask(int boneCount, BitSet required) {
        this.boneCount = boneCount;
        this.required = (BitSet) required.clone();
        this.requiredCount = this.required.cardinality();
    }

    public static BoneDependencyMask all(SkeletonBinding skeleton) {
        Objects.requireNonNull(skeleton, "skeleton");
        BitSet bits = new BitSet(skeleton.size());
        bits.set(0, skeleton.size());
        return new BoneDependencyMask(skeleton.size(), bits);
    }

    /**
     * Builds the minimal transitive parent closure for all requested leaf/target bone names.
     */
    public static BoneDependencyMask fromTargetBones(SkeletonBinding skeleton, Collection<String> targetBoneNames) {
        Objects.requireNonNull(skeleton, "skeleton");
        BitSet bits = new BitSet(skeleton.size());
        if (targetBoneNames != null) {
            for (String name : targetBoneNames) {
                if (name == null) {
                    continue;
                }
                int idx = skeleton.indexOf(name);
                while (idx >= 0 && !bits.get(idx)) {
                    bits.set(idx);
                    idx = skeleton.parentIndex(idx);
                }
            }
        }
        return new BoneDependencyMask(skeleton.size(), bits);
    }

    public BoneDependencyMask union(BoneDependencyMask other) {
        Objects.requireNonNull(other, "other");
        BitSet merged = (BitSet) this.required.clone();
        merged.or(other.required);
        return new BoneDependencyMask(Math.max(this.boneCount, other.boneCount), merged);
    }

    public boolean isRequired(int boneIndex) {
        return boneIndex >= 0 && boneIndex < boneCount && required.get(boneIndex);
    }

    public int requiredCount() {
        return requiredCount;
    }

    public int totalBones() {
        return boneCount;
    }

    public int skippedCount() {
        return Math.max(0, boneCount - requiredCount);
    }
}
