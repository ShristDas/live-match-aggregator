package com.fancode.aggregator.provider.b;

import com.fancode.aggregator.ingestion.api.MatchIngestion;
import com.fancode.aggregator.util.JsonCodec;
import com.fancode.aggregator.util.RetryingHttpGet;
import com.fancode.aggregator.util.RestClients;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.scheduling.annotation.EnableScheduling;
import org.springframework.validation.annotation.Validated;
import org.springframework.web.client.RestClient;

import java.net.URI;
import java.time.Duration;

@Configuration(proxyBeanMethods = false)
@ConditionalOnProperty(prefix = "provider-b.poll", name = "base-url")
@EnableConfigurationProperties(ProviderBPollConfiguration.Properties.class)
@EnableScheduling
class ProviderBPollConfiguration {
    @Bean
    RetryingHttpGet providerBHttpGet(RestClient.Builder builder, Properties properties) {
        var timeout = properties.requestTimeout();
        return new RetryingHttpGet(RestClients.withTimeouts(builder, timeout, timeout)
                .baseUrl(properties.baseUrl())
                .defaultHeader(HttpHeaders.ACCEPT, MediaType.APPLICATION_JSON_VALUE)
                .build());
    }

    @Bean
    ProviderBClient providerBClient(RetryingHttpGet providerBHttpGet, JsonCodec json) {
        return new ProviderBClient(providerBHttpGet, json);
    }

    @Bean
    ProviderBPoller providerBPoller(ProviderBClient client, MatchIngestion ingestion, Properties properties) {
        return new ProviderBPoller(client, ingestion, properties.matchId());
    }

    @ConfigurationProperties("provider-b.poll")
    @Validated
    record Properties(@NotNull URI baseUrl, @NotBlank String matchId, @NotNull Duration requestTimeout) {
        Properties {
            if (baseUrl != null && (baseUrl.getHost() == null || baseUrl.getUserInfo() != null
                    || baseUrl.getQuery() != null || baseUrl.getFragment() != null
                    || !("http".equalsIgnoreCase(baseUrl.getScheme()) || "https".equalsIgnoreCase(baseUrl.getScheme())))) {
                throw new IllegalArgumentException("Provider B base URL must be an HTTP(S) URL without credentials, query, or fragment");
            }
            if (requestTimeout != null && requestTimeout.compareTo(Duration.ofMillis(1)) < 0) {
                throw new IllegalArgumentException("Provider B request timeout must be at least 1 ms");
            }
        }
    }
}
