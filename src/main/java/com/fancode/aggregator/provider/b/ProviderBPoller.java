package com.fancode.aggregator.provider.b;

import com.fancode.aggregator.ingestion.api.IngestionException;
import com.fancode.aggregator.ingestion.api.IngestionModels.MatchUpdate;
import com.fancode.aggregator.ingestion.api.MatchIngestion;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DataAccessException;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.transaction.TransactionException;

import java.io.IOException;
import java.util.Map;

class ProviderBPoller {
    private static final Logger log = LoggerFactory.getLogger(ProviderBPoller.class);

    private final ProviderBClient client;
    private final MatchIngestion ingestion;
    private final String matchId;

    ProviderBPoller(ProviderBClient client, MatchIngestion ingestion, String matchId) {
        this.client = client;
        this.ingestion = ingestion;
        this.matchId = matchId;
    }

    @Scheduled(fixedDelayString = "${provider-b.poll.fixed-delay}", initialDelayString = "${provider-b.poll.fixed-delay}")
    void poll() {
        try {
            pollEndpoint("score", client::fetchScore);
            pollEndpoint("commentary", client::fetchCommentary);
        } catch (InterruptedException exception) {
            Thread.currentThread().interrupt();
        }
    }

    private void pollEndpoint(String endpoint, Fetch fetch) throws InterruptedException {
        try {
            var result = ingestion.apply(fetch.forMatch(matchId));
            logRejectedFact(endpoint, result.matchId(), result.score());
            for (var item : result.commentary()) {
                logRejectedFact(endpoint, result.matchId(), item);
            }
        } catch (IOException | IngestionException exception) {
            log.warn("Provider B {} poll failed for {}: {}", endpoint, matchId, exception.getMessage());
        } catch (DataAccessException | TransactionException exception) {
            log.warn("Provider B {} poll could not persist data for {}: {}",
                    endpoint, matchId, exception.getClass().getSimpleName());
        }
    }

    private void logRejectedFact(String endpoint, String canonicalMatchId, Map<String, Object> decision) {
        var outcome = decision.get("outcome");
        if ("stale".equals(outcome) || "equal_version_conflict".equals(outcome)) {
            // The shared result contains decision metadata only, including the compared versions.
            log.info("Provider B poll rejected fact: endpoint={} provider_match_id={} match_id={} decision={}",
                    endpoint, matchId, canonicalMatchId, decision);
        }
    }

    @FunctionalInterface
    private interface Fetch {
        MatchUpdate forMatch(String matchId) throws IOException, InterruptedException;
    }
}
