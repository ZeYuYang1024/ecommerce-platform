package com.ecommerce.cart.controller;

import com.ecommerce.cart.dto.CartItem;
import com.ecommerce.cart.service.CartRecommendationPublisher;
import com.ecommerce.cart.service.CartService;
import com.ecommerce.common.exception.GlobalExceptionHandler;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.server.ResponseStatusException;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@ExtendWith(MockitoExtension.class)
class CartControllerTest {

    @Mock
    private CartService cartService;
    @Mock
    private CartRecommendationPublisher recommendationPublisher;

    private MockMvc mockMvc;

    @BeforeEach
    void setUp() {
        mockMvc = MockMvcBuilders.standaloneSetup(new CartController(cartService, recommendationPublisher))
                .setControllerAdvice(new GlobalExceptionHandler())
                .build();
    }

    @Test
    void respondsIdenticallyToTheFirstAddAndReplayButPublishesOnlyOnce() throws Exception {
        when(cartService.addItem(eq(7L), any(CartItem.class), eq("add-1"))).thenReturn(true, false);
        String request = """
                {"skuId":"42","spuId":"8","quantity":2,"clientRequestId":"add-1"}
                """;
        String firstResponse = mockMvc.perform(post("/api/v1/cart/items")
                        .header("X-User-Id", "7")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(request))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(200))
                .andReturn().getResponse().getContentAsString();

        mockMvc.perform(post("/api/v1/cart/items")
                        .header("X-User-Id", "7")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(request))
                .andExpect(status().isOk())
                .andExpect(content().json(firstResponse));

        var eventItem = ArgumentCaptor.forClass(CartItem.class);
        verify(recommendationPublisher).added(eq(7L), eventItem.capture());
        assertThat(eventItem.getValue().getSkuId()).isEqualTo(42L);
        assertThat(eventItem.getValue().getQuantity()).isEqualTo(2);
        assertThat(new ObjectMapper().writeValueAsString(eventItem.getValue())).doesNotContain("clientRequestId");
    }

    @Test
    void acceptsAndPublishesAnAdditionWithoutARequestId() throws Exception {
        when(cartService.addItem(eq(7L), any(CartItem.class), isNull())).thenReturn(true);

        mockMvc.perform(post("/api/v1/cart/items")
                        .header("X-User-Id", "7")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"skuId":42,"quantity":1}
                                """))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(200));

        verify(recommendationPublisher).added(eq(7L), any(CartItem.class));
    }

    @Test
    void reportsARequestIdConflictWithoutPublishingAnEvent() throws Exception {
        when(cartService.addItem(eq(7L), any(CartItem.class), eq("add-1")))
                .thenThrow(new ResponseStatusException(HttpStatus.CONFLICT, "加购请求标识已用于其他商品规格或数量"));

        mockMvc.perform(post("/api/v1/cart/items")
                        .header("X-User-Id", "7")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"skuId":42,"quantity":2,"clientRequestId":"add-1"}
                                """))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value(409));

        verifyNoInteractions(recommendationPublisher);
    }

    @Test
    void returnsUncachedReceiptStatusForTheCurrentBuyer() throws Exception {
        when(cartService.hasAddReceipt(7L, "add-1", 42L, 2)).thenReturn(false, true);

        for (boolean found : new boolean[]{false, true}) {
            mockMvc.perform(get("/api/v1/cart/add-requests/add-1")
                            .header("X-User-Id", "7")
                            .param("skuId", "42")
                            .param("quantity", "2"))
                    .andExpect(status().isOk())
                    .andExpect(header().string(HttpHeaders.CACHE_CONTROL, "no-store"))
                    .andExpect(jsonPath("$.code").value(200))
                    .andExpect(jsonPath("$.data").value(found));
        }

        verifyNoInteractions(recommendationPublisher);
    }

    @Test
    void returnsAConflictWhenTheReceiptBelongsToADifferentSkuOrQuantity() throws Exception {
        when(cartService.hasAddReceipt(7L, "add-1", 42L, 2))
                .thenThrow(new ResponseStatusException(HttpStatus.CONFLICT, "加购请求标识已用于其他商品规格或数量"));

        mockMvc.perform(get("/api/v1/cart/add-requests/add-1")
                        .header("X-User-Id", "7")
                        .param("skuId", "42")
                        .param("quantity", "2"))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value(409));
    }

    @Test
    void requiresTheBuyerHeader() throws Exception {
        mockMvc.perform(get("/api/v1/cart/add-requests/add-1")
                        .param("skuId", "42")
                        .param("quantity", "2"))
                .andExpect(status().isBadRequest());

        verifyNoInteractions(cartService, recommendationPublisher);
    }
}
