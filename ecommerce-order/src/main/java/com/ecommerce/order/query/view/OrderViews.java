package com.ecommerce.order.query.view;

import com.ecommerce.common.constant.OrderStatus;
import com.ecommerce.order.client.dto.FulfillmentSummaryVO;
import com.ecommerce.order.dto.response.OrderSummaryVO;
import com.ecommerce.order.dto.response.OrderVO;
import com.ecommerce.order.entity.Order;
import com.ecommerce.order.entity.OrderItem;
import com.ecommerce.order.lifecycle.policy.OrderPaymentWindow;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;

@Component
@RequiredArgsConstructor
public class OrderViews {
    private final OrderPaymentWindow paymentWindow;

    public OrderVO created(Order order) {
        return toVO(order, List.of(), null);
    }

    public OrderVO replayed(Order order, List<OrderItem> items) {
        return toVO(order, items, null);
    }

    public OrderVO detail(Order order, List<OrderItem> items, FulfillmentSummaryVO fulfillment) {
        return toVO(order, items, fulfillment);
    }

    public OrderVO merchantView(Order order, List<OrderItem> visible, int totalItems,
                                FulfillmentSummaryVO fulfillment) {
        OrderVO view = toVO(order, visible, fulfillment);
        if (visible.size() != totalItems) {
            view.setMerchantManaged(false);
            view.setTotalAmount(null);
            view.setOriginalAmount(visible.stream().map(OrderItem::getTotalPrice)
                    .filter(Objects::nonNull).reduce(BigDecimal.ZERO, BigDecimal::add));
            view.setPointsUsed(null);
            view.setPointsDeductionAmount(null);
            view.setPointsDeductionRatio(null);
            view.setReceiverName(null);
            view.setReceiverPhone(null);
            view.setReceiverAddress(null);
        }
        return view;
    }

    private OrderVO toVO(Order order, List<OrderItem> items,
                           FulfillmentSummaryVO fulfillment) {
        OrderVO vo = new OrderVO();
        vo.setId(order.getId());
        vo.setOrderNo(order.getOrderNo());
        vo.setUserId(order.getUserId());
        vo.setUserCouponId(order.getUserCouponId());
        vo.setTotalAmount(order.getTotalAmount());
        vo.setOriginalAmount(order.getOriginalAmount());
        vo.setCouponDiscountAmount(order.getCouponDiscountAmount());
        vo.setPointsUsed(order.getPointsUsed());
        vo.setPointsDeductionAmount(order.getPointsDeductionAmount());
        vo.setPointsDeductionRatio(order.getPointsDeductionRatio());
        vo.setStatus(order.getStatus());
        vo.setStatusText(OrderStatus.text(order.getStatus()));
        vo.setInventoryReserved(Boolean.TRUE.equals(order.getInventoryReserved()));
        vo.setCompensationRefundPending(Integer.valueOf(OrderStatus.CANCELLED).equals(order.getStatus())
                && Boolean.TRUE.equals(order.getPaymentRefundRequired()));
        if (fulfillment != null) {
            vo.setFulfillmentStatus(fulfillment.getFulfillmentStatus());
            vo.setFulfillmentStatusText(fulfillment.getFulfillmentStatusText());
        }
        vo.setReceiverName(order.getReceiverName());
        vo.setReceiverPhone(order.getReceiverPhone());
        vo.setReceiverAddress(order.getReceiverAddress());
        vo.setCreatedAt(order.getCreatedAt());
        vo.setPaymentExpiresAt(paymentWindow.expiresAt(order.getCreatedAt()));

        List<OrderVO.OrderItemVO> itemVOs = new ArrayList<>();
        for (OrderItem item : items) {
            OrderVO.OrderItemVO iv = new OrderVO.OrderItemVO();
            iv.setId(item.getId());
            iv.setSkuId(item.getSkuId());
            iv.setSpuId(item.getSpuId());
            iv.setName(item.getName());
            iv.setImage(item.getImage());
            iv.setPrice(item.getPrice());
            iv.setQuantity(item.getQuantity());
            iv.setTotalPrice(item.getTotalPrice());
            itemVOs.add(iv);
        }
        vo.setItems(itemVOs);
        return vo;
    }

    public OrderSummaryVO summary(Order order, List<OrderItem> items) {
        OrderSummaryVO summary = new OrderSummaryVO();
        summary.setOrderNo(order.getOrderNo());
        summary.setTotalAmount(order.getTotalAmount());
        summary.setStatus(order.getStatus());
        summary.setStatusText(OrderStatus.text(order.getStatus()));
        summary.setCreatedAt(order.getCreatedAt());
        if (!items.isEmpty()) {
            OrderItem firstItem = items.getFirst();
            int itemCount = items.stream()
                    .map(OrderItem::getQuantity)
                    .filter(Objects::nonNull)
                    .mapToInt(Integer::intValue)
                    .sum();
            String firstItemName = firstItem.getName();
            summary.setFirstItemName(firstItemName);
            summary.setItemCount(itemCount);
            summary.setItemSummary(buildItemSummary(firstItemName, itemCount));
        }
        return summary;
    }

    private String buildItemSummary(String firstItemName, int itemCount) {
        if (firstItemName == null || firstItemName.isBlank()) {
            return null;
        }
        if (itemCount <= 1) {
            return firstItemName;
        }
        return firstItemName + " and " + itemCount + " items";
    }
}
