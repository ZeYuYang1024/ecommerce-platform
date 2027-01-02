package com.ecommerce.payment.controller;

import com.ecommerce.common.config.JacksonConfig;
import com.ecommerce.payment.dto.response.PaymentVO;
import com.ecommerce.payment.service.PaymentService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.springframework.http.converter.json.JacksonJsonHttpMessageConverter;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import tools.jackson.databind.json.JsonMapper;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.stream.Stream;

import static org.hamcrest.Matchers.is;
import static org.mockito.Mockito.only;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@ExtendWith(MockitoExtension.class)
class BuyerPaymentQueryHttpTest {

    private static final long USER_ID = 9_007_199_254_740_995L;
    private static final String ORDER_NO = "202605091200000001";

    @Mock
    private PaymentService paymentService;

    private MockMvc mockMvc;

    @BeforeEach
    void setUp() {
        try (var context = new AnnotationConfigApplicationContext(JacksonConfig.class)) {
            mockMvc = MockMvcBuilders.standaloneSetup(new PaymentController(paymentService))
                    .setMessageConverters(new JacksonJsonHttpMessageConverter(context.getBean(JsonMapper.class)))
                    .build();
        }
    }

    static Stream<Arguments> queries() {
        return Stream.of("/api/v1/payment/{orderNo}", "/api/v1/payment/orders/{orderNo}")
                .flatMap(path -> Stream.of(
                        Arguments.of(path, 0, "待支付", false),
                        Arguments.of(path, 1, "已支付", true),
                        Arguments.of(path, 2, "退款中", true),
                        Arguments.of(path, 3, "已退款", true),
                        Arguments.of(path, 4, "已关闭", false)));
    }

    @ParameterizedTest(name = "{0} {1} {2}")
    @MethodSource("queries")
    void queryReturnsPaymentJson(String path, int state, String label, boolean paid) throws Exception {
        PaymentVO payment = new PaymentVO();
        payment.setId(9_007_199_254_740_993L);
        payment.setUserId(USER_ID);
        payment.setPaymentNo("PAY123");
        payment.setOrderNo(ORDER_NO);
        payment.setPayMethod("alipay");
        payment.setAmount(new BigDecimal("19.87"));
        payment.setStatus(state);
        payment.setStatusText(label);
        payment.setCreatedAt(LocalDateTime.of(2026, 5, 9, 12, 0));
        payment.setPaidAt(paid ? LocalDateTime.of(2026, 5, 9, 12, 1, 2) : null);
        when(paymentService.queryByOrderNoForUser(USER_ID, ORDER_NO)).thenReturn(payment);

        mockMvc.perform(get(path, ORDER_NO).header("X-User-Id", USER_ID))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code", is(200)))
                .andExpect(jsonPath("$.message", is("success")))
                .andExpect(jsonPath("$.data.id", is("9007199254740993")))
                .andExpect(jsonPath("$.data.userId", is("9007199254740995")))
                .andExpect(jsonPath("$.data.paymentNo", is("PAY123")))
                .andExpect(jsonPath("$.data.orderNo", is(ORDER_NO)))
                .andExpect(jsonPath("$.data.payMethod", is("alipay")))
                .andExpect(jsonPath("$.data.amount", is(19.87)))
                .andExpect(jsonPath("$.data.status", is(state)))
                .andExpect(jsonPath("$.data.statusText", is(label)))
                .andExpect(jsonPath("$.data.createdAt", is("2026-05-09 12:00:00")))
                .andExpect(jsonPath("$.data.paidAt").hasJsonPath())
                .andExpect(jsonPath("$.data.paidAt", is(paid ? "2026-05-09 12:01:02" : null)));

        verify(paymentService, only()).queryByOrderNoForUser(USER_ID, ORDER_NO);
    }
}
