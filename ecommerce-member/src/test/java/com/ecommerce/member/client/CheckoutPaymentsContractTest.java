package com.ecommerce.member.client;

import com.ecommerce.common.checkout.CheckoutV2.Association;
import com.ecommerce.common.checkout.CheckoutV2.RefundEvidence;
import com.ecommerce.common.checkout.CheckoutV2.RefundPage;
import com.ecommerce.common.checkout.CheckoutV2.RefundType;
import com.ecommerce.common.config.JacksonConfig;
import com.ecommerce.common.result.Result;
import feign.Feign;
import feign.Request;
import feign.Response;
import org.junit.jupiter.api.Test;
import org.springframework.cloud.openfeign.support.SpringMvcContract;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.springframework.core.ParameterizedTypeReference;
import tools.jackson.databind.DeserializationFeature;
import tools.jackson.databind.cfg.JsonNodeFeature;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.math.BigDecimal;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

class CheckoutPaymentsContractTest {
    private static final String TOKEN = "refund-consumer-test-token-0123456789";
    private static final String FIRST_PAGE = readPage("checkout-refund-page-v1.json");
    private static final String LAST_PAGE = readPage("checkout-refund-last-page-v1.json");

    private static String readPage(String filename) {
        var resource = Path.of("ecommerce-payment/src/test/resources/contracts", filename);
        var start = Path.of("").toAbsolutePath();
        for (var dir = start; dir != null; dir = dir.getParent()) {
            var file = dir.resolve(resource);
            if (Files.isRegularFile(file)) {
                try {
                    return Files.readString(file);
                } catch (IOException e) {
                    throw new UncheckedIOException("Cannot read " + file, e);
                }
            }
        }
        throw new AssertionError("Missing " + resource + " searching upwards from " + start);
    }

    @Test
    void globalScanOmitsMissingOrderAndCursor() {
        var page = fetch(null, null, FIRST_PAGE, "limit=100");

        assertThat(page.nextCursor()).isEqualTo("23");
        assertThat(page.items()).containsExactly(new RefundEvidence(
                "P1", "R1", "O1", 17L, new BigDecimal("100.00"), new BigDecimal("12.34"),
                new BigDecimal("42.34"), RefundType.PARTIAL, "SUCCESS", Instant.parse("2026-01-02T03:04:05Z"),
                List.of(new Association("req1", 41L, "manual1", 2, "V2")), "refund confirmed"));
    }

    @Test
    void continuedGlobalScanDecodesFullRefundOnTerminalPage() {
        var page = fetch(null, "23", readPage("checkout-refund-full-terminal-v1.json"), "cursor=23", "limit=100");

        var amount = new BigDecimal("100.00");
        assertThat(page.items()).containsExactly(new RefundEvidence(
                "P2", "R2", "O2", 18L, amount, amount, amount,
                RefundType.FULL, "SUCCESS", Instant.parse("2026-01-03T03:04:05Z"),
                List.of(new Association("O2", null, null, null, "COMPENSATION")),
                "{\"refundNo\":\"R2\",\"orderNo\":\"O2\",\"refundType\":\"FULL\"}"));
        assertThat(page.nextCursor()).isNull();
    }

    @Test
    void continuedOrderScanPreservesAllLinksAndOriginalManualRefund() {
        var page = fetch("A", "2", readPage("checkout-refund-multi-link-v1.json"),
                "orderNo=A", "cursor=2", "limit=100");

        assertThat(page.items()).containsExactly(new RefundEvidence(
                "payA", "R3", "A", 701L,
                new BigDecimal("17.00"), new BigDecimal("10.00"), new BigDecimal("17.00"),
                RefundType.FULL, "SUCCESS", Instant.parse("2026-01-04T03:04:05Z"),
                List.of(new Association("A:third", null, "A:third", null, "MANUAL"),
                        new Association("A", null, null, null, "COMPENSATION"),
                        new Association("9:2", 9L, null, 2, "AFTER_SALE")),
                "{\"refundNo\":\"R3\",\"orderNo\":\"A\",\"refundAmount\":10,"
                        + "\"refundType\":\"FULL\",\"refundStatus\":\"SUCCESS\",\"idempotencyKey\":\"payment-refund:A:R3\","
                        + "\"refundAttempt\":0,\"cumulativeRefundAmount\":17,\"manualRefundKey\":\"A:third\"}"));
        assertThat(page.nextCursor()).isNull();
    }

    @Test
    void globalScanPreservesExplicitZeroCursor() {
        fetch(null, "0", FIRST_PAGE, "cursor=0", "limit=100");
    }

    @Test
    void globalScanPreservesLargeCursorsAcrossPages() {
        var mapper = JsonMapper.builder()
                .enable(DeserializationFeature.USE_BIG_DECIMAL_FOR_FLOATS)
                .disable(JsonNodeFeature.STRIP_TRAILING_BIGDECIMAL_ZEROES)
                .build();
        var root = mapper.readTree(FIRST_PAGE);
        ((ObjectNode) root.required("data")).put("nextCursor", "9007199254740995");
        var response = mapper.writeValueAsString(root);
        var page = fetch(null, "9007199254740993", response, "cursor=9007199254740993", "limit=100");

        assertThat(page.items()).isNotEmpty();
        assertThat(page.nextCursor()).isEqualTo("9007199254740995");

        var lastPage = fetch(null, page.nextCursor(), LAST_PAGE, "cursor=9007199254740995", "limit=100");

        assertThat(lastPage.items()).isEmpty();
        assertThat(lastPage.nextCursor()).isNull();
    }

    @Test
    void firstOrderScanOmitsMissingCursor() {
        fetch("O1", null, FIRST_PAGE, "orderNo=O1", "limit=100");
    }

    @Test
    void continuedOrderScanDecodesEmptyTerminalPage() {
        var page = fetch("O1", "23", LAST_PAGE, "orderNo=O1", "cursor=23", "limit=100");

        assertThat(page.items()).isEmpty();
        assertThat(page.nextCursor()).isNull();
    }

    private static RefundPage fetch(String orderNo, String cursor, String json, String... expectedQuery) {
        try (var context = new AnnotationConfigApplicationContext(JacksonConfig.class)) {
            var mapper = context.getBean(JsonMapper.class);
            var requests = new ArrayList<Request>();
            var client = Feign.builder()
                    .contract(new SpringMvcContract())
                    .client((request, options) -> {
                        requests.add(request);
                        return Response.builder().request(request).status(200).reason("OK")
                                .body(json, StandardCharsets.UTF_8).build();
                    })
                    .decoder((response, type) -> {
                        assertThat(type).isEqualTo(new ParameterizedTypeReference<Result<RefundPage>>() {}.getType());
                        return mapper.readValue(response.body().asInputStream(), mapper.constructType(type));
                    })
                    .target(CheckoutPayments.class, "http://ecommerce-payment");

            var result = client.refunds(orderNo, cursor, 100, TOKEN);

            assertThat(requests).hasSize(1);
            var request = requests.getFirst();
            assertThat(request.httpMethod()).isEqualTo(Request.HttpMethod.GET);
            assertThat(request.headers().get("X-Checkout-Token")).containsExactly(TOKEN);
            var uri = URI.create(request.url());
            assertThat(uri.getRawPath()).isEqualTo("/internal/checkout/v2/refunds");
            assertThat(uri.getRawQuery().split("&", -1)).containsExactlyInAnyOrder(expectedQuery);
            assertThat(result.getCode()).isEqualTo(200);
            assertThat(result.getMessage()).isEqualTo("success");
            assertThat(result.getData()).isNotNull();
            return result.getData();
        }
    }
}
