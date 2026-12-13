package com.lithin.sova.worker;

import com.lithin.sova.ai.DlqTriageService;
import com.lithin.sova.domain.Job;
import java.util.UUID;
import org.springframework.stereotype.Component;

/**
 * Executes asynchronous AI root-cause triage and pgvector clustering for DEAD jobs.
 */
@Component
public class DlqTriageJobHandler implements JobHandler {

    private final DlqTriageService triageService;

    public DlqTriageJobHandler(DlqTriageService triageService) {
        this.triageService = triageService;
    }

    @Override
    public String type() {
        return "dlq_triage";
    }

    @Override
    public void handle(Job job) {
        UUID targetJobId = UUID.fromString(job.getPayload().trim());
        triageService.triageDeadJob(targetJobId);
    }
}
