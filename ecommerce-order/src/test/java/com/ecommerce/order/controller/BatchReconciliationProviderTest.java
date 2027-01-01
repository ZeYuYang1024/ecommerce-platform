package com.ecommerce.order.controller;

import com.ecommerce.common.config.JacksonConfig;
import com.ecommerce.common.dto.ReconOrderVO;
import com.ecommerce.common.result.Result;
import com.ecommerce.order.internalapi.OrderInternalApi;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.springframework.core.io.ClassPathResource;
import org.springframework.http.MediaType;
import org.springframework.http.converter.json.JacksonJsonHttpMessageConverter;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import tools.jackson.databind.json.JsonMapper;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoMoreInteractions;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

class BatchReconciliationProviderTest {
    @ParameterizedTest
    @ValueSource(strings = {"mixed", "empty"})
    void reconcilesByOrderNumbers(String scenario) throws Exception {
        try (var context = new AnnotationConfigApplicationContext(JacksonConfig.class)) {
            var mapper = context.getBean(JsonMapper.class);
            var sample = new ClassPathResource("contracts/batch-reconciliation-v1.json");
            var contract = mapper.readTree(sample.getContentAsByteArray());
            var path = contract.required("path").stringValue();
            assertThat(path).isEqualTo("/api/v1/internal/orders/reconciliation");
            assertThat(contract.required("method").stringValue()).isEqualTo("POST");

            var example = contract.required(scenario);
            var request = example.required("request");
            boolean mixed = scenario.equals("mixed");
            var numbers = mixed ? List.of("00123", "9007199254740993") : List.of("00123");
            assertThat(request).isEqualTo(mapper.valueToTree(numbers));

            var api = mock(OrderInternalApi.class);
            List<ReconOrderVO> rows = mixed ? List.of(matchedOrder()) : List.of();
            when(api.reconciliationByOrderNumbers(numbers)).thenReturn(Result.ok(rows));
            var mvc = MockMvcBuilders.standaloneSetup(new OrderInternalController(api))
                    .setMessageConverters(new JacksonJsonHttpMessageConverter(mapper)).build();
            var result = mvc.perform(post(path).contentType(MediaType.APPLICATION_JSON)
                            .content(mapper.writeValueAsBytes(request)))
                    .andExpect(status().isOk())
                    .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_JSON))
                    .andReturn();
            verify(api).reconciliationByOrderNumbers(numbers);
            verifyNoMoreInteractions(api);

            var actual = mapper.readTree(result.getResponse().getContentAsByteArray());
            assertThat(actual).isEqualTo(example.required("response"));
            assertThat(actual.required("code").isIntegralNumber()).isTrue();
            assertThat(actual.required("code").intValue()).isEqualTo(200);
            assertThat(actual.required("message").stringValue()).isEqualTo("success");
            var data = actual.required("data");
            assertThat(data.isArray()).isTrue();
            assertThat(data.size()).isEqualTo(rows.size());
            if (mixed) {
                var row = data.required(0);
                assertThat(row.required("orderNo").stringValue()).isEqualTo("9007199254740993");
                assertThat(row.required("amount").isFloatingPointNumber()).isTrue();
                assertThat(row.required("amount").decimalValue()).isEqualByComparingTo("123.45");
                assertThat(row.required("status").isIntegralNumber()).isTrue();
                assertThat(row.required("status").intValue()).isEqualTo(2);
                assertThat(row.required("updatedAt").stringValue()).isEqualTo("2026-03-04 15:06:07");
            }
        }
    }

    private static ReconOrderVO matchedOrder() {
        var row = new ReconOrderVO();
        row.setOrderNo("9007199254740993");
        row.setAmount(new BigDecimal("123.45"));
        row.setStatus(2);
        row.setUpdatedAt(LocalDateTime.of(2026, 3, 4, 15, 6, 7));
        return row;
    }
}
