package com.fancode.aggregator.assignment.mock;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Properties;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Supplier;

/** Standalone assignment fixture, runnable with the JDK source-file launcher. */
public final class ProviderBMock implements AutoCloseable {
    private static final String MATCH_PATH = "/provider/matches/b-match-1001";
    private static final Path FIXTURES = Path.of("src/main/resources/fixtures/provider-b");
    private final List<Stage> timeline;
    private final HttpServer server;
    private final AtomicInteger stage = new AtomicInteger();

    public ProviderBMock(int port) throws IOException {
        this(port, "full-timeline");
    }

    ProviderBMock(int port, String scenario) throws IOException {
        this(bindHost(), port, scenario, FIXTURES);
    }

    ProviderBMock(String host, int port, String scenario, Path fixtures) throws IOException {
        timeline = readScenario(fixtures, scenario);
        server = HttpServer.create(new InetSocketAddress(host, port), 0);
        server.createContext(MATCH_PATH + "/score", exchange ->
                respond(exchange, "GET", MATCH_PATH + "/score", () -> currentStage().score().observe()));
        server.createContext(MATCH_PATH + "/commentary", exchange ->
                respond(exchange, "GET", MATCH_PATH + "/commentary", () -> currentStage().commentary().observe()));
        server.createContext("/scenario", exchange -> respond(exchange, "GET", "/scenario", () -> scenario(currentStage())));
        server.createContext("/scenario/advance", exchange ->
                respond(exchange, "POST", "/scenario/advance", () -> scenario(advance())));
        server.start();
    }

    public static void main(String[] args) throws IOException, InterruptedException {
        var arguments = new ArrayList<>(List.of(args));
        boolean manual = arguments.remove("--manual");
        int port = 8082;
        if (!arguments.isEmpty() && arguments.getFirst().matches("[0-9]+")) {
            port = Integer.parseInt(arguments.removeFirst());
        }
        if (arguments.size() > 1) {
            throw new IllegalArgumentException("Usage: ProviderBMock [port] [scenario-name] [--manual]");
        }
        boolean timed = !manual && !arguments.isEmpty();
        String scenario = arguments.isEmpty() ? "full-timeline" : arguments.getFirst();
        var host = bindHost();
        // The HTTP server continues serving the last stage until the process stops.
        var mock = new ProviderBMock(host, port, scenario, FIXTURES);
        Runtime.getRuntime().addShutdownHook(new Thread(mock::close));
        System.out.printf("Provider B listening on http://%s:%d (%s, %s)%n",
                host, mock.port(), scenario, timed ? "timed" : "manual");
        if (timed) mock.playTimeline(false);
    }

    private static String bindHost() {
        return System.getenv().getOrDefault("PROVIDER_B_BIND_HOST", "127.0.0.1");
    }

    public int port() {
        return server.getAddress().getPort();
    }

    @Override
    public void close() {
        server.stop(0);
    }

    private Stage currentStage() {
        return timeline.get(stage.get());
    }

    private Stage advance() {
        int next = stage.updateAndGet(index -> Math.min(index + 1, timeline.size() - 1));
        return timeline.get(next);
    }

    void playTimeline(boolean waitForPolls) throws InterruptedException {
        while (true) {
            int index = stage.get();
            var current = timeline.get(index);
            System.out.println("Provider B: " + current.name());
            Thread.sleep(current.holdMs());
            if (waitForPolls && (!current.score().read().await(30, TimeUnit.SECONDS)
                    || !current.commentary().read().await(30, TimeUnit.SECONDS))) {
                throw new IllegalStateException("Provider B did not receive both polls for " + current.name()
                        + ". Check that the aggregator is running and verify its poll URL and interval.");
            }
            if (index == timeline.size() - 1) return;
            stage.compareAndSet(index, index + 1);
        }
    }

    private static void respond(HttpExchange exchange, String method, String path,
                                Supplier<Response> action) throws IOException {
        try (exchange) {
            Response response;
            if (!path.equals(exchange.getRequestURI().getPath())) {
                response = new Response(404, "{\"error\":\"unknown route\"}");
            } else if (!method.equals(exchange.getRequestMethod())) {
                exchange.getResponseHeaders().set("Allow", method);
                response = new Response(405, "{\"error\":\"method not allowed\"}");
            } else {
                response = action.get();
            }
            var bytes = response.body().getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().set("Content-Type", "application/json");
            exchange.sendResponseHeaders(response.status(), bytes.length);
            exchange.getResponseBody().write(bytes);
        }
    }

    private static Response scenario(Stage stage) {
        return new Response(200, "{\"stage\":\"" + stage.name() + "\"}");
    }

    private static List<Stage> readScenario(Path fixtures, String name) throws IOException {
        var catalog = new Properties();
        try (var reader = Files.newBufferedReader(fixtures.resolve("scenarios.properties"))) {
            catalog.load(reader);
        }
        String steps = catalog.getProperty(name);
        if (steps == null) throw new IllegalArgumentException("Unknown Provider B scenario: " + name);
        var stages = new ArrayList<Stage>();
        for (String step : steps.split(",", -1)) {
            String[] parts = step.trim().split(":", 2);
            if (parts.length != 2 || !parts[1].trim().matches("[A-Za-z0-9_-]+")) {
                throw new IllegalArgumentException("Expected milliseconds:stage-name in " + name + ": " + step);
            }
            long holdMs = Long.parseLong(parts[0].trim());
            if (holdMs < 0) throw new IllegalArgumentException("Negative stage duration: " + step);
            String stage = parts[1].trim();
            stages.add(new Stage(stage, holdMs, loadEndpoint(fixtures, catalog, stage, "score"),
                    loadEndpoint(fixtures, catalog, stage, "commentary")));
        }
        return List.copyOf(stages);
    }

    private static Endpoint loadEndpoint(Path fixtures, Properties catalog, String stage, String endpoint) throws IOException {
        String key = stage + "." + endpoint + "-status";
        int status = Integer.parseInt(catalog.getProperty(key, "200").trim());
        if (status < 200 || status > 599) throw new IllegalArgumentException("Invalid HTTP status for " + key);
        String body = Files.readString(fixtures.resolve(stage).resolve(endpoint + ".json"));
        return new Endpoint(new Response(status, body), new CountDownLatch(1));
    }

    private record Stage(String name, long holdMs, Endpoint score, Endpoint commentary) {}

    private record Endpoint(Response response, CountDownLatch read) {
        Response observe() {
            read.countDown();
            return response;
        }
    }

    private record Response(int status, String body) {}
}
