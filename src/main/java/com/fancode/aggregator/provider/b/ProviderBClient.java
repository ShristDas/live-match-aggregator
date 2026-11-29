package com.fancode.aggregator.provider.b;

import com.fancode.aggregator.ingestion.api.IngestionModels.Commentary;
import com.fancode.aggregator.ingestion.api.IngestionModels.MatchUpdate;
import com.fancode.aggregator.ingestion.api.IngestionModels.Snapshot;
import com.fancode.aggregator.util.JsonCodec;
import com.fancode.aggregator.util.RetryingHttpGet;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.client.RestClientException;
import org.springframework.web.client.RestClientResponseException;

import java.io.IOException;
import java.util.List;
import java.util.Objects;
import java.util.Optional;

import static com.fancode.aggregator.ingestion.api.ProviderIds.PROVIDER_B;

final class ProviderBClient {
    private static final String MATCH_PATH = "/provider/matches/{matchId}";

    private final RetryingHttpGet http;
    private final JsonCodec json;

    ProviderBClient(RetryingHttpGet http, JsonCodec json) {
        this.http = http;
        this.json = json;
    }

    MatchUpdate fetchScore(String matchId) throws IOException, InterruptedException {
        var response = fetch(MATCH_PATH + "/score", matchId, ScoreResponse.class);
        validateIdentity(matchId, response.provider(), response.providerMatchId());
        var snapshot = Optional.ofNullable(response.snapshot());
        if (snapshot.isEmpty()) {
            throw new IOException("Missing snapshot");
        }
        return new MatchUpdate(PROVIDER_B, matchId, Optional.empty(), snapshot, List.of());
    }

    MatchUpdate fetchCommentary(String matchId) throws IOException, InterruptedException {
        var response = fetch(MATCH_PATH + "/commentary", matchId, CommentaryResponse.class);
        validateIdentity(matchId, response.provider(), response.providerMatchId());
        if (response.items() == null || response.items().stream().anyMatch(Objects::isNull)) {
            throw new IOException("Missing commentary list or null item");
        }
        return new MatchUpdate(PROVIDER_B, matchId, Optional.empty(), Optional.empty(), response.items());
    }

    private <T> T fetch(String uriTemplate, String matchId, Class<T> responseType)
            throws IOException, InterruptedException {
        ResponseEntity<byte[]> response;
        try {
            response = http.get(uriTemplate, matchId);
        } catch (RestClientResponseException failure) {
            throw new IOException("HTTP " + failure.getStatusCode().value(), failure);
        } catch (RestClientException failure) {
            if (Thread.currentThread().isInterrupted()) {
                throw new InterruptedException("Interrupted while fetching Provider B");
            }
            throw new IOException("HTTP fetch failed: " + failure.getMostSpecificCause().getClass().getSimpleName(), failure);
        }
        if (!HttpStatus.OK.equals(response.getStatusCode())) {
            throw new IOException("HTTP " + response.getStatusCode().value());
        }
        return json.readRequired(response.getBody(), responseType);
    }

    private void validateIdentity(String expectedMatchId, String provider, String matchId) throws IOException {
        if (!PROVIDER_B.equals(provider) || matchId == null || !matchId.equals(expectedMatchId)) {
            throw new IOException("Unexpected provider or match identity");
        }
    }

    private record ScoreResponse(String provider, String providerMatchId, Snapshot snapshot) {}

    private record CommentaryResponse(String provider, String providerMatchId, List<Commentary> items) {}
}
