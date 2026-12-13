package com.lithin.sova.web;

import com.lithin.sova.ai.DlqTriageService;
import com.lithin.sova.dto.DlqClusterResponse;
import com.lithin.sova.dto.JobResponse;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/ai")
public class AiTriageController {

    private final DlqTriageService triageService;

    public AiTriageController(DlqTriageService triageService) {
        this.triageService = triageService;
    }

    @GetMapping("/clusters")
    public List<DlqClusterResponse> listClusters() {
        return triageService.listClusters();
    }

    @PostMapping("/triage/{jobId}")
    public DlqClusterResponse triageJob(@PathVariable UUID jobId) {
        return triageService.triageDeadJob(jobId);
    }

    @PostMapping("/clusters/{clusterId}/replay")
    public Map<String, Object> replayCluster(@PathVariable UUID clusterId) {
        List<JobResponse> replayed = triageService.replayCluster(clusterId);
        return Map.of(
                "clusterId", clusterId,
                "replayedCount", replayed.size(),
                "jobs", replayed);
    }
}
