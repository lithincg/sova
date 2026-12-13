package com.lithin.sova.config;

import org.springframework.boot.context.properties.ConfigurationProperties;

@ConfigurationProperties(prefix = "sova.ai")
public record SovaAiProperties(
        boolean enabled,
        String provider,
        String apiKey,
        String baseUrl,
        String chatModel,
        String embeddingModel,
        double similarityThreshold) {

    public SovaAiProperties {
        if (provider == null || provider.isBlank()) {
            provider = "auto";
        }
        if (similarityThreshold <= 0.0 || similarityThreshold > 1.0) {
            similarityThreshold = 0.85;
        }
    }
}
