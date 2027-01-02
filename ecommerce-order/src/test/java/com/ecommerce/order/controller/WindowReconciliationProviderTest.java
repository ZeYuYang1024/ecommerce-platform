package com.ecommerce.order.controller;

import com.ecommerce.common.config.JacksonConfig;
import com.ecommerce.common.dto.ReconOrderVO;
import com.ecommerce.order.internalapi.OrderInternalApi;
import com.ecommerce.order.lifecycle.OrderLifecycle;
import com.ecommerce.order.outboxoperations.OrderOutboxOperations;
import com.ecommerce.order.query.OrderQueries;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.springframework.http.MediaType;
import org.springframework.http.converter.json.JacksonJsonHttpMessageConverter;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import tools.jackson.databind.DeserializationFeature;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

class WindowReconciliationProviderTest {
    private static final String START = "2026-03-04T12:03:04";
    private static final String END = "2026-03-04T16:07:08";
    private static final LocalDateTime START_TIME = LocalDateTime.parse(START);
    private static final LocalDateTime END_TIME = LocalDateTime.parse(END);

    private final OrderInternalApi internalApi = mock(OrderInternalApi.class);
    private JsonMapper mapper;
    private MockMvc mvc;

    @BeforeEach
    void setUp() {
        try (var context = new AnnotationConfigApplicationContext(JacksonConfig.class)) {
            mapper = context.getBean(JsonMapper.class);
        }
        var controller = new AdminOrderController(mock(OrderOutboxOperations.class),
                mock(OrderLifecycle.class), mock(OrderQueries.Management.class), internalApi);
        mvc = MockMvcBuilders.standaloneSetup(controller)
                .setMessageConverters(new JacksonJsonHttpMessageConverter(mapper)).build();
    }

    @Test
    void publishesOrderForRequestedWindow() throws Exception {
        var order = new ReconOrderVO();
        order.setOrderNo("9007199254740993");
        order.setAmount(new BigDecimal("123.45"));
        order.setStatus(2);
        order.setUpdatedAt(LocalDateTime.of(2026, 3, 4, 15, 6, 7));
        when(internalApi.reconciliationByCreatedAt(START_TIME, END_TIME)).thenReturn(List.of(order));

        var data = successfulWindow();
        assertThat(data.size()).isEqualTo(1);
        var row = data.get(0);
        assertThat(row.path("orderNo").isString()).isTrue();
        assertThat(row.path("orderNo").stringValue()).isEqualTo("9007199254740993");
        assertThat(row.path("amount").isNumber()).isTrue();
        assertThat(row.path("amount").decimalValue()).isEqualByComparingTo("123.45");
        assertThat(row.path("status").isIntegralNumber()).isTrue();
        assertThat(row.path("status").longValue()).isEqualTo(2);
        assertThat(row.path("updatedAt").isString()).isTrue();
        assertThat(row.path("updatedAt").stringValue()).isEqualTo("2026-03-04 15:06:07");
    }

    @Test
    void publishesEmptyArrayForEmptyWindow() throws Exception {
        when(internalApi.reconciliationByCreatedAt(START_TIME, END_TIME)).thenReturn(List.of());

        assertThat(successfulWindow().size()).isZero();
    }

    @Test
    void rejectsInvalidStartBeforeQueryingOrders() throws Exception {
        requestWindow("invalid", END, 400);
        verifyNoInteractions(internalApi);
    }

    @Test
    void rejectsInvalidEndBeforeQueryingOrders() throws Exception {
        requestWindow(START, "invalid", 400);
        verifyNoInteractions(internalApi);
    }

    private JsonNode successfulWindow() throws Exception {
        var data = requestWindow(START, END, 200).path("data");
        verify(internalApi).reconciliationByCreatedAt(START_TIME, END_TIME);
        verifyNoMoreInteractions(internalApi);
        assertThat(data.isArray()).isTrue();
        return data;
    }

    private JsonNode requestWindow(String start, String end, int expectedCode) throws Exception {
        var body = mvc.perform(get("/api/v1/admin/orders/recon")
                        .queryParam("start", start).queryParam("end", end))
                .andExpect(status().isOk())
                .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_JSON))
                .andReturn().getResponse().getContentAsByteArray();
        var result = mapper.reader().with(DeserializationFeature.USE_BIG_DECIMAL_FOR_FLOATS).readTree(body);
        assertThat(result.path("code").isIntegralNumber()).isTrue();
        assertThat(result.path("code").longValue()).isEqualTo(expectedCode);
        return result;
    }
}
