package com.ecommerce.order.controller;

import com.ecommerce.common.config.JacksonConfig;
import com.ecommerce.order.internalapi.OrderInternalApi;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.springframework.core.io.ClassPathResource;
import org.springframework.http.converter.json.JacksonJsonHttpMessageConverter;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import tools.jackson.databind.json.JsonMapper;

import java.util.List;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoMoreInteractions;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

class MerchantOrderNosProviderTest {
    private static Stream<Arguments> cases() {
        var orders = List.of("000123", "9007199254740995");
        return Stream.of(
                Arguments.of("aboveSafeInteger", 9007199254740993L, "populated", orders),
                Arguments.of("aboveSafeInteger", 9007199254740993L, "empty", List.of()),
                Arguments.of("maxLong", Long.MAX_VALUE, "populated", orders),
                Arguments.of("maxLong", Long.MAX_VALUE, "empty", List.of()));
    }

    @ParameterizedTest
    @MethodSource("cases")
    void merchantOrderNosV1(String key, long merchantId, String state, List<String> expected) throws Exception {
        try (var context = new AnnotationConfigApplicationContext(JacksonConfig.class)) {
            var mapper = context.getBean(JsonMapper.class);
            var sample = new ClassPathResource("contracts/merchant-order-nos-v1.json");
            var contract = mapper.readTree(sample.getContentAsByteArray());
            var path = contract.required("path").stringValue();
            var query = contract.required("queries").required(key).stringValue();
            assertThat(contract.required("method").stringValue()).isEqualTo("GET");
            assertThat(path).isEqualTo("/api/v1/internal/orders/merchant/order-nos");
            assertThat(query).isEqualTo("merchantId=" + merchantId);

            var body = contract.required(state);
            assertThat(body.required("code")).isEqualTo(mapper.getNodeFactory().numberNode(200));
            assertThat(body.required("message").stringValue()).isEqualTo("success");
            assertThat(body.required("data")).isEqualTo(mapper.valueToTree(expected));

            var api = mock(OrderInternalApi.class);
            when(api.merchantOrderNumbers(merchantId)).thenReturn(expected);
            var mvc = MockMvcBuilders.standaloneSetup(new OrderInternalController(api))
                    .setMessageConverters(new JacksonJsonHttpMessageConverter(mapper)).build();

            var result = mvc.perform(get(path + "?" + query)).andExpect(status().isOk()).andReturn();
            assertThat(result.getRequest().getQueryString()).isEqualTo(query);
            verify(api).merchantOrderNumbers(merchantId);
            verifyNoMoreInteractions(api);
            var actual = mapper.readTree(result.getResponse().getContentAsByteArray());
            assertThat(actual.required("code")).isEqualTo(body.required("code"));
            assertThat(actual.required("message")).isEqualTo(body.required("message"));
            assertThat(actual.required("data")).isEqualTo(body.required("data"));
        }
    }
}
