package com.fancode.aggregator.matchconfig.service;

import com.fancode.aggregator.ingestion.api.ProviderDataReset;
import com.fancode.aggregator.matchconfig.repository.PrimaryProviderRepository;
import org.springframework.stereotype.Service;

@Service
public class MatchProviderService {
    private final PrimaryProviderRepository providers;
    private final ProviderDataReset resets;

    public MatchProviderService(PrimaryProviderRepository providers, ProviderDataReset resets) {
        this.providers = providers;
        this.resets = resets;
    }

    public boolean setPrimaryProvider(String matchId, String provider) {
        return providers.setPrimaryProvider(matchId, provider);
    }

    public boolean resetProviderData(String matchId, String provider) {
        return resets.resetProviderData(matchId, provider);
    }
}
