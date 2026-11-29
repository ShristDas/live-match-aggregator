package com.fancode.aggregator.assignment.mock;

import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import tools.jackson.databind.ObjectMapper;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.StringReader;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class ProviderAMockTest {
    @TempDir Path temporary;

    @Test
    void sendsSelectedFileUnchanged(@TempDir Path directory) throws Exception {
        var file = directory.resolve("custom delivery.json");
        String body = Files.readString(Path.of("src/main/resources/fixtures/provider-a/d2.json"))
                .replace("\"d2\"", "\"custom-id\"");
        Files.writeString(file, body);
        try (var webhook = new Webhook(200)) {
            ProviderAMock.main(new String[]{webhook.url(), file.toString()});
            assertThat(webhook.bodies).containsExactly(body);
        }
    }

    @Test
    void missingPathFailsBeforeSending() throws Exception {
        try (var webhook = new Webhook(200)) {
            assertThatThrownBy(() -> ProviderAMock.main(new String[]{webhook.url()}))
                    .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("<delivery.json>");
            assertThat(webhook.bodies).isEmpty();
        }
    }

    @Test
    void reportsFailureWithoutRetrying() throws Exception {
        for (int status : List.of(400, 409, 429, 503)) {
            try (var webhook = new Webhook(status, 200)) {
                assertThatThrownBy(() -> ProviderAMock.main(new String[]{webhook.url(),
                        "src/main/resources/fixtures/provider-a/d1.json"}))
                        .isInstanceOf(IOException.class).hasMessageContaining("Undelivered d1")
                        .hasMessageContaining("HTTP " + status);
                assertThat(webhook.bodies).hasSize(1);
            }
        }
    }

    @Test
    void timedPlaybackPreservesDelaysPayloadsOrderAndDuplicate() throws Exception {
        var delays = new ArrayList<Long>();
        try (var webhook = new Webhook(200)) {
            ProviderAMock.run(new String[]{webhook.url(), "full-timeline"},
                    input(""), delays::add);
            var mapper = new ObjectMapper();
            var expectedFiles = List.of("d1.json", "d2.json", "d2.json", "d4.json", "d3.json", "d5.json");
            assertThat(delays).containsExactly(0L, 5000L, 3000L, 5000L, 8000L, 5000L);
            assertThat(webhook.bodies).hasSize(6);
            for (int i = 0; i < webhook.bodies.size(); i++) {
                String expected = Files.readString(Path.of("src/main/resources/fixtures/provider-a", expectedFiles.get(i)));
                assertThat(webhook.bodies.get(i)).isEqualTo(expected);
                assertThat(mapper.readTree(expected).has("delayMs")).isFalse();
            }
            assertThat(webhook.bodies.get(1)).isEqualTo(webhook.bodies.get(2));
        }
    }

    @Test
    void manualModeReadsBeforeEachSendIgnoresDelaysAndStopsOnEof() throws Exception {
        try (var webhook = new Webhook(200)) {
            // Each read checks that the next event has not already been sent.
            var input = new BufferedReader(new StringReader("")) {
                private int reads;
                @Override public String readLine() {
                    assertThat(webhook.bodies).hasSize(reads);
                    return reads++ < 2 ? "" : null;
                }
            };
            ProviderAMock.run(new String[]{webhook.url(), "full-timeline", "--manual"},
                    input, ignored -> { throw new AssertionError("Manual mode must not sleep"); });
            assertThat(webhook.bodies).hasSize(2);
        }
    }

    @Test
    void closedInputDoesNotSendEvenTheFirstEvent() throws Exception {
        try (var webhook = new Webhook(200)) {
            ProviderAMock.run(new String[]{webhook.url(), "ordered", "--manual"},
                    input(""), ignored -> {});
            assertThat(webhook.bodies).isEmpty();
        }
    }

    @Test
    void rejectsInvalidLaterStepsBeforeSendingAnyEvent() throws Exception {
        Files.writeString(temporary.resolve("first.json"), "{\"deliveryId\":\"first\"}");
        for (String badDelay : List.of("-1", "1.5", "five", "null", "9223372036854775808")) {
            var fixture = temporary.resolve("scenarios.properties");
            Files.writeString(fixture, "invalid=0:first.json, " + badDelay + ":second.json\n");
            try (var webhook = new Webhook(200)) {
                assertThatThrownBy(() -> ProviderAMock.run(new String[]{webhook.url(), "invalid"},
                        input(""), ignored -> {}, fixture)).isInstanceOf(IllegalArgumentException.class)
                        .hasMessageContaining("Invalid step 2");
                assertThat(webhook.bodies).isEmpty();
            }
        }
    }

    @Test
    void abortsOnHttpFailureWithoutSendingLaterSteps() throws Exception {
        try (var webhook = new Webhook(503)) {
            var delays = new ArrayList<Long>();
            assertThatThrownBy(() -> ProviderAMock.run(
                    new String[]{webhook.url(), "full-timeline"}, input(""), delays::add))
                    .isInstanceOf(IOException.class).hasMessageContaining("Undelivered d1: HTTP 503");
            assertThat(webhook.bodies).hasSize(1);
            assertThat(delays).containsExactly(0L);
        }
    }

    @Test
    void allBundledScenariosArePlayable() throws Exception {
        var expected = java.util.Map.of("ordered", 4, "duplicate", 3, "out-of-order", 4,
                "delayed-snapshot", 2, "commentary-correction", 3, "full-timeline", 6);
        for (var scenario : expected.entrySet()) {
            try (var webhook = new Webhook(200)) {
                ProviderAMock.run(new String[]{webhook.url(), scenario.getKey()}, input(""), ignored -> {});
                assertThat(webhook.bodies).hasSize(scenario.getValue());
            }
        }
    }

    private static BufferedReader input(String text) {
        return new BufferedReader(new StringReader(text));
    }

    private static final class Webhook implements AutoCloseable {
        private final HttpServer server;
        private final List<String> bodies = new CopyOnWriteArrayList<>();

        Webhook(int... statuses) throws IOException {
            server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
            server.createContext("/webhook", exchange -> {
                try (exchange) {
                    bodies.add(new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8));
                    int status = statuses[Math.min(bodies.size(), statuses.length) - 1];
                    exchange.sendResponseHeaders(status, -1);
                }
            });
            server.start();
        }

        String url() {
            return "http://127.0.0.1:" + server.getAddress().getPort() + "/webhook";
        }

        public void close() {
            server.stop(0);
        }
    }
}
