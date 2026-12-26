package com.ecommerce.order.outboxoperations;

import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.ecommerce.common.outbox.OutboxSummary;
import com.ecommerce.order.dto.response.OutboxMessageVO;

public interface OrderOutboxOperations {
    record Filter(String topic, Integer status, String aggregateId) {}

    Page<OutboxMessageVO> messages(Filter filter, int page, int size);

    OutboxSummary summary(Filter filter);

    int retryOne(Long messageId);

    int retryBatch(Filter filter, int limit);
}
