package com.ecommerce.seckill.service.impl;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.ecommerce.common.result.BusinessException;
import com.ecommerce.common.tenant.MerchantTenantSupport;
import com.ecommerce.seckill.common.SeckillErrorCode;
import com.ecommerce.seckill.dto.SeckillOrderMessage;
import com.ecommerce.seckill.entity.SeckillItem;
import com.ecommerce.seckill.entity.SeckillSession;
import com.ecommerce.seckill.mapper.SeckillItemMapper;
import com.ecommerce.seckill.mapper.SeckillSessionMapper;
import com.ecommerce.seckill.service.SeckillService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.apache.rocketmq.spring.core.RocketMQTemplate;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.DefaultRedisScript;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDateTime;
import java.util.List;

@Slf4j
@Service
@RequiredArgsConstructor
public class SeckillServiceImpl implements SeckillService {

    private static final String STOCK_KEY_PREFIX = "seckill:stock:";

    private static final String LUA_DEDUCT =
            "local key = KEYS[1]\n" +
            "local stock = redis.call('get', key)\n" +
            "if not stock or tonumber(stock) <= 0 then return 0 end\n" +
            "redis.call('decr', key)\n" +
            "return 1";

    private final SeckillSessionMapper sessionMapper;
    private final SeckillItemMapper itemMapper;
    private final StringRedisTemplate redisTemplate;
    private final RocketMQTemplate rocketMQTemplate;
    private final DefaultRedisScript<Long> deductScript = new DefaultRedisScript<>(LUA_DEDUCT, Long.class);

    @Override
    public SeckillSession createSession(SeckillSession session) {
        session.setMerchantId(null);
        sessionMapper.insert(session);
        return session;
    }

    @Override
    public SeckillSession createSession(SeckillSession session, Long merchantId) {
        session.setMerchantId(MerchantTenantSupport.requireMerchantId(merchantId, SeckillErrorCode.SECKILL_FORBIDDEN));
        sessionMapper.insert(session);
        return session;
    }

    @Override
    public List<SeckillSession> listSessions() {
        return sessionMapper.selectList(new LambdaQueryWrapper<SeckillSession>()
                .orderByDesc(SeckillSession::getStartTime));
    }

    @Override
    public Page<SeckillSession> listSessions(int page, int size) {
        return sessionMapper.selectPage(new Page<>(page, size), new LambdaQueryWrapper<SeckillSession>()
                .orderByDesc(SeckillSession::getStartTime));
    }

    @Override
    public Page<SeckillSession> listSessionsByMerchant(Long merchantId, int page, int size) {
        Long scopedMerchantId = MerchantTenantSupport.requireMerchantId(merchantId, SeckillErrorCode.SECKILL_FORBIDDEN);
        return sessionMapper.selectPage(new Page<>(page, size), new LambdaQueryWrapper<SeckillSession>()
                .eq(SeckillSession::getMerchantId, scopedMerchantId)
                .orderByDesc(SeckillSession::getStartTime));
    }

    @Override
    public List<SeckillSession> activeSessions() {
        LocalDateTime now = LocalDateTime.now();
        return sessionMapper.selectList(new LambdaQueryWrapper<SeckillSession>()
                .le(SeckillSession::getStartTime, now)
                .ge(SeckillSession::getEndTime, now)
                .orderByAsc(SeckillSession::getStartTime));
    }

    @Override
    @Transactional
    public SeckillItem createItem(SeckillItem item) {
        validateStock(item);
        item.setMerchantId(null);
        itemMapper.insert(item);
        preloadStock(item.getId());
        return item;
    }

    @Override
    @Transactional
    public SeckillItem createItem(SeckillItem item, Long merchantId) {
        validateStock(item);
        Long scopedMerchantId = MerchantTenantSupport.requireMerchantId(merchantId, SeckillErrorCode.SECKILL_FORBIDDEN);
        SeckillSession session = sessionMapper.selectById(item.getSessionId());
        if (session == null) {
            throw new BusinessException(SeckillErrorCode.SESSION_NOT_FOUND);
        }
        MerchantTenantSupport.requireMerchantScope("merchant", scopedMerchantId, session.getMerchantId(), SeckillErrorCode.SECKILL_FORBIDDEN);
        item.setMerchantId(scopedMerchantId);
        itemMapper.insert(item);
        preloadStock(item.getId());
        return item;
    }

    @Override
    public List<SeckillItem> listItems(Long sessionId) {
        return itemMapper.selectList(new LambdaQueryWrapper<SeckillItem>()
                .eq(sessionId != null, SeckillItem::getSessionId, sessionId)
                .eq(SeckillItem::getStatus, 1)
                .orderByDesc(SeckillItem::getCreatedAt));
    }

    @Override
    public Page<SeckillItem> listItems(Long sessionId, int page, int size) {
        return itemMapper.selectPage(new Page<>(page, size), new LambdaQueryWrapper<SeckillItem>()
                .eq(sessionId != null, SeckillItem::getSessionId, sessionId)
                .eq(SeckillItem::getStatus, 1)
                .orderByDesc(SeckillItem::getCreatedAt));
    }

    @Override
    public Page<SeckillItem> listItemsByMerchant(Long merchantId, Long sessionId, int page, int size) {
        Long scopedMerchantId = MerchantTenantSupport.requireMerchantId(merchantId, SeckillErrorCode.SECKILL_FORBIDDEN);
        return itemMapper.selectPage(new Page<>(page, size), new LambdaQueryWrapper<SeckillItem>()
                .eq(SeckillItem::getMerchantId, scopedMerchantId)
                .eq(sessionId != null, SeckillItem::getSessionId, sessionId)
                .orderByDesc(SeckillItem::getCreatedAt));
    }

    @Override
    @Transactional
    public long placeOrder(Long itemId, Long userId) {
        SeckillItem item = itemMapper.selectById(itemId);
        if (item == null || item.getStatus() == 0) {
            throw new BusinessException(SeckillErrorCode.ITEM_NOT_FOUND);
        }

        SeckillSession session = sessionMapper.selectById(item.getSessionId());
        if (session == null) {
            throw new BusinessException(SeckillErrorCode.SESSION_NOT_FOUND);
        }
        LocalDateTime now = LocalDateTime.now();
        if (now.isBefore(session.getStartTime()) || now.isAfter(session.getEndTime())) {
            throw new BusinessException(SeckillErrorCode.SESSION_NOT_ACTIVE);
        }

        String stockKey = STOCK_KEY_PREFIX + itemId;
        Long result = redisTemplate.execute(deductScript, List.of(stockKey));
        if (result == null || result == 0) {
            throw new BusinessException(SeckillErrorCode.STOCK_INSUFFICIENT);
        }

        int rows;
        try {
            rows = itemMapper.update(null,
                    new LambdaUpdateWrapper<SeckillItem>()
                            .eq(SeckillItem::getId, itemId)
                            .gt(SeckillItem::getRemainingCount, 0)
                            .setSql("remaining_count = remaining_count - 1"));
        } catch (RuntimeException databaseFailure) {
            restoreRedisReservation(itemId, stockKey, databaseFailure);
            throw databaseFailure;
        }
        if (rows == 0) {
            restoreRedisReservation(itemId, stockKey, null);
            throw new BusinessException(SeckillErrorCode.STOCK_INSUFFICIENT);
        }

        SeckillOrderMessage message = new SeckillOrderMessage(
                itemId, userId, item.getSkuId(), item.getSeckillPrice());
        try {
            rocketMQTemplate.syncSend("seckill-order", message);
        } catch (RuntimeException sendFailure) {
            restoreRedisReservation(itemId, stockKey, sendFailure);
            throw sendFailure;
        }
        log.info("Seckill order placed: itemId={}, userId={}", itemId, userId);

        return result;
    }

    private void validateStock(SeckillItem item) {
        if (item == null || item.getStockCount() == null || item.getRemainingCount() == null
                || item.getStockCount() < 0 || item.getRemainingCount() < 0
                || item.getRemainingCount() > item.getStockCount()) {
            throw new BusinessException(SeckillErrorCode.INVALID_STOCK);
        }
    }

    private void restoreRedisReservation(Long itemId, String stockKey, RuntimeException failure) {
        try {
            Long restored = redisTemplate.opsForValue().increment(stockKey);
            if (restored == null) {
                log.error("Seckill stock compensation returned no result: itemId={}", itemId);
            }
        } catch (RuntimeException compensationFailure) {
            if (failure != null) failure.addSuppressed(compensationFailure);
            log.error("Failed to restore seckill stock after reservation failure: itemId={}", itemId,
                    compensationFailure);
        }
    }

    @Override
    public void preloadStock(Long itemId) {
        SeckillItem item = itemMapper.selectById(itemId);
        if (item != null) {
            String key = STOCK_KEY_PREFIX + itemId;
            redisTemplate.opsForValue().set(key, String.valueOf(item.getRemainingCount()));
            log.info("Stock preloaded: {} -> {}", key, item.getRemainingCount());
        }
    }
}
