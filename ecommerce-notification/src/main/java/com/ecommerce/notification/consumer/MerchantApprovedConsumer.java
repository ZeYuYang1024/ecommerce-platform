package com.ecommerce.notification.consumer;

import com.ecommerce.common.dto.MerchantApprovedMessage;
import com.ecommerce.notification.service.impl.MerchantApprovalNotifications;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.apache.rocketmq.spring.annotation.RocketMQMessageListener;
import org.apache.rocketmq.spring.core.RocketMQListener;
import org.springframework.stereotype.Component;

@Slf4j
@Component
@RequiredArgsConstructor
@RocketMQMessageListener(
    topic = "merchant-approved",
    consumerGroup = "${rocketmq.consumer.group}-merchant-approved"
)
public class MerchantApprovedConsumer implements RocketMQListener<MerchantApprovedMessage> {

    private final MerchantApprovalNotifications approvals;

    @Override
    public void onMessage(MerchantApprovedMessage msg) {
        log.info("Merchant approved: merchantId={}", msg.getMerchantId());
        approvals.receive(msg);
    }
}
