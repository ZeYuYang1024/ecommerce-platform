package com.ecommerce.order.outbox;

import com.ecommerce.common.dto.CouponReleaseMessage;
import com.ecommerce.common.outbox.OutboxService;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

@Service
public class CouponReleaseOutboxService {

    private final OutboxService outboxService;

    public CouponReleaseOutboxService(OutboxService outboxService) {
        this.outboxService = outboxService;
    }

    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public void enqueue(Long userCouponId, String orderNo) {
        outboxService.enqueue("order", orderNo, CouponReleaseMessage.TOPIC,
                new CouponReleaseMessage(userCouponId, orderNo));
    }
}
