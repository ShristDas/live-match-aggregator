package com.fancode.aggregator.provider.b;

import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import com.fancode.aggregator.assignment.mock.ProviderBMock;
import com.fancode.aggregator.support.TestSchema;
import com.fancode.aggregator.util.RestClients;
import org.springframework.web.client.RestClient;
import org.springframework.http.ResponseEntity;
import org.springframework.http.MediaType;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.boot.web.server.servlet.context.ServletWebServerApplicationContext;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.config.ScheduledTaskHolder;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import static org.assertj.core.api.Assertions.assertThat;

@ExtendWith(OutputCaptureExtension.class)
class ProviderBPollingTest {
    private final RestClient http = RestClients.withTimeouts(
            RestClient.builder(), Duration.ofSeconds(5), Duration.ofSeconds(5)).build();

    @Test
    void scriptedPollsApplyIndependentlyAndRespectThePublicProvider(CapturedOutput output) throws Exception {
        try (var postgres = new TestSchema();
             var provider = new ProviderBMock(0);
             var application = (ServletWebServerApplicationContext) postgres.application("assignment").run(
                             "--server.port=0",
                             "--provider-b.poll.base-url=http://127.0.0.1:" + provider.port(),
                             "--provider-b.poll.fixed-delay=1h")) {
            var mapper = application.getBean(ObjectMapper.class);
            var jdbc = application.getBean(JdbcTemplate.class);
            var poller = application.getBean(ProviderBPoller.class);
            int appPort = application.getWebServer().getPort();
            assertThat(application.getBean(ScheduledTaskHolder.class).getScheduledTasks()).hasSize(1);

            poller.poll();
            var waiting = score(mapper, appPort);
            assertThat(waiting.path("scoreAvailable").isBoolean()).isTrue();
            assertThat(waiting.path("scoreAvailable").booleanValue()).isFalse();
            assertThat(waiting.path("score").isNull()).isTrue();
            assertThat(selectPrimary(appPort, "match-1001", "provider-b")).isEqualTo(200);
            assertThat(selectPrimary(appPort, "match-1001", "provider-b")).isEqualTo(200);
            assertThat(selectPrimary(appPort, "match-1001", "provider-c")).isEqualTo(400);
            assertThat(selectPrimary(appPort, "unknown", "provider-a")).isEqualTo(404);
            assertThat(score(mapper, appPort).at("/score/runs").asInt()).isEqualTo(98);

            poller.poll();
            assertThat(commentary(mapper, appPort).size()).isEqualTo(1);

            advance(mapper, provider.port(), "newer");
            poller.poll();
            assertThat(score(mapper, appPort).at("/score/runs").asInt()).isEqualTo(100);
            var current = commentary(mapper, appPort);
            assertThat(current.size()).isEqualTo(2);
            assertThat(current.at("/0/ballId").asString()).isEqualTo("b1");
            assertThat(current.at("/0/revision").asInt()).isEqualTo(2);
            assertThat(current.at("/0/text").asString()).contains("confirmed");
            assertThat(current.at("/1/ballId").asString()).isEqualTo("b2");

            advance(mapper, provider.port(), "stale");
            poller.poll();
            assertThat(score(mapper, appPort).at("/score/runs").asInt()).isEqualTo(100);
            assertThat(commentary(mapper, appPort)).isEqualTo(current);
            var rejectionLogs = output.getOut().lines()
                    .filter(line -> line.contains("Provider B poll rejected fact")).toList();
            assertThat(rejectionLogs).hasSize(2).allSatisfy(line -> assertThat(line)
                    .contains("provider_match_id=b-match-1001", "match_id=match-1001", "outcome=stale")
                    .doesNotContain("runs=", "wickets=", "overs=", "text=", "Driven to long-on"));
            assertThat(rejectionLogs.getFirst()).contains("endpoint=score", "incoming=[15, 1]", "stored=[16, 1]");
            assertThat(rejectionLogs.getLast()).contains("endpoint=commentary", "ball_id=b1", "incoming=1", "stored=2");

            advance(mapper, provider.port(), "score-unavailable");
            poller.poll();
            var lastGood = score(mapper, appPort);
            assertThat(lastGood.path("scoreAvailable").booleanValue()).isTrue();
            assertThat(lastGood.at("/score/overs").asString()).isEqualTo("12.5");
            assertThat(commentary(mapper, appPort).at("/2/ballId").asString()).isEqualTo("b3");
            assertThat(jdbc.queryForObject("SELECT count(*) FROM push_receipt", Long.class)).isZero();

            assertThat(selectPrimary(appPort, "match-1001", "provider-a")).isEqualTo(200);
            var push = request(appPort, "/webhooks/provider-a", """
                    {"provider":"provider-a","deliveryId":"a-1","providerMatchId":"a-match-1001",
                     "occurredAt":"2026-10-22T14:03:11Z",
                     "snapshot":{"sequence":1,"revision":1,"status":"live","innings":1,
                                 "runs":4,"wickets":0,"overs":"0.4"}}
                    """);
            assertThat(push.getStatusCode().value()).isEqualTo(200);
            advance(mapper, provider.port(), "recovered");
            poller.poll();
            assertThat(jdbc.queryForObject("SELECT sequence FROM score WHERE provider = 'provider-b'", Long.class))
                    .isEqualTo(17L);
            assertThat(score(mapper, appPort).at("/score/runs").asInt()).isEqualTo(4);
            assertThat(commentary(mapper, appPort).size()).isZero();
        }
    }

    @Test
    void badScoreResponsesPreservePublicStateUntilAValidRevisionArrives(CapturedOutput output) throws Exception {
        var server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        var scoreCalls = new AtomicInteger();
        var ballRevision = new AtomicInteger();
        var scoreOverride = new AtomicReference<String>();
        var commentaryOverride = new AtomicReference<String>();
        var timeoutCycleFinished = new CountDownLatch(1);
        String original = """
                {"provider":"provider-b","providerMatchId":"b-match-1001","snapshot":{
                "sequence":15,"revision":1,"status":"live","innings":1,"runs":98,"wickets":2,"overs":"12.4","asOf":null}}
                """;
        String corrected = original.replace("\"revision\":1", "\"revision\":2").replace("\"runs\":98", "\"runs\":96");
        String path = "/feed/provider/matches/b-match-1001";
        server.createContext(path + "/score", exchange -> {
            int call = scoreCalls.incrementAndGet();
            var override = scoreOverride.get();
            if (override != null) {
                respond(exchange, override);
                return;
            }
            if (call == 2 || call == 3) {
                // Send headers and part of a valid correction. Only the client's deadline
                // can let it reach the commentary endpoint while the score body is pending.
                var bytes = corrected.strip().getBytes(StandardCharsets.UTF_8);
                try (exchange) {
                    exchange.sendResponseHeaders(200, bytes.length);
                    var out = exchange.getResponseBody();
                    out.write(bytes, 0, bytes.length - 1);
                    out.flush();
                    timeoutCycleFinished.await(10, TimeUnit.SECONDS);
                    out.write(bytes[bytes.length - 1]);
                } catch (InterruptedException interrupted) {
                    Thread.currentThread().interrupt();
                }
                return;
            }
            if (call == 7 || call == 8) {
                try (exchange) {
                    exchange.sendResponseHeaders(call == 7 ? 401 : 503, -1);
                }
                return;
            }
            respond(exchange, switch (call) {
                case 4 -> "{";
                case 5 -> corrected.replace("provider-b", "provider-a");
                case 6 -> corrected.replace("b-match-1001", "wrong-match");
                case 9 -> corrected;
                case 11 -> corrected.replace("\"runs\":96", "\"runs\":97");
                default -> original;
            });
        });
        server.createContext(path + "/commentary", exchange -> {
            int revision = ballRevision.incrementAndGet();
            if (revision == 2) timeoutCycleFinished.countDown();
            var override = commentaryOverride.get();
            respond(exchange, override != null ? override : """
                    {"provider":"provider-b","providerMatchId":"b-match-1001","items":[{
                    "ballId":"b1","sequence":1,"revision":%d,"innings":1,"over":12,"ball":4,"text":"call %d","occurredAt":null}]}
                    """.formatted(revision, revision));
        });

        try (var handlers = Executors.newVirtualThreadPerTaskExecutor()) {
            server.setExecutor(handlers);
            server.start();
            try (var postgres = new TestSchema();
                 var app = (ServletWebServerApplicationContext) postgres.application("assignment").run(
                         "--server.port=0", "--provider-b.poll.fixed-delay=1h",
                         "--provider-b.poll.request-timeout=1s",
                         "--provider-b.poll.base-url=http://127.0.0.1:" + server.getAddress().getPort() + "/feed")) {
                var poller = app.getBean(ProviderBPoller.class);
                var mapper = app.getBean(ObjectMapper.class);
                int port = app.getWebServer().getPort();
                assertThat(selectPrimary(port, "match-1001", "provider-b")).isEqualTo(200);
                poller.poll();
                var lastGood = score(mapper, port);
                assertThat(lastGood.at("/score/runs").asInt()).isEqualTo(98);
                poller.poll();
                assertThat(scoreCalls.get()).as("one retry for a stalled body").isEqualTo(3);
                assertThat(score(mapper, port)).isEqualTo(lastGood);
                assertThat(commentary(mapper, port).at("/0/revision").asInt()).isEqualTo(2);

                int cycle = 2;
                for (String failure : List.of("malformed JSON", "wrong provider", "wrong match", "HTTP 401")) {
                    cycle++;
                    poller.poll();
                    assertThat(scoreCalls.get()).as(failure).isEqualTo(cycle + 1);
                    assertThat(score(mapper, port)).as(failure).isEqualTo(lastGood);
                    assertThat(commentary(mapper, port).at("/0/revision").asInt()).as(failure).isEqualTo(cycle);
                }
                poller.poll(); // A 503 is followed by a same-sequence correction on retry.
                assertThat(scoreCalls.get()).as("503 recovered in the same cycle").isEqualTo(9);
                var repaired = score(mapper, port);
                assertThat(repaired.at("/score/runs").asInt()).isEqualTo(96);
                poller.poll(); // Same sequence, old revision cannot undo the correction.
                assertThat(score(mapper, port)).isEqualTo(repaired);
                poller.poll(); // Same tuple, different runs is a provider conflict.
                assertThat(score(mapper, port)).isEqualTo(repaired);
                assertThat(scoreCalls.get()).isEqualTo(11);
                var conflicts = output.getOut().lines().filter(line -> line.contains("Provider B poll rejected fact")
                        && line.contains("outcome=equal_version_conflict")).toList();
                assertThat(conflicts).singleElement().satisfies(line -> assertThat(line)
                        .contains("endpoint=score", "incoming=[15, 2]", "stored=[15, 2]")
                        .doesNotContain("runs=", "wickets=", "overs="));

                for (String invalid : List.of("null", corrected.replace("\"provider-b\"", "null"),
                        corrected.replace("\"b-match-1001\"", "null"), """
                        {"provider":"provider-b","providerMatchId":"b-match-1001","snapshot":null}
                        """, corrected.replace("\"revision\":2", "\"revision\":3").replace("\"runs\":96", "\"runs\":null"))) {
                    scoreOverride.set(invalid);
                    int before = scoreCalls.get();
                    poller.poll();
                    assertThat(scoreCalls.get()).isEqualTo(before + 1);
                    assertThat(score(mapper, port)).isEqualTo(repaired);
                    assertThat(commentary(mapper, port).at("/0/revision").asInt()).isEqualTo(ballRevision.get());
                }
                scoreOverride.set(null);

                var savedCommentary = commentary(mapper, port);
                for (String invalid : List.of("""
                        {"provider":"provider-b","providerMatchId":"b-match-1001","items":null}
                        """, """
                        {"provider":"provider-b","providerMatchId":"b-match-1001","items":[
                        {"ballId":"b2","sequence":2,"revision":1,"innings":1,"over":12,"ball":5,"text":"two"},null]}
                        """, """
                        {"provider":"provider-b","providerMatchId":"b-match-1001","items":[
                        {"ballId":"b2","sequence":2,"revision":1,"innings":1,"over":12,"ball":5,"text":"two"},
                        {"ballId":"b3","sequence":3,"revision":1,"innings":1,"over":12,"ball":6,"text":null}]}
                        """)) {
                    commentaryOverride.set(invalid);
                    int before = ballRevision.get();
                    poller.poll();
                    assertThat(ballRevision.get()).isEqualTo(before + 1);
                    assertThat(commentary(mapper, port)).isEqualTo(savedCommentary);
                }
            } finally {
                timeoutCycleFinished.countDown();
                server.stop(0);
            }
        }
    }

    private static void respond(HttpExchange exchange, String body) throws IOException {
        var bytes = body.getBytes(StandardCharsets.UTF_8);
        try (exchange) {
            exchange.getResponseHeaders().set("Content-Type", "application/json");
            exchange.sendResponseHeaders(200, bytes.length);
            exchange.getResponseBody().write(bytes);
        }
    }

    private int selectPrimary(int port, String matchId, String provider) {
        return http.put().uri("http://127.0.0.1:" + port + "/matches/{id}/primary-provider", matchId)
                .contentType(MediaType.APPLICATION_JSON).body(java.util.Map.of("primaryProvider", provider))
                .exchange((request, response) -> response.getStatusCode().value());
    }

    private JsonNode score(ObjectMapper mapper, int port) throws Exception {
        return json(mapper, request(port, "/matches/match-1001/score", null));
    }

    private JsonNode commentary(ObjectMapper mapper, int port) throws Exception {
        return json(mapper, request(port, "/matches/match-1001/commentary", null)).path("items");
    }

    private void advance(ObjectMapper mapper, int port, String stage) throws Exception {
        assertThat(json(mapper, request(port, "/scenario/advance", "")).path("stage").asString()).isEqualTo(stage);
    }

    private JsonNode json(ObjectMapper mapper, ResponseEntity<String> response) throws Exception {
        assertThat(response.getStatusCode().value()).isEqualTo(200);
        return mapper.readTree(response.getBody());
    }

    private ResponseEntity<String> request(int port, String path, String body) throws Exception {
        var uri = URI.create("http://127.0.0.1:" + port + path);
        if (body == null) {
            return http.get().uri(uri).retrieve().toEntity(String.class);
        }
        return http.post().uri(uri).contentType(MediaType.APPLICATION_JSON).body(body)
                .retrieve().toEntity(String.class);
    }
}
