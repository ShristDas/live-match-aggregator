package com.fancode.aggregator;

import com.fancode.aggregator.ingestion.api.IngestionModels.Commentary;
import com.fancode.aggregator.ingestion.api.IngestionModels.MatchUpdate;
import com.fancode.aggregator.ingestion.api.IngestionModels.Snapshot;
import com.fancode.aggregator.ingestion.api.MatchIngestion;
import com.fancode.aggregator.support.TestSchema;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;

import java.util.List;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;

class CoreApplicationIsolationTest {
    @Test
    void startsWithoutAssignmentDataAndAcceptsIndependentlyProvisionedMappings() throws Exception {
        try (var postgres = new TestSchema();
             var application = postgres.application().run("--server.port=0")) {
            var jdbc = application.getBean(JdbcTemplate.class);
            assertThat(jdbc.queryForObject("SELECT count(*) FROM matches", Long.class)).isZero();
            assertThat(jdbc.queryForObject("SELECT count(*) FROM provider_match", Long.class)).isZero();
            assertThat(jdbc.queryForObject("SELECT count(*) FROM flyway_schema_history WHERE success", Long.class))
                    .isEqualTo(1L);
            assertThat(application.getEnvironment().getActiveProfiles()).contains("test").doesNotContain("assignment");
            assertThat(jdbc.queryForObject("SELECT current_schema()", String.class)).startsWith("test_");
            assertThat(application.containsBean("assignmentConfiguration")).isFalse();

            jdbc.update("INSERT INTO matches (match_id, primary_provider) VALUES (?, ?)",
                    "custom-match", "provider-b");
            jdbc.update("INSERT INTO provider_match (provider, provider_match_id, match_id) VALUES (?, ?, ?)",
                    "provider-a", "external-match", "custom-match");
            var result = application.getBean(MatchIngestion.class).apply(new MatchUpdate(
                    "provider-a", "external-match", Optional.of("custom-delivery"),
                    Optional.of(new Snapshot(1L, 1, "live", 1, 4, 0, "0.4")),
                    List.of(new Commentary("custom-ball", 1L, 1, 1, 0, 4, "four"))));
            assertThat(result.matchId()).isEqualTo("custom-match");
            assertThat(result.deliveryOutcome()).isEqualTo("processed");
            assertThat(jdbc.queryForObject("SELECT runs FROM score WHERE match_id = 'custom-match'", Integer.class))
                    .isEqualTo(4);
            assertThat(jdbc.queryForObject("SELECT count(*) FROM push_receipt", Long.class)).isEqualTo(1L);
            assertThat(jdbc.queryForObject("SELECT count(*) FROM commentary", Long.class)).isEqualTo(1L);
        }
    }
}
