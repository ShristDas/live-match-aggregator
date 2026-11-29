package com.fancode.aggregator.ingestion.repository;

import com.fancode.aggregator.ingestion.api.IngestionModels.Snapshot;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

import java.util.Optional;

@Repository
public class ScoreRepository {
    private final JdbcClient jdbc;

    public ScoreRepository(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    public Optional<Snapshot> find(String matchId, String provider) {
        return jdbc.sql("""
                SELECT sequence, revision, status, innings, runs, wickets, overs
                FROM score WHERE match_id = :matchId AND provider = :provider
                """).param("matchId", matchId).param("provider", provider)
                .query((rs, row) -> new Snapshot(rs.getLong("sequence"), rs.getInt("revision"),
                        rs.getString("status"), rs.getInt("innings"), rs.getInt("runs"),
                        rs.getInt("wickets"), rs.getString("overs"))).optional();
    }

    public boolean upsertIfNewer(String matchId, String provider, Snapshot snapshot) {
        return jdbc.sql("""
                INSERT INTO score (match_id, provider, sequence, revision, status, innings, runs, wickets, overs)
                VALUES (:matchId, :provider, :sequence, :revision, :status, :innings, :runs, :wickets, :overs)
                ON CONFLICT (match_id, provider) DO UPDATE SET
                    sequence = EXCLUDED.sequence, revision = EXCLUDED.revision, status = EXCLUDED.status,
                    innings = EXCLUDED.innings, runs = EXCLUDED.runs, wickets = EXCLUDED.wickets, overs = EXCLUDED.overs
                WHERE (EXCLUDED.sequence, EXCLUDED.revision) > (score.sequence, score.revision)
                """).param("matchId", matchId).param("provider", provider)
                .param("sequence", snapshot.sequence()).param("revision", snapshot.revision())
                .param("status", snapshot.status()).param("innings", snapshot.innings())
                .param("runs", snapshot.runs()).param("wickets", snapshot.wickets())
                .param("overs", snapshot.overs()).update() > 0;
    }
}
