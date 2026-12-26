package com.ecommerce.order.fulfillment;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.ecommerce.common.constant.OrderStatus;
import com.ecommerce.common.result.BusinessException;
import com.ecommerce.order.aftersale.interop.RefundShippingInterlock;
import com.ecommerce.order.common.OrderErrorCode;
import com.ecommerce.order.entity.Order;
import com.ecommerce.order.fulfillment.evidence.ShippingEvidence;
import com.ecommerce.order.mapper.OrderMapper;
import com.ecommerce.order.mapper.ShippingClaimMapper;

import lombok.RequiredArgsConstructor;

import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

import java.util.Objects;

@Component
@RequiredArgsConstructor
class OrderFulfillmentClaims implements OrderFulfillment.Claims {
    private final OrderMapper orders;
    private final ShippingClaimMapper shippingClaims;
    private final ShippingEvidence shippingEvidence;
    private final RefundShippingInterlock refundInterlock;

    @Override
    @Transactional
    public void claim(Long orderId, String shippingNo, Long shippingId, boolean managed) {
        // The order row serializes shipment claims with buyer applications.
        Order order =
                orders.selectOne(
                        new LambdaQueryWrapper<Order>()
                                .eq(Order::getId, orderId)
                                .last("FOR UPDATE"));
        if (order == null || !Objects.equals(order.getStatus(), OrderStatus.PAID)) {
            throw new BusinessException(OrderErrorCode.ORDER_NOT_PAID);
        }
        if (!Boolean.TRUE.equals(order.getInventoryReserved())) {
            throw new BusinessException(OrderErrorCode.ORDER_INVENTORY_UNCONFIRMED);
        }
        if (shippingEvidence.reconcileClaimsAndCheckOtherShipping(orderId, shippingNo)) {
            throw new BusinessException(OrderErrorCode.ORDER_ALREADY_SHIPPED);
        }
        if (refundInterlock.blocksShipping(orderId, order.getManualRefundKey())) {
            throw new BusinessException(OrderErrorCode.AFTER_SALE_BLOCKS_SHIPPING);
        }
        shippingClaims.claim(orderId, shippingNo, shippingId, managed);
    }

    @Override
    public void confirm(Long orderId, String shippingNo) {
        shippingClaims.confirm(orderId, shippingNo);
    }

    @Override
    public void releaseUnconfirmed(Long orderId, String shippingNo) {
        shippingClaims.release(orderId, shippingNo);
    }

    @Override
    public void releaseCancelled(Long orderId, String shippingNo) {
        shippingClaims.releaseManaged(orderId, shippingNo);
    }

    @Override
    public int releaseExpired(Long orderId) {
        return shippingEvidence.releaseExpired(orderId);
    }
}
