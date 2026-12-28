package com.ecommerce.logistics.controller.internal;

import com.ecommerce.common.config.JacksonConfig;
import com.ecommerce.logistics.dto.response.ShippingOrderVO;
import com.ecommerce.logistics.service.ShippingService;
import com.ecommerce.logistics.service.ShippingTemplateService;
import org.junit.jupiter.api.Test;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.springframework.core.io.ClassPathResource;
import org.springframework.http.converter.json.JacksonJsonHttpMessageConverter;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import tools.jackson.databind.json.JsonMapper;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

class ShippingByOrderProviderTest {

    @Test
    void returnsShipmentForExactOrderId() throws Exception {
        long orderId = 9007199254740993L;
        var shipment = new ShippingOrderVO();
        shipment.setId(9007199254740995L);
        shipment.setOrderId(orderId);
        shipment.setShippingNo("SHIP-08");
        var service = mock(ShippingService.class);
        when(service.getShippingByOrderId(orderId)).thenReturn(shipment);
        var controller = new InternalLogisticsController(service, mock(ShippingTemplateService.class));
        try (var context = new AnnotationConfigApplicationContext(JacksonConfig.class)) {
            var mapper = context.getBean(JsonMapper.class);
            var mvc = MockMvcBuilders.standaloneSetup(controller)
                    .setMessageConverters(new JacksonJsonHttpMessageConverter(mapper)).build();
            var response = mvc.perform(get("/api/v1/internal/logistics/shipping/by-order/{orderId}", orderId))
                    .andExpect(status().isOk()).andReturn().getResponse();
            verify(service).getShippingByOrderId(orderId);

            var sample = new ClassPathResource("contracts/shipping-by-order-v1.json");
            var expected = mapper.readTree(sample.getContentAsByteArray());
            var actual = mapper.readTree(response.getContentAsByteArray());
            assertThat(expected.required("code")).isEqualTo(mapper.readTree("200"));
            assertThat(expected.at("/data/id").isString()).isTrue();
            assertThat(expected.at("/data/orderId").isString()).isTrue();
            assertThat(expected.at("/data/id").stringValue()).isEqualTo("9007199254740995");
            assertThat(expected.at("/data/orderId").stringValue()).isEqualTo("9007199254740993");
            for (var path : new String[]{"/code", "/message", "/data/id", "/data/orderId", "/data/shippingNo"}) {
                assertThat(actual.at(path)).as(path).isEqualTo(expected.at(path));
            }
        }
    }
}
