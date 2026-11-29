package com.ecommerce.seckill.service.impl;

import com.ecommerce.common.result.BusinessException;
import com.ecommerce.seckill.dto.SeckillOrderMessage;
import com.ecommerce.seckill.entity.SeckillItem;
import com.ecommerce.seckill.entity.SeckillSession;
import com.ecommerce.seckill.mapper.SeckillItemMapper;
import com.ecommerce.seckill.mapper.SeckillSessionMapper;
import org.apache.rocketmq.spring.core.RocketMQTemplate;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.ValueOperations;

import java.math.BigDecimal;
import java.time.LocalDateTime;

import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class SeckillServiceImplTest {

    @Mock
    private SeckillSessionMapper sessionMapper;

    @Mock
    private SeckillItemMapper itemMapper;

    @Mock
    private StringRedisTemplate redisTemplate;

    @Mock
    private RocketMQTemplate rocketMQTemplate;

    @InjectMocks
    private SeckillServiceImpl seckillService;

    @Test
    void createItem_shouldRejectCrossTenantSessionBinding() {
        SeckillSession foreignSession = new SeckillSession();
        foreignSession.setId(7001L);
        foreignSession.setMerchantId(3002L);
        foreignSession.setName("foreign-session");
        when(sessionMapper.selectById(7001L)).thenReturn(foreignSession);

        SeckillItem item = new SeckillItem();
        item.setSessionId(7001L);
        item.setSpuId(11L);
        item.setSkuId(12L);
        item.setName("hack-item");
        item.setOriginalPrice(new BigDecimal("99.00"));
        item.setSeckillPrice(new BigDecimal("59.00"));
        item.setStockCount(10);
        item.setRemainingCount(10);
        item.setStatus(1);

        assertThatThrownBy(() -> seckillService.createItem(item, 2001L))
                .isInstanceOf(BusinessException.class);

        verify(itemMapper, never()).insert(any(SeckillItem.class));
    }

    @Test
    void createItem_shouldRejectRemainingStockAboveTotal() {
        SeckillItem item = new SeckillItem();
        item.setStockCount(5);
        item.setRemainingCount(6);

        assertThatThrownBy(() -> seckillService.createItem(item))
                .isInstanceOf(BusinessException.class);

        verifyNoInteractions(itemMapper, redisTemplate);
    }

    @Test
    void createItem_shouldRejectNegativeStock() {
        SeckillItem item = new SeckillItem();
        item.setStockCount(5);
        item.setRemainingCount(-1);

        assertThatThrownBy(() -> seckillService.createItem(item))
                .isInstanceOf(BusinessException.class);

        verifyNoInteractions(itemMapper, redisTemplate);
    }

    @Test
    @SuppressWarnings("unchecked")
    void placeOrder_shouldRestoreRedisStockWhenMessageSendFails() {
        SeckillItem item = new SeckillItem();
        item.setId(71L);
        item.setSessionId(81L);
        item.setSkuId(91L);
        item.setSeckillPrice(new BigDecimal("9.99"));
        item.setStatus(1);
        SeckillSession session = new SeckillSession();
        session.setId(81L);
        session.setStartTime(LocalDateTime.now().minusMinutes(1));
        session.setEndTime(LocalDateTime.now().plusMinutes(1));
        when(itemMapper.selectById(71L)).thenReturn(item);
        when(sessionMapper.selectById(81L)).thenReturn(session);
        when(redisTemplate.execute(any(), anyList())).thenReturn(1L);
        when(itemMapper.update(eq(null), any())).thenReturn(1);
        ValueOperations<String, String> valueOperations = org.mockito.Mockito.mock(ValueOperations.class);
        when(redisTemplate.opsForValue()).thenReturn(valueOperations);
        when(valueOperations.increment("seckill:stock:71")).thenReturn(1L);
        doThrow(new IllegalStateException("broker unavailable"))
                .when(rocketMQTemplate).syncSend(eq("seckill-order"), any(SeckillOrderMessage.class));

        assertThatThrownBy(() -> seckillService.placeOrder(71L, 101L))
                .isInstanceOf(IllegalStateException.class)
                .hasMessage("broker unavailable");

        verify(valueOperations).increment("seckill:stock:71");
        verify(itemMapper).update(eq(null), any());
    }
}
