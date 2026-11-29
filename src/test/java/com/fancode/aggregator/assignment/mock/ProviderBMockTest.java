package com.fancode.aggregator.assignment.mock;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.web.client.RestClient;

import java.nio.file.Files;
import java.nio.file.Path;

import static org.assertj.core.api.Assertions.assertThat;

class ProviderBMockTest {
    @Test
    void playsCustomStagesAndServesTheirExactResponseBodies(@TempDir Path fixtures) throws Exception {
        Files.writeString(fixtures.resolve("scenarios.properties"),
                "custom=0:paused, 0:back\npaused.score-status=503\n");
        var paused = Files.createDirectory(fixtures.resolve("paused"));
        var back = Files.createDirectory(fixtures.resolve("back"));
        String error = "{\"error\": \"maintenance\"}\n";
        String score = Files.readString(Path.of("src/main/resources/fixtures/provider-b/recovered/score.json"))
                .replace("\"runs\": 100", "\"runs\": 111");
        String commentary = Files.readString(Path.of("src/main/resources/fixtures/provider-b/initial/commentary.json"));
        Files.writeString(paused.resolve("score.json"), error);
        Files.writeString(paused.resolve("commentary.json"), commentary);
        Files.writeString(back.resolve("score.json"), score);
        Files.writeString(back.resolve("commentary.json"), commentary);

        try (var mock = new ProviderBMock("127.0.0.1", 0, "custom", fixtures)) {
            var http = RestClient.create("http://127.0.0.1:" + mock.port());
            String match = "/provider/matches/b-match-1001";
            var failure = http.get().uri(match + "/score").retrieve()
                    .onStatus(status -> status.value() == 503, (request, response) -> {}).toEntity(String.class);
            assertThat(failure.getStatusCode().value()).isEqualTo(503);
            assertThat(failure.getBody()).isEqualTo(error);
            assertThat(http.get().uri(match + "/commentary").retrieve().body(String.class)).isEqualTo(commentary);

            mock.playTimeline(false);
            assertThat(http.get().uri("/scenario").retrieve().body(String.class)).contains("\"back\"");
            assertThat(http.get().uri(match + "/score").retrieve().body(String.class)).isEqualTo(score);
        }
    }
}
