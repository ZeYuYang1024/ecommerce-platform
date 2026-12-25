package com.ecommerce.common.outbox;

import com.baomidou.mybatisplus.extension.plugins.pagination.Page;

import java.util.List;
import java.util.Optional;

public interface OutboxService {
    void enqueue(String aggregateType, String aggregateId, String topic, Object payload);

    void recordCompleted(String aggregateType, String aggregateId, String topic, Object payload);

    List<OutboxMessage> loadPendingBatch(int limit);

    /** Claims the candidate without changing the message snapshot. */
    Optional<OutboxLease> markSending(OutboxMessage message);

    /** Completion methods return false when the lease no longer matches the row. */
    boolean markSent(OutboxLease lease);

    boolean markFailed(OutboxLease lease, String error);

    boolean markPermanentlyFailed(OutboxLease lease, String error);

    Page<OutboxMessage> queryMessages(OutboxQuery query, int page, int size);

    OutboxSummary summarize(OutboxQuery query);

    boolean retryMessage(Long id);

    int retryBatch(OutboxQuery query, int limit);
}
