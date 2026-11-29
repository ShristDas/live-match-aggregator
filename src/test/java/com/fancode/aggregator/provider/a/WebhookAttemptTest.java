package com.fancode.aggregator.provider.a;

import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class WebhookAttemptTest {
    @Test
    void logsTheSuppliedProviderEvenBeforeReadingADelivery() {
        var attempt = new WebhookAttempt("another-provider");

        assertThat(attempt.logEvent(400)).containsEntry("provider", "another-provider");
    }
}
