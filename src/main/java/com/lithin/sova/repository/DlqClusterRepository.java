package com.lithin.sova.repository;

import com.lithin.sova.domain.DlqCluster;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

public interface DlqClusterRepository extends JpaRepository<DlqCluster, UUID> {

    List<DlqCluster> findAllByOrderByUpdatedAtDesc();

    /**
     * Find the closest failure cluster by pgvector cosine similarity (1 - cosine_distance).
     * Uses HNSW index idx_dlq_clusters_embedding.
     */
    @Query(value = """
            SELECT id
            FROM dlq_clusters
            WHERE 1 - (embedding <=> CAST(:embedding AS vector)) >= :minSimilarity
            ORDER BY embedding <=> CAST(:embedding AS vector)
            LIMIT 1
            """, nativeQuery = true)
    Optional<UUID> findNearestClusterId(
            @Param("embedding") String embeddingLiteral,
            @Param("minSimilarity") double minSimilarity);

    @Modifying
    @Query(value = """
            INSERT INTO dlq_clusters (
                id, fingerprint, sample_error, embedding, category, safe_to_replay, job_count, created_at, updated_at
            ) VALUES (
                :id, :fingerprint, :sampleError, CAST(:embedding AS vector), 'PENDING_TRIAGE', false, 1, now(), now()
            )
            """, nativeQuery = true)
    void insertCluster(
            @Param("id") UUID id,
            @Param("fingerprint") String fingerprint,
            @Param("sampleError") String sampleError,
            @Param("embedding") String embeddingLiteral);

    @Modifying
    @Query(value = """
            UPDATE dlq_clusters
            SET job_count = job_count + 1,
                updated_at = now()
            WHERE id = :id
            """, nativeQuery = true)
    void incrementJobCount(@Param("id") UUID id);
}
