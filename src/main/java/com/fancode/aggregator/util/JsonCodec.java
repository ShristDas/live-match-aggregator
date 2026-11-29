package com.fancode.aggregator.util;

import org.springframework.stereotype.Component;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.ObjectMapper;

import java.io.IOException;

@Component
public class JsonCodec {
    private final ObjectMapper mapper;

    public JsonCodec(ObjectMapper mapper) {
        this.mapper = mapper;
    }

    public <T> T readRequired(byte[] bytes, Class<T> type) throws IOException {
        if (bytes == null || bytes.length == 0) {
            throw new IOException("Missing JSON value");
        }
        try {
            var value = mapper.readValue(bytes, type);
            if (value == null) {
                throw new IOException("Missing JSON value");
            }
            return value;
        } catch (JacksonException failure) {
            throw new IOException("Invalid JSON", failure);
        }
    }

    public byte[] writeBytes(Object value) throws IOException {
        try {
            return mapper.writeValueAsBytes(value);
        } catch (JacksonException failure) {
            throw new IOException("Could not write JSON", failure);
        }
    }
}
