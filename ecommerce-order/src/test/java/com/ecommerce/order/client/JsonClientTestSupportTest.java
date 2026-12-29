package com.ecommerce.order.client;

import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static com.ecommerce.order.client.JsonClientTestSupport.assertJsonContentType;
import static org.junit.jupiter.api.Assertions.assertThrows;

class JsonClientTestSupportTest {
    @Test
    void acceptsMixedCaseAndParameters() {
        assertJsonContentType(Map.of("cOnTeNt-TyPe", List.of("Application/JSON; charset=UTF-8")));
    }

    @Test
    void rejectsMissingContentType() {
        assertThrows(AssertionError.class, () -> assertJsonContentType(Map.of()));
    }

    @Test
    void rejectsDuplicateValuesAcrossHeaderNames() {
        var headers = Map.of("Content-Type", List.of("application/json"),
                "content-type", List.of("application/json"));
        assertThrows(AssertionError.class, () -> assertJsonContentType(headers));
    }

    @Test
    void rejectsWrongType() {
        assertThrows(AssertionError.class, () ->
                assertJsonContentType(Map.of("Content-Type", List.of("text/plain"))));
    }

    @Test
    void rejectsWildcard() {
        assertThrows(AssertionError.class, () ->
                assertJsonContentType(Map.of("Content-Type", List.of("application/*"))));
    }
}
