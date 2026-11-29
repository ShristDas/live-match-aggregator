package com.fancode.aggregator.assignment.mock;

import com.fancode.aggregator.util.RestClients;
import org.springframework.boot.context.config.ConfigDataEnvironmentPostProcessor;
import org.springframework.core.env.StandardEnvironment;
import org.springframework.http.MediaType;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;
import tools.jackson.databind.ObjectMapper;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Properties;

/** Sends a Provider A delivery file or plays a named scenario from the fixture catalog. */
public final class ProviderAMock {
    private static final Duration TIMEOUT = Duration.ofSeconds(5);

    private ProviderAMock() {}

    public static void main(String[] args) throws IOException, InterruptedException {
        run(args, new BufferedReader(new InputStreamReader(System.in, StandardCharsets.UTF_8)), Thread::sleep);
    }

    static void run(String[] args, BufferedReader input, Pause pause) throws IOException, InterruptedException {
        run(args, input, pause, Path.of("src/main/resources/fixtures/provider-a/scenarios.properties"));
    }

    static void run(String[] args, BufferedReader input, Pause pause, Path catalog) throws IOException, InterruptedException {
        var arguments = new ArrayList<>(List.of(args));
        boolean manual = !arguments.isEmpty() && arguments.getLast().equals("--manual");
        if (manual) arguments.removeLast();

        URI override = null;
        if (!arguments.isEmpty() && arguments.getFirst().matches("(?i)https?://.*")) {
            override = URI.create(arguments.removeFirst());
        }
        if (arguments.size() != 1 || arguments.getFirst().isBlank() || arguments.getFirst().startsWith("--")) {
            throw new IllegalArgumentException(
                    "Usage: ProviderAMock [webhook-url] <delivery.json> or <scenario-name> [--manual]");
        }
        URI url = override == null ? configuredWebhook() : override;
        if (url.getHost() == null || !("http".equalsIgnoreCase(url.getScheme())
                || "https".equalsIgnoreCase(url.getScheme()))) {
            throw new IllegalArgumentException("Webhook URL must be an absolute HTTP(S) URL");
        }

        String target = arguments.getFirst();
        Path file = Path.of(target);
        var client = RestClients.withTimeouts(RestClient.builder(), TIMEOUT, TIMEOUT).build();
        if (target.endsWith(".json") || Files.isRegularFile(file)) {
            if (manual) throw new IllegalArgumentException("--manual applies to named scenarios");
            send(client, url, Delivery.read(file));
            return;
        }
        var scenario = readScenario(catalog, target);
        System.out.printf("Scenario: %s (%d steps, %s)%n", scenario.name(), scenario.steps().size(),
                manual ? "manual" : "timed");
        for (int index = 0; index < scenario.steps().size(); index++) {
            var step = scenario.steps().get(index);
            System.out.printf("[%d/%d] %s: %s%n", index + 1, scenario.steps().size(),
                    step.delivery().id(), step.file());
            if (manual) {
                System.out.print("Press Enter to send (Ctrl+C to stop): ");
                System.out.flush();
                if (input.readLine() == null) {
                    System.out.println("Input closed; remaining events were not sent.");
                    return;
                }
            } else {
                System.out.printf("Waiting %d ms%n", step.delayMs());
                pause.sleep(step.delayMs());
            }
            send(client, url, step.delivery());
        }
    }

    private static Scenario readScenario(Path path, String name) throws IOException {
        var properties = new Properties();
        try (var reader = Files.newBufferedReader(path, StandardCharsets.UTF_8)) {
            properties.load(reader);
        }
        String timeline = properties.getProperty(name);
        if (timeline == null) {
            throw new IllegalArgumentException("Unknown scenario '" + name + "'. Available: "
                    + String.join(", ", properties.stringPropertyNames().stream().sorted().toList()));
        }
        var steps = new ArrayList<Step>();
        for (String entry : timeline.split(",", -1)) {
            String[] parts = entry.trim().split(":", 2);
            long delay;
            try {
                delay = Long.parseLong(parts[0].trim());
                if (delay < 0 || parts.length != 2 || parts[1].isBlank()) {
                    throw new NumberFormatException();
                }
            } catch (NumberFormatException exception) {
                throw new IllegalArgumentException("Invalid step " + (steps.size() + 1)
                        + ": expected nonnegative delay in milliseconds:filename.json", exception);
            }
            var file = path.toAbsolutePath().getParent().resolve(parts[1].trim());
            steps.add(new Step(delay, parts[1].trim(), Delivery.read(file)));
        }
        return new Scenario(name, List.copyOf(steps));
    }

    private static URI configuredWebhook() {
        var environment = new StandardEnvironment();
        environment.addActiveProfile("assignment");
        ConfigDataEnvironmentPostProcessor.applyTo(environment);
        return environment.getRequiredProperty("provider-a.webhook-url", URI.class);
    }

    private static void send(RestClient client, URI url, Delivery delivery) throws IOException {
        int status;
        try {
            status = client.post()
                    .uri(url)
                    .contentType(MediaType.APPLICATION_JSON)
                    .body(delivery.body())
                    .exchange((request, response) -> response.getStatusCode().value());
        } catch (RestClientException exception) {
            throw new IOException("Undelivered " + delivery.id() + ": " + exception.getMessage(), exception);
        }
        if (status != 200) {
            throw new IOException("Undelivered " + delivery.id() + ": HTTP " + status);
        }
        System.out.printf("%s acknowledged%n", delivery.id());
    }

    private record Delivery(String id, String body) {
        private static final ObjectMapper MAPPER = new ObjectMapper();

        static Delivery read(Path file) throws IOException {
            String body = Files.readString(file);
            var event = MAPPER.readTree(body);
            if (event == null || !event.isObject() || !event.path("deliveryId").isString()
                    || event.path("deliveryId").asString().isBlank()) {
                throw new IllegalArgumentException("Expected a provider event with a deliveryId in " + file);
            }
            return new Delivery(event.path("deliveryId").asString(), body);
        }
    }
    @FunctionalInterface
    interface Pause {
        void sleep(long milliseconds) throws InterruptedException;
    }

    private record Scenario(String name, List<Step> steps) {}
    private record Step(long delayMs, String file, Delivery delivery) {}
}
