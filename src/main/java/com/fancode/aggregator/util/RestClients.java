package com.fancode.aggregator.util;

import org.springframework.boot.http.client.ClientHttpRequestFactoryBuilder;
import org.springframework.boot.http.client.HttpClientSettings;
import org.springframework.boot.http.client.HttpRedirects;
import org.springframework.web.client.RestClient;

import java.time.Duration;

public final class RestClients {
    private RestClients() {}

    public static RestClient.Builder withTimeouts(RestClient.Builder builder, Duration connect, Duration read) {
        var settings = HttpClientSettings.defaults().withTimeouts(connect, read)
                .withRedirects(HttpRedirects.DONT_FOLLOW);
        return builder.requestFactory(ClientHttpRequestFactoryBuilder.jdk().build(settings));
    }
}
