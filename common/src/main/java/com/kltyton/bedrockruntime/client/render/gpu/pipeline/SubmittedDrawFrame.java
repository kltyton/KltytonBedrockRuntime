package com.kltyton.bedrockruntime.client.render.gpu.pipeline;

import java.util.Map;
import java.util.Objects;

import com.kltyton.bedrockruntime.client.render.gpu.indirect.GpuInstanceCompactor;
import com.kltyton.bedrockruntime.client.render.gpu.memory.BonePalettePool;

/**
 * Immutable Stage-2 (Submission) output handed off to Stage-3 (Drawing) on the render thread (K10, C02, C03).
 */
public record SubmittedDrawFrame(
        long frameIndex,
        GpuInstanceCompactor.CompactedDrawPayload compactedPayload,
        BonePalettePool.Lease bonePaletteLease,
        Map<Integer, Integer> selectedLodsByEntity,
        SubmissionStats stats) {

    public SubmittedDrawFrame {
        Objects.requireNonNull(compactedPayload, "compactedPayload");
        selectedLodsByEntity = selectedLodsByEntity == null ? Map.of() : Map.copyOf(selectedLodsByEntity);
        Objects.requireNonNull(stats, "stats");
    }

    public boolean isEmpty() {
        return compactedPayload.isEmpty();
    }

    public record SubmissionStats(
            int totalSubmittedEntities,
            int frustumCulled,
            int hiZCulled,
            int visibleEntities,
            int drawCommands,
            int drawGroups,
            int bonePaletteBones,
            long submissionNanos) {
        public static final SubmissionStats EMPTY = new SubmissionStats(0, 0, 0, 0, 0, 0, 0, 0L);
    }
}
