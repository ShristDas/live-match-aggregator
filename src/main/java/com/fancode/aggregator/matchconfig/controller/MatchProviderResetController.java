package com.fancode.aggregator.matchconfig.controller;

import com.fancode.aggregator.matchconfig.service.MatchProviderService;
import org.springframework.context.annotation.Profile;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

@Profile("assignment")
@RestController
public class MatchProviderResetController {
    private final MatchProviderService providers;

    public MatchProviderResetController(MatchProviderService providers) {
        this.providers = providers;
    }

    @DeleteMapping("/matches/{id}/providers/{provider:provider-a|provider-b}/data")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void reset(@PathVariable String id, @PathVariable String provider) {
        if (!providers.resetProviderData(id, provider)) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Match not found");
        }
    }
}
