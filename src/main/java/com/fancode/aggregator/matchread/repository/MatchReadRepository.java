package com.fancode.aggregator.matchread.repository;

import com.fancode.aggregator.matchread.model.CommentaryItem;
import com.fancode.aggregator.matchread.model.MatchView;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

@Repository
public class MatchReadRepository {
    private static final String MATCH_WITH_SCORE = """
            SELECT m.match_id, s.status, s.innings, s.runs, s.wickets, s.overs
            FROM matches m LEFT JOIN score s
              ON s.match_id = m.match_id AND s.provider = m.primary_provider
            """;

    private final JdbcClient jdbc;

    public MatchReadRepository(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    public List<MatchView> listMatches(Optional<String> status, Optional<String> afterId, int limit) {
        return jdbc.sql(MATCH_WITH_SCORE + """
                WHERE (CAST(:status AS text) IS NULL OR s.status = :status)
                  AND (CAST(:afterId AS text) IS NULL OR m.match_id > :afterId)
                ORDER BY m.match_id
                LIMIT :limit
                """)
                .param("status", status.orElse(null), java.sql.Types.VARCHAR)
                .param("afterId", afterId.orElse(null), java.sql.Types.VARCHAR)
                .param("limit", limit)
                .query(this::mapMatch).list();
    }

    public Optional<MatchView> findMatch(String matchId) {
        return jdbc.sql(MATCH_WITH_SCORE + "WHERE m.match_id = :id")
                .param("id", matchId).query(this::mapMatch).optional();
    }

    private MatchView mapMatch(ResultSet rs, int row) throws SQLException {
        String status = rs.getString("status");
        MatchView.Score score = null;
        if (status != null) {
            score = new MatchView.Score(rs.getInt("innings"), rs.getInt("runs"),
                    rs.getInt("wickets"), rs.getString("overs"));
        }
        return new MatchView(rs.getString("match_id"), status, score);
    }

    public Optional<CommentaryPage> findCommentary(String matchId, Optional<Long> beforeSequence,
                                                   Optional<String> beforeBallId, int limit) {
        return jdbc.sql("""
                SELECT c.ball_id, c.sequence, c.revision, c.innings, c.over_number, c.ball, c.text,
                       EXISTS (SELECT 1 FROM commentary available
                               WHERE available.match_id = m.match_id AND available.provider = m.primary_provider)
                           AS commentary_available
                FROM matches m LEFT JOIN LATERAL (
                    SELECT ball_id, sequence, revision, innings, over_number, ball, text
                    FROM commentary
                    WHERE match_id = m.match_id AND provider = m.primary_provider
                      AND (CAST(:beforeSequence AS bigint) IS NULL
                           OR (sequence, ball_id) < (:beforeSequence, :beforeBallId))
                    ORDER BY sequence DESC, ball_id DESC
                    LIMIT :limit
                ) c ON true
                WHERE m.match_id = :id
                ORDER BY c.sequence DESC, c.ball_id DESC
                """).param("id", matchId)
                .param("beforeSequence", beforeSequence.orElse(null), java.sql.Types.BIGINT)
                .param("beforeBallId", beforeBallId.orElse(null), java.sql.Types.VARCHAR)
                .param("limit", limit).query(rs -> {
                    if (!rs.next()) return Optional.empty();
                    boolean available = rs.getBoolean("commentary_available");
                    var items = new ArrayList<CommentaryItem>();
                    do {
                        String ballId = rs.getString("ball_id");
                        if (ballId != null) {
                            items.add(new CommentaryItem(ballId, rs.getLong("sequence"), rs.getInt("revision"),
                                    rs.getInt("innings"), rs.getInt("over_number"), rs.getInt("ball"),
                                    rs.getString("text")));
                        }
                    } while (rs.next());
                    return Optional.of(new CommentaryPage(available, items));
                });
    }

    public record CommentaryPage(boolean available, List<CommentaryItem> items) {}
}
