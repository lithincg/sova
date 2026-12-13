package com.lithin.sova.ai;

import com.lithin.sova.config.SovaAiProperties;
import com.lithin.sova.domain.DlqCluster;
import com.lithin.sova.domain.Job;
import com.lithin.sova.domain.JobAttempt;
import com.lithin.sova.domain.JobStatus;
import com.lithin.sova.dto.DlqClusterResponse;
import com.lithin.sova.dto.JobResponse;
import com.lithin.sova.repository.DlqClusterRepository;
import com.lithin.sova.repository.JobAttemptRepository;
import com.lithin.sova.repository.JobRepository;
import com.lithin.sova.service.JobNotFoundException;
import io.micrometer.core.instrument.MeterRegistry;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class DlqTriageService {

    private static final Logger log = LoggerFactory.getLogger(DlqTriageService.class);

    private final JobRepository jobRepository;
    private final JobAttemptRepository attemptRepository;
    private final DlqClusterRepository clusterRepository;
    private final AiGatewayClient aiClient;
    private final SovaAiProperties aiProperties;
    private final MeterRegistry meterRegistry;

    public DlqTriageService(
            JobRepository jobRepository,
            JobAttemptRepository attemptRepository,
            DlqClusterRepository clusterRepository,
            AiGatewayClient aiClient,
            SovaAiProperties aiProperties,
            MeterRegistry meterRegistry) {
        this.jobRepository = jobRepository;
        this.attemptRepository = attemptRepository;
        this.clusterRepository = clusterRepository;
        this.aiClient = aiClient;
        this.aiProperties = aiProperties;
        this.meterRegistry = meterRegistry;
    }

    @Transactional
    public DlqClusterResponse triageDeadJob(UUID jobId) {
        Job job = jobRepository.findById(jobId).orElseThrow(() -> new JobNotFoundException(jobId));
        if (job.getStatus() != JobStatus.DEAD) {
            throw new IllegalStateException("Only DEAD jobs can be triaged; current status is " + job.getStatus());
        }

        if (job.getClusterId() != null) {
            DlqCluster existing = clusterRepository.findById(job.getClusterId()).orElse(null);
            if (existing != null) {
                return DlqClusterResponse.from(existing, countDeadInCluster(existing.getId()));
            }
        }

        List<JobAttempt> attempts = attemptRepository.findByJobIdOrderByIdAsc(jobId);
        String errorTrace = extractLatestError(attempts);
        String fingerprintInput = job.getType() + " | " + errorTrace;

        float[] vector = aiClient.embed(fingerprintInput);
        String vectorLiteral = AiGatewayClient.toPgVectorLiteral(vector);

        Optional<UUID> nearestId = clusterRepository.findNearestClusterId(
                vectorLiteral, aiProperties.similarityThreshold());

        DlqCluster cluster;
        if (nearestId.isPresent()) {
            UUID clusterId = nearestId.get();
            clusterRepository.incrementJobCount(clusterId);
            job.assignCluster(clusterId);
            jobRepository.save(job);
            cluster = clusterRepository.findById(clusterId).orElseThrow();
            meterRegistry.counter("sova.ai.clusters.matched").increment();
            log.info("Matched DEAD job {} to existing DLQ cluster {} ({})",
                    jobId, clusterId, cluster.getCategory());
        } else {
            UUID clusterId = UUID.randomUUID();
            String fingerprint = buildFingerprint(job.getType(), errorTrace);
            clusterRepository.insertCluster(clusterId, fingerprint, errorTrace, vectorLiteral);

            AiGatewayClient.TriageResult triage = aiClient.triageFailure(
                    job.getType(), job.getPayload(), errorTrace);

            cluster = clusterRepository.findById(clusterId).orElseThrow();
            cluster.applyTriage(
                    triage.category(),
                    triage.safeToReplay(),
                    triage.summary(),
                    triage.suggestedFix());
            clusterRepository.save(cluster);

            job.assignCluster(clusterId);
            jobRepository.save(job);

            meterRegistry.counter("sova.ai.clusters.created").increment();
            meterRegistry.counter("sova.ai.triage.completed", "category", triage.category().name()).increment();
            log.info("Created DLQ cluster {} for job {} category={} safeToReplay={}",
                    clusterId, jobId, triage.category(), triage.safeToReplay());
        }

        return DlqClusterResponse.from(cluster, countDeadInCluster(cluster.getId()));
    }

    @Transactional(readOnly = true)
    public List<DlqClusterResponse> listClusters() {
        Map<UUID, Long> deadCounts = new HashMap<>();
        for (Object[] row : jobRepository.countDeadJobsByCluster()) {
            deadCounts.put((UUID) row[0], ((Number) row[1]).longValue());
        }
        return clusterRepository.findAllByOrderByUpdatedAtDesc().stream()
                .map(c -> DlqClusterResponse.from(c, deadCounts.getOrDefault(c.getId(), 0L)))
                .toList();
    }

    @Transactional
    public List<JobResponse> replayCluster(UUID clusterId) {
        if (!clusterRepository.existsById(clusterId)) {
            throw new IllegalArgumentException("DLQ cluster not found: " + clusterId);
        }
        List<Job> deadJobs = jobRepository.findByClusterIdAndStatus(clusterId, JobStatus.DEAD);
        for (Job job : deadJobs) {
            job.replay();
        }
        List<Job> saved = jobRepository.saveAll(deadJobs);
        meterRegistry.counter("sova.ai.clusters.replayed").increment(saved.size());
        return saved.stream().map(JobResponse::from).toList();
    }

    private long countDeadInCluster(UUID clusterId) {
        return jobRepository.findByClusterIdAndStatus(clusterId, JobStatus.DEAD).size();
    }

    private static String extractLatestError(List<JobAttempt> attempts) {
        for (int i = attempts.size() - 1; i >= 0; i--) {
            String err = attempts.get(i).getError();
            if (err != null && !err.isBlank()) {
                return err;
            }
        }
        return "Unknown failure (no attempt error recorded)";
    }

    private static String buildFingerprint(String jobType, String errorTrace) {
        String normalized = errorTrace
                .replaceAll("[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}", "<uuid>")
                .replaceAll("\\d+", "<n>");
        String combined = jobType + ": " + normalized;
        return combined.length() <= 160 ? combined : combined.substring(0, 160);
    }
}
