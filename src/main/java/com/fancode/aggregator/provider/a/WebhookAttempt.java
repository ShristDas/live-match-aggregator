package com.fancode.aggregator.provider.a;

import com.fancode.aggregator.ingestion.api.IngestionModels.UpdateResult;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;

final class WebhookAttempt {
    static final String ATTRIBUTE = "webhookAttempt";

    private final String id = UUID.randomUUID().toString();
    private final String provider;
    private final Map<String, Object> details = new LinkedHashMap<>();

    WebhookAttempt(String provider) {
        this.provider = provider;
    }

    String id() {
        return id;
    }

    void recordDelivery(String deliveryId, String providerMatchId) {
        details.put("delivery_id", deliveryId);
        details.put("provider_match_id", providerMatchId);
    }

    void recordMatchId(String matchId) {
        if (matchId != null) {
            details.put("match_id", matchId);
        }
    }

    void recordResult(UpdateResult result) {
        recordMatchId(result.matchId());
        details.put("delivery_outcome", result.deliveryOutcome());
        if (!result.score().isEmpty()) {
            details.put("score", result.score());
        }
        if (!result.commentary().isEmpty()) {
            details.put("commentary", result.commentary().getFirst());
        }
    }

    Map<String, Object> logEvent(int status) {
        var event = new LinkedHashMap<String, Object>();
        event.put("attempt_id", id);
        event.put("provider", provider);
        event.put("http_status", status);
        event.putAll(details);
        event.putIfAbsent("delivery_outcome", outcomeFromStatus(status));
        return event;
    }

    private static String outcomeFromStatus(int status) {
        if (status == 409) return "delivery_id_conflict";
        if (status >= 500) return "temporary_failure";
        if (status >= 400) return "invalid";
        return "processed";
    }
}
