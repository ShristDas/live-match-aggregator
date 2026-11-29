package com.fancode.aggregator.ingestion.service;

import com.fancode.aggregator.ingestion.api.MatchIngestion;
import com.fancode.aggregator.ingestion.api.ProviderDataReset;
import com.fancode.aggregator.ingestion.api.IngestionException;
import com.fancode.aggregator.ingestion.repository.CommentaryRepository;
import com.fancode.aggregator.ingestion.repository.MatchRepository;
import com.fancode.aggregator.ingestion.repository.PushReceiptRepository;
import com.fancode.aggregator.ingestion.repository.ScoreRepository;
import com.fancode.aggregator.util.JsonCodec;
import jakarta.validation.Validator;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.io.IOException;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.function.Predicate;

import static com.fancode.aggregator.ingestion.api.IngestionModels.*;

@Service
public class MatchUpdateService implements MatchIngestion, ProviderDataReset {
    private final MatchRepository matches;
    private final PushReceiptRepository receipts;
    private final ScoreRepository scores;
    private final CommentaryRepository balls;
    private final Validator validator;
    private final JsonCodec json;

    public MatchUpdateService(MatchRepository matches, PushReceiptRepository receipts,
                              ScoreRepository scores, CommentaryRepository balls,
                              Validator validator, JsonCodec json) {
        this.matches = matches;
        this.receipts = receipts;
        this.scores = scores;
        this.balls = balls;
        this.validator = validator;
        this.json = json;
    }

    @Override
    @Transactional(timeout = 10)
    public UpdateResult apply(MatchUpdate update) {
        if (update == null || !validator.validate(update).isEmpty()) {
            throw IngestionException.invalid();
        }
        var matchId = matches.resolveMatchId(update.provider(), update.providerMatchId())
                .orElseThrow(IngestionException::invalid);

        // Serialize the whole delivery, including its receipt, with a scenario reset.
        if (!matches.lockForFactUpdate(matchId)) throw IngestionException.invalid();
        if (!update.deliveryId().map(id -> claimDelivery(update, matchId, id)).orElse(true)) {
            return new UpdateResult(matchId, "duplicate", Map.of(), List.of());
        }

        var score = update.snapshot().map(snapshot -> applySnapshot(matchId, update.provider(), snapshot))
                .orElseGet(Map::of);
        var commentary = new ArrayList<Map<String, Object>>();
        for (var item : update.commentary()) {
            commentary.add(applyCommentary(matchId, update.provider(), item));
        }
        return new UpdateResult(matchId, "processed", score, List.copyOf(commentary));
    }

    @Override
    @Transactional
    public boolean resetProviderData(String matchId, String provider) {
        if (!matches.lockForFactUpdate(matchId)) return false;
        matches.deleteProviderData(matchId, provider);
        return true;
    }

    private boolean claimDelivery(MatchUpdate update, String matchId, String deliveryId) {
        var digest = digest(update);
        if (receipts.insertIfAbsent(update.provider(), deliveryId, matchId, digest)) {
            return true;
        }
        var receipt = receipts.find(update.provider(), deliveryId)
                .orElseThrow(() -> new IllegalStateException("Conflicting delivery has no stored receipt"));
        if (!matchId.equals(receipt.matchId()) || !digest.equals(receipt.factsDigest())) {
            throw IngestionException.deliveryConflict(matchId);
        }
        return false;
    }

    private Map<String, Object> applySnapshot(String matchId, String provider, Snapshot incoming) {
        var stored = scores.find(matchId, provider);
        var changed = scores.upsertIfNewer(matchId, provider, incoming);
        var outcome = factOutcome(changed, stored, incoming, current ->
                incoming.sequence().equals(current.sequence()) && incoming.revision().equals(current.revision()));
        return Map.of("outcome", outcome, "incoming", List.of(incoming.sequence(), incoming.revision()),
                "stored", stored.map(current -> List.of(current.sequence(), current.revision())).orElseGet(List::of));
    }

    private Map<String, Object> applyCommentary(String matchId, String provider, Commentary incoming) {
        var stored = balls.find(matchId, provider, incoming.ballId());
        var changed = balls.upsertIfNewer(matchId, provider, incoming);
        var outcome = factOutcome(changed, stored, incoming, current -> incoming.revision().equals(current.revision()));
        return Map.of("outcome", outcome, "ball_id", incoming.ballId(), "incoming", incoming.revision(),
                "stored", stored.map(Commentary::revision).orElse(0));
    }

    private static <T> String factOutcome(boolean changed, Optional<T> stored, T incoming,
                                         Predicate<T> sameVersion) {
        if (changed) {
            return stored.isPresent() ? "updated" : "inserted";
        }
        var current = stored.orElseThrow(() -> new IllegalStateException("Rejected fact has no stored version"));
        if (sameVersion.test(current)) {
            return incoming.equals(current) ? "unchanged" : "equal_version_conflict";
        }
        return "stale";
    }

    private String digest(MatchUpdate update) {
        try {
            // Typed records normalize field order and omit delivery IDs, transport timestamps,
            // and unknown metadata. Commentary text and overs remain byte-for-byte facts.
            var facts = new DeliveryFacts(update.provider(), update.providerMatchId(),
                    update.snapshot().orElse(null), update.commentary());
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
                    .digest(json.writeBytes(facts)));
        } catch (IOException | NoSuchAlgorithmException e) {
            throw new IllegalStateException("Cannot digest normalized facts", e);
        }
    }

    private record DeliveryFacts(String provider, String providerMatchId,
                                 Snapshot snapshot, List<Commentary> commentary) {}
}
