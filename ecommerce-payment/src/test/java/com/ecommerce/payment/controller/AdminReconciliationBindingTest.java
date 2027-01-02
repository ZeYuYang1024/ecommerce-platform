package com.ecommerce.payment.controller;

import com.ecommerce.common.config.JacksonConfig;
import com.ecommerce.common.exception.GlobalExceptionHandler;
import com.ecommerce.payment.dto.response.ReconciliationVO;
import com.ecommerce.payment.service.ReconciliationService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.springframework.http.converter.json.JacksonJsonHttpMessageConverter;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.RequestBuilder;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import tools.jackson.databind.json.JsonMapper;

import static org.hamcrest.Matchers.is;
import static org.mockito.Mockito.only;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@ExtendWith(MockitoExtension.class)
class AdminReconciliationBindingTest {

    private static final String BASE = "/api/v1/admin/reconciliation";

    @Mock
    private ReconciliationService reconciliationService;

    private MockMvc mockMvc;

    @BeforeEach
    void setUp() {
        try (var context = new AnnotationConfigApplicationContext(JacksonConfig.class)) {
            var mapper = context.getBean(JsonMapper.class);
            mockMvc = MockMvcBuilders.standaloneSetup(new AdminReconciliationController(reconciliationService))
                    .setControllerAdvice(new GlobalExceptionHandler())
                    .setMessageConverters(new JacksonJsonHttpMessageConverter(mapper))
                    .build();
        }
    }

    @ParameterizedTest
    @CsvSource({
            "page, abc",
            "page, 2147483648",
            "size, abc",
            "size, 2147483648"
    })
    void shouldRejectInvalidPagination(String parameter, String value) throws Exception {
        assertTypeMismatch(get(BASE).param(parameter, value));
    }

    @ParameterizedTest
    @ValueSource(strings = {"abc", "9223372036854775808"})
    void shouldRejectInvalidDetailId(String id) throws Exception {
        assertTypeMismatch(get(BASE + "/{id}", id));
    }

    private void assertTypeMismatch(RequestBuilder request) throws Exception {
        mockMvc.perform(request)
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code", is(400)))
                .andExpect(jsonPath("$.message").value("Invalid request parameter type"))
                .andExpect(jsonPath("$.data").doesNotHaveJsonPath());

        verifyNoInteractions(reconciliationService);
    }

    @Test
    void shouldBindValidDetailIdAndReturnBatch() throws Exception {
        var batch = new ReconciliationVO();
        batch.setId(42L);
        batch.setBatchNo("REC042");
        when(reconciliationService.getReconciliationDetail(42L)).thenReturn(batch);

        mockMvc.perform(get(BASE + "/{id}", 42))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code", is(200)))
                .andExpect(jsonPath("$.message").value("success"))
                .andExpect(jsonPath("$.data.id", is("42")))
                .andExpect(jsonPath("$.data.batchNo").value("REC042"));

        verify(reconciliationService, only()).getReconciliationDetail(42L);
    }
}
