package com.ecommerce.order.controller;

import com.ecommerce.common.config.JacksonConfig;
import com.ecommerce.common.dto.ManualRefundCommand;
import com.ecommerce.order.aftersale.OrderAfterSales;
import com.ecommerce.order.fulfillment.OrderFulfillment;
import com.ecommerce.order.lifecycle.OrderLifecycle;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.springframework.core.io.ClassPathResource;
import org.springframework.http.MediaType;
import org.springframework.http.converter.json.JacksonJsonHttpMessageConverter;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import tools.jackson.databind.json.JsonMapper;

import java.math.BigDecimal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.only;
import static org.mockito.Mockito.verify;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

class ManualRefundRequestProviderTest {
    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void bindsManualRefundRequestV1(boolean afterShipment) throws Exception {
        var manual = mock(OrderAfterSales.Manual.class);
        var controller = new AfterSaleController(mock(OrderAfterSales.class), manual,
                mock(OrderLifecycle.class), mock(OrderFulfillment.Claims.class));
        var expected = afterShipment
                ? new ManualRefundCommand("partial-2", "damaged item", new BigDecimal("12.34"), true)
                : new ManualRefundCommand("full-1", "cancel order", null, false);

        try (var context = new AnnotationConfigApplicationContext(JacksonConfig.class)) {
            var mapper = context.getBean(JsonMapper.class);
            var mvc = MockMvcBuilders.standaloneSetup(controller)
                    .setMessageConverters(new JacksonJsonHttpMessageConverter(mapper)).build();
            var sample = new ClassPathResource("contracts/manual-refund-request-v1.json");
            var body = mapper.readTree(sample.getContentAsByteArray()).path(afterShipment ? "after" : "before");
            assertThat(body.path("afterShipment").isBoolean()).isTrue();
            assertThat(afterShipment ? body.path("amount").isNumber() : body.path("amount").isNull()).isTrue();

            mvc.perform(post("/api/v1/internal/orders/{orderNo}/manual-refunds", "ORD-42")
                            .contentType(MediaType.APPLICATION_JSON).content(mapper.writeValueAsBytes(body)))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.code").value(200));
            verify(manual, only()).requestManualRefund("ORD-42", expected);
        }
    }
}
