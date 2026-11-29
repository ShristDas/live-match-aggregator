package com.fancode.aggregator.assignment;

import tools.jackson.databind.ObjectMapper;
import com.fancode.aggregator.support.TestSchema;
import com.fancode.aggregator.util.RestClients;
import org.springframework.web.client.RestClient;
import org.junit.jupiter.api.Test;
import org.springframework.boot.web.server.servlet.context.ServletWebServerApplicationContext;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.jdbc.core.JdbcTemplate;

import java.net.URI;
import java.time.Duration;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class ApplicationBootstrapTest {

    @Test
    void migratesSeedsAndRestartsAgainstTheSamePostgresDatabase() throws Exception {
        try (var postgres = new TestSchema()) {
            try (var application = startApplication(postgres)) {
                var jdbc = application.getBean(JdbcTemplate.class);
                assertThat(jdbc.queryForObject(
                        "SELECT primary_provider FROM matches WHERE match_id = 'match-1001'",
                        String.class)).isEqualTo("provider-a");
                assertThat(jdbc.queryForList("""
                        SELECT provider, provider_match_id, match_id
                        FROM provider_match ORDER BY provider
                        """)).containsExactly(
                        java.util.Map.of("provider", "provider-a", "provider_match_id", "a-match-1001",
                                "match_id", "match-1001"),
                        java.util.Map.of("provider", "provider-b", "provider_match_id", "b-match-1001",
                                "match_id", "match-1001"));
                assertThat(jdbc.queryForObject("SELECT count(*) FROM score", Long.class)).isZero();
                assertThat(jdbc.queryForObject("SELECT count(*) FROM commentary", Long.class)).isZero();
                assertThat(jdbc.queryForObject("SELECT count(*) FROM push_receipt", Long.class)).isZero();

                assertThatThrownBy(() -> jdbc.update("""
                        INSERT INTO provider_match (provider, provider_match_id, match_id)
                        VALUES ('provider-a', 'a-match-1001', 'match-1001')
                        """)).isInstanceOf(DataIntegrityViolationException.class);
                assertThatThrownBy(() -> jdbc.update("""
                        INSERT INTO push_receipt (provider, delivery_id, match_id, facts_digest)
                        VALUES ('provider-a', 'orphan', 'unknown-match', 'digest')
                        """)).isInstanceOf(DataIntegrityViolationException.class);

                // A restart must preserve stored facts and must not repeat seed inserts.
                jdbc.update("""
                        INSERT INTO score
                            (match_id, provider, sequence, revision, status, innings, runs, wickets, overs)
                        VALUES ('match-1001', 'provider-a', 4, 1, 'live', 1, 10, 1, '1.0')
                        """);
                assertThatThrownBy(() -> jdbc.update("""
                        INSERT INTO score
                            (match_id, provider, sequence, revision, status, innings, runs, wickets, overs)
                        VALUES ('match-1001', 'provider-b', 1, 0, 'live', 1, 0, 0, '0.0')
                        """)).isInstanceOf(DataIntegrityViolationException.class);
                // Ball identities belong to a provider; equal ball IDs across feeds are valid.
                jdbc.update("""
                        INSERT INTO commentary
                            (match_id, provider, ball_id, sequence, revision, innings, over_number, ball, text)
                        VALUES
                            ('match-1001', 'provider-a', 'b1', 1, 1, 1, 0, 4, 'four'),
                            ('match-1001', 'provider-b', 'b1', 8, 1, 1, 0, 4, 'boundary')
                        """);
                assertThatThrownBy(() -> jdbc.update("""
                        INSERT INTO commentary
                            (match_id, provider, ball_id, sequence, revision, innings, over_number, ball, text)
                        VALUES ('match-1001', 'provider-a', 'b1', 2, 2, 1, 0, 4, 'duplicate identity')
                        """)).isInstanceOf(DataIntegrityViolationException.class);
                jdbc.update("""
                        INSERT INTO push_receipt (provider, delivery_id, match_id, facts_digest)
                        VALUES ('provider-a', 'd1', 'match-1001', 'test-digest')
                        """);
                assertThatThrownBy(() -> jdbc.update("""
                        INSERT INTO push_receipt (provider, delivery_id, match_id, facts_digest)
                        VALUES ('provider-a', 'd1', 'match-1001', 'test-digest')
                        """)).isInstanceOf(DataIntegrityViolationException.class);
                assertHealthy(application);
            }

            try (var application = startApplication(postgres)) {
                var jdbc = application.getBean(JdbcTemplate.class);
                assertThat(jdbc.queryForObject("SELECT count(*) FROM matches", Long.class)).isEqualTo(1L);
                assertThat(jdbc.queryForObject("SELECT count(*) FROM provider_match", Long.class)).isEqualTo(2L);
                assertThat(jdbc.queryForObject("""
                        SELECT count(*) FROM flyway_schema_history WHERE success
                        """, Long.class)).isEqualTo(2L);
                assertThat(jdbc.queryForMap("SELECT runs, overs FROM score WHERE provider = 'provider-a'"))
                        .containsEntry("runs", 10).containsEntry("overs", "1.0");
                assertThat(jdbc.queryForObject("SELECT count(*) FROM commentary", Long.class)).isEqualTo(2L);
                assertThat(jdbc.queryForObject("SELECT count(*) FROM push_receipt", Long.class)).isEqualTo(1L);
                assertHealthy(application);
            }
        }
    }

    private ServletWebServerApplicationContext startApplication(TestSchema postgres) {
        return (ServletWebServerApplicationContext) postgres.application("assignment")
                .run("--server.address=127.0.0.1", "--server.port=0");
    }

    private void assertHealthy(ServletWebServerApplicationContext application) throws Exception {
        var uri = URI.create("http://127.0.0.1:" + application.getWebServer().getPort() + "/actuator/health");
        var timeout = Duration.ofSeconds(5);
        var client = RestClients.withTimeouts(RestClient.builder(), timeout, timeout).build();
        var response = client.get().uri(uri).retrieve().toEntity(String.class);
        assertThat(response.getStatusCode().value()).as("GET %s", uri).isEqualTo(200);
        assertThat(new ObjectMapper().readTree(response.getBody()).path("status").asString()).isEqualTo("UP");
        assertThat(response.getBody()).doesNotContain("components", "jdbc:", "password");
    }
}
