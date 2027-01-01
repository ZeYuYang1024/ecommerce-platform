package com.ecommerce.order.query;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.ecommerce.common.result.BusinessException;
import com.ecommerce.common.result.Result;
import com.ecommerce.order.client.LogisticsClient;
import com.ecommerce.order.client.dto.FulfillmentSummaryVO;
import com.ecommerce.order.client.dto.ShippingOrderLookupVO;
import com.ecommerce.order.client.dto.TrackingVO;
import com.ecommerce.order.common.OrderErrorCode;
import com.ecommerce.order.dto.response.OrderSummaryVO;
import com.ecommerce.order.dto.response.OrderVO;
import com.ecommerce.order.entity.Order;
import com.ecommerce.order.entity.OrderItem;
import com.ecommerce.order.mapper.OrderItemMapper;
import com.ecommerce.order.mapper.OrderMapper;
import com.ecommerce.order.query.scope.OrderMerchantScope;
import com.ecommerce.order.query.view.OrderViews;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.stream.Collectors;

@Service
@Slf4j
@RequiredArgsConstructor
class OrderQueriesImpl implements OrderQueries, OrderQueries.Management {
    private final OrderMapper orderMapper;
    private final OrderItemMapper itemMapper;
    private final LogisticsClient logisticsClient;
    private final OrderMerchantScope merchantScope;
    private final OrderViews views;

    @Override
    public OrderVO buyerDetailByNumber(Long userId, String orderNo) {
        Order order = orderMapper.selectOne(
                new LambdaQueryWrapper<Order>()
                        .eq(Order::getOrderNo, orderNo)
                        .eq(Order::getUserId, userId));
        if (order == null) {
            throw new BusinessException(OrderErrorCode.ORDER_NOT_FOUND);
        }
        return buyerDetail(userId, order.getId());
    }

    @Override
    public OrderVO buyerDetail(Long userId, Long id) {
        Order order = orderMapper.selectById(id);
        if (order == null) {
            throw new BusinessException(OrderErrorCode.ORDER_NOT_FOUND);
        }
        if (!Objects.equals(order.getUserId(), userId)) {
            throw new BusinessException(OrderErrorCode.ORDER_FORBIDDEN);
        }
        Map<Long, List<OrderItem>> itemsMap = loadItemsForOrders(Collections.singletonList(order));
        return views.detail(order, itemsMap.getOrDefault(id, List.of()),
                loadFulfillmentSummaryMap(Collections.singletonList(order)).get(id));
    }

    @Override
    public Page<OrderVO> buyerOrders(Long userId, int page, int size, Integer status) {
        Page<Order> pageReq = new Page<>(page, size);
        Page<Order> result = orderMapper.selectPage(pageReq,
                new LambdaQueryWrapper<Order>()
                        .eq(Order::getUserId, userId)
                        .eq(status != null, Order::getStatus, status)
                        .orderByDesc(Order::getCreatedAt).orderByDesc(Order::getId));
        Map<Long, List<OrderItem>> itemsMap = loadItemsForOrders(result.getRecords());
        Map<Long, FulfillmentSummaryVO> fulfillmentMap = loadFulfillmentSummaryMap(result.getRecords());
        List<OrderVO> vos = result.getRecords().stream().map(o -> views.detail(o, itemsMap.getOrDefault(o.getId(), List.of()), fulfillmentMap.get(o.getId()))).collect(Collectors.toList());
        Page<OrderVO> voPage = new Page<>(result.getCurrent(), result.getSize(), result.getTotal());
        voPage.setRecords(vos);
        return voPage;
    }

    @Override
    public List<OrderSummaryVO> buyerSummaries(Long userId, int limit) {
        int size = normalizeSummaryLimit(limit);
        Page<Order> result = orderMapper.selectPage(new Page<>(1, size),
                new LambdaQueryWrapper<Order>()
                        .eq(Order::getUserId, userId)
                        .orderByDesc(Order::getCreatedAt).orderByDesc(Order::getId));
        if (result.getRecords().isEmpty()) {
            return Collections.emptyList();
        }
        Map<Long, List<OrderItem>> itemsMap = loadItemsForOrders(result.getRecords());
        return result.getRecords().stream()
                .map(order -> views.summary(order, itemsMap.getOrDefault(order.getId(), List.of())))
                .collect(Collectors.toList());
    }

    @Override
    public Page<OrderVO> platformOrders(int page, int size, Integer status) {
        LambdaQueryWrapper<Order> wrapper = new LambdaQueryWrapper<>();
        if (status != null) {
            wrapper.eq(Order::getStatus, status);
        }
        wrapper.orderByDesc(Order::getCreatedAt).orderByDesc(Order::getId);
        Page<Order> pageReq = new Page<>(page, size);
        Page<Order> result = orderMapper.selectPage(pageReq, wrapper);
        Map<Long, List<OrderItem>> itemsMap = loadItemsForOrders(result.getRecords());
        Map<Long, FulfillmentSummaryVO> fulfillmentMap = loadFulfillmentSummaryMap(result.getRecords());
        List<OrderVO> vos = result.getRecords().stream().map(o -> views.detail(o, itemsMap.getOrDefault(o.getId(), List.of()), fulfillmentMap.get(o.getId()))).collect(Collectors.toList());
        return new Page<OrderVO>(result.getCurrent(), result.getSize(), result.getTotal()).setRecords(vos);
    }

    @Override
    public Page<OrderVO> merchantOrders(Long merchantId, int page, int size, Integer status) {
        List<Long> merchantSpuIds = merchantScope.loadMerchantSpuIds(merchantId);
        List<Long> orderIds = merchantScope.loadMerchantOrderIds(merchantId, merchantSpuIds);
        if (orderIds.isEmpty()) {
            return new Page<>(page, size, 0);
        }
        LambdaQueryWrapper<Order> wrapper = new LambdaQueryWrapper<Order>()
                .in(Order::getId, orderIds)
                .eq(status != null, Order::getStatus, status)
                .orderByDesc(Order::getCreatedAt).orderByDesc(Order::getId);
        Page<Order> pageReq = new Page<>(page, size);
        Page<Order> result = orderMapper.selectPage(pageReq, wrapper);
        Map<Long, List<OrderItem>> itemsMap = loadItemsForOrders(result.getRecords());
        Map<Long, FulfillmentSummaryVO> fulfillmentMap = loadFulfillmentSummaryMap(result.getRecords());
        List<OrderVO> vos = result.getRecords().stream().map(order -> {
            List<OrderItem> all = itemsMap.getOrDefault(order.getId(), List.of());
            List<OrderItem> visible = all.stream().filter(item -> merchantScope.belongsTo(item, merchantId, merchantSpuIds)).toList();
            return views.merchantView(order, visible, all.size(), fulfillmentMap.get(order.getId()));
        }).toList();
        return new Page<OrderVO>(result.getCurrent(), result.getSize(), result.getTotal()).setRecords(vos);
    }

    @Override
    public Result<TrackingVO> buyerTracking(Long userId, String orderNo) {
        OrderVO order = buyerDetailByNumber(userId, orderNo);
        Result<ShippingOrderLookupVO> shipping = logisticsClient.getShippingByOrderId(order.getId());
        if (shipping == null || shipping.getCode() != 200 || shipping.getData() == null) {
            return Result.fail(404, "物流信息不存在");
        }
        return logisticsClient.getTrackingByShippingId(shipping.getData().getId());
    }

    private Map<Long, List<OrderItem>> loadItemsForOrders(List<Order> orders) {
        if (orders.isEmpty()) {
            return Collections.emptyMap();
        }
        List<Long> orderIds = orders.stream().map(Order::getId).collect(Collectors.toList());
        List<OrderItem> items = itemMapper.findByOrderIds(orderIds);
        return items.stream().collect(Collectors.groupingBy(OrderItem::getOrderId));
    }

    private Map<Long, FulfillmentSummaryVO> loadFulfillmentSummaryMap(List<Order> orders) {
        if (orders.isEmpty()) {
            return Collections.emptyMap();
        }
        List<Long> orderIds = orders.stream().map(Order::getId).filter(Objects::nonNull).toList();
        if (orderIds.isEmpty()) {
            return Collections.emptyMap();
        }
        try {
            Result<List<FulfillmentSummaryVO>> response = logisticsClient.getFulfillmentSummary(orderIds);
            if (response == null || response.getCode() != 200 || response.getData() == null) {
                return Collections.emptyMap();
            }
            return response.getData().stream()
                    .filter(Objects::nonNull)
                    .filter(summary -> summary.getOrderId() != null)
                    .collect(Collectors.toMap(FulfillmentSummaryVO::getOrderId, summary -> summary, (left, right) -> left));
        } catch (Exception e) {
            log.warn("load fulfillment summary failed: orderIds={}", orderIds, e);
            return Collections.emptyMap();
        }
    }

    private int normalizeSummaryLimit(int limit) {
        if (limit <= 0) {
            return 5;
        }
        return Math.min(limit, 20);
    }
}
