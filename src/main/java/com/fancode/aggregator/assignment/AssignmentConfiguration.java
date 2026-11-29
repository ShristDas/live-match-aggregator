package com.fancode.aggregator.assignment;

import org.springframework.boot.flyway.autoconfigure.FlywayConfigurationCustomizer;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Profile;

/** Adds assignment fixtures only when the assignment profile is explicitly enabled. */
@Configuration(proxyBeanMethods = false)
@Profile("assignment")
public class AssignmentConfiguration {
    @Bean
    FlywayConfigurationCustomizer assignmentMigrations() {
        return configuration -> configuration.locations(
                "classpath:db/migration", "classpath:assignment/db/migration");
    }
}
