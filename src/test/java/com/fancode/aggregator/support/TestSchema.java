package com.fancode.aggregator.support;

import com.fancode.aggregator.AggregatorApplication;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.boot.context.event.ApplicationEnvironmentPreparedEvent;
import org.springframework.context.ApplicationListener;
import org.springframework.core.env.MapPropertySource;

import java.sql.DriverManager;
import java.sql.SQLException;
import java.util.Map;
import java.util.UUID;
import java.util.stream.Stream;

/** Keeps test writes in a disposable schema in the application database. */
public final class TestSchema implements AutoCloseable {
    private final String schema = "test_" + UUID.randomUUID().toString().replace("-", "");
    private String url;
    private String username;
    private String password;
    private boolean initialized;

    public SpringApplicationBuilder application(String... profiles) {
        return new SpringApplicationBuilder(AggregatorApplication.class)
                .profiles(Stream.concat(Stream.of(profiles), Stream.of("test")).toArray(String[]::new))
                .listeners((ApplicationListener<ApplicationEnvironmentPreparedEvent>) event -> {
                    var environment = event.getEnvironment();
                    // Keep the pool and migrations inside the owned schema, including on restart.
                    environment.getPropertySources().addFirst(new MapPropertySource("temporaryTestSchema", Map.of(
                            "spring.datasource.hikari.schema", schema,
                            "spring.flyway.default-schema", schema,
                            "spring.flyway.schemas", schema)));
                    if (initialized) return;
                    url = environment.getRequiredProperty("spring.datasource.url");
                    username = environment.getRequiredProperty("spring.datasource.username");
                    password = environment.getRequiredProperty("spring.datasource.password");
                    try (var connection = DriverManager.getConnection(url, username, password);
                         var statement = connection.createStatement()) {
                        statement.execute("CREATE SCHEMA " + schema);
                        initialized = true;
                    } catch (SQLException exception) {
                        throw new IllegalStateException(
                                "Cannot create a temporary test schema. Check the application database connection "
                                        + "and the user's CREATE privilege.", exception);
                    }
                });
    }

    /** Close application contexts first so their pools no longer use this schema. */
    @Override
    public void close() throws SQLException {
        if (!initialized) return;
        try (var connection = DriverManager.getConnection(url, username, password);
             var statement = connection.createStatement()) {
            statement.execute("DROP SCHEMA " + schema + " CASCADE");
            initialized = false;
        }
    }
}
