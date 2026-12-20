package com.ecommerce.auth.consumer;

import com.ecommerce.auth.service.impl.MerchantAccountProvisioningService;
import com.ecommerce.common.dto.MerchantApprovedMessage;
import lombok.extern.slf4j.Slf4j;
import org.apache.rocketmq.spring.annotation.RocketMQMessageListener;
import org.apache.rocketmq.spring.core.RocketMQListener;
import org.springframework.stereotype.Component;

@Slf4j
@Component
@RocketMQMessageListener(
    topic = "merchant-approved",
    consumerGroup = "${spring.application.name}-consumer"
)
public class MerchantApprovedConsumer implements RocketMQListener<MerchantApprovedMessage> {

    private final MerchantAccountProvisioningService provisioningService;

    public MerchantApprovedConsumer(MerchantAccountProvisioningService provisioningService) {
        this.provisioningService = provisioningService;
    }

    @Override
    public void onMessage(MerchantApprovedMessage msg) {
        log.info("MQ merchant-approved: id={}", msg.getMerchantId());
        provisioningService.provisionFromApproval(msg.getMerchantId());
    }
}
