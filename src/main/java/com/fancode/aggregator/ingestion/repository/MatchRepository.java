package com.fancode.aggregator.ingestion.repository;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

import java.util.Optional;

@Repository
public class MatchRepository {
    private final JdbcClient jdbc;

    public MatchRepository(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    public Optional<String> resolveMatchId(String provider, String providerMatchId) {
        return jdbc.sql("""
                SELECT match_id FROM provider_match
                WHERE provider = :provider AND provider_match_id = :providerMatchId
                """).param("provider", provider).param("providerMatchId", providerMatchId)
                .query(String.class).optional();
    }

    /** Must be called inside the service transaction before reading or writing facts. */
    public boolean lockForFactUpdate(String matchId) {
        return jdbc.sql("SELECT match_id FROM matches WHERE match_id = :matchId FOR NO KEY UPDATE")
                .param("matchId", matchId).query(String.class).optional().isPresent();
    }

    public void deleteProviderData(String matchId, String provider) {
        jdbc.sql("DELETE FROM push_receipt WHERE match_id = :id AND provider = :provider")
                .param("id", matchId).param("provider", provider).update();
        jdbc.sql("DELETE FROM commentary WHERE match_id = :id AND provider = :provider")
                .param("id", matchId).param("provider", provider).update();
        jdbc.sql("DELETE FROM score WHERE match_id = :id AND provider = :provider")
                .param("id", matchId).param("provider", provider).update();
    }
}
