package com.ecommerce.logistics.controller.internal;

import com.ecommerce.common.config.JacksonConfig;
import com.ecommerce.logistics.dto.response.FulfillmentSummaryVO;
import com.ecommerce.logistics.service.ShippingService;
import com.ecommerce.logistics.service.ShippingTemplateService;
import org.junit.jupiter.api.Test;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.springframework.core.io.ClassPathResource;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import tools.jackson.databind.json.JsonMapper;

import java.lang.reflect.ParameterizedType;
import java.time.LocalDateTime;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class FulfillmentSummaryProviderTest {

    @Test
    void postsToFulfillmentSummary() throws Exception {
        var controller = InternalLogisticsController.class;
        var method = controller.getMethod("getFulfillmentSummary", List.class);
        var body = method.getParameters()[0];
        assertThat(body.isAnnotationPresent(RequestBody.class)).isTrue();
        assertThat(body.getParameterizedType()).isInstanceOfSatisfying(ParameterizedType.class, type -> {
            assertThat(type.getRawType()).isEqualTo(List.class);
            assertThat(type.getActualTypeArguments()).containsExactly(Long.class);
        });
        assertThat(controller.getAnnotation(RequestMapping.class).value())
                .containsExactly("/api/v1/internal/logistics");
        assertThat(method.getAnnotation(PostMapping.class).value()).containsExactly("/fulfillment-summary");
    }

    @Test
    void responseMatchesPublishedContract() throws Exception {
        var dispatched = new FulfillmentSummaryVO();
        dispatched.setOrderId(9007199254740993L);
        dispatched.setFulfillmentStatus("DISPATCHED");
        dispatched.setFulfillmentStatusText("已发货");
        dispatched.setLatestTraceDesc("正在派送");
        dispatched.setLatestTraceTime(LocalDateTime.of(2026, 12, 26, 14, 5, 9));
        dispatched.setShippingCount(3);
        dispatched.setDeliveredCount(1);

        var waiting = new FulfillmentSummaryVO();
        waiting.setOrderId(9007199254740995L);
        waiting.setFulfillmentStatus("WAITING_SHIP");
        waiting.setFulfillmentStatusText("待发货");

        var ids = List.of(dispatched.getOrderId(), waiting.getOrderId());
        var service = mock(ShippingService.class);
        when(service.getFulfillmentSummary(ids)).thenReturn(List.of(dispatched, waiting));
        var controller = new InternalLogisticsController(service, mock(ShippingTemplateService.class));

        try (var context = new AnnotationConfigApplicationContext(JacksonConfig.class)) {
            var mapper = context.getBean(JsonMapper.class);
            var sample = new ClassPathResource("contracts/fulfillment-summary-v1.json");
            var response = mapper.writeValueAsBytes(controller.getFulfillmentSummary(ids));
            assertThat(mapper.readTree(response)).isEqualTo(mapper.readTree(sample.getContentAsByteArray()));
        }
    }
}
