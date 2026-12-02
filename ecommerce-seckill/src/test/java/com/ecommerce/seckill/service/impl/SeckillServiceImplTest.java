package com.ecommerce.seckill.service.impl;

import com.ecommerce.common.dto.SeckillOrderMessage;
import com.ecommerce.common.result.BusinessException;
import com.ecommerce.seckill.common.SeckillErrorCode;
import com.ecommerce.seckill.entity.SeckillItem;
import com.ecommerce.seckill.entity.SeckillSession;
import com.ecommerce.seckill.entity.SeckillStockRelease;
import com.ecommerce.seckill.mapper.SeckillItemMapper;
import com.ecommerce.seckill.mapper.SeckillSessionMapper;
import com.ecommerce.seckill.mapper.SeckillStockReleaseMapper;
import org.apache.rocketmq.spring.core.RocketMQTemplate;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.ValueOperations;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.assertThat;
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
    private SeckillStockReleaseMapper stockReleaseMapper;

    @Mock
    private StringRedisTemplate redisTemplate;

    @Mock
    private ValueOperations<String, String> values;

    @Mock
    private RocketMQTemplate rocketMQTemplate;

    @Mock
    private com.ecommerce.seckill.client.MerchantSalesClient merchantSales;

    @Mock
    private com.ecommerce.seckill.client.ProductSalesClient productSales;

    @org.junit.jupiter.api.BeforeEach
    void enableSales() {
        org.mockito.Mockito.lenient().when(merchantSales.isSelling(org.mockito.ArgumentMatchers.anyLong())).thenReturn(com.ecommerce.common.result.Result.ok(true));
        org.mockito.Mockito.lenient().when(productSales.isSkuMerchantSelling(org.mockito.ArgumentMatchers.anyLong())).thenReturn(com.ecommerce.common.result.Result.ok(true));
    }

    @InjectMocks
    private SeckillServiceImpl seckillService;

    @Test
    void requestLookupUsesBuyerScopeAndDoesNotReserveOrPublish() {
        when(redisTemplate.opsForValue()).thenReturn(values);
        when(values.get("seckill:request:101:original-request")).thenReturn("existing-reservation");

        var original = seckillService.findOrderRequest(101L, "original-request", 71L);
        var differentBuyer = seckillService.findOrderRequest(102L, "original-request", 71L);

        assertThat(original.reserved()).isTrue();
        assertThat(original.canRetry()).isFalse();
        assertThat(differentBuyer.reserved()).isFalse();
        assertThat(differentBuyer.orderNo()).isNotEqualTo(original.orderNo());
        verify(itemMapper).selectById(71L);
        verify(redisTemplate, never()).execute(any(), anyList(), any());
        verifyNoInteractions(rocketMQTemplate);
    }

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
                .isInstanceOfSatisfying(BusinessException.class, error ->
                        org.assertj.core.api.Assertions.assertThat(error.getErrorCode())
                                .isEqualTo(SeckillErrorCode.INVALID_STOCK));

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
    void createItem_shouldRejectNegativeSeckillPrice() {
        SeckillItem item = new SeckillItem();
        item.setStockCount(5);
        item.setRemainingCount(5);
        item.setOriginalPrice(new BigDecimal("10.00"));
        item.setSeckillPrice(new BigDecimal("-1.00"));

        assertThatThrownBy(() -> seckillService.createItem(item))
                .isInstanceOf(BusinessException.class);

        verifyNoInteractions(itemMapper, redisTemplate);
    }

    @Test
    void placeOrder_shouldRejectEndedSessionBeforeReservingStock() {
        SeckillItem item = new SeckillItem();
        item.setId(71L);
        item.setSessionId(81L);
        item.setStatus(1);
        item.setSeckillPrice(new BigDecimal("9.99"));
        when(itemMapper.selectById(71L)).thenReturn(item);
        SeckillSession session = new SeckillSession();
        session.setId(81L);
        session.setStatus(2);
        session.setStartTime(LocalDateTime.now().minusMinutes(1));
        session.setEndTime(LocalDateTime.now().plusMinutes(1));
        when(sessionMapper.selectById(81L)).thenReturn(session);
        when(redisTemplate.execute(any(), anyList(), any(), eq("false"))).thenReturn(-2L);

        assertThatThrownBy(() -> seckillService.placeOrder(71L, 101L, "client-1", "Ada", "12345678", "address"))
                .isInstanceOfSatisfying(BusinessException.class, error ->
                        org.assertj.core.api.Assertions.assertThat(error.getErrorCode())
                                .isEqualTo(SeckillErrorCode.SESSION_NOT_ACTIVE));

        verify(itemMapper, never()).update(eq(null), any());
        verifyNoInteractions(rocketMQTemplate);
    }

    @Test
    @SuppressWarnings("unchecked")
    void placeOrder_shouldRestoreRedisStockWhenMessageSendFails() {
        SeckillItem item = new SeckillItem();
        item.setId(71L);
        item.setSessionId(81L);
        item.setSkuId(91L);
        item.setOriginalPrice(new BigDecimal("19.99"));
        item.setSeckillPrice(new BigDecimal("9.99"));
        item.setStatus(1);
        SeckillSession session = new SeckillSession();
        session.setId(81L);
        session.setStartTime(LocalDateTime.now().minusMinutes(1));
        session.setEndTime(LocalDateTime.now().plusMinutes(1));
        when(itemMapper.selectById(71L)).thenReturn(item);
        when(sessionMapper.selectById(81L)).thenReturn(session);
        when(redisTemplate.execute(any(), anyList(), any(), eq("true"))).thenReturn(1L);
        when(itemMapper.update(eq(null), any())).thenReturn(1);
        doThrow(new IllegalStateException("broker unavailable"))
                .when(rocketMQTemplate).syncSend(eq("seckill-order"), any(SeckillOrderMessage.class));

        assertThatThrownBy(() -> seckillService.placeOrder(71L, 101L, "client-1", "Ada", "12345678", "address"))
                .isInstanceOf(IllegalStateException.class)
                .hasMessage("broker unavailable");

        verify(redisTemplate).execute(any(), anyList(), any());
        verify(itemMapper).update(eq(null), any());
    }

    @Test
    void releaseOrderStock_shouldRetryRedisWithoutRestoringDatabaseStockTwice() {
        var release = new SeckillStockRelease();
        release.setOrderNo("SK-1");
        release.setItemId(71L);
        var keys = List.of("seckill:stock:71", "seckill:released:SK-1");
        when(stockReleaseMapper.insert(release)).thenReturn(1)
                .thenThrow(new DuplicateKeyException("already released"));
        SeckillItem item = new SeckillItem();
        item.setId(71L);
        item.setStockCount(5);
        when(itemMapper.selectById(71L)).thenReturn(item);
        when(redisTemplate.execute(any(), eq(keys), eq(5)))
                .thenThrow(new IllegalStateException("redis unavailable"))
                .thenReturn(1L);

        TransactionSynchronizationManager.initSynchronization();
        try {
            seckillService.releaseOrderStock(71L, "SK-1");

            verifyNoInteractions(redisTemplate);
            var synchronization = TransactionSynchronizationManager.getSynchronizations().getFirst();
            assertThatThrownBy(synchronization::afterCommit).hasMessage("redis unavailable");
        } finally {
            TransactionSynchronizationManager.clearSynchronization();
        }

        seckillService.releaseOrderStock(71L, "SK-1");

        verify(itemMapper).update(eq(null), any());
        verify(redisTemplate, org.mockito.Mockito.times(2)).execute(any(), eq(keys), eq(5));
    }
}
