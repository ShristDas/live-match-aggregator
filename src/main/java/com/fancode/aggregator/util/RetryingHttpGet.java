package com.fancode.aggregator.util;

import org.springframework.http.ResponseEntity;
import org.springframework.resilience.annotation.Retryable;
import org.springframework.web.client.HttpServerErrorException;
import org.springframework.web.client.RestClient;

import javax.net.ssl.SSLException;
import java.io.IOException;
import java.net.ProtocolException;
import java.net.UnknownHostException;

/** Shared policy for read-only HTTP calls. */
public class RetryingHttpGet {
    private final RestClient client;

    public RetryingHttpGet(RestClient client) {
        this.client = client;
    }

    @Retryable(
            includes = {IOException.class,
                    HttpServerErrorException.BadGateway.class, HttpServerErrorException.ServiceUnavailable.class, HttpServerErrorException.GatewayTimeout.class},
            excludes = {InterruptedException.class, SSLException.class, ProtocolException.class, UnknownHostException.class},
            maxRetries = 1,
            delay = 200)
    public ResponseEntity<byte[]> get(String uriTemplate, Object... variables) {
        return client.get().uri(uriTemplate, variables).retrieve().toEntity(byte[].class);
    }
}
