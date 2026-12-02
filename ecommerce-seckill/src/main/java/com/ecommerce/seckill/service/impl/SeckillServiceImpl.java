package com.ecommerce.seckill.service.impl;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.ecommerce.common.dto.SeckillOrderMessage;
import com.ecommerce.common.result.BusinessException;
import com.ecommerce.common.tenant.MerchantTenantSupport;
import com.ecommerce.common.util.AfterCommitExecutor;
import com.ecommerce.seckill.common.SeckillErrorCode;
import com.ecommerce.seckill.client.MerchantSalesClient;
import com.ecommerce.seckill.client.ProductSalesClient;
import com.ecommerce.seckill.entity.SeckillItem;
import com.ecommerce.seckill.entity.SeckillSession;
import com.ecommerce.seckill.entity.SeckillStockRelease;
import com.ecommerce.seckill.mapper.SeckillItemMapper;
import com.ecommerce.seckill.mapper.SeckillSessionMapper;
import com.ecommerce.seckill.mapper.SeckillStockReleaseMapper;
import com.ecommerce.seckill.service.SeckillService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.apache.rocketmq.spring.core.RocketMQTemplate;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.DefaultRedisScript;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.LocalDateTime;
import java.util.HexFormat;
import java.util.List;
import java.util.Locale;

@Slf4j
@Service
@RequiredArgsConstructor
public class SeckillServiceImpl implements SeckillService {

    private static final String STOCK_KEY_PREFIX = "seckill:stock:";
    private static final int SESSION_ENDED = 2;

    private static final String LUA_DEDUCT = """
            local existing = redis.call('get', KEYS[2])
            if existing then
                if existing == ARGV[1] then return 2 else return -1 end
            end
            if ARGV[2] == 'false' then return -2 end
            local stock = redis.call('get', KEYS[1])
            if not stock or tonumber(stock) <= 0 then return 0 end
            redis.call('decr', KEYS[1])
            redis.call('set', KEYS[2], ARGV[1])
            return 1
            """;
    private static final String LUA_RESTORE_RESERVATION = """
            local existing = redis.call('get', KEYS[2])
            if existing ~= ARGV[1] then return 0 end
            redis.call('incr', KEYS[1])
            redis.call('del', KEYS[2])
            return 1
            """;
    private static final String LUA_RELEASE_ORDER = """
            if redis.call('exists', KEYS[2]) == 1 then return 0 end
            if redis.call('exists', KEYS[1]) == 1 then
                local stock = tonumber(redis.call('get', KEYS[1]))
                if stock < tonumber(ARGV[1]) then redis.call('incr', KEYS[1]) end
            end
            redis.call('set', KEYS[2], '1')
            return 1
            """;

    private final SeckillSessionMapper sessionMapper;
    private final SeckillItemMapper itemMapper;
    private final SeckillStockReleaseMapper stockReleaseMapper;
    private final StringRedisTemplate redisTemplate;
    private final MerchantSalesClient merchantSales;
    private final ProductSalesClient productSales;
    private final RocketMQTemplate rocketMQTemplate;
    private final DefaultRedisScript<Long> deductScript = new DefaultRedisScript<>(LUA_DEDUCT, Long.class);
    private final DefaultRedisScript<Long> restoreScript = new DefaultRedisScript<>(LUA_RESTORE_RESERVATION, Long.class);
    private final DefaultRedisScript<Long> releaseOrderScript = new DefaultRedisScript<>(LUA_RELEASE_ORDER, Long.class);

    private boolean isMerchantSelling(Long merchantId) {
        if (merchantId == null) return true;
        var result = merchantSales.isSelling(merchantId);
        return result != null && result.getCode() == 200 && Boolean.TRUE.equals(result.getData());
    }

    private boolean saleAllowed(SeckillItem item) {
        try {
            if (!isMerchantSelling(item.getMerchantId())) return false;
            var result = productSales.isSkuMerchantSelling(item.getSkuId());
            return result != null && result.getCode() == 200 && Boolean.TRUE.equals(result.getData());
        } catch (RuntimeException unavailable) {
            log.warn("Cannot verify seckill sale eligibility for SKU {}", item.getSkuId());
            return false;
        }
    }

    @Override
    public SeckillSession createSession(SeckillSession session) {
        session.setMerchantId(null);
        sessionMapper.insert(session);
        return session;
    }

    @Override
    public SeckillSession createSession(SeckillSession session, Long merchantId) {
        session.setMerchantId(MerchantTenantSupport.requireMerchantId(merchantId, SeckillErrorCode.SECKILL_FORBIDDEN));
        if (!isMerchantSelling(merchantId)) throw new BusinessException(SeckillErrorCode.SECKILL_FORBIDDEN);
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
                .orderByDesc(SeckillSession::getStartTime, SeckillSession::getId));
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
        return sessionMapper.selectList(activeSessionQuery());
    }

    @Override
    public Page<SeckillSession> activeSessions(int page, int size) {
        return sessionMapper.selectPage(new Page<>(page, size), activeSessionQuery());
    }

    private LambdaQueryWrapper<SeckillSession> activeSessionQuery() {
        LocalDateTime now = LocalDateTime.now();
        return new LambdaQueryWrapper<SeckillSession>()
                .le(SeckillSession::getStartTime, now)
                .ge(SeckillSession::getEndTime, now)
                .and(session -> session.ne(SeckillSession::getStatus, SESSION_ENDED)
                        .or().isNull(SeckillSession::getStatus))
                .orderByAsc(SeckillSession::getStartTime, SeckillSession::getId);
    }

    @Override
    public SeckillSession getSession(Long id) {
        SeckillSession session = sessionMapper.selectById(id);
        if (session == null) throw new BusinessException(SeckillErrorCode.SESSION_NOT_FOUND);
        return session;
    }

    @Override
    @Transactional
    public SeckillItem createItem(SeckillItem item) {
        validateStock(item);
        validatePrice(item);
        item.setMerchantId(null);
        itemMapper.insert(item);
        preloadStock(item.getId());
        return item;
    }

    @Override
    @Transactional
    public SeckillItem createItem(SeckillItem item, Long merchantId) {
        validateStock(item);
        validatePrice(item);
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
                .orderByDesc(SeckillItem::getCreatedAt, SeckillItem::getId));
    }

    @Override
    public SeckillItem getItem(Long sessionId, Long itemId) {
        SeckillItem item = itemMapper.selectOne(new LambdaQueryWrapper<SeckillItem>()
                .eq(SeckillItem::getId, itemId)
                .eq(SeckillItem::getSessionId, sessionId)
                .eq(SeckillItem::getStatus, 1));
        if (item == null) throw new BusinessException(SeckillErrorCode.ITEM_NOT_FOUND);
        return item;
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
    public String placeOrder(Long itemId, Long userId, String clientRequestId,
                             String receiverName, String receiverPhone, String receiverAddress) {
        SeckillItem item = itemMapper.selectById(itemId);
        if (item == null || item.getStatus() == 0) {
            throw new BusinessException(SeckillErrorCode.ITEM_NOT_FOUND);
        }

        SeckillSession session = sessionMapper.selectById(item.getSessionId());
        if (session == null) {
            throw new BusinessException(SeckillErrorCode.SESSION_NOT_FOUND);
        }
        validatePrice(item);
        boolean active = canPlaceOrder(item, session);
        String stockKey = STOCK_KEY_PREFIX + itemId;
        String requestKey = orderRequestKey(userId, clientRequestId);
        String requestDigest = digest(userId + ":" + clientRequestId);
        String orderNo = orderNoFromDigest(requestDigest);
        String scopedRequestId = "sk-" + requestDigest.substring(0, 32);
        String fingerprint = digest(itemId + "|" + receiverName + "|" + receiverPhone + "|" + receiverAddress);
        String reservationValue = fingerprint + "|" + orderNo;
        Long reservation = redisTemplate.execute(deductScript, List.of(stockKey, requestKey),
                reservationValue, Boolean.toString(active));
        if (reservation == null || reservation == 0) {
            throw new BusinessException(SeckillErrorCode.STOCK_INSUFFICIENT);
        }
        if (reservation == -2) {
            throw new BusinessException(SeckillErrorCode.SESSION_NOT_ACTIVE);
        }
        if (reservation < 0) throw new BusinessException(SeckillErrorCode.REQUEST_CONFLICT);

        boolean firstReservation = reservation == 1;
        if (firstReservation) {
            try {
                int rows = itemMapper.update(null,
                        new LambdaUpdateWrapper<SeckillItem>()
                                .eq(SeckillItem::getId, itemId)
                                .gt(SeckillItem::getRemainingCount, 0)
                                .setSql("remaining_count = remaining_count - 1"));
                if (rows == 0) {
                    throw new BusinessException(SeckillErrorCode.STOCK_INSUFFICIENT);
                }
            } catch (RuntimeException databaseFailure) {
                restoreRedisReservation(stockKey, requestKey, reservationValue);
                throw databaseFailure;
            }
        }

        SeckillOrderMessage message = new SeckillOrderMessage(orderNo, scopedRequestId, fingerprint,
                itemId, userId, item.getSkuId(), item.getSpuId(), item.getMerchantId(), item.getName(),
                item.getSeckillPrice(), receiverName, receiverPhone, receiverAddress);
        try {
            rocketMQTemplate.syncSend("seckill-order", message);
        } catch (RuntimeException sendFailure) {
            if (firstReservation) restoreRedisReservation(stockKey, requestKey, reservationValue);
            throw sendFailure;
        }
        log.info("Seckill order placed: itemId={}, userId={}", itemId, userId);

        return orderNo;
    }

    @Override
    public OrderRequestStatus findOrderRequest(Long userId, String clientRequestId, Long itemId) {
        String orderNo = orderNoFromDigest(digest(userId + ":" + clientRequestId));
        if (redisTemplate.opsForValue().get(orderRequestKey(userId, clientRequestId)) != null) {
            return new OrderRequestStatus(orderNo, true, false);
        }
        SeckillItem item = itemMapper.selectById(itemId);
        boolean canRetry = item != null && Integer.valueOf(1).equals(item.getStatus())
                && item.getRemainingCount() != null && item.getRemainingCount() > 0
                && item.getSeckillPrice() != null && item.getSeckillPrice().signum() >= 0
                && canPlaceOrder(item, sessionMapper.selectById(item.getSessionId()));
        return new OrderRequestStatus(orderNo, false, canRetry);
    }

    private boolean canPlaceOrder(SeckillItem item, SeckillSession session) {
        LocalDateTime now = LocalDateTime.now();
        return session != null && session.getStartTime() != null && session.getEndTime() != null
                && !Integer.valueOf(SESSION_ENDED).equals(session.getStatus())
                && !now.isBefore(session.getStartTime()) && !now.isAfter(session.getEndTime())
                && saleAllowed(item);
    }

    private String orderRequestKey(Long userId, String clientRequestId) {
        return "seckill:request:" + userId + ":" + clientRequestId;
    }

    private String orderNoFromDigest(String digest) {
        return "SK" + digest.substring(0, 30).toUpperCase(Locale.ROOT);
    }

    private void validateStock(SeckillItem item) {
        if (item == null || item.getStockCount() == null || item.getRemainingCount() == null
                || item.getStockCount() < 0 || item.getRemainingCount() < 0
                || item.getRemainingCount() > item.getStockCount()) {
            throw new BusinessException(SeckillErrorCode.INVALID_STOCK);
        }
    }

    private void validatePrice(SeckillItem item) {
        if (item.getSeckillPrice() == null || item.getSeckillPrice().signum() < 0) {
            throw new BusinessException(SeckillErrorCode.INVALID_PRICE);
        }
    }

    @Override
    @Transactional
    public void releaseOrderStock(Long itemId, String orderNo) {
        SeckillItem item = itemMapper.selectById(itemId);
        if (item == null) {
            throw new BusinessException(SeckillErrorCode.ITEM_NOT_FOUND);
        }
        if (recordStockRelease(itemId, orderNo)) {
            itemMapper.update(null, new LambdaUpdateWrapper<SeckillItem>()
                    .eq(SeckillItem::getId, itemId)
                    .apply("remaining_count < stock_count")
                    .setSql("remaining_count = remaining_count + 1"));
        }
        AfterCommitExecutor.run(() -> {
            Long released = redisTemplate.execute(releaseOrderScript,
                    List.of(STOCK_KEY_PREFIX + itemId, "seckill:released:" + orderNo), item.getStockCount());
            if (released == null) {
                throw new IllegalStateException("Could not release seckill Redis stock");
            }
        });
    }

    private boolean recordStockRelease(Long itemId, String orderNo) {
        SeckillStockRelease release = new SeckillStockRelease();
        release.setOrderNo(orderNo);
        release.setItemId(itemId);
        try {
            stockReleaseMapper.insert(release);
            return true;
        } catch (DuplicateKeyException duplicateRelease) {
            return false;
        }
    }

    private void restoreRedisReservation(String stockKey, String requestKey, String reservationValue) {
        try {
            redisTemplate.execute(restoreScript, List.of(stockKey, requestKey), reservationValue);
        } catch (RuntimeException compensationFailure) {
            log.error("Failed to restore seckill stock reservation: requestKey={}", requestKey,
                    compensationFailure);
        }
    }

    private String digest(String value) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
                    .digest(value.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException unavailable) {
            throw new IllegalStateException(unavailable);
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
