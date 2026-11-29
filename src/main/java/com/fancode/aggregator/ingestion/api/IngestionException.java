package com.fancode.aggregator.ingestion.api;

import java.util.Optional;

public class IngestionException extends RuntimeException {
    private final boolean conflict;
    private final String matchId;

    private IngestionException(String message, boolean conflict, String matchId) {
        super(message);
        this.conflict = conflict;
        this.matchId = matchId;
    }

    public static IngestionException invalid() {
        return new IngestionException("Invalid provider update or unknown provider match", false, null);
    }

    public static IngestionException deliveryConflict(String matchId) {
        return new IngestionException("Delivery ID was already committed with different facts", true, matchId);
    }

    public boolean isConflict() {
        return conflict;
    }

    public Optional<String> matchId() {
        return Optional.ofNullable(matchId);
    }
}
