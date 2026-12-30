package com.ecommerce.payment.controller;

import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.ecommerce.common.exception.GlobalExceptionHandler;
import com.ecommerce.payment.dto.response.PaymentVO;
import com.ecommerce.payment.service.PaymentService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.bind.MissingRequestHeaderException;
import org.springframework.web.method.annotation.MethodArgumentTypeMismatchException;

import java.util.List;

import static org.hamcrest.Matchers.not;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.only;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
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

    @Test
    void shouldUseHeaderMerchantAndBindStatusAndPagination() throws Exception {
        PaymentVO payment = new PaymentVO();
        payment.setPaymentNo("PAY035");
        Page<PaymentVO> page = new Page<>(3, 17, 35);
        page.setRecords(List.of(payment));
        when(paymentService.listByMerchant(2001L, 2, 3, 17)).thenReturn(page);

        mockMvc.perform(get(URL).header(HEADER, "2001")
                        .param("merchantId", "9002")
                        .param("status", "2")
                        .param("page", "3")
                        .param("size", "17"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(200))
                .andExpect(jsonPath("$.data.records[0].paymentNo").value("PAY035"));

        verify(paymentService, only()).listByMerchant(2001L, 2, 3, 17);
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

    @Test
    void shouldRejectNonNumericHeaderDespiteMerchantQueryParameter() throws Exception {
        mockMvc.perform(get(URL).header(HEADER, "abc").param("merchantId", "9002"))
                .andExpect(result -> assertEquals(HEADER, assertInstanceOf(
                        MethodArgumentTypeMismatchException.class, result.getResolvedException()).getName()))
                .andExpect(result -> {
                    int status = result.getResponse().getStatus();
                    assertTrue(status >= 400 && status < 600, "Expected HTTP error, got " + status);
                })
                .andExpect(jsonPath("$.code").isNumber())
                .andExpect(jsonPath("$.code").value(not(200)));

        verifyNoInteractions(paymentService);
    }
}
