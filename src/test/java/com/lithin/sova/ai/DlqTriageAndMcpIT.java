package com.lithin.sova.ai;

import static org.junit.jupiter.api.Assertions.*;

import com.lithin.sova.BaseIntegrationTest;
import com.lithin.sova.domain.Job;
import com.lithin.sova.domain.JobStatus;
import com.lithin.sova.domain.TriageCategory;
import com.lithin.sova.dto.DlqClusterResponse;
import com.lithin.sova.repository.DlqClusterRepository;
import com.lithin.sova.repository.JobRepository;
import com.lithin.sova.worker.JobClaimService;
import com.lithin.sova.worker.JobExecutionService;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.web.client.TestRestTemplate;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;

class DlqTriageAndMcpIT extends BaseIntegrationTest {

    @Autowired
    private JobRepository jobRepository;

    @Autowired
    private DlqClusterRepository clusterRepository;

    @Autowired
    private JobClaimService claimService;

    @Autowired
    private JobExecutionService executionService;

    @Autowired
    private DlqTriageService triageService;

    @Autowired
    private TestRestTemplate restTemplate;

    @BeforeEach
    void clean() {
        jobRepository.deleteAll();
        clusterRepository.deleteAll();
    }

    @Test
    void pgvectorClustering_groupsSimilarDeadJobsAndMcpReplaysCluster() {
        Job j1 = createDeadJob("flaky", "p1", new RuntimeException("upstream 503 timeout on host 1"));
        Job j2 = createDeadJob("flaky", "p2", new RuntimeException("upstream 503 timeout on host 2"));
        Job j3 = createDeadJob("webhook", "bad", new IllegalArgumentException("invalid JSON payload"));

        DlqClusterResponse c1 = triageService.triageDeadJob(j1.getId());
        DlqClusterResponse c2 = triageService.triageDeadJob(j2.getId());
        DlqClusterResponse c3 = triageService.triageDeadJob(j3.getId());

        assertEquals(c1.id(), c2.id(), "Similar errors should share the same pgvector cluster");
        assertNotEquals(c1.id(), c3.id(), "Distinct error should create a separate cluster");
        assertEquals(TriageCategory.TRANSIENT_UPSTREAM, c2.category());
        assertTrue(c2.safeToReplay());
        assertEquals(2L, c2.activeDeadJobs());
        assertEquals(TriageCategory.BAD_PAYLOAD, c3.category());
        assertFalse(c3.safeToReplay());

        // Verify MCP tools/list
        ResponseEntity<Map> listResp = postMcp(Map.of(
                "jsonrpc", "2.0",
                "id", 1,
                "method", "tools/list",
                "params", Map.of()));
        assertEquals(HttpStatus.OK, listResp.getStatusCode());
        Map result = (Map) listResp.getBody().get("result");
        List tools = (List) result.get("tools");
        assertTrue(tools.size() >= 6);

        // Verify MCP tools/call replay_dlq_cluster
        ResponseEntity<Map> replayResp = postMcp(Map.of(
                "jsonrpc", "2.0",
                "id", 2,
                "method", "tools/call",
                "params", Map.of(
                        "name", "replay_dlq_cluster",
                        "arguments", Map.of("cluster_id", c1.id().toString()))));
        assertEquals(HttpStatus.OK, replayResp.getStatusCode());

        assertEquals(JobStatus.PENDING, jobRepository.findById(j1.getId()).orElseThrow().getStatus());
        assertEquals(JobStatus.PENDING, jobRepository.findById(j2.getId()).orElseThrow().getStatus());
        assertEquals(JobStatus.DEAD, jobRepository.findById(j3.getId()).orElseThrow().getStatus());
    }

    private Job createDeadJob(String type, String payload, Throwable error) {
        Job job = jobRepository.save(new Job(type, payload, 0, 1, null));
        claimService.claimBatch("test-worker", 1);
        executionService.markRunning(job.getId());
        executionService.handleFailure(job.getId(), error, "test-worker", Instant.now());
        return jobRepository.findById(job.getId()).orElseThrow();
    }

    private ResponseEntity<Map> postMcp(Map<String, Object> body) {
        HttpHeaders headers = new HttpHeaders();
        headers.setContentType(MediaType.APPLICATION_JSON);
        return restTemplate.postForEntity("/mcp", new HttpEntity<>(body, headers), Map.class);
    }
}
