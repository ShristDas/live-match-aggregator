package com.fancode.aggregator.ingestion.repository;

import com.fancode.aggregator.ingestion.api.IngestionModels.Commentary;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

import java.util.Optional;

@Repository
public class CommentaryRepository {
    private final JdbcClient jdbc;

    public CommentaryRepository(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    public Optional<Commentary> find(String matchId, String provider, String ballId) {
        return jdbc.sql("""
                SELECT ball_id, sequence, revision, innings, over_number, ball, text
                FROM commentary WHERE match_id = :matchId AND provider = :provider AND ball_id = :ballId
                """)
                .param("matchId", matchId).param("provider", provider).param("ballId", ballId)
                .query(
                        (rs, row) -> new Commentary(
                                rs.getString("ball_id"), rs.getLong("sequence"),
                                rs.getInt("revision"), rs.getInt("innings"), rs.getInt("over_number"),
                                rs.getInt("ball"), rs.getString("text")))
                .optional();
    }

    public boolean upsertIfNewer(String matchId, String provider, Commentary item) {
        return jdbc.sql("""
                INSERT INTO commentary (match_id, provider, ball_id, sequence, revision, innings, over_number, ball, text)
                VALUES (:matchId, :provider, :ballId, :sequence, :revision, :innings, :over, :ball, :text)
                ON CONFLICT (match_id, provider, ball_id) DO UPDATE SET
                    sequence = EXCLUDED.sequence, revision = EXCLUDED.revision, innings = EXCLUDED.innings,
                    over_number = EXCLUDED.over_number, ball = EXCLUDED.ball, text = EXCLUDED.text
                WHERE EXCLUDED.revision > commentary.revision
                """)
                .param("matchId", matchId).param("provider", provider)
                .param("ballId", item.ballId()).param("sequence", item.sequence())
                .param("revision", item.revision()).param("innings", item.innings())
                .param("over", item.over()).param("ball", item.ball())
                .param("text", item.text())
                .update() > 0;
    }
}
