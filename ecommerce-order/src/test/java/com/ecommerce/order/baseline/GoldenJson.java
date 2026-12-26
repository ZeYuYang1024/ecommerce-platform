package com.ecommerce.order.baseline;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

final class GoldenJson {
    private static final String ROOT = "/order-phase1/";
    private static final JsonMapper MAPPER = JsonMapper.builder().build();
    private static final Set<String> IDS =
            Set.of("id", "orderId", "orderItemId", "afterSaleId", "transactionId");
    private static final Set<String> TIMES =
            Set.of(
                    "createdAt",
                    "updatedAt",
                    "paymentExpiresAt",
                    "nextRetryAt",
                    "oldestRetryableCreatedAt");
    private static final DateTimeFormatter TIMESTAMP =
            DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss");

    private final Map<String, String> fixtureIds = new HashMap<>();

    void reset() {
        fixtureIds.clear();
    }

    static List<String> lines(String resource) throws IOException {
        return load(resource).lines().toList();
    }

    private static String load(String resource) throws IOException {
        try (var stream = GoldenJson.class.getResourceAsStream(ROOT + resource)) {
            assertNotNull(stream, "Missing frozen Phase 0 resource " + resource);
            return new String(stream.readAllBytes(), StandardCharsets.UTF_8);
        }
    }

    JsonNode read(String resource) {
        try {
            return parse(load(resource + ".json"));
        } catch (IOException failure) {
            throw new AssertionError(resource, failure);
        }
    }

    JsonNode parse(String json) {
        return MAPPER.readTree(json);
    }

    void assertMatch(String resource, String actual) {
        assertMatch(read(resource), parse(actual), resource);
    }

    void assertMatch(JsonNode expected, JsonNode actual, String source) {
        compare(expected, actual, source, "", true);
    }

    void assertExact(JsonNode expected, JsonNode actual, String source) {
        compare(expected, actual, source, "", false);
    }

    private void compare(
            JsonNode expected, JsonNode actual, String path, String field, boolean normalize) {
        assertNotNull(actual, path + " (missing)");
        assertEquals(expected.getNodeType(), actual.getNodeType(), path);
        if (expected.isObject()) {
            assertEquals(expected.size(), actual.size(), path + " field count");
            expected.properties()
                    .forEach(
                            entry ->
                                    compare(
                                            entry.getValue(),
                                            actual.get(entry.getKey()),
                                            path + "." + entry.getKey(),
                                            entry.getKey(),
                                            normalize));
        } else if (expected.isArray()) {
            assertEquals(expected.size(), actual.size(), path);
            for (int index = 0; index < expected.size(); index++) {
                compare(
                        expected.get(index),
                        actual.get(index),
                        path + "[" + index + "]",
                        field,
                        normalize);
            }
        } else if (expected.isNumber()) {
            assertEquals(
                    expected.isIntegralNumber(),
                    actual.isIntegralNumber(),
                    path + " numeric representation");
            assertEquals(0, expected.decimalValue().compareTo(actual.decimalValue()), path);
        } else if (normalize
                && expected.isString()
                && TIMES.contains(field)
                && expected.asText().startsWith("2026-12-25 ")) {
            // Generated timestamps in the captured run. Fixed fixture timestamps remain exact.
            var timestamp = LocalDateTime.parse(actual.asText(), TIMESTAMP);
            assertEquals(actual.asText(), timestamp.format(TIMESTAMP), path);
        } else if (normalize
                && expected.isString()
                && IDS.contains(field)
                && expected.asText().matches("[1-9][0-9]{18}")) {
            assertTrue(actual.asText().matches("[1-9][0-9]{18}"), path + " snowflake ID");
            // Keep identity across responses and nested references within each scenario.
            assertEquals(
                    actual.asText(),
                    fixtureIds.computeIfAbsent(
                            expected.asText(),
                            key -> {
                                assertTrue(
                                        !fixtureIds.containsValue(actual.asText()),
                                        path + " ID reused");
                                return actual.asText();
                            }),
                    path + " identity");
        } else {
            assertEquals(expected, actual, path);
        }
    }
}
