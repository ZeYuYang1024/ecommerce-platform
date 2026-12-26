package com.ecommerce.common.outbox;

import tools.jackson.core.exc.StreamConstraintsException;
import tools.jackson.core.exc.StreamReadException;
import tools.jackson.databind.exc.MismatchedInputException;
import tools.jackson.databind.json.JsonMapper;

final class JacksonOutboxPayloadReader implements OutboxPayloadReader {

    private final JsonMapper mapper;

    JacksonOutboxPayloadReader(JsonMapper mapper) {
        this.mapper = mapper;
    }

    @Override
    public Object read(String json, Class<?> payloadType) {
        if (json == null || json.isBlank() || "null".equals(json.strip())) {
            throw new InvalidOutboxPayloadException(payloadType.getName(), null);
        }
        try {
            Object payload = mapper.readValue(json, payloadType);
            if (payload == null) {
                throw new InvalidOutboxPayloadException(payloadType.getName(), null);
            }
            return payload;
        } catch (StreamReadException
                | StreamConstraintsException
                | MismatchedInputException failure) {
            throw new InvalidOutboxPayloadException(payloadType.getName(), failure);
        }
    }
}
