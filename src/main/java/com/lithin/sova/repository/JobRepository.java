package com.lithin.sova.repository;

import com.lithin.sova.domain.Job;
import com.lithin.sova.domain.JobStatus;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

public interface JobRepository extends JpaRepository<Job, UUID> {
    List<Job> findByStatusOrderByCreatedAtDesc(JobStatus status);

    List<Job> findAllByOrderByCreatedAtDesc();

    // Bounded variants for the dashboard so a public demo never streams an unbounded table.
    List<Job> findTop200ByOrderByCreatedAtDesc();

    List<Job> findTop200ByStatusOrderByCreatedAtDesc(JobStatus status);

    Optional<Job> findByIdempotencyKey(String idempotencyKey);

    List<Job> findByClusterIdAndStatus(UUID clusterId, JobStatus status);

    @Query("SELECT j.clusterId, COUNT(j) FROM Job j WHERE j.status = com.lithin.sova.domain.JobStatus.DEAD AND j.clusterId IS NOT NULL GROUP BY j.clusterId")
    List<Object[]> countDeadJobsByCluster();

    @Query("SELECT j.status, COUNT(j) FROM Job j GROUP BY j.status")
    List<Object[]> countGroupedByStatus();

    // Atomic single-statement claim using partial index idx_jobs_claimable.
    // SKIP LOCKED prevents concurrent workers from blocking or double-claiming the same rows.
    @Query(value = """
            WITH next_jobs AS (
                SELECT id
                FROM jobs
                WHERE status = 'PENDING'
                  AND (scheduled_at IS NULL OR scheduled_at <= now())
                  AND (next_retry_at IS NULL OR next_retry_at <= now())
                ORDER BY priority DESC, created_at
                FOR UPDATE SKIP LOCKED
                LIMIT :batchSize
            )
            UPDATE jobs j
            SET status = 'CLAIMED',
                claimed_by = :workerId,
                claimed_at = now(),
                updated_at = now()
            FROM next_jobs
            WHERE j.id = next_jobs.id
            RETURNING j.*
            """, nativeQuery = true)
    List<Job> claimBatch(@Param("workerId") String workerId, @Param("batchSize") int batchSize);

    @Query("""
            SELECT j FROM Job j
            WHERE j.status IN (com.lithin.sova.domain.JobStatus.CLAIMED, com.lithin.sova.domain.JobStatus.RUNNING)
              AND j.claimedAt < :claimedBefore
            """)
    List<Job> findStaleInFlightJobs(@Param("claimedBefore") Instant claimedBefore);
}
