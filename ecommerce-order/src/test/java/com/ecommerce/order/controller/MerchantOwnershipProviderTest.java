package com.ecommerce.order.controller;

import com.ecommerce.common.config.JacksonConfig;
import com.ecommerce.order.internalapi.OrderInternalApi;
import org.springframework.core.io.ClassPathResource;
import org.springframework.http.converter.json.JacksonJsonHttpMessageConverter;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import tools.jackson.databind.json.JsonMapper;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoMoreInteractions;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

class MerchantOwnershipProviderTest {
    @ParameterizedTest
    @CsvSource({
            "owned,true,2001,2001",
            "denied,false,2001,2001",
            "owned,true,9007199254740993,9007199254740993",
            "denied,false,9007199254740993,9007199254740993",
            "owned,true,9223372036854775807,9223372036854775807",
            "denied,false,9223372036854775807,9223372036854775807"
    })
    void merchantOwnershipV1(String state, boolean expected, String merchantIdText, Long merchantId) throws Exception {
        try (var context = new AnnotationConfigApplicationContext(JacksonConfig.class)) {
            var mapper = context.getBean(JsonMapper.class);
            var sample = new ClassPathResource("contracts/merchant-ownership-v1.json");
            var contract = mapper.readTree(sample.getContentAsByteArray());
            var body = contract.required(state);
            var data = body.required("data");
            assertThat(data.isBoolean()).isTrue();
            assertThat(data.booleanValue()).isEqualTo(expected);
            var query = contract.required("query");
            assertThat(query.required("merchantId").stringValue()).isEqualTo("2001");
            assertThat(contract.required("method").stringValue()).isEqualTo("GET");
            var path = contract.required("path").stringValue();
            assertThat(path).isEqualTo("/api/v1/internal/orders/merchant/owns-entire-order");
            var api = mock(OrderInternalApi.class);
            when(api.merchantOwnsEntireOrder(merchantId, "ORDER-1")).thenReturn(expected);
            var mvc = MockMvcBuilders.standaloneSetup(new OrderInternalController(api))
                    .setMessageConverters(new JacksonJsonHttpMessageConverter(mapper)).build();

            var response = mvc.perform(get(path)
                            .param("merchantId", merchantIdText)
                            .param("orderNo", query.required("orderNo").stringValue()))
                    .andExpect(status().isOk()).andReturn().getResponse();
            assertThat(mapper.readTree(response.getContentAsByteArray())).isEqualTo(body);
            verify(api).merchantOwnsEntireOrder(merchantId, "ORDER-1");
            verifyNoMoreInteractions(api);
        }
    }
}
