package com.fancode.aggregator.provider.a;

import com.fancode.aggregator.ingestion.api.IngestionModels.Commentary;
import com.fancode.aggregator.ingestion.api.IngestionModels.MatchUpdate;
import com.fancode.aggregator.ingestion.api.IngestionModels.Snapshot;
import com.fancode.aggregator.ingestion.api.ProviderIds;
import jakarta.validation.Valid;
import jakarta.validation.constraints.AssertTrue;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;

import java.time.Instant;
import java.util.Optional;

public record PushDelivery(
        @NotNull @Pattern(regexp = ProviderIds.PROVIDER_A) String provider,
        @NotBlank String deliveryId,
        @NotNull Instant occurredAt,
        @NotBlank String providerMatchId,
        @Valid Snapshot snapshot,
        @Valid Commentary commentary) {
    @AssertTrue
    public boolean isFactPresent() {
        return snapshot != null || commentary != null;
    }

    public MatchUpdate normalize() {
        return new MatchUpdate(provider, providerMatchId, Optional.ofNullable(deliveryId),
                Optional.ofNullable(snapshot), Optional.ofNullable(commentary).stream().toList());
    }
}
