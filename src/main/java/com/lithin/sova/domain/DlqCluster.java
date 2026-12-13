package com.lithin.sova.domain;

import jakarta.persistence.*;
import java.time.Instant;
import java.util.UUID;

@Entity
@Table(name = "dlq_clusters")
public class DlqCluster {

    @Id
    private UUID id;

    @Column(nullable = false, columnDefinition = "text")
    private String fingerprint;

    @Column(name = "sample_error", nullable = false, columnDefinition = "text")
    private String sampleError;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 40)
    private TriageCategory category;

    @Column(name = "safe_to_replay", nullable = false)
    private boolean safeToReplay;

    @Column(columnDefinition = "text")
    private String summary;

    @Column(name = "suggested_fix", columnDefinition = "text")
    private String suggestedFix;

    @Column(name = "job_count", nullable = false)
    private int jobCount;

    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt;

    @Column(name = "updated_at", nullable = false)
    private Instant updatedAt;

    protected DlqCluster() {}

    public UUID getId() { return id; }
    public String getFingerprint() { return fingerprint; }
    public String getSampleError() { return sampleError; }
    public TriageCategory getCategory() { return category; }
    public boolean isSafeToReplay() { return safeToReplay; }
    public String getSummary() { return summary; }
    public String getSuggestedFix() { return suggestedFix; }
    public int getJobCount() { return jobCount; }
    public Instant getCreatedAt() { return createdAt; }
    public Instant getUpdatedAt() { return updatedAt; }

    public void applyTriage(TriageCategory category, boolean safeToReplay, String summary, String suggestedFix) {
        this.category = category;
        this.safeToReplay = safeToReplay;
        this.summary = summary;
        this.suggestedFix = suggestedFix;
        this.updatedAt = Instant.now();
    }
}
