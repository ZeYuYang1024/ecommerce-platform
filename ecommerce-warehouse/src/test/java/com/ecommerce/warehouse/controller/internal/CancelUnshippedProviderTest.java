package com.ecommerce.warehouse.controller.internal;

import com.ecommerce.common.config.JacksonConfig;
import com.ecommerce.warehouse.service.OutboundService;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.springframework.core.io.ClassPathResource;
import org.springframework.http.converter.json.JacksonJsonHttpMessageConverter;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import tools.jackson.databind.json.JsonMapper;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

class CancelUnshippedProviderTest {

    @ParameterizedTest
    @CsvSource({"releasable,true", "retained,false"})
    void passesExactShippingIdAndReturnsSuccess(String scenario, boolean result) throws Exception {
        long shippingId = 9007199254740993L;
        var outbound = mock(OutboundService.class);
        when(outbound.cancelUnshipped(shippingId)).thenReturn(result);
        var controller = new InternalWarehouseController(null, null, outbound, null, null, null);
        try (var context = new AnnotationConfigApplicationContext(JacksonConfig.class)) {
            var mapper = context.getBean(JsonMapper.class);
            var mvc = MockMvcBuilders.standaloneSetup(controller)
                    .setMessageConverters(new JacksonJsonHttpMessageConverter(mapper)).build();
            var response = mvc.perform(put("/api/v1/internal/warehouse/outbounds/shipping/{shippingId}/cancel-unshipped",
                            shippingId))
                    .andExpect(status().isOk()).andReturn().getResponse();
            verify(outbound).cancelUnshipped(shippingId);
            var sample = new ClassPathResource("contracts/cancel-unshipped-v1.json");
            var expected = mapper.readTree(sample.getContentAsByteArray()).required(scenario);
            assertThat(mapper.readTree(response.getContentAsByteArray())).isEqualTo(expected);
        }
    }
}
