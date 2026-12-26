package com.ecommerce.order.outboxoperations;

import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.ecommerce.common.outbox.OutboxMessage;
import com.ecommerce.common.outbox.OutboxQuery;
import com.ecommerce.common.outbox.OutboxService;
import com.ecommerce.common.outbox.OutboxSummary;
import com.ecommerce.order.dto.response.OutboxMessageVO;

import lombok.RequiredArgsConstructor;

import org.springframework.stereotype.Service;

@Service
@RequiredArgsConstructor
class OrderOutboxOperationsImpl implements OrderOutboxOperations {
    private final OutboxService outboxService;

    @Override
    public Page<OutboxMessageVO> messages(Filter filter, int page, int size) {
        Page<OutboxMessage> result = outboxService.queryMessages(orderQuery(filter), page, size);
        Page<OutboxMessageVO> voPage =
                new Page<>(result.getCurrent(), result.getSize(), result.getTotal());
        voPage.setRecords(result.getRecords().stream().map(this::toOutboxVO).toList());
        return voPage;
    }

    @Override
    public OutboxSummary summary(Filter filter) {
        return outboxService.summarize(orderQuery(filter));
    }

    @Override
    public int retryOne(Long messageId) {
        return outboxService.retryMessage(messageId) ? 1 : 0;
    }

    @Override
    public int retryBatch(Filter filter, int limit) {
        return outboxService.retryBatch(orderQuery(filter), limit);
    }

    private OutboxQuery orderQuery(Filter filter) {
        return new OutboxQuery("order", filter.topic(), filter.status(), filter.aggregateId());
    }

    private OutboxMessageVO toOutboxVO(OutboxMessage message) {
        OutboxMessageVO vo = new OutboxMessageVO();
        vo.setId(message.getId());
        vo.setAggregateId(message.getAggregateId());
        vo.setTopic(message.getTopic());
        vo.setStatus(message.getStatus());
        vo.setRetryCount(message.getRetryCount());
        vo.setNextRetryAt(message.getNextRetryAt());
        vo.setLastError(message.getLastError());
        vo.setCreatedAt(message.getCreatedAt());
        return vo;
    }
}
