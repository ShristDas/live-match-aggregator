package com.fancode.aggregator.ingestion.api;

public interface ProviderDataReset {
    /** Clears one provider's stored facts and receipts atomically. Returns false for an unknown match. */
    boolean resetProviderData(String matchId, String provider);
}
