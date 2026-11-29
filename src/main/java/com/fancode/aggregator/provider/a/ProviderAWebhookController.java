package com.fancode.aggregator.provider.a;

import com.fancode.aggregator.ingestion.api.IngestionException;
import com.fancode.aggregator.ingestion.api.MatchIngestion;
import jakarta.validation.Validator;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestAttribute;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;

import java.util.Map;

@RestController
public class ProviderAWebhookController {
    private final MatchIngestion updates;
    private final Validator validator;

    public ProviderAWebhookController(MatchIngestion updates, Validator validator) {
        this.updates = updates;
        this.validator = validator;
    }

    @PostMapping("${provider-a.webhook-path}")
    Map<String, String> accept(@RequestBody PushDelivery delivery,
                               @RequestAttribute(WebhookAttempt.ATTRIBUTE) WebhookAttempt attempt) {
        attempt.recordDelivery(delivery.deliveryId(), delivery.providerMatchId());
        if (!validator.validate(delivery).isEmpty()) {
            throw IngestionException.invalid();
        }
        // The service proxy commits before it returns. Only then mark this attempt successful.
        var result = updates.apply(delivery.normalize());
        attempt.recordResult(result);
        return Map.of("matchId", result.matchId(), "outcome", result.deliveryOutcome());
    }
}
