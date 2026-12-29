package com.ecommerce.order.service;

import com.ecommerce.common.dto.AfterSaleRefundRequest;
import com.ecommerce.common.outbox.OutboxQuery;
import com.ecommerce.common.outbox.OutboxService;

record ManualRefundHistory(OutboxService outbox, String key) {
    static final String REJECTED_TOPIC = "manual-refund-rejected";

    ManualRefundHistory(OutboxService outbox, String orderNo, String requestId) {
        this(outbox, orderNo + ":" + requestId);
    }

    boolean rejected() {
        return exists(REJECTED_TOPIC);
    }

    boolean requested() {
        return exists(AfterSaleRefundRequest.TOPIC);
    }

    String state() {
        if (rejected()) return "REJECTED";
        return requested() ? "PENDING" : "UNKNOWN";
    }

    private boolean exists(String topic) {
        return !outbox.queryMessages(new OutboxQuery("manual-refund", topic, null, key), 1, 1).getRecords().isEmpty();
    }
}
