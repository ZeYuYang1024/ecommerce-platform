package com.ecommerce.seckill.controller;

import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.ecommerce.common.exception.GlobalExceptionHandler;
import com.ecommerce.seckill.entity.SeckillItem;
import com.ecommerce.seckill.entity.SeckillSession;
import com.ecommerce.seckill.service.SeckillService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@ExtendWith(MockitoExtension.class)
class SeckillControllerTest {
    @Mock private SeckillService seckillService;
    private MockMvc mockMvc;

    @BeforeEach
    void setUp() {
        mockMvc = MockMvcBuilders.standaloneSetup(new SeckillController(seckillService))
                .setControllerAdvice(new GlobalExceptionHandler())
                .build();
    }

    @Test
    void selectsActiveSessionsBeforePaging() throws Exception {
        when(seckillService.activeSessions(2, 10)).thenReturn(new Page<>(2, 10, 11));

        mockMvc.perform(get("/api/v1/seckill/sessions").param("activeOnly", "true").param("page", "2"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.total").value(11));

        verify(seckillService).activeSessions(2, 10);
    }

    @Test
    void getsTheRequestedItemWithinItsSession() throws Exception {
        SeckillSession session = new SeckillSession();
        session.setId(10L);
        SeckillItem item = new SeckillItem();
        item.setId(71L);
        when(seckillService.getSession(10L)).thenReturn(session);
        when(seckillService.getItem(10L, 71L)).thenReturn(item);

        mockMvc.perform(get("/api/v1/seckill/sessions/10/items/71"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.session.id").value(10))
                .andExpect(jsonPath("$.data.item.id").value(71));
    }

    @Test
    void submitsAuthenticatedUserAndShippingAddress() throws Exception {
        when(seckillService.placeOrder(71L, 101L, "request-1", "Ada", "12345678", "1 Main St"))
                .thenReturn("SK-1");

        mockMvc.perform(post("/api/v1/seckill/order")
                        .header("X-User-Id", "101")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {
                                  "itemId": 71,
                                  "clientRequestId": "request-1",
                                  "receiverName": "Ada",
                                  "receiverPhone": "12345678",
                                  "receiverAddress": "1 Main St"
                                }
                                """))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(200))
                .andExpect(jsonPath("$.data").value("SK-1"));

        verify(seckillService).placeOrder(71L, 101L, "request-1", "Ada", "12345678", "1 Main St");
    }

    @Test
    void rejectsRequestsWithoutRequiredShippingAddress() throws Exception {
        mockMvc.perform(post("/api/v1/seckill/order")
                        .header("X-User-Id", "101")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"itemId":71,"clientRequestId":"request-1"}
                                """))
                .andExpect(status().isBadRequest());
    }
}
