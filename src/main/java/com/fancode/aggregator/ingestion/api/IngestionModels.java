package com.fancode.aggregator.ingestion.api;

import com.fancode.aggregator.domain.MatchStatuses;
import jakarta.validation.Valid;
import jakarta.validation.constraints.AssertTrue;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;

import java.util.List;
import java.util.Map;
import java.util.Optional;

public final class IngestionModels {
    private IngestionModels() {}

    public record Snapshot(
            @NotNull @Min(0) Long sequence,
            @NotNull @Min(1) Integer revision,
            @NotNull @Pattern(regexp = MatchStatuses.PATTERN) String status,
            @NotNull @Min(1) Integer innings,
            @NotNull @Min(0) Integer runs,
            @NotNull @Min(0) Integer wickets,
            @NotNull String overs) {}

    public record Commentary(
            @NotBlank String ballId,
            @NotNull @Min(0) Long sequence,
            @NotNull @Min(1) Integer revision,
            @NotNull @Min(1) Integer innings,
            @NotNull @Min(0) Integer over,
            @NotNull @Min(0) Integer ball,
            @NotNull String text) {}

    // Poll results have no delivery ID and supply either a snapshot or a list of balls.
    public record MatchUpdate(
            @NotNull @Pattern(regexp = ProviderIds.PROVIDER_A + "|" + ProviderIds.PROVIDER_B) String provider,
            @NotBlank String providerMatchId,
            @NotNull Optional<String> deliveryId,
            @NotNull Optional<@Valid Snapshot> snapshot,
            @NotNull List<@NotNull @Valid Commentary> commentary) {
        public MatchUpdate {
            if (commentary != null) {
                // Keep null elements so Bean Validation can reject them as invalid input.
                commentary = commentary.stream().toList();
            }
        }

        @AssertTrue
        public boolean isDeliveryIdentityValid() {
            if (deliveryId == null || snapshot == null || commentary == null) {
                return false;
            }
            return ProviderIds.PROVIDER_A.equals(provider)
                    ? deliveryId.filter(id -> !id.isBlank()).isPresent()
                    && (snapshot.isPresent() || !commentary.isEmpty())
                    : deliveryId.isEmpty();
        }
    }

    public record UpdateResult(String matchId, String deliveryOutcome,
                               Map<String, Object> score, List<Map<String, Object>> commentary) {}
}
