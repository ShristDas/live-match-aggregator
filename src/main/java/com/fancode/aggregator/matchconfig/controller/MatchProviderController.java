package com.fancode.aggregator.matchconfig.controller;

import com.fancode.aggregator.ingestion.api.ProviderIds;
import com.fancode.aggregator.matchconfig.service.MatchProviderService;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

@RestController
public class MatchProviderController {
    private final MatchProviderService providers;

    public MatchProviderController(MatchProviderService providers) {
        this.providers = providers;
    }

    @PutMapping("/matches/{id}/primary-provider")
    public PrimaryProvider setPrimaryProvider(@PathVariable String id, @Valid @RequestBody PrimaryProvider choice) {
        if (!providers.setPrimaryProvider(id, choice.primaryProvider())) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Match not found");
        }
        return choice;
    }

    public record PrimaryProvider(
            @NotNull @Pattern(regexp = ProviderIds.PROVIDER_A + "|" + ProviderIds.PROVIDER_B) String primaryProvider) {}
}
