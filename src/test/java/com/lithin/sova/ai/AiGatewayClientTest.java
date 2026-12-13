package com.lithin.sova.ai;

import static org.junit.jupiter.api.Assertions.*;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.lithin.sova.config.SovaAiProperties;
import com.lithin.sova.domain.TriageCategory;
import org.junit.jupiter.api.Test;

class AiGatewayClientTest {

    @Test
    void deterministicEmbedding_produces768NormalizedDimsAndHighSimilarityForSimilarErrors() {
        float[] a = AiGatewayClient.deterministicEmbedding("flaky | RuntimeException: upstream 503 timeout on node 1");
        float[] b = AiGatewayClient.deterministicEmbedding("flaky | RuntimeException: upstream 503 timeout on node 2");
        float[] c = AiGatewayClient.deterministicEmbedding("billing | IllegalArgumentException: invalid JSON payload");

        assertEquals(AiGatewayClient.EMBEDDING_DIM, a.length);
        double simSame = cosine(a, b);
        double simDiff = cosine(a, c);
        assertTrue(simSame > 0.90, "Near-identical errors should have high similarity, got " + simSame);
        assertTrue(simSame > simDiff, "Similar errors should score higher than unrelated errors");
    }

    @Test
    void heuristicTriage_classifiesTransientAndBadPayloadAccurately() {
        var transientRes = AiGatewayClient.heuristicTriage("flaky", "RuntimeException: 503 upstream timeout");
        assertEquals(TriageCategory.TRANSIENT_UPSTREAM, transientRes.category());
        assertTrue(transientRes.safeToReplay());

        var badPayloadRes = AiGatewayClient.heuristicTriage("webhook", "IllegalArgumentException: invalid JSON body");
        assertEquals(TriageCategory.BAD_PAYLOAD, badPayloadRes.category());
        assertFalse(badPayloadRes.safeToReplay());
    }

    @Test
    void resolveProvider_fallsBackToHeuristicWithoutKey() {
        var props = new SovaAiProperties(true, "auto", "", "", "", "", 0.85);
        var client = new AiGatewayClient(props, new ObjectMapper());
        assertEquals("heuristic", client.resolveProvider());
    }

    private static double cosine(float[] x, float[] y) {
        double dot = 0;
        for (int i = 0; i < x.length; i++) {
            dot += x[i] * y[i];
        }
        return dot;
    }
}
