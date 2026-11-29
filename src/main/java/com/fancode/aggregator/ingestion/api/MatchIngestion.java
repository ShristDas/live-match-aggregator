package com.fancode.aggregator.ingestion.api;

import com.fancode.aggregator.ingestion.api.IngestionModels.MatchUpdate;
import com.fancode.aggregator.ingestion.api.IngestionModels.UpdateResult;

/** Applies one normalized delivery or poll response in a single transaction. */
public interface MatchIngestion {
    UpdateResult apply(MatchUpdate update);
}
