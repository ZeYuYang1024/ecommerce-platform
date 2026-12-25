package com.ecommerce.common.outbox;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.ecommerce.common.util.SnowflakeUtils;
import org.apache.ibatis.exceptions.PersistenceException;
import org.springframework.dao.DataAccessException;

import java.time.Clock;
import java.time.LocalDateTime;
import java.time.temporal.ChronoUnit;
import java.util.Comparator;
import java.util.List;
import java.util.Optional;
import java.util.function.Supplier;

public class OutboxServiceImpl implements OutboxService {

    private static final int DEFAULT_MAX_RETRY_COUNT = 20;
    private static final int MAX_BATCH_RETRY_LIMIT = 100;
    private static final int BASE_RETRY_DELAY_SECONDS = 5;
    private static final int MAX_RETRY_DELAY_SECONDS = 300;
    private static final int SEND_LEASE_SECONDS = 120;
    private static final int MAX_ERROR_LENGTH = 512;

    private final OutboxMapper outboxMapper;
    private final OutboxPayloadSerializer serializer;
    private final Clock clock;

    public OutboxServiceImpl(OutboxMapper outboxMapper, OutboxPayloadSerializer serializer) {
        this(outboxMapper, serializer, Clock.systemDefaultZone());
    }

    OutboxServiceImpl(OutboxMapper outboxMapper, OutboxPayloadSerializer serializer, Clock clock) {
        this.outboxMapper = outboxMapper;
        this.serializer = serializer;
        this.clock = clock;
    }

    @Override
    public void enqueue(String aggregateType, String aggregateId, String topic, Object payload) {
        insertMessage(aggregateType, aggregateId, topic, payload, OutboxStatus.PENDING);
    }

    @Override
    public void recordCompleted(String aggregateType, String aggregateId, String topic, Object payload) {
        insertMessage(aggregateType, aggregateId, topic, payload, OutboxStatus.SENT);
    }

    private void insertMessage(String aggregateType, String aggregateId, String topic, Object payload, OutboxStatus status) {
        OutboxMessage message = new OutboxMessage();
        message.setId(SnowflakeUtils.nextId());
        message.setAggregateType(aggregateType);
        message.setAggregateId(aggregateId);
        message.setTopic(topic);
        message.setPayloadJson(serializer.toJson(payload));
        message.setStatus(status.getCode());
        message.setRetryCount(0);
        message.setMaxRetryCount(DEFAULT_MAX_RETRY_COUNT);
        message.setNextRetryAt(now());
        persist("insertMessage", () -> outboxMapper.insert(message));
    }

    @Override
    public List<OutboxMessage> loadPendingBatch(int limit) {
        Page<OutboxMessage> page = new Page<>(1, Math.max(limit, 1), false);
        LambdaQueryWrapper<OutboxMessage> wrapper = new LambdaQueryWrapper<OutboxMessage>()
                .in(OutboxMessage::getStatus, OutboxStatus.PENDING.getCode(),
                        OutboxStatus.FAILED.getCode(), OutboxStatus.SENDING.getCode())
                .le(OutboxMessage::getNextRetryAt, now())
                .apply("retry_count < max_retry_count")
                .orderByAsc(OutboxMessage::getId);
        return persist("loadPendingBatch", () -> outboxMapper.selectPage(page, wrapper)).getRecords();
    }

    @Override
    public Optional<OutboxLease> markSending(OutboxMessage message) {
        LocalDateTime now = now();
        OutboxLease lease = new OutboxLease(message.getId(), now.plusSeconds(SEND_LEASE_SECONDS), message.getRetryCount());
        LambdaUpdateWrapper<OutboxMessage> update = new LambdaUpdateWrapper<OutboxMessage>()
                .set(OutboxMessage::getStatus, OutboxStatus.SENDING.getCode())
                .set(OutboxMessage::getNextRetryAt, lease.leaseUntil())
                .eq(OutboxMessage::getId, lease.messageId())
                .eq(OutboxMessage::getStatus, message.getStatus())
                .in(OutboxMessage::getStatus, OutboxStatus.PENDING.getCode(),
                        OutboxStatus.FAILED.getCode(), OutboxStatus.SENDING.getCode())
                .eq(OutboxMessage::getRetryCount, lease.retryCount())
                .eq(OutboxMessage::getNextRetryAt, message.getNextRetryAt())
                .le(OutboxMessage::getNextRetryAt, now)
                .apply("retry_count < max_retry_count");
        return persist("markSending", () -> outboxMapper.update(null, update)) == 1
                ? Optional.of(lease) : Optional.empty();
    }

    @Override
    public boolean markSent(OutboxLease lease) {
        LambdaUpdateWrapper<OutboxMessage> update = currentLease(lease)
                .set(OutboxMessage::getStatus, OutboxStatus.SENT.getCode())
                .set(OutboxMessage::getLastError, null);
        return persist("markSent", () -> outboxMapper.update(null, update)) == 1;
    }

    @Override
    public boolean markFailed(OutboxLease lease, String error) {
        int nextRetryCount = lease.retryCount() + 1;
        LambdaUpdateWrapper<OutboxMessage> update = currentLease(lease)
                .set(OutboxMessage::getStatus, OutboxStatus.FAILED.getCode())
                .set(OutboxMessage::getRetryCount, nextRetryCount)
                .set(OutboxMessage::getLastError, trimError(error))
                .set(OutboxMessage::getNextRetryAt, now().plusSeconds(retryDelaySeconds(nextRetryCount)));
        return persist("markFailed", () -> outboxMapper.update(null, update)) == 1;
    }

    @Override
    public boolean markPermanentlyFailed(OutboxLease lease, String error) {
        LambdaUpdateWrapper<OutboxMessage> update = currentLease(lease)
                .set(OutboxMessage::getStatus, OutboxStatus.FAILED.getCode())
                .set(OutboxMessage::getLastError, trimError(error))
                .set(OutboxMessage::getNextRetryAt, now())
                .setSql("retry_count = max_retry_count");
        return persist("markPermanentlyFailed", () -> outboxMapper.update(null, update)) == 1;
    }

    private LambdaUpdateWrapper<OutboxMessage> currentLease(OutboxLease lease) {
        return new LambdaUpdateWrapper<OutboxMessage>()
                .eq(OutboxMessage::getId, lease.messageId())
                .eq(OutboxMessage::getStatus, OutboxStatus.SENDING.getCode())
                .eq(OutboxMessage::getNextRetryAt, lease.leaseUntil())
                .eq(OutboxMessage::getRetryCount, lease.retryCount());
    }

    @Override
    public Page<OutboxMessage> queryMessages(OutboxQuery query, int page, int size) {
        Page<OutboxMessage> request = new Page<>(Math.max(page, 1), Math.max(size, 1));
        LambdaQueryWrapper<OutboxMessage> wrapper = buildQueryWrapper(query);
        return persist("queryMessages", () -> outboxMapper.selectPage(request, wrapper));
    }

    @Override
    public OutboxSummary summarize(OutboxQuery query) {
        LambdaQueryWrapper<OutboxMessage> wrapper = buildQueryWrapper(withoutStatus(query));
        List<OutboxMessage> messages = persist("summarize", () -> outboxMapper.selectList(wrapper));
        long pendingCount = countByStatus(messages, OutboxStatus.PENDING);
        long sendingCount = countByStatus(messages, OutboxStatus.SENDING);
        long sentCount = countByStatus(messages, OutboxStatus.SENT);
        long failedCount = countByStatus(messages, OutboxStatus.FAILED);
        long exhaustedCount = messages.stream()
                .filter(this::isExhausted)
                .count();
        LocalDateTime oldestRetryableCreatedAt = messages.stream()
                .filter(this::isRetryable)
                .map(OutboxMessage::getCreatedAt)
                .filter(createdAt -> createdAt != null)
                .min(Comparator.naturalOrder())
                .orElse(null);
        return new OutboxSummary(pendingCount, sendingCount, sentCount, failedCount,
                exhaustedCount, oldestRetryableCreatedAt);
    }

    @Override
    public boolean retryMessage(Long id) {
        LambdaUpdateWrapper<OutboxMessage> update = retryResetUpdate(now())
                .eq(OutboxMessage::getId, id)
                .in(OutboxMessage::getStatus, OutboxStatus.PENDING.getCode(), OutboxStatus.FAILED.getCode());
        return persist("retryMessage", () -> outboxMapper.update(null, update)) == 1;
    }

    @Override
    public int retryBatch(OutboxQuery query, int limit) {
        validateRetryBatch(query, limit);
        LocalDateTime now = now();
        LambdaUpdateWrapper<OutboxMessage> update = retryResetUpdate(now);
        applyQueryFilters(update, query);
        if (query.getStatus() == null) {
            update.in(OutboxMessage::getStatus, OutboxStatus.PENDING.getCode(), OutboxStatus.FAILED.getCode());
        } else if (query.getStatus() == OutboxStatus.SENDING.getCode()) {
            update.le(OutboxMessage::getNextRetryAt, now);
        }
        update.last("limit " + limit);
        return persist("retryBatch", () -> outboxMapper.update(null, update));
    }

    private int retryDelaySeconds(int retryCount) {
        int exponent = Math.max(0, retryCount - 1);
        long delay = (long) BASE_RETRY_DELAY_SECONDS * (1L << Math.min(exponent, 8));
        return (int) Math.min(delay, MAX_RETRY_DELAY_SECONDS);
    }

    private String trimError(String error) {
        if (error == null || error.length() <= MAX_ERROR_LENGTH) {
            return error;
        }
        return error.substring(0, MAX_ERROR_LENGTH);
    }

    private LambdaUpdateWrapper<OutboxMessage> retryResetUpdate(LocalDateTime now) {
        return new LambdaUpdateWrapper<OutboxMessage>()
                .set(OutboxMessage::getStatus, OutboxStatus.PENDING.getCode())
                .set(OutboxMessage::getRetryCount, 0)
                .set(OutboxMessage::getLastError, null)
                .set(OutboxMessage::getNextRetryAt, now);
    }

    private LocalDateTime now() {
        return LocalDateTime.now(clock).truncatedTo(ChronoUnit.SECONDS);
    }

    private <T> T persist(String operation, Supplier<T> action) {
        try {
            return action.get();
        } catch (DataAccessException | PersistenceException ex) {
            throw new OutboxPersistenceException(operation, ex);
        }
    }

    private long countByStatus(List<OutboxMessage> messages, OutboxStatus status) {
        return messages.stream()
                .filter(message -> Integer.valueOf(status.getCode()).equals(message.getStatus()))
                .count();
    }

    private boolean isExhausted(OutboxMessage message) {
        return Integer.valueOf(OutboxStatus.FAILED.getCode()).equals(message.getStatus())
                && message.getRetryCount() != null
                && message.getMaxRetryCount() != null
                && message.getRetryCount() >= message.getMaxRetryCount();
    }

    private boolean isRetryable(OutboxMessage message) {
        return Integer.valueOf(OutboxStatus.PENDING.getCode()).equals(message.getStatus())
                || Integer.valueOf(OutboxStatus.FAILED.getCode()).equals(message.getStatus());
    }

    private OutboxQuery withoutStatus(OutboxQuery query) {
        if (query == null) {
            return null;
        }
        return new OutboxQuery(query.getAggregateType(), query.getTopic(), null, query.getAggregateId());
    }

    private void validateRetryBatch(OutboxQuery query, int limit) {
        if (query == null || isUnfiltered(query)) {
            throw new IllegalArgumentException("retry batch requires a filter");
        }
        if (limit < 1 || limit > MAX_BATCH_RETRY_LIMIT) {
            throw new IllegalArgumentException("retry batch limit must be between 1 and " + MAX_BATCH_RETRY_LIMIT);
        }
        Integer status = query.getStatus();
        if (status != null && status != OutboxStatus.PENDING.getCode()
                && status != OutboxStatus.FAILED.getCode() && status != OutboxStatus.SENDING.getCode()) {
            throw new IllegalArgumentException("retry batch supports only PENDING, FAILED or expired SENDING");
        }
    }

    private boolean isUnfiltered(OutboxQuery query) {
        return query.getAggregateType() == null
                && query.getAggregateId() == null
                && query.getTopic() == null
                && query.getStatus() == null;
    }

    private LambdaQueryWrapper<OutboxMessage> buildQueryWrapper(OutboxQuery query) {
        LambdaQueryWrapper<OutboxMessage> wrapper = new LambdaQueryWrapper<>();
        applyQueryFilters(wrapper, query);
        return wrapper.orderByDesc(OutboxMessage::getCreatedAt)
                .orderByDesc(OutboxMessage::getId);
    }

    private void applyQueryFilters(LambdaQueryWrapper<OutboxMessage> wrapper, OutboxQuery query) {
        if (query == null) {
            return;
        }
        if (query.getAggregateType() != null) {
            wrapper.eq(OutboxMessage::getAggregateType, query.getAggregateType());
        }
        if (query.getAggregateId() != null) {
            wrapper.eq(OutboxMessage::getAggregateId, query.getAggregateId());
        }
        if (query.getTopic() != null) {
            wrapper.eq(OutboxMessage::getTopic, query.getTopic());
        }
        if (query.getStatus() != null) {
            wrapper.eq(OutboxMessage::getStatus, query.getStatus());
        }
    }

    private void applyQueryFilters(LambdaUpdateWrapper<OutboxMessage> wrapper, OutboxQuery query) {
        if (query == null) {
            return;
        }
        if (query.getAggregateType() != null) {
            wrapper.eq(OutboxMessage::getAggregateType, query.getAggregateType());
        }
        if (query.getAggregateId() != null) {
            wrapper.eq(OutboxMessage::getAggregateId, query.getAggregateId());
        }
        if (query.getTopic() != null) {
            wrapper.eq(OutboxMessage::getTopic, query.getTopic());
        }
        if (query.getStatus() != null) {
            wrapper.eq(OutboxMessage::getStatus, query.getStatus());
        }
    }
}
