package com.ecommerce.order.internalapi;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.ecommerce.common.constant.OrderStatus;
import com.ecommerce.common.dto.OrderInternalVO;
import com.ecommerce.common.dto.OrderMemberVO;
import com.ecommerce.common.dto.ReconOrderVO;
import com.ecommerce.common.dto.SkuBatchVO;
import com.ecommerce.common.result.BusinessException;
import com.ecommerce.common.result.Result;
import com.ecommerce.order.client.ProductSpuClient;
import com.ecommerce.order.common.OrderErrorCode;
import com.ecommerce.order.entity.Order;
import com.ecommerce.order.entity.OrderItem;
import com.ecommerce.order.lifecycle.policy.OrderPaymentWindow;
import com.ecommerce.order.mapper.OrderItemMapper;
import com.ecommerce.order.mapper.OrderMapper;
import com.ecommerce.order.query.scope.OrderMerchantScope;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

import java.time.LocalDateTime;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.stream.Collectors;

@Service
@RequiredArgsConstructor
class OrderInternalApiImpl implements OrderInternalApi {
    private final OrderMapper orderMapper;
    private final OrderItemMapper orderItemMapper;
    private final ProductSpuClient productSpuClient;
    private final OrderMerchantScope merchantScope;
    private final OrderPaymentWindow paymentWindow;

    @Override
    public Optional<OrderInternalVO> paymentSnapshot(String orderNo, Long buyerId) {
        return Optional.ofNullable(orderMapper.selectOne(new LambdaQueryWrapper<Order>()
                        .eq(Order::getOrderNo, orderNo).eq(Order::getUserId, buyerId)))
                .map(this::orderSnapshot);
    }

    @Override
    public Optional<OrderInternalVO> shippingSnapshot(Long orderId) {
        Order order = orderMapper.selectById(orderId);
        if (order == null) {
            return Optional.empty();
        }

        OrderInternalVO view = orderSnapshot(order);
        List<OrderItem> items = orderItemMapper.selectList(
                new LambdaQueryWrapper<OrderItem>().eq(OrderItem::getOrderId, order.getId()));
        List<OrderItem> legacy = items.stream()
                .filter(item -> !Boolean.TRUE.equals(item.getMerchantScopeRecorded())).toList();
        Map<Long, Long> merchantMap = loadMerchantMap(legacy);
        view.setItems(items.stream().map(item -> {
            OrderInternalVO.OrderItemSnapshot snapshot = new OrderInternalVO.OrderItemSnapshot();
            snapshot.setOrderItemId(item.getId());
            snapshot.setSkuId(item.getSkuId());
            snapshot.setMerchantId(Boolean.TRUE.equals(item.getMerchantScopeRecorded())
                    ? item.getMerchantId() : merchantMap.get(item.getSkuId()));
            snapshot.setQuantity(item.getQuantity());
            return snapshot;
        }).toList());
        List<Long> owners = view.getItems().stream().map(OrderInternalVO.OrderItemSnapshot::getMerchantId)
                .distinct().toList();
        view.setMerchantId(owners.size() == 1 ? owners.getFirst() : null);
        return Optional.of(view);
    }

    @Override
    public Optional<OrderMemberVO> memberSnapshot(String orderNo) {
        Order order = orderMapper.selectOne(new LambdaQueryWrapper<Order>().eq(Order::getOrderNo, orderNo));
        if (order == null) {
            return Optional.empty();
        }
        OrderMemberVO view = new OrderMemberVO();
        view.setId(order.getId());
        view.setOrderNo(order.getOrderNo());
        view.setUserId(order.getUserId());
        view.setTotalAmount(order.getTotalAmount());
        view.setOriginalAmount(order.getOriginalAmount());
        view.setPointsUsed(order.getPointsUsed());
        view.setPointsDeductionAmount(order.getPointsDeductionAmount());
        view.setPointsDeductionRatio(order.getPointsDeductionRatio());
        view.setStatus(order.getStatus());
        return Optional.of(view);
    }

    @Override
    public boolean reviewEligible(Long orderId, Long buyerId, Long spuId) {
        Order order = orderMapper.selectById(orderId);
        return order != null && Objects.equals(order.getUserId(), buyerId)
                && Integer.valueOf(OrderStatus.COMPLETED).equals(order.getStatus())
                && orderItemMapper.exists(new LambdaQueryWrapper<OrderItem>()
                        .eq(OrderItem::getOrderId, orderId).eq(OrderItem::getSpuId, spuId));
    }

    @Override
    public List<String> merchantOrderNumbers(Long merchantId) {
        // Merchant finance endpoints operate on whole payment records.
        List<Long> merchantSpuIds = merchantScope.loadMerchantSpuIds(merchantId);
        List<Long> orderIds = merchantScope.loadMerchantOrderIds(merchantId, merchantSpuIds);
        if (orderIds.isEmpty()) {
            return Collections.emptyList();
        }
        List<Order> orders = orderMapper.selectList(new LambdaQueryWrapper<Order>().in(Order::getId, orderIds));
        Map<Long, List<OrderItem>> items = orders.isEmpty() ? Map.of()
                : orderItemMapper.findByOrderIds(orders.stream().map(Order::getId).toList())
                        .stream().collect(Collectors.groupingBy(OrderItem::getOrderId));
        return orders.stream()
                .filter(order -> merchantScope.entirelyOwned(items.getOrDefault(order.getId(), List.of()), merchantId, merchantSpuIds))
                .map(Order::getOrderNo)
                .filter(Objects::nonNull)
                .distinct()
                .collect(Collectors.toList());
    }

    @Override
    public boolean merchantOwnsEntireOrder(Long merchantId, String orderNo) {
        Order order = orderMapper.selectOne(new LambdaQueryWrapper<Order>().eq(Order::getOrderNo, orderNo));
        if (order == null) return false;
        try {
            merchantScope.requireEntireOwnership(merchantId, order.getId());
            return true;
        } catch (BusinessException denied) {
            if (denied.getErrorCode() != OrderErrorCode.ORDER_FORBIDDEN) throw denied;
            return false;
        }
    }

    @Override
    public List<ReconOrderVO> reconciliationByCreatedAt(LocalDateTime start, LocalDateTime end) {
        return orderMapper.findForReconciliation(start, end).stream().map(this::reconRow).collect(Collectors.toList());
    }

    @Override
    public Result<List<ReconOrderVO>> reconciliationByOrderNumbers(List<String> orderNos) {
        if (orderNos.isEmpty() || orderNos.size() > 100) {
            return Result.fail(400, "invalid order number batch");
        }
        return Result.ok(orderMapper.selectList(new LambdaQueryWrapper<Order>().in(Order::getOrderNo, orderNos))
                .stream().map(this::reconRow).toList());
    }

    private ReconOrderVO reconRow(Order order) {
        ReconOrderVO row = new ReconOrderVO();
        row.setOrderNo(order.getOrderNo());
        row.setAmount(order.getTotalAmount());
        row.setStatus(order.getStatus());
        row.setUpdatedAt(order.getUpdatedAt());
        return row;
    }

    private OrderInternalVO orderSnapshot(Order order) {
        OrderInternalVO view = new OrderInternalVO();
        view.setId(order.getId());
        view.setOrderNo(order.getOrderNo());
        view.setUserId(order.getUserId());
        view.setTotalAmount(order.getTotalAmount());
        view.setOriginalAmount(order.getOriginalAmount());
        view.setPointsUsed(order.getPointsUsed());
        view.setPointsDeductionAmount(order.getPointsDeductionAmount());
        view.setPointsDeductionRatio(order.getPointsDeductionRatio());
        view.setStatus(order.getStatus());
        view.setPaymentExpiresAt(paymentWindow.expiresAt(order.getCreatedAt()));
        return view;
    }

    private Map<Long, Long> loadMerchantMap(List<OrderItem> items) {
        List<Long> skuIds = items.stream()
                .map(OrderItem::getSkuId)
                .filter(Objects::nonNull)
                .distinct()
                .toList();
        if (skuIds.isEmpty()) {
            return Map.of();
        }
        Result<List<SkuBatchVO>> response = productSpuClient.batchQuerySkus(skuIds);
        if (response == null || response.getCode() != 200 || response.getData() == null) {
            return Map.of();
        }
        return response.getData().stream()
                .filter(sku -> sku != null && sku.getSkuId() != null && sku.getMerchantId() != null)
                .collect(Collectors.toMap(
                        SkuBatchVO::getSkuId,
                        SkuBatchVO::getMerchantId,
                        (left, right) -> left));
    }
}
