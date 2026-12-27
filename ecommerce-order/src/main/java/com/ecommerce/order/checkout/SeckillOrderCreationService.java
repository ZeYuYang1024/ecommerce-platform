package com.ecommerce.order.checkout;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.ecommerce.common.constant.OrderStatus;
import com.ecommerce.common.dto.OrderInventoryMessage;
import com.ecommerce.common.dto.OrderItemMessage;
import com.ecommerce.common.dto.SeckillOrderMessage;
import com.ecommerce.common.outbox.OutboxService;
import com.ecommerce.common.util.SnowflakeUtils;
import com.ecommerce.order.entity.Order;
import com.ecommerce.order.entity.OrderItem;
import com.ecommerce.order.mapper.OrderItemMapper;
import com.ecommerce.order.mapper.OrderMapper;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.util.List;
import java.util.Objects;

@Service
@RequiredArgsConstructor
class SeckillOrderCreationService implements OrderCheckout.SeckillIntake {
    @org.springframework.beans.factory.annotation.Autowired(required=false)
    private LegacyScope routes;
    private final OrderMapper orders;
    private final OrderItemMapper items;
    private final OutboxService outbox;

    @Override
    @Transactional
    public void accept(SeckillOrderMessage message) {
        validate(message);
        Order existing = orders.selectOne(new LambdaQueryWrapper<Order>()
                .eq(Order::getOrderNo, message.getOrderNo()));
        if (existing != null) {
            if (!Objects.equals(existing.getUserId(), message.getUserId())
                    || !Objects.equals(existing.getCheckoutFingerprint(), message.getCheckoutFingerprint())) {
                throw new IllegalStateException("Seckill order number was reused with different data");
            }
            return;
        }

        Order order = new Order();
        order.setId(SnowflakeUtils.nextId());
        order.setOrderNo(message.getOrderNo());
        order.setClientRequestId(message.getClientRequestId());
        order.setCheckoutFingerprint(message.getCheckoutFingerprint());
        order.setSeckillItemId(message.getItemId());
        order.setUserId(message.getUserId());
        order.setTotalAmount(message.getSeckillPrice());
        order.setOriginalAmount(message.getSeckillPrice());
        order.setCouponDiscountAmount(BigDecimal.ZERO.setScale(2));
        order.setPointsUsed(0);
        order.setPointsDeductionAmount(BigDecimal.ZERO.setScale(2));
        order.setStatus(OrderStatus.PENDING);
        order.setInventoryReserved(false);
        order.setReceiverName(message.getReceiverName());
        order.setReceiverPhone(message.getReceiverPhone());
        order.setReceiverAddress(message.getReceiverAddress());
        if (routes != null) routes.seckill(order);
        orders.insert(order);

        OrderItem item = new OrderItem();
        item.setId(SnowflakeUtils.nextId());
        item.setOrderId(order.getId());
        item.setOrderNo(order.getOrderNo());
        item.setSkuId(message.getSkuId());
        item.setSpuId(message.getSpuId());
        item.setMerchantId(message.getMerchantId());
        item.setMerchantScopeRecorded(true);
        item.setName(message.getItemName());
        item.setPrice(message.getSeckillPrice());
        item.setQuantity(1);
        item.setTotalPrice(message.getSeckillPrice());
        items.insert(item);

        outbox.enqueue("order", order.getOrderNo(), "order-created",
                new OrderInventoryMessage(order.getOrderNo(), SnowflakeUtils.nextIdStr(),
                        "order-created:" + order.getOrderNo(),
                        List.of(new OrderItemMessage(message.getSkuId(), 1))));
    }

    private void validate(SeckillOrderMessage message) {
        if (message == null || message.getOrderNo() == null || message.getUserId() == null
                || message.getItemId() == null || message.getSkuId() == null || message.getSpuId() == null
                || message.getClientRequestId() == null || message.getCheckoutFingerprint() == null
                || message.getItemName() == null || message.getSeckillPrice() == null
                || message.getSeckillPrice().signum() < 0 || message.getReceiverName() == null
                || message.getReceiverPhone() == null || message.getReceiverAddress() == null) {
            throw new IllegalArgumentException("Invalid seckill order message");
        }
    }
}
