package com.fancode.aggregator.matchconfig.repository;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

@Repository
public class PrimaryProviderRepository {
    private final JdbcClient jdbc;

    public PrimaryProviderRepository(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    public boolean setPrimaryProvider(String matchId, String provider) {
        return jdbc.sql("UPDATE matches SET primary_provider = :provider WHERE match_id = :matchId")
                .param("provider", provider).param("matchId", matchId).update() == 1;
    }
}
