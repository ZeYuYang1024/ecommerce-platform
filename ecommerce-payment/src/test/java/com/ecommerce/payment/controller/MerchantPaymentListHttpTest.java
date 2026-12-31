package com.ecommerce.payment.controller;

import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.ecommerce.common.exception.GlobalExceptionHandler;
import com.ecommerce.payment.dto.response.PaymentVO;
import com.ecommerce.payment.service.PaymentService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.RequestBuilder;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.bind.MissingRequestHeaderException;
import org.springframework.web.method.annotation.MethodArgumentTypeMismatchException;

import java.util.List;

import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.not;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.mockito.Mockito.only;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@ExtendWith(MockitoExtension.class)
class MerchantPaymentListHttpTest {

    private static final String URL = "/api/v1/admin/merchant/payment";
    private static final String HEADER = "X-Merchant-Id";

    @Mock
    private PaymentService paymentService;

    private MockMvc mockMvc;

    @BeforeEach
    void setUp() {
        mockMvc = MockMvcBuilders.standaloneSetup(new MerchantPaymentController(paymentService))
                .setControllerAdvice(new GlobalExceptionHandler())
                .build();
    }

    @ParameterizedTest
    @ValueSource(longs = {2001L, 4294967297L})
    void shouldUseHeaderMerchantAndBindStatusAndPagination(long merchantId) throws Exception {
        PaymentVO payment = new PaymentVO();
        payment.setPaymentNo("PAY035");
        Page<PaymentVO> page = new Page<>(3, 17, 35);
        page.setRecords(List.of(payment));
        when(paymentService.listByMerchant(merchantId, 2, 3, 17)).thenReturn(page);

        mockMvc.perform(get(URL).header(HEADER, Long.toString(merchantId))
                        .param("merchantId", "9002")
                        .param("status", "2")
                        .param("page", "3")
                        .param("size", "17"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(200))
                .andExpect(jsonPath("$.data.records[0].paymentNo").value("PAY035"));

        verify(paymentService, only()).listByMerchant(merchantId, 2, 3, 17);
    }

    @Test
    void shouldRejectMissingHeaderDespiteMerchantQueryParameter() throws Exception {
        mockMvc.perform(get(URL).param("merchantId", "9002"))
                .andExpect(result -> assertEquals(HEADER, assertInstanceOf(
                        MissingRequestHeaderException.class, result.getResolvedException()).getHeaderName()))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value(400));

        verifyNoInteractions(paymentService);
    }

    @ParameterizedTest
    @ValueSource(strings = {"invalid-merchant", "9223372036854775808"})
    void shouldRejectInvalidHeaderDespiteMerchantQueryParameter(String invalidId) throws Exception {
        assertTypeMismatch(get(URL).header(HEADER, invalidId).param("merchantId", "9002"), HEADER, invalidId);
    }

    @ParameterizedTest
    @CsvSource({
            "status, invalid-status",
            "page, invalid-page",
            "size, invalid-size",
            "status, 2147483648",
            "page, 2147483648",
            "size, 2147483648"
    })
    void shouldRejectInvalidListParameter(String name, String value) throws Exception {
        assertTypeMismatch(get(URL).header(HEADER, "2001").param(name, value), name, value);
    }

    private void assertTypeMismatch(RequestBuilder request, String name, String value) throws Exception {
        mockMvc.perform(request)
                .andExpect(result -> assertEquals(name, assertInstanceOf(
                        MethodArgumentTypeMismatchException.class, result.getResolvedException()).getName()))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value(400))
                .andExpect(jsonPath("$.message").value("Invalid request parameter type"))
                .andExpect(content().string(not(containsString(value))));

        verifyNoInteractions(paymentService);
    }
}
