package com.ecommerce.order.client;

import com.ecommerce.common.config.JacksonConfig;
import com.ecommerce.common.result.Result;
import com.ecommerce.order.client.dto.FulfillmentSummaryVO;
import org.junit.jupiter.api.Test;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;

import java.nio.file.Files;
import java.nio.file.Path;
import java.lang.reflect.ParameterizedType;
import java.time.LocalDateTime;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

class FulfillmentSummaryConsumerTest {

    @Test
    void readsPublishedResponseAndAcceptsAdditionalFields() throws Exception {
        var method = LogisticsClient.class.getMethod("getFulfillmentSummary", List.class);
        var body = method.getParameters()[0];
        assertThat(body.isAnnotationPresent(RequestBody.class)).isTrue();
        assertThat(body.getParameterizedType()).isInstanceOfSatisfying(ParameterizedType.class, type -> {
            assertThat(type.getRawType()).isEqualTo(List.class);
            assertThat(type.getActualTypeArguments()).containsExactly(Long.class);
        });
        assertThat(method.getAnnotation(PostMapping.class).value())
                .containsExactly("/api/v1/internal/logistics/fulfillment-summary");

        var sample = Path.of(System.getProperty("basedir", "."), "..", "ecommerce-logistics",
                "src/test/resources/contracts/fulfillment-summary-v1.json");
        try (var context = new AnnotationConfigApplicationContext(JacksonConfig.class)) {
            var mapper = context.getBean(JsonMapper.class);
            var type = mapper.constructType(method.getGenericReturnType());
            var json = Files.readAllBytes(sample);
            assertResponse(mapper.readValue(json, type));

            var extended = (ObjectNode) mapper.readTree(json);
            extended.put("requestId", "trace-08");
            ((ObjectNode) extended.get("data").get(0)).put("carrierName", "快递");
            assertResponse(mapper.readValue(mapper.writeValueAsBytes(extended), type));
        }
    }

    private void assertResponse(Result<List<FulfillmentSummaryVO>> response) {
        assertThat(response.getCode()).isEqualTo(200);
        assertThat(response.getMessage()).isEqualTo("success");
        assertThat(response.getData()).hasSize(2);

        var dispatched = response.getData().getFirst();
        assertThat(dispatched.getOrderId()).isEqualTo(9007199254740993L);
        assertThat(dispatched.getFulfillmentStatus()).isEqualTo("DISPATCHED");
        assertThat(dispatched.getFulfillmentStatusText()).isEqualTo("已发货");
        assertThat(dispatched.getLatestTraceDesc()).isEqualTo("正在派送");
        assertThat(dispatched.getLatestTraceTime()).isEqualTo(LocalDateTime.of(2026, 12, 26, 14, 5, 9));
        assertThat(dispatched.getShippingCount()).isEqualTo(3);
        assertThat(dispatched.getDeliveredCount()).isEqualTo(1);

        var waiting = response.getData().getLast();
        assertThat(waiting.getOrderId()).isEqualTo(9007199254740995L);
        assertThat(waiting.getFulfillmentStatus()).isEqualTo("WAITING_SHIP");
        assertThat(waiting.getFulfillmentStatusText()).isEqualTo("待发货");
        assertThat(waiting.getLatestTraceDesc()).isNull();
        assertThat(waiting.getLatestTraceTime()).isNull();
        assertThat(waiting.getShippingCount()).isZero();
        assertThat(waiting.getDeliveredCount()).isZero();
    }
}
