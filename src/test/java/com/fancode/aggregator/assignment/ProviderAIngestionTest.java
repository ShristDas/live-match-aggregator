package com.fancode.aggregator.assignment;

import com.fancode.aggregator.assignment.mock.ProviderAMock;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.node.ObjectNode;
import com.fancode.aggregator.ingestion.api.IngestionException;
import com.fancode.aggregator.ingestion.api.IngestionModels.Commentary;
import com.fancode.aggregator.ingestion.api.IngestionModels.MatchUpdate;
import com.fancode.aggregator.ingestion.api.IngestionModels.Snapshot;
import com.fancode.aggregator.ingestion.api.MatchIngestion;
import com.fancode.aggregator.provider.a.PushDecisionLogFilter;
import com.fancode.aggregator.support.TestSchema;
import com.fancode.aggregator.util.RestClients;
import org.springframework.web.client.RestClient;
import org.springframework.http.ResponseEntity;
import org.springframework.http.MediaType;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.slf4j.LoggerFactory;
import org.springframework.boot.web.server.servlet.context.ServletWebServerApplicationContext;
import org.springframework.jdbc.core.JdbcTemplate;

import java.net.URI;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.CopyOnWriteArrayList;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.awaitility.Awaitility.await;

@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class ProviderAIngestionTest {
    private TestSchema postgres;
    private ServletWebServerApplicationContext application;
    private JdbcTemplate jdbc;
    private final ObjectMapper json = new ObjectMapper();
    private final RestClient readClient = testClient(Duration.ofSeconds(5));
    private final RestClient writeClient = testClient(Duration.ofSeconds(20));

    private static RestClient testClient(Duration readTimeout) {
        return RestClients.withTimeouts(RestClient.builder(), Duration.ofSeconds(5), readTimeout)
                // Tests assert on error responses as well as acknowledgements.
                .defaultStatusHandler(status -> status.isError(), (request, response) -> {})
                .build();
    }

    private ListAppender<ILoggingEvent> logs;

    @BeforeAll
    void start() throws Exception {
        postgres = new TestSchema();
        startApplication();
        logs = new ListAppender<>();
        logs.list = new CopyOnWriteArrayList<>();
        logs.start();
        ((Logger) LoggerFactory.getLogger(PushDecisionLogFilter.class)).addAppender(logs);
    }

    @BeforeEach
    void reset() {
        jdbc.execute("TRUNCATE score, commentary, push_receipt");
        logs.list.clear();
    }

    @AfterAll
    void stop() throws Exception {
        if (logs != null) {
            ((Logger) LoggerFactory.getLogger(PushDecisionLogFilter.class)).detachAppender(logs);
            logs.stop();
        }
        if (application != null) application.close();
        if (postgres != null) postgres.close();
    }

    @Test
    void generatorTimelineAndReplayProduceTheWorkedPublicView() throws Exception {
        String base = "http://127.0.0.1:" + application.getWebServer().getPort();
        String webhook = base + "/webhooks/provider-a";
        sendWorkedExample(webhook);
        var events = decisionEvents();
        assertThat(events).extracting(e -> e.path("delivery_id").asString())
                .containsExactly("d1", "d2", "d2", "d4", "d3", "d5");
        assertThat(events.get(2).path("delivery_outcome").asString()).isEqualTo("duplicate");
        assertThat(events.get(4).at("/score/outcome").asString()).isEqualTo("stale");
        sendWorkedExample(webhook);
        assertThat(count("push_receipt")).isEqualTo(5);
        assertThat(getJson("/matches/match-1001/score").at("/score/runs").asInt()).isEqualTo(10);
        var balls = getJson("/matches/match-1001/commentary").path("items");
        assertThat(balls.findValuesAsString("ballId")).containsExactly("b1", "b2", "b3", "b4");
        assertThat(balls.at("/1/text").asString()).isEqualTo("out, review stays out");
    }

    @Test
    void resetAllowsChangedDeliveriesAndPreservesTheOtherFeed() throws Exception {
        var first = event("d1", 1, 1, 4, "b1", 1, 1, "four");
        var changed = event("d1", 1, 1, 6, "b1", 1, 1, "six");
        assertAccepted(first);
        assertThat(send(changed).getStatusCode().value()).isEqualTo(409);
        jdbc.update("""
                INSERT INTO score (match_id, provider, sequence, revision, status, innings, runs, wickets, overs)
                VALUES ('match-1001', 'provider-b', 1, 1, 'live', 1, 98, 2, '12.4')
                """);

        var url = "http://localhost:" + application.getWebServer().getPort()
                + "/matches/{id}/providers/{provider}/data";
        assertThat(writeClient.delete().uri(url, "unknown", "provider-a").retrieve()
                .toBodilessEntity().getStatusCode().value()).isEqualTo(404);
        for (int i = 0; i < 2; i++) {
            assertThat(writeClient.delete().uri(url, "match-1001", "provider-a").retrieve()
                    .toBodilessEntity().getStatusCode().value()).isEqualTo(204);
        }
        assertThat(count("push_receipt")).isZero();
        assertThat(count("commentary")).isZero();
        assertThat(getJson("/matches/match-1001/score").path("scoreAvailable").asBoolean()).isFalse();
        assertThat(jdbc.queryForObject("SELECT runs FROM score WHERE provider = 'provider-b'", Integer.class))
                .isEqualTo(98);
        assertAccepted(changed);
        assertThat(getJson("/matches/match-1001/score").at("/score/runs").asInt()).isEqualTo(6);
        assertThat(getJson("/matches/match-1001/commentary").at("/items/0/text").asString()).isEqualTo("six");
    }

    private void sendWorkedExample(String webhook) throws Exception {
        for (String id : List.of("d1", "d2", "d2", "d4", "d3", "d5")) {
            ProviderAMock.main(new String[]{webhook, "src/main/resources/fixtures/provider-a/" + id + ".json"});
        }
    }

    @Test
    void workedExampleKeepsNewScoreAndAcceptsLateAndCorrectedBalls() throws Exception {
        assertAccepted(event("d1", 1, 1, 4, "b1", 1, 1, "four"));
        var d2 = event("d2", 2, 1, 4, "b2", 2, 1, "out");
        assertAccepted(d2);
        assertThat(send(d2).getBody()).contains("duplicate");
        assertAccepted(event("d4", 4, 1, 10, "b4", 4, 1, "next"));
        assertAccepted(event("d3", 3, 1, 8, "b3", 3, 1, "late"));
        assertThat(score().get("runs")).isEqualTo(10);
        var late = decisionEvents().getLast();
        assertThat(late.at("/score/outcome").asString()).isEqualTo("stale");
        assertThat(late.at("/commentary/outcome").asString()).isEqualTo("inserted");
        assertAccepted(event("d5", 4, 1, 10, "b2", 2, 2, "out, review stays out"));
        assertThat(jdbc.queryForList("SELECT ball_id FROM commentary ORDER BY sequence, ball_id", String.class))
                .containsExactly("b1", "b2", "b3", "b4");
        assertThat(jdbc.queryForObject("SELECT text FROM commentary WHERE ball_id = 'b2'", String.class))
                .isEqualTo("out, review stays out");
        assertThat(count("push_receipt")).isEqualTo(5);

        // Higher snapshot revision can reduce the score; a newer sequence outranks any old revision.
        assertAccepted(event("d6", 4, 2, 9, null, 0, 0, ""));
        assertThat(score().get("runs")).isEqualTo(9);
        assertAccepted(event("d7", 5, 1, 12, null, 0, 0, ""));
        assertAccepted(event("d8", 4, 99, 99, null, 0, 0, ""));
        assertThat(score().get("runs")).isEqualTo(12);
    }

    @Test
    void receiptsIgnoreTimestampsAndJsonOrderButRejectChangedFacts() throws Exception {
        var original = event("d10", 1, 1, 10, null, 0, 0, "");
        var first = send(original);
        assertThat(first.getStatusCode().value()).isEqualTo(200);
        var reordered = json.createObjectNode();
        reordered.set("snapshot", original.get("snapshot"));
        reordered.put("providerMatchId", "a-match-1001");
        reordered.put("occurredAt", "2026-11-27T20:00:00Z");
        reordered.put("deliveryId", "d10");
        reordered.put("provider", "provider-a");
        reordered.put("extraMetadata", "ignored");
        assertThat(send(reordered).getBody()).contains("duplicate");
        var conflict = event("d10", 1, 1, 12, null, 0, 0, "");
        assertThat(send(conflict).getStatusCode().value()).isEqualTo(409);
        assertThat(count("push_receipt")).isEqualTo(1);
        assertThat(score().get("runs")).isEqualTo(10);

        var events = decisionEvents();
        assertThat(events).extracting(e -> e.path("delivery_outcome").asString())
                .containsExactly("processed", "duplicate", "delivery_id_conflict");
        assertThat(events).allSatisfy(e -> {
            assertThat(e.path("provider").asString()).isEqualTo("provider-a");
            assertThat(e.path("delivery_id").asString()).isEqualTo("d10");
            assertThat(e.path("provider_match_id").asString()).isEqualTo("a-match-1001");
            assertThat(e.path("match_id").asString()).isEqualTo("match-1001");
        });
        assertThat(events).extracting(e -> e.path("attempt_id").asString()).doesNotHaveDuplicates();
        assertThat(first.getHeaders().getFirst("X-Attempt-Id")).isEqualTo(events.getFirst().path("attempt_id").asString());
    }

    @Test
    void correctionCanMoveBallAndEqualVersionsKeepFirstFacts() throws Exception {
        assertAccepted(event("d1", 1, 1, 4, "b1", 1, 1, "original"));
        assertAccepted(event("d2", 1, 1, 99, "b2", 2, 1, "independent"));
        assertThat(score().get("runs")).isEqualTo(4);
        assertThat(decisionEvents().getLast().at("/score/outcome").asString()).isEqualTo("equal_version_conflict");
        var correction = event("d3", 1, 1, 4, "b1", 3, 2, "  verbatim corrected text\n");
        correction.remove("snapshot");
        assertAccepted(correction);
        var equalRevision = event("d4", 1, 1, 4, "b1", 99, 2, "contradiction");
        equalRevision.remove("snapshot");
        assertAccepted(equalRevision);
        assertThat(decisionEvents().getLast().at("/commentary/outcome").asString()).isEqualTo("equal_version_conflict");
        var lowerRevision = event("d5", 1, 1, 4, "b1", 0, 1, "stale");
        lowerRevision.remove("snapshot");
        assertAccepted(lowerRevision);
        assertThat(decisionEvents().getLast().at("/commentary/outcome").asString()).isEqualTo("stale");
        assertThat(jdbc.queryForList("SELECT ball_id FROM commentary ORDER BY sequence, ball_id", String.class))
                .containsExactly("b2", "b1");
        assertThat(jdbc.queryForObject("SELECT text FROM commentary WHERE ball_id = 'b1'", String.class))
                .isEqualTo("  verbatim corrected text\n");
        assertThat(logs.list).allSatisfy(e -> assertThat(e.getFormattedMessage())
                .doesNotContain("\"runs\"", "\"wickets\"", "\"overs\"", "\"text\"",
                        "contradiction", "verbatim corrected text"));
    }

    @Test
    void malformedAndIncompleteEventsLeaveNoReceipts() throws Exception {
        var valid = event("bad", 1, 1, 0, "b1", 1, 1, "four");
        var invalids = new ArrayList<ObjectNode>();
        var noFacts = valid.deepCopy(); noFacts.remove(List.of("snapshot", "commentary")); invalids.add(noFacts);
        var missingTime = valid.deepCopy(); missingTime.remove("occurredAt"); invalids.add(missingTime);
        var missingSequence = valid.deepCopy(); ((ObjectNode) missingSequence.get("snapshot")).remove("sequence"); invalids.add(missingSequence);
        var badProvider = valid.deepCopy(); badProvider.put("provider", "provider-b"); invalids.add(badProvider);
        var unknown = valid.deepCopy(); unknown.put("providerMatchId", "unknown"); invalids.add(unknown);
        var fractional = valid.deepCopy(); ((ObjectNode) fractional.get("snapshot")).put("runs", 1.5); invalids.add(fractional);
        var quotedRuns = valid.deepCopy();
        ((ObjectNode) quotedRuns.get("snapshot")).put("runs", "1");
        invalids.add(quotedRuns);
        var badRevision = valid.deepCopy(); ((ObjectNode) badRevision.get("snapshot")).put("revision", 0); invalids.add(badRevision);
        var badStatus = valid.deepCopy(); ((ObjectNode) badStatus.get("snapshot")).put("status", "finished"); invalids.add(badStatus);
        for (var invalid : invalids) assertThat(send(invalid).getStatusCode().value()).as("%s", invalid).isEqualTo(400);
        assertThat(sendRaw("{not-json").getStatusCode().value()).isEqualTo(400);
        assertThat(count("push_receipt")).isZero();
        assertThat(count("score")).isZero();
        assertThat(count("commentary")).isZero();
        assertThat(decisionEvents()).hasSize(invalids.size() + 1).allSatisfy(e -> {
            assertThat(e.path("delivery_outcome").asString()).isEqualTo("invalid");
            assertThat(e.path("provider").asString()).isEqualTo("provider-a");
        });
    }

    @Test
    void emptyDeliveryLeavesIdAvailableForAValidResend() throws Exception {
        var deliveryId = "empty-then-valid";
        var valid = event(deliveryId, 1, 1, 4, "b1", 1, 1, "four");
        var empty = valid.deepCopy();
        empty.remove(List.of("snapshot", "commentary"));
        assertThat(send(empty).getStatusCode().value()).isEqualTo(400);
        assertThat(send(empty.putNull("snapshot").putNull("commentary")).getStatusCode().value()).isEqualTo(400);
        assertThat(count("push_receipt")).isZero();
        assertThat(count("score")).isZero();
        assertThat(count("commentary")).isZero();

        var accepted = send(valid);
        assertThat(accepted.getStatusCode().value()).isEqualTo(200);
        assertThat(json.readTree(accepted.getBody()).path("outcome").asString()).isEqualTo("processed");

        var replay = send(valid);
        assertThat(replay.getStatusCode().value()).isEqualTo(200);
        assertThat(json.readTree(replay.getBody()).path("outcome").asString()).isEqualTo("duplicate");
        var changed = event(deliveryId, 2, 1, 6, "b1", 1, 2, "six");
        assertThat(send(changed).getStatusCode().value()).isEqualTo(409);
        assertThat(jdbc.queryForList("SELECT delivery_id FROM push_receipt", String.class))
                .containsExactly(deliveryId);
        assertThat(score().get("runs")).isEqualTo(4);
        assertThat(jdbc.queryForList("SELECT text FROM commentary", String.class)).containsExactly("four");
        assertThat(decisionEvents()).extracting(e -> e.path("delivery_outcome").asString())
                .containsExactly("invalid", "invalid", "processed", "duplicate", "delivery_id_conflict");
    }

    @Test
    void explicitNullsInRequiredWebhookFieldsAreRejectedBeforeWriting() throws Exception {
        var valid = event("null-check", 1, 1, 4, "b1", 1, 1, "four");
        assertThat(sendRaw("null").getStatusCode().value()).isEqualTo(400);
        for (String field : List.of("provider", "providerMatchId", "deliveryId", "occurredAt")) {
            assertThat(send(valid.deepCopy().putNull(field)).getStatusCode().value()).as(field).isEqualTo(400);
        }
        for (String field : List.of("sequence", "revision", "status", "innings", "runs", "wickets", "overs")) {
            var invalid = valid.deepCopy();
            ((ObjectNode) invalid.get("snapshot")).putNull(field);
            assertThat(send(invalid).getStatusCode().value()).as("snapshot.%s", field).isEqualTo(400);
        }
        for (String field : List.of("ballId", "sequence", "revision", "innings", "over", "ball", "text")) {
            var invalid = valid.deepCopy();
            ((ObjectNode) invalid.get("commentary")).putNull(field);
            assertThat(send(invalid).getStatusCode().value()).as("commentary.%s", field).isEqualTo(400);
        }
        assertThat(count("push_receipt")).isZero();
        assertThat(count("score")).isZero();
        assertThat(count("commentary")).isZero();
    }

    @Test
    void receiptScoreAndBallRollBackTogetherAndSameDeliveryCanRetry() throws Exception {
        jdbc.execute("""
                CREATE FUNCTION fail_ball_write() RETURNS trigger LANGUAGE plpgsql AS $$
                BEGIN RAISE EXCEPTION 'injected failure' USING ERRCODE = '40001'; END; $$
                """);
        jdbc.execute("CREATE TRIGGER fail_ball BEFORE INSERT ON commentary FOR EACH ROW EXECUTE FUNCTION fail_ball_write()");
        var delivery = event("retry", 1, 1, 4, "b1", 1, 1, "four");
        try {
            var failure = send(delivery);
            assertThat(failure.getStatusCode().value()).isEqualTo(503);
            assertThat(failure.getHeaders().getFirst("Retry-After")).isEqualTo("1");
            assertThat(count("push_receipt")).isZero();
            assertThat(count("score")).isZero();
            assertThat(count("commentary")).isZero();
            assertThat(decisionEvents().getLast().path("delivery_outcome").asString()).isEqualTo("temporary_failure");
        } finally {
            jdbc.execute("DROP TRIGGER fail_ball ON commentary");
            jdbc.execute("DROP FUNCTION fail_ball_write()");
        }
        assertAccepted(delivery);
        assertThat(count("push_receipt")).isEqualTo(1);
    }

    @Test
    void concurrentDuplicateAndRevisionRacesConverge() throws Exception {
        var duplicate = event("same", 1, 1, 4, "b1", 1, 1, "four");
        var tasks = new ArrayList<Callable<Integer>>();
        for (int i = 0; i < 8; i++) tasks.add(() -> send(duplicate).getStatusCode().value());
        assertThat(race(tasks)).containsOnly(200);
        assertThat(count("push_receipt")).isEqualTo(1);
        assertThat(count("commentary")).isEqualTo(1);

        tasks.clear();
        for (int i = 2; i <= 9; i++) {
            var update = event("revision-" + i, 1, i, i, "b1", i, i, "revision " + i);
            tasks.add(() -> send(update).getStatusCode().value());
        }
        assertThat(race(tasks)).containsOnly(200);
        assertThat(score().get("revision")).isEqualTo(9);
        assertThat(score().get("runs")).isEqualTo(9);
        assertThat(jdbc.queryForObject("SELECT revision FROM commentary", Integer.class)).isEqualTo(9);

        tasks.clear();
        tasks.add(() -> send(event("conflict-race", 2, 1, 20, null, 0, 0, "")).getStatusCode().value());
        tasks.add(() -> send(event("conflict-race", 2, 1, 30, null, 0, 0, "")).getStatusCode().value());
        assertThat(race(tasks)).containsExactlyInAnyOrder(200, 409);
        assertThat(score().get("runs")).isIn(20, 30);
    }

    @Test
    void lostAcknowledgementCanBeReplayedAfterApplicationRestart() throws Exception {
        assertAccepted(event("first", 2, 1, 10, "b2", 2, 1, "two"));
        assertAccepted(event("late", 1, 1, 8, "b1", 1, 1, "four"));
        var correction = event("durable", 2, 2, 9, "b1", 1, 2, "scorer confirms three");
        ((ObjectNode) correction.get("snapshot")).put("status", "innings_break").put("overs", "01.04");
        send(correction); // The sender never acts on this acknowledgement.
        application.close();
        startApplication();

        var path = "/matches/match-1001";
        var expectedScore = json.readTree("""
                {"scoreAvailable":true,"status":"innings_break","score":{"innings":1,"runs":9,"wickets":1,"overs":"01.04"}}
                """);
        var expectedBalls = json.readTree("""
                {"commentaryAvailable":true,"nextPageToken":null,"items":[
                 {"ballId":"b1","sequence":1,"revision":2,"innings":1,"over":0,"ball":4,"text":"scorer confirms three"},
                 {"ballId":"b2","sequence":2,"revision":1,"innings":1,"over":0,"ball":4,"text":"two"}]}
                """);
        assertThat(getJson(path + "/score")).isEqualTo(expectedScore);
        assertThat(getJson(path + "/commentary")).isEqualTo(expectedBalls);

        var replay = send(correction);
        assertThat(replay.getStatusCode().value()).isEqualTo(200);
        assertThat(json.readTree(replay.getBody()).path("outcome").asString()).isEqualTo("duplicate");
        assertThat(count("push_receipt")).isEqualTo(3);
        assertThat(getJson(path + "/score")).isEqualTo(expectedScore);
        assertThat(getJson(path + "/commentary")).isEqualTo(expectedBalls);
    }

    @ParameterizedTest
    @ValueSource(strings = {"completed", "abandoned"})
    void snapshotOnlyStatusChangesFollowPublicationOrder(String finalStatus) throws Exception {
        String path = "/matches/match-1001";
        int sequence = 0;
        for (var status : List.of("scheduled", "live", "innings_break", "live", finalStatus)) {
            sequence++;
            var update = event("status-" + sequence, sequence, 1, 0, null, 0, 0, "");
            ((ObjectNode) update.get("snapshot")).put("status", status);
            update.putNull("commentary");
            assertAccepted(update);
            assertThat(getJson(path + "/score").path("status").asString()).isEqualTo(status);
        }
        var delayed = event("late-live", sequence - 1, 9, 7, null, 0, 0, "");
        assertAccepted(delayed);
        assertThat(getJson(path + "/score").path("status").asString()).isEqualTo(finalStatus);
        assertThat(getJson(path).path("status").asString()).isEqualTo(finalStatus);
        assertThat(getJson("/matches").at("/items/0/status").asString()).isEqualTo(finalStatus);
        assertThat(getJson(path + "/commentary")).isEqualTo(json.readTree("""
                {"commentaryAvailable":false,"items":[],"nextPageToken":null}
                """));
    }

    @Test
    void sharedIngestionRejectsNullUpdateAndCommentaryItemsBeforeWriting() {
        var ingestion = application.getBean(MatchIngestion.class);
        var snapshot = Optional.of(new Snapshot(1L, 1, "live", 1, 4, 0, "0.4"));
        var invalidSnapshot = Optional.of(new Snapshot(1L, 1, "live", 1, null, 0, "0.4"));
        var deliveryId = Optional.of("bad-update");
        assertThatThrownBy(() -> ingestion.apply(null)).isInstanceOf(IngestionException.class);
        assertThatThrownBy(() -> ingestion.apply(new MatchUpdate("provider-a", "a-match-1001", deliveryId,
                snapshot, null))).isInstanceOf(IngestionException.class);
        assertThatThrownBy(() -> ingestion.apply(new MatchUpdate("provider-a", "a-match-1001", deliveryId,
                snapshot, Collections.singletonList(null)))).isInstanceOf(IngestionException.class);
        assertThatThrownBy(() -> ingestion.apply(new MatchUpdate("provider-a", "a-match-1001", deliveryId,
                invalidSnapshot, List.of()))).isInstanceOf(IngestionException.class);
        assertThatThrownBy(() -> ingestion.apply(new MatchUpdate("provider-a", "a-match-1001", deliveryId,
                null, List.of()))).isInstanceOf(IngestionException.class);
        assertThatThrownBy(() -> ingestion.apply(new MatchUpdate("provider-a", "a-match-1001", null,
                snapshot, List.of()))).isInstanceOf(IngestionException.class);
        assertThat(count("push_receipt")).isZero();
        assertThat(count("score")).isZero();
        assertThat(count("commentary")).isZero();
    }

    @Test
    void sharedServiceKeepsProviderVersionsAndBallsIndependent() throws Exception {
        assertAccepted(event("a1", 100, 1, 4, "b1", 100, 1, "A commentary"));
        var service = application.getBean(MatchIngestion.class);
        var update = new MatchUpdate("provider-b", "b-match-1001", Optional.empty(),
                Optional.of(new Snapshot(1L, 1, "live", 1, 12, 0, "opaque overs")),
                List.of(new Commentary("b1", 1L, 1, 1, 1, 1, "B commentary")));
        service.apply(update);
        service.apply(update);
        assertThat(count("score")).isEqualTo(2);
        assertThat(count("commentary")).isEqualTo(2);
        assertThat(count("push_receipt")).isEqualTo(1);
        assertThat(score().get("runs")).isEqualTo(4);
        assertThat(jdbc.queryForObject("SELECT overs FROM score WHERE provider = 'provider-b'", String.class))
                .isEqualTo("opaque overs");
    }

    private void startApplication() {
        application = (ServletWebServerApplicationContext) postgres.application("assignment").run("--server.port=0");
        jdbc = application.getBean(JdbcTemplate.class);
        if (logs != null) {
            // Spring Boot resets logging when the application restarts in this test JVM.
            logs.start();
            var logger = (Logger) LoggerFactory.getLogger(PushDecisionLogFilter.class);
            if (!logger.isAttached(logs)) logger.addAppender(logs);
        }
    }

    @Test
    void publicReadsUseTheConfiguredPrimaryEvenWhenOnlyTheOtherFeedHasAScore() throws Exception {
        String path = "/matches/match-1001";
        var ingestion = application.getBean(MatchIngestion.class);
        ingestion.apply(new MatchUpdate("provider-b", "b-match-1001", Optional.empty(),
                Optional.of(new Snapshot(99L, 1, "live", 2, 150, 3, "18.0")),
                List.of(new Commentary("only-b", 42L, 1, 2, 18, 0, "secondary feed"))));

        var emptyScore = json.readTree("""
                {"scoreAvailable":false,"status":null,"score":null}
                """);
        assertThat(getJson(path + "/score")).isEqualTo(emptyScore);
        assertThat(getJson(path + "/commentary")).isEqualTo(json.readTree("""
                {"commentaryAvailable":false,"items":[],"nextPageToken":null}
                """));
        var emptyMatch = getJson(path);
        assertThat(emptyMatch).isEqualTo(json.readTree("""
                {"matchId":"match-1001","scoreAvailable":false,"status":null,"score":null}
                """));
        assertThat(getJson("/matches").path("items")).isEqualTo(json.createArrayNode().add(emptyMatch));

        var ballOnly = event("ball", 1, 1, 0, "first-a", 1, 1, "primary feed");
        ballOnly.putNull("snapshot");
        assertAccepted(ballOnly);
        assertThat(getJson(path + "/score")).isEqualTo(emptyScore);
        var primaryCommentary = getJson(path + "/commentary");
        assertThat(primaryCommentary.path("commentaryAvailable").booleanValue()).isTrue();
        assertThat(primaryCommentary.at("/items/0/text").asString()).isEqualTo("primary feed");

        jdbc.update("UPDATE matches SET primary_provider = 'provider-b' WHERE match_id = 'match-1001'");
        try {
            assertThat(getJson(path + "/score").at("/score/runs").intValue()).isEqualTo(150);
            assertThat(getJson(path + "/commentary")).isEqualTo(json.readTree("""
                    {"commentaryAvailable":true,"nextPageToken":null,"items":[
                     {"ballId":"only-b","sequence":42,"revision":1,"innings":2,"over":18,"ball":0,"text":"secondary feed"}]}
                    """));
        } finally {
            jdbc.update("UPDATE matches SET primary_provider = 'provider-a' WHERE match_id = 'match-1001'");
        }
    }

    @Test
    void publicReadsImmediatelyReflectCommittedScoreLateBallAndCorrection() throws Exception {
        var newest = event("ahead", 8, 1, 21, "b8", 8, 1, "eight");
        ((ObjectNode) newest.get("snapshot")).put("overs", "01.04");
        assertAccepted(newest);
        String path = "/matches/match-1001";
        var expectedScore = json.readTree("""
                {"scoreAvailable":true,"status":"live","score":{"innings":1,"runs":21,"wickets":1,"overs":"01.04"}}
                """);
        assertThat(getJson(path + "/score")).isEqualTo(expectedScore);
        assertAccepted(event("late", 2, 1, 7, "b2", 2, 1, "late"));
        assertThat(getJson(path + "/score")).isEqualTo(expectedScore);
        assertThat(getJson(path + "/commentary").findValuesAsString("ballId")).containsExactly("b2", "b8");

        var correction = event("fix", 2, 1, 7, "b8", 2, 2, " corrected eight ");
        assertAccepted(correction);
        assertThat(getJson(path + "/commentary")).isEqualTo(json.readTree("""
                {"commentaryAvailable":true,"nextPageToken":null,"items":[
                 {"ballId":"b2","sequence":2,"revision":1,"innings":1,"over":0,"ball":4,"text":"late"},
                 {"ballId":"b8","sequence":2,"revision":2,"innings":1,"over":0,"ball":4,"text":" corrected eight "}]}
                """));
        var expectedMatch = ((ObjectNode) expectedScore).deepCopy().put("matchId", "match-1001");
        assertThat(getJson(path)).isEqualTo(expectedMatch);
        assertThat(getJson("/matches").path("items")).isEqualTo(json.createArrayNode().add(expectedMatch));
    }

    @Test
    void matchListFiltersByPrimaryStatusAcrossPages() throws Exception {
        jdbc.update("""
                INSERT INTO matches (match_id, primary_provider) VALUES
                    ('match-1002', 'provider-b'),
                    ('match-1003', 'provider-a'),
                    ('match-1004', 'provider-a')
                """);
        try {
            assertAccepted(event("first", 1, 1, 4, null, 0, 0, ""));
            jdbc.update("""
                    INSERT INTO score (match_id, provider, status, sequence, revision, innings, runs, wickets, overs)
                    VALUES ('match-1002', 'provider-b', 'live', 1, 1, 1, 4, 0, '0.1'),
                           ('match-1003', 'provider-a', 'completed', 1, 1, 1, 4, 0, '0.1'),
                           ('match-1004', 'provider-b', 'live', 1, 1, 1, 4, 0, '0.1')
                    """);
            String query = "/matches?status=live&pageSize=1";
            var first = getJson(query);
            assertThat(first.findValuesAsString("matchId")).containsExactly("match-1001");
            String token = first.path("nextPageToken").asString();
            assertThat(token).isNotBlank();
            var second = getJson(query + "&pageToken=" + token);
            assertThat(second.findValuesAsString("matchId")).containsExactly("match-1002");
            assertThat(second.path("nextPageToken").isNull()).isTrue();
            assertThat(getJson("/matches").findValuesAsString("matchId"))
                    .containsExactly("match-1001", "match-1002", "match-1003", "match-1004");
            assertThat(getJson("/matches?status=live").findValuesAsString("matchId"))
                    .containsExactly("match-1001", "match-1002");
            assertThat(getJson("/matches?status=completed").findValuesAsString("matchId"))
                    .containsExactly("match-1003");
            assertThat(getJson("/matches?status=abandoned").path("items").isEmpty()).isTrue();
            assertInvalidQuery("/matches?status=completed&pageToken=" + token);
        } finally {
            jdbc.update("DELETE FROM score WHERE match_id IN ('match-1002','match-1003','match-1004')");
            jdbc.update("DELETE FROM matches WHERE match_id IN ('match-1002','match-1003','match-1004')");
        }
    }

    @Test
    void commentaryPagesFromNewestToOldestWithoutSkippingTiedSequences() throws Exception {
        assertAccepted(event("d1", 1, 1, 4, "b1", 1, 1, "first"));
        assertAccepted(event("d2", 2, 1, 5, "b2", 2, 1, "second"));
        assertAccepted(event("d3", 3, 1, 6, "b3", 2, 1, "third"));
        assertAccepted(event("d4", 4, 1, 7, "b4", 3, 1, "fourth"));
        var query = "/matches/match-1001/commentary?pageSize=2";
        var first = getJson(query);
        assertThat(first.findValuesAsString("ballId")).containsExactly("b3", "b4");
        assertThat(first.path("commentaryAvailable").booleanValue()).isTrue();
        String token = first.path("nextPageToken").asString();
        assertThat(token).isNotBlank();
        assertAccepted(event("d5", 5, 1, 8, "b5", 4, 1, "arrived after page one"));
        var second = getJson(query + "&pageToken=" + token);
        assertThat(second.findValuesAsString("ballId")).containsExactly("b1", "b2");
        assertThat(second.path("nextPageToken").isNull()).isTrue();
        assertInvalidQuery("/matches?pageToken=" + token);
        assertInvalidQuery("/matches/another-match/commentary?pageToken=" + token);
    }

    @Test
    void invalidListParametersReturnProblemDetails() throws Exception {
        for (String path : List.of("/matches?status=unknown", "/matches?status=", "/matches?pageToken=",
                "/matches?pageSize=0", "/matches?pageSize=abc", "/matches?pageToken=!!!", "/matches?pageToken=bnVsbA",
                "/matches/match-1001/commentary?pageSize=101")) {
            assertInvalidQuery(path);
        }
    }

    private void assertInvalidQuery(String path) throws Exception {
        var response = get(path);
        assertThat(response.getStatusCode().value()).as(path).isEqualTo(400);
        assertThat(response.getHeaders().getFirst("Content-Type")).isEqualTo("application/problem+json");
        assertThat(json.readTree(response.getBody()).path("code").asString()).isEqualTo("invalid_query");
    }

    @Test
    void unknownClientMatchReturns404OnAllIndividualRoutes() throws Exception {
        for (String suffix : List.of("", "/score", "/commentary")) {
            var response = get("/matches/unknown" + suffix);
            assertThat(response.getStatusCode().value()).isEqualTo(404);
            assertThat(response.getHeaders().getFirst("Content-Type")).isEqualTo("application/problem+json");
            var error = json.readTree(response.getBody());
            assertThat(error.path("code").asString()).isEqualTo("match_not_found");
            assertThat(error.path("matchId").asString()).isEqualTo("unknown");
            assertThat(error.path("status").asInt()).isEqualTo(404);
        }
    }

    private JsonNode getJson(String path) throws Exception {
        var response = get(path);
        assertThat(response.getStatusCode().value()).as(path).isEqualTo(200);
        return json.readTree(response.getBody());
    }

    private ResponseEntity<String> get(String path) throws Exception {
        var uri = URI.create("http://localhost:" + application.getWebServer().getPort() + path);
        return readClient.get().uri(uri).retrieve().toEntity(String.class);
    }

    private ObjectNode event(String deliveryId, long sequence, int revision, int runs,
                             String ballId, long ballSequence, int ballRevision, String text) {
        var event = json.createObjectNode();
        event.put("provider", "provider-a").put("deliveryId", deliveryId)
                .put("occurredAt", "2026-10-22T14:03:11.000Z").put("providerMatchId", "a-match-1001");
        event.putObject("snapshot").put("sequence", sequence).put("revision", revision)
                .put("status", "live").put("innings", 1).put("runs", runs).put("wickets", 1).put("overs", "1.0");
        if (ballId != null) event.putObject("commentary").put("ballId", ballId).put("sequence", ballSequence)
                .put("revision", ballRevision).put("innings", 1).put("over", 0).put("ball", 4).put("text", text);
        return event;
    }

    private ResponseEntity<String> send(ObjectNode body) throws Exception {
        return sendRaw(json.writeValueAsString(body));
    }

    private ResponseEntity<String> sendRaw(String body) throws Exception {
        var uri = URI.create("http://localhost:" + application.getWebServer().getPort() + "/webhooks/provider-a");
        var response = writeClient.post().uri(uri).contentType(MediaType.APPLICATION_JSON)
                .body(body).retrieve().toEntity(String.class);
        var attemptId = response.getHeaders().getFirst("X-Attempt-Id");
        assertThat(attemptId).isNotNull();
        // The HTTP client may see the body before the servlet filter has emitted its log.
        await().atMost(Duration.ofSeconds(5)).until(() -> logs.list.stream()
                .anyMatch(e -> e.getFormattedMessage().contains(attemptId)));
        return response;
    }

    private void assertAccepted(ObjectNode event) throws Exception {
        var response = send(event);
        assertThat(response.getStatusCode().value()).withFailMessage(response.getBody()).isEqualTo(200);
    }

    private java.util.Map<String, Object> score() {
        return jdbc.queryForMap("SELECT * FROM score WHERE provider = 'provider-a'");
    }

    private long count(String table) {
        return jdbc.queryForObject("SELECT count(*) FROM " + table, Long.class);
    }

    private List<JsonNode> decisionEvents() throws Exception {
        var events = new ArrayList<JsonNode>();
        for (var event : logs.list) events.add(json.readTree(event.getFormattedMessage()));
        return events;
    }

    private List<Integer> race(List<Callable<Integer>> actions) throws Exception {
        try (var executor = Executors.newFixedThreadPool(actions.size())) {
            var ready = new CountDownLatch(actions.size());
            var go = new CountDownLatch(1);
            var futures = actions.stream().map(action -> executor.submit(() -> {
                ready.countDown();
                if (!go.await(10, TimeUnit.SECONDS)) throw new IllegalStateException("Race did not start");
                return action.call();
            })).toList();
            assertThat(ready.await(10, TimeUnit.SECONDS)).isTrue();
            go.countDown();
            var statuses = new ArrayList<Integer>();
            for (var future : futures) statuses.add(future.get(30, TimeUnit.SECONDS));
            return statuses;
        }
    }
}
