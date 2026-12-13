package com.lithin.sova.dto;

import com.lithin.sova.domain.DlqCluster;
import com.lithin.sova.domain.TriageCategory;
import java.time.Instant;
import java.util.UUID;

public record DlqClusterResponse(
        UUID id,
        String fingerprint,
        String sampleError,
        TriageCategory category,
        boolean safeToReplay,
        String summary,
        String suggestedFix,
        int jobCount,
        long activeDeadJobs,
        Instant createdAt,
        Instant updatedAt) {

    public static DlqClusterResponse from(DlqCluster c, long activeDeadJobs) {
        return new DlqClusterResponse(
                c.getId(),
                c.getFingerprint(),
                c.getSampleError(),
                c.getCategory(),
                c.isSafeToReplay(),
                c.getSummary(),
                c.getSuggestedFix(),
                c.getJobCount(),
                activeDeadJobs,
                c.getCreatedAt(),
                c.getUpdatedAt());
    }
}
