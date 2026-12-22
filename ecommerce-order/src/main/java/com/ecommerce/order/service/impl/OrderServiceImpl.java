package com.ecommerce.order.service.impl;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.ecommerce.common.constant.OrderStatus;
import com.ecommerce.common.dto.CheckoutCartLine;
import com.ecommerce.common.dto.CompensationRefundRequest;
import com.ecommerce.common.dto.CouponReleaseMessage;
import com.ecommerce.common.dto.CouponVerifyVO;
import com.ecommerce.common.dto.OrderInventoryMessage;
import com.ecommerce.common.dto.SeckillStockReleaseMessage;
import com.ecommerce.common.dto.OrderItemMessage;
import com.ecommerce.common.dto.OrderPaidMessage;
import com.ecommerce.common.dto.RecommendationSignal;
import com.ecommerce.common.dto.SkuBatchVO;
import com.ecommerce.common.outbox.OutboxMessage;
import com.ecommerce.common.outbox.OutboxQuery;
import com.ecommerce.common.outbox.OutboxService;
import com.ecommerce.common.outbox.OutboxSummary;
import com.ecommerce.common.result.BusinessException;
import com.ecommerce.common.result.ErrorCode;
import com.ecommerce.common.result.Result;
import com.ecommerce.common.transaction.DistributedTransactionContext;
import com.ecommerce.common.util.SnowflakeUtils;
import com.ecommerce.order.client.CartClient;
import com.ecommerce.order.client.CartClientFallback;
import com.ecommerce.order.client.CouponClient;
import com.ecommerce.order.client.LogisticsClient;
import com.ecommerce.order.client.MemberClient;
import com.ecommerce.order.client.ProductSpuClient;
import com.ecommerce.order.client.dto.FulfillmentSummaryVO;
import com.ecommerce.order.client.dto.CouponUseRequest;
import com.ecommerce.order.client.dto.CouponVerifyRequest;
import com.ecommerce.order.client.dto.MemberPointsReservationReleaseRequest;
import com.ecommerce.order.client.dto.MemberPointsReserveRequest;
import com.ecommerce.order.client.dto.MemberPointsReserveResponse;
import com.ecommerce.order.outbox.CouponReleaseOutboxService;
import com.ecommerce.order.common.OrderErrorCode;
import com.ecommerce.order.dto.request.CreateOrderRequest;
import com.ecommerce.order.dto.response.OrderSummaryVO;
import com.ecommerce.order.dto.response.OrderVO;
import com.ecommerce.order.dto.response.OutboxMessageVO;
import com.ecommerce.order.entity.Order;
import com.ecommerce.order.entity.OrderItem;
import com.ecommerce.order.mapper.OrderItemMapper;
import com.ecommerce.order.mapper.OrderMapper;
import com.ecommerce.order.service.OrderService;
import com.ecommerce.order.transaction.OrderTransactionCoordinator;
import feign.FeignException;
import feign.RetryableException;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.DeserializationFeature;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDateTime;
import java.time.Duration;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.StringJoiner;
import java.time.ZoneId;
import java.util.stream.Collectors;
import java.util.stream.Stream;

@Slf4j
@Service
public class OrderServiceImpl implements OrderService {

    private static final int ITEM_NAME_MAX_LENGTH = 256;
    private static final String ITEM_NAME_SEPARATOR = " · ";
    private static final JsonMapper SKU_SPEC_MAPPER = JsonMapper.builder()
            .enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS)
            .build();

    private final OrderMapper orderMapper;
    private final OrderItemMapper itemMapper;
    private final CartClient cartClient;
    private final CouponClient couponClient;
    private final ProductSpuClient productSpuClient;
    private final MemberClient memberClient;
    private final LogisticsClient logisticsClient;
    private final OutboxService outboxService;
    private final CouponReleaseOutboxService couponReleaseOutboxService;

    @Value("${member.points.deduction.enabled:true}")
    private boolean pointsDeductionEnabled;

    @Value("${member.points.deduction.points-per-yuan:100}")
    private int pointsPerYuan;

    @Value("${order.payment-window:30m}")
    private Duration paymentWindow = Duration.ofMinutes(30);

    public OrderServiceImpl(OrderMapper orderMapper, OrderItemMapper itemMapper, ProductSpuClient productSpuClient,
                            CartClient cartClient, CouponClient couponClient, MemberClient memberClient, LogisticsClient logisticsClient,
                            OutboxService outboxService, CouponReleaseOutboxService couponReleaseOutboxService) {
        this.orderMapper = orderMapper;
        this.itemMapper = itemMapper;
        this.cartClient = cartClient;
        this.couponClient = couponClient;
        this.productSpuClient = productSpuClient;
        this.memberClient = memberClient;
        this.logisticsClient = logisticsClient;
        this.outboxService = outboxService;
        this.couponReleaseOutboxService = couponReleaseOutboxService;
    }

    @Override
    @Transactional
    public OrderVO createOrder(Long userId, CreateOrderRequest request) {
        if (request.getItems() == null || request.getItems().isEmpty()) {
            throw new BusinessException(OrderErrorCode.ORDER_ITEMS_EMPTY);
        }

        for (CreateOrderRequest.OrderItemRequest item : request.getItems()) {
            if (item == null || item.getSkuId() == null || item.getSkuId() <= 0
                    || item.getQuantity() == null || item.getQuantity() <= 0) {
                throw new BusinessException(OrderErrorCode.ORDER_ITEM_INVALID_QUANTITY);
            }
        }
        String requestId = request.getClientRequestId();
        String fingerprint = requestId == null ? null : checkoutFingerprint(request);
        if (requestId != null) {
            Order existing = orderMapper.selectOne(checkoutScope(userId, requestId));
            if (existing != null) {
                if (Objects.equals(existing.getUserCouponId(), request.getUserCouponId())) {
                    return existingCheckout(existing, fingerprint);
                }
                throw new BusinessException(OrderErrorCode.CHECKOUT_CONFLICT);
            }
        }
        Map<Long, SkuBatchVO> skuMap = loadSkuSnapshots(request);

        BigDecimal originalTotal = BigDecimal.ZERO;
        Map<Long, BigDecimal> merchantSubtotals = new HashMap<>();
        for (CreateOrderRequest.OrderItemRequest item : request.getItems()) {
            SkuBatchVO sku = skuMap.get(item.getSkuId());
            BigDecimal lineAmount = sku.getPrice().multiply(BigDecimal.valueOf(item.getQuantity()));
            originalTotal = originalTotal.add(lineAmount);
            if (sku.getMerchantId() != null) {
                merchantSubtotals.merge(sku.getMerchantId(), lineAmount, BigDecimal::add);
            }
        }

        BigDecimal couponDiscount = verifyCoupon(request.getUserCouponId(), userId, originalTotal, merchantSubtotals);
        BigDecimal amountAfterCoupon = originalTotal.subtract(couponDiscount);
        PointsDeductionSnapshot deduction = calculatePointsDeduction(request, amountAfterCoupon);

        Order order = new Order();
        order.setId(SnowflakeUtils.nextId());
        order.setOrderNo(requestId == null ? generateOrderNo()
                : "C" + digest(userId + ":" + requestId).substring(0, 31).toUpperCase(java.util.Locale.ROOT));
        order.setClientRequestId(requestId);
        order.setCheckoutFingerprint(fingerprint);
        order.setCreatedAt(LocalDateTime.now().truncatedTo(java.time.temporal.ChronoUnit.SECONDS));
        order.setUserId(userId);
        order.setOriginalAmount(originalTotal);
        order.setCouponDiscountAmount(couponDiscount);
        order.setUserCouponId(request.getUserCouponId());
        order.setTotalAmount(amountAfterCoupon.subtract(deduction.deductionAmount()));
        order.setPointsUsed(deduction.pointsUsed());
        order.setPointsDeductionAmount(deduction.deductionAmount());
        order.setPointsDeductionRatio(deduction.pointsDeductionRatio());
        order.setStatus(OrderStatus.PENDING);
        order.setReceiverName(request.getReceiverName());
        order.setReceiverPhone(request.getReceiverPhone());
        order.setReceiverAddress(request.getReceiverAddress());

        try {
            orderMapper.insert(order);
        } catch (DuplicateKeyException duplicate) {
            if (requestId == null) throw duplicate;
            Order existing = orderMapper.selectOne(checkoutScope(userId, requestId).last("FOR UPDATE"));
            if (existing == null) throw duplicate;
            return existingCheckout(existing, fingerprint);
        }

        try {
            List<OrderItemMessage> lockItems = new ArrayList<>();
            for (CreateOrderRequest.OrderItemRequest i : request.getItems()) {
                SkuBatchVO sku = skuMap.get(i.getSkuId());
                OrderItem item = new OrderItem();
                item.setId(SnowflakeUtils.nextId());
                item.setOrderId(order.getId());
                item.setOrderNo(order.getOrderNo());
                item.setSkuId(i.getSkuId());
                item.setSpuId(sku.getSpuId());
                item.setMerchantId(sku.getMerchantId());
                item.setMerchantScopeRecorded(true);
                item.setName(snapshotItemName(sku));
                item.setImage(sku.getImage());
                BigDecimal price = sku.getPrice();
                item.setPrice(price);
                item.setQuantity(i.getQuantity());
                item.setTotalPrice(price.multiply(BigDecimal.valueOf(i.getQuantity())));
                itemMapper.insert(item);

                lockItems.add(new OrderItemMessage(i.getSkuId(), i.getQuantity()));
            }

            DistributedTransactionContext transaction = OrderTransactionCoordinator.startOrderCreated(order.getOrderNo());
            outboxService.enqueue("order", order.getOrderNo(), "order-created",
                    OrderTransactionCoordinator.buildInventoryMessage(transaction, lockItems));

            String reservationNo = reservePointsIfNeeded(userId, request, order.getOrderNo(), deduction);
            if (reservationNo != null) {
                order.setPointsReservationNo(reservationNo);
                orderMapper.setPointsReservation(order.getId(), reservationNo);
            }

            if (request.getUserCouponId() != null) {
                releaseCouponIfCheckoutRollsBack(request.getUserCouponId(), order.getOrderNo());
                Result<Void> used = couponClient.use(new CouponUseRequest(request.getUserCouponId(), order.getOrderNo()));
                if (used == null || used.getCode() != 200) {
                    throw remoteBusinessException(used, OrderErrorCode.ORDER_FORBIDDEN.getCode(),
                            "coupon reservation failed");
                }
            }

            return toVO(order, Collections.emptyMap(), Collections.emptyMap());
        } catch (RuntimeException ex) {
            releaseReservedPointsQuietly(order.getPointsReservationNo(), order.getOrderNo(), "ORDER_CREATE_FAILED");
            throw ex;
        }
    }

    private BigDecimal verifyCoupon(Long userCouponId, Long userId, BigDecimal originalTotal,
                                    Map<Long, BigDecimal> merchantSubtotals) {
        if (userCouponId == null) return BigDecimal.ZERO.setScale(2, RoundingMode.DOWN);
        Result<CouponVerifyVO> result = couponClient.verify(
                new CouponVerifyRequest(userCouponId, userId, originalTotal, merchantSubtotals));
        if (result == null || result.getCode() != 200 || result.getData() == null
                || !result.getData().isValid()
                || result.getData().getDiscount() == null) {
            throw remoteBusinessException(result, OrderErrorCode.ORDER_FORBIDDEN.getCode(), "coupon verification failed");
        }
        BigDecimal discount = result.getData().getDiscount();
        if (discount.signum() < 0 || discount.compareTo(originalTotal) > 0) {
            throw new BusinessException(OrderErrorCode.ORDER_FORBIDDEN);
        }
        return discount;
    }

    private void enqueueCouponReleaseQuietly(Long userCouponId, String orderNo) {
        try {
            couponReleaseOutboxService.enqueue(userCouponId, orderNo);
        } catch (Exception ex) {
            log.warn("enqueue coupon release after checkout failure failed: userCouponId={}, orderNo={}", userCouponId, orderNo, ex);
        }
    }

    private void releaseCouponIfCheckoutRollsBack(Long userCouponId, String orderNo) {
        if (!TransactionSynchronizationManager.isSynchronizationActive()) {
            return;
        }
        TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
            @Override
            public void afterCompletion(int status) {
                if (status == TransactionSynchronization.STATUS_ROLLED_BACK) {
                    enqueueCouponReleaseQuietly(userCouponId, orderNo);
                }
            }
        });
    }

    private LambdaQueryWrapper<Order> checkoutScope(Long userId, String requestId) {
        return new LambdaQueryWrapper<Order>().eq(Order::getUserId, userId).eq(Order::getClientRequestId, requestId);
    }

    @Override
    public OrderVO getOrderByCheckoutRequest(Long userId, String requestId) {
        Order order = orderMapper.selectOne(checkoutScope(userId, requestId));
        if (order == null) {
            throw new BusinessException(OrderErrorCode.ORDER_NOT_FOUND);
        }
        OrderVO view = getOrder(userId, order.getId());
        view.setUserCouponId(order.getUserCouponId());
        return view;
    }

    @Override
    public Result<Void> cleanPurchasedCartItems(Long userId, String orderNo, List<CheckoutCartLine> lines) {
        OrderVO order = getOrderByOrderNo(userId, orderNo);
        if (Integer.valueOf(OrderStatus.CANCELLED).equals(order.getStatus())
                || Integer.valueOf(OrderStatus.REFUNDED).equals(order.getStatus())) return Result.ok();

        Map<Long, Integer> purchased = new HashMap<>();
        for (OrderVO.OrderItemVO item : order.getItems()) {
            purchased.merge(item.getSkuId(), item.getQuantity(), Math::addExact);
        }
        List<CheckoutCartLine> eligible = new ArrayList<>();
        for (CheckoutCartLine line : lines) {
            Integer quantity = purchased.remove(line.skuId());
            if (quantity != null) {
                eligible.add(new CheckoutCartLine(line.skuId(), Math.min(quantity, line.quantity()), line.lineId(), line.addedCount()));
            }
        }
        if (eligible.isEmpty()) return Result.ok();
        try {
            return cartClient.removePurchased(userId, order.getId(), eligible);
        } catch (FeignException.FeignServerException | RetryableException failure) {
            // Without a circuit breaker Feign propagates 5xx and transport failures directly.
            log.warn("Cart cleanup failed for orderId={}, status={}", order.getId(), failure.status());
            return CartClientFallback.unavailable();
        }
    }

    private OrderVO existingCheckout(Order order, String fingerprint) {
        if (!Objects.equals(fingerprint, order.getCheckoutFingerprint())) {
            throw new BusinessException(OrderErrorCode.CHECKOUT_CONFLICT);
        }
        OrderVO view = toVO(order, loadItemsForOrders(List.of(order)), Collections.emptyMap());
        view.setUserCouponId(order.getUserCouponId());
        return view;
    }

    private String checkoutFingerprint(CreateOrderRequest request) {
        Map<Long, Long> quantities = new java.util.TreeMap<>();
        request.getItems().forEach(item -> quantities.merge(item.getSkuId(), item.getQuantity().longValue(), Long::sum));
        return digest(List.of(request.getReceiverName(), request.getReceiverPhone(), request.getReceiverAddress()).stream()
                .map(value -> value.length() + ":" + value).collect(Collectors.joining())
                + "|" + (Boolean.TRUE.equals(request.getUsePoints()) ? request.getPointsToUse() : 0)
                + "|" + request.getUserCouponId()
                + "|" + quantities);
    }

    private String digest(String value) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
                    .digest(value.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException unavailable) {
            throw new IllegalStateException(unavailable);
        }
    }

    @Override
    public OrderVO getOrderByOrderNo(Long userId, String orderNo) {
        Order order = orderMapper.selectOne(
                new LambdaQueryWrapper<Order>()
                        .eq(Order::getOrderNo, orderNo)
                        .eq(Order::getUserId, userId));
        if (order == null) {
            throw new BusinessException(OrderErrorCode.ORDER_NOT_FOUND);
        }
        return getOrder(userId, order.getId());
    }

    @Override
    public OrderVO getOrder(Long userId, Long id) {
        Order order = orderMapper.selectById(id);
        if (order == null) {
            throw new BusinessException(OrderErrorCode.ORDER_NOT_FOUND);
        }
        if (!Objects.equals(order.getUserId(), userId)) {
            throw new BusinessException(OrderErrorCode.ORDER_FORBIDDEN);
        }
        Map<Long, List<OrderItem>> itemsMap = loadItemsForOrders(Collections.singletonList(order));
        return toVO(order, itemsMap, loadFulfillmentSummaryMap(Collections.singletonList(order)));
    }

    @Override
    public Page<OrderVO> listByUser(Long userId, int page, int size) {
        return listByUser(userId, page, size, null);
    }

    @Override
    public Page<OrderVO> listByUser(Long userId, int page, int size, Integer status) {
        Page<Order> pageReq = new Page<>(page, size);
        Page<Order> result = orderMapper.selectPage(pageReq,
                new LambdaQueryWrapper<Order>()
                        .eq(Order::getUserId, userId)
                        .eq(status != null, Order::getStatus, status)
                        .orderByDesc(Order::getCreatedAt));
        Map<Long, List<OrderItem>> itemsMap = loadItemsForOrders(result.getRecords());
        Map<Long, FulfillmentSummaryVO> fulfillmentMap = loadFulfillmentSummaryMap(result.getRecords());
        List<OrderVO> vos = result.getRecords().stream().map(o -> toVO(o, itemsMap, fulfillmentMap)).collect(Collectors.toList());
        Page<OrderVO> voPage = new Page<>(result.getCurrent(), result.getSize(), result.getTotal());
        voPage.setRecords(vos);
        return voPage;
    }

    @Override
    public List<OrderSummaryVO> listSummariesByUser(Long userId, int limit) {
        int size = normalizeSummaryLimit(limit);
        Page<Order> result = orderMapper.selectPage(new Page<>(1, size),
                new LambdaQueryWrapper<Order>()
                        .eq(Order::getUserId, userId)
                        .orderByDesc(Order::getCreatedAt));
        if (result.getRecords().isEmpty()) {
            return Collections.emptyList();
        }
        Map<Long, List<OrderItem>> itemsMap = loadItemsForOrders(result.getRecords());
        return result.getRecords().stream()
                .map(order -> toSummaryVO(order, itemsMap.getOrDefault(order.getId(), Collections.emptyList())))
                .collect(Collectors.toList());
    }

    @Override
    @Transactional
    public void cancelOrder(Long userId, Long id) {
        Order order = orderMapper.selectById(id);
        if (order == null) {
            throw new BusinessException(OrderErrorCode.ORDER_NOT_FOUND);
        }
        if (!Objects.equals(order.getUserId(), userId)) {
            throw new BusinessException(OrderErrorCode.ORDER_FORBIDDEN);
        }
        if (!Objects.equals(order.getStatus(), OrderStatus.PENDING)
                || !orderMapper.transitionStatus(id, OrderStatus.PENDING, OrderStatus.CANCELLED)) {
            throw new BusinessException(OrderErrorCode.ORDER_NOT_PENDING);
        }

        publishCancellation(order);
    }

    @Override
    public LocalDateTime paymentExpiresAt(Order order) {
        return order.getCreatedAt() == null ? null : order.getCreatedAt().plus(paymentWindow);
    }

    @Override
    public List<Long> expiredPendingOrders(int limit) {
        return orderMapper.findExpiredPending(LocalDateTime.now().minus(paymentWindow), limit);
    }

    @Override
    @Transactional
    public void expirePendingOrder(Long id) {
        Order order = orderMapper.selectById(id);
        if (order == null || !Integer.valueOf(OrderStatus.PENDING).equals(order.getStatus())
                || !paymentHasExpired(order, LocalDateTime.now())) return;
        if (orderMapper.transitionStatus(id, OrderStatus.PENDING, OrderStatus.CANCELLED)) {
            publishCancellation(order);
        }
    }

    private boolean paymentHasExpired(Order order, LocalDateTime time) {
        LocalDateTime expiresAt = paymentExpiresAt(order);
        return expiresAt != null && !time.isBefore(expiresAt);
    }

    private void publishCancellation(Order order) {
        List<OrderItemMessage> releaseItems = itemMapper.selectList(new LambdaQueryWrapper<OrderItem>()
                        .eq(OrderItem::getOrderId, order.getId())).stream()
                .map(item -> new OrderItemMessage(item.getSkuId(), item.getQuantity())).toList();
        outboxService.enqueue("order", order.getOrderNo(), "order-cancelled",
                new OrderInventoryMessage(order.getOrderNo(), releaseItems));
        if (order.getSeckillItemId() != null) {
            outboxService.enqueue("order", order.getOrderNo(), SeckillStockReleaseMessage.TOPIC,
                    new SeckillStockReleaseMessage(order.getSeckillItemId(), order.getOrderNo()));
        }
        if (order.getUserCouponId() != null) {
            outboxService.enqueue("order", order.getOrderNo(), CouponReleaseMessage.TOPIC,
                    new CouponReleaseMessage(order.getUserCouponId(), order.getOrderNo()));
        }
    }

    @Override
    public Page<OrderVO> listAll(int page, int size, Integer status) {
        LambdaQueryWrapper<Order> wrapper = new LambdaQueryWrapper<>();
        if (status != null) {
            wrapper.eq(Order::getStatus, status);
        }
        wrapper.orderByDesc(Order::getCreatedAt);
        Page<Order> pageReq = new Page<>(page, size);
        Page<Order> result = orderMapper.selectPage(pageReq, wrapper);
        Map<Long, List<OrderItem>> itemsMap = loadItemsForOrders(result.getRecords());
        Map<Long, FulfillmentSummaryVO> fulfillmentMap = loadFulfillmentSummaryMap(result.getRecords());
        List<OrderVO> vos = result.getRecords().stream().map(o -> toVO(o, itemsMap, fulfillmentMap)).collect(Collectors.toList());
        return new Page<OrderVO>(result.getCurrent(), result.getSize(), result.getTotal()).setRecords(vos);
    }

    @Override
    public Page<OrderVO> listByMerchant(Long merchantId, int page, int size, Integer status) {
        List<Long> merchantSpuIds = loadMerchantSpuIds(merchantId);
        List<Long> orderIds = loadMerchantOrderIds(merchantId, merchantSpuIds);
        if (orderIds.isEmpty()) {
            return new Page<>(page, size, 0);
        }
        LambdaQueryWrapper<Order> wrapper = new LambdaQueryWrapper<Order>()
                .in(Order::getId, orderIds)
                .eq(status != null, Order::getStatus, status)
                .orderByDesc(Order::getCreatedAt);
        Page<Order> pageReq = new Page<>(page, size);
        Page<Order> result = orderMapper.selectPage(pageReq, wrapper);
        Map<Long, List<OrderItem>> itemsMap = loadItemsForOrders(result.getRecords());
        Map<Long, FulfillmentSummaryVO> fulfillmentMap = loadFulfillmentSummaryMap(result.getRecords());
        List<OrderVO> vos = result.getRecords().stream().map(order -> {
            List<OrderItem> all = itemsMap.getOrDefault(order.getId(), List.of());
            List<OrderItem> visible = all.stream().filter(item -> belongsTo(item, merchantId, merchantSpuIds)).toList();
            OrderVO view = toVO(order, Map.of(order.getId(), visible), fulfillmentMap);
            if (visible.size() != all.size()) {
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
        }).toList();
        return new Page<OrderVO>(result.getCurrent(), result.getSize(), result.getTotal()).setRecords(vos);
    }

    @Override
    public List<String> listOrderNosByMerchant(Long merchantId) {
        // Merchant finance endpoints operate on whole payment records.
        List<Long> merchantSpuIds = loadMerchantSpuIds(merchantId);
        List<Long> orderIds = loadMerchantOrderIds(merchantId, merchantSpuIds);
        if (orderIds.isEmpty()) {
            return Collections.emptyList();
        }
        List<Order> orders = orderMapper.selectList(new LambdaQueryWrapper<Order>().in(Order::getId, orderIds));
        Map<Long, List<OrderItem>> items = loadItemsForOrders(orders);
        return orders.stream()
                .filter(order -> entirelyOwned(items.getOrDefault(order.getId(), List.of()), merchantId, merchantSpuIds))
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
            ensureMerchantOwnsOrder(order, "merchant", merchantId);
            return true;
        } catch (BusinessException denied) {
            if (denied.getErrorCode() != OrderErrorCode.ORDER_FORBIDDEN) throw denied;
            return false;
        }
    }

    @Override
    public List<Order> listForRecon(LocalDateTime start, LocalDateTime end) {
        return orderMapper.selectList(
                new LambdaQueryWrapper<Order>()
                        .between(start != null && end != null, Order::getCreatedAt, start, end)
                        .orderByAsc(Order::getCreatedAt));
    }

    @Override
    @Transactional
    public void updateStatus(Long id, Integer status, String userType, Long merchantId) {
        Order order = orderMapper.selectById(id);
        if (order == null) {
            throw new BusinessException(OrderErrorCode.ORDER_NOT_FOUND);
        }
        ensureMerchantOwnsOrder(order, userType, merchantId);
        Integer currentStatus = order.getStatus();
        validateStatusTransition(currentStatus, status);
        if (Objects.equals(currentStatus, status)) {
            return;
        }
        if (!orderMapper.transitionStatus(id, currentStatus, status)) {
            throw new BusinessException(OrderErrorCode.ORDER_NOT_PENDING);
        }
        publishCancellation(order);
    }

    @Override
    @Transactional
    public boolean confirmPayment(Order order, OrderPaidMessage message) {
        Order locked = lockOrderByNumber(message.getOrderNo());
        if (locked == null) return false;
        if (Integer.valueOf(OrderStatus.CANCELLED).equals(locked.getStatus())) {
            requestCompensationRefund(locked, "订单在支付确认前已取消");
            return false;
        }
        if (!Integer.valueOf(OrderStatus.PENDING).equals(locked.getStatus())) return false;
        LocalDateTime paidAt = Objects.requireNonNullElseGet(message.getPaidAt(), LocalDateTime::now);
        if (paymentHasExpired(locked, paidAt)) {
            if (orderMapper.transitionStatus(locked.getId(), OrderStatus.PENDING, OrderStatus.CANCELLED)) {
                publishCancellation(locked);
                requestCompensationRefund(locked, "订单超过支付时限后收款");
            }
            return false;
        }
        if (!orderMapper.transitionStatus(locked.getId(), OrderStatus.PENDING, OrderStatus.PAID)) return false;
        List<Long> spuIds = itemMapper.selectList(new LambdaQueryWrapper<OrderItem>()
                        .select(OrderItem::getSpuId).eq(OrderItem::getOrderId, order.getId())).stream()
                .map(OrderItem::getSpuId).filter(Objects::nonNull).distinct().toList();
        if (!spuIds.isEmpty()) {
            long occurredAt = message.getPaidAt() == null ? System.currentTimeMillis()
                    : message.getPaidAt().atZone(ZoneId.systemDefault()).toInstant().toEpochMilli();
            outboxService.enqueue("order", order.getOrderNo(), RecommendationSignal.TOPIC,
                    new RecommendationSignal(order.getOrderNo(), RecommendationSignal.Type.PAID,
                            order.getUserId(), spuIds, null, occurredAt));
        }
        return true;
    }

    @Override
    @Transactional
    public void applyInventoryCompensation(OrderPaidMessage message) {
        if (message == null || message.getOrderNo() == null || message.getStatus() == null) {
            return;
        }
        Order order = lockOrderByNumber(message.getOrderNo());
        if (order == null || !OrderTransactionCoordinator.shouldApplyInventoryCompensation(
                order.getStatus(), message.getStatus())) return;

        int previous = order.getStatus();
        if (orderMapper.transitionStatus(order.getId(), previous, OrderStatus.CANCELLED)) {
            publishCancellation(order);
            if (previous == OrderStatus.PAID) {
                requestCompensationRefund(order, "支付成功后确认库存不足");
            }
        }
    }

    private Order lockOrderByNumber(String orderNo) {
        return orderMapper.selectOne(new LambdaQueryWrapper<Order>()
                .eq(Order::getOrderNo, orderNo).last("FOR UPDATE"));
    }

    private void requestCompensationRefund(Order order, String reason) {
        if (Boolean.TRUE.equals(order.getPaymentRefundRequired())) return;
        orderMapper.markCompensationRefundRequired(order.getId());
        enqueueCompensationRefund(order, reason);
    }

    private void enqueueCompensationRefund(Order order, String reason) {
        outboxService.enqueue("order", order.getOrderNo(), CompensationRefundRequest.TOPIC,
                new CompensationRefundRequest(order.getOrderNo(), reason));
    }

    @Override
    @Transactional
    public void retryCompensationRefund(Long id) {
        Order order = orderMapper.selectOne(new LambdaQueryWrapper<Order>().eq(Order::getId, id).last("FOR UPDATE"));
        if (order == null) throw new BusinessException(OrderErrorCode.ORDER_NOT_FOUND);
        if (!Integer.valueOf(OrderStatus.CANCELLED).equals(order.getStatus())
                || !Boolean.TRUE.equals(order.getPaymentRefundRequired())) {
            throw new BusinessException(OrderErrorCode.ORDER_NO_COMPENSATION_REFUND);
        }
        outboxService.enqueue("order", order.getOrderNo(), CompensationRefundRequest.TOPIC,
                new CompensationRefundRequest(order.getOrderNo(), "管理员重试订单补偿退款", true));
    }

    @Override
    public Page<OutboxMessageVO> listOutbox(OutboxQuery query, int page, int size) {
        Page<OutboxMessage> result = outboxService.queryMessages(query, page, size);
        Page<OutboxMessageVO> voPage = new Page<>(result.getCurrent(), result.getSize(), result.getTotal());
        voPage.setRecords(result.getRecords().stream().map(this::toOutboxVO).toList());
        return voPage;
    }

    @Override
    public OutboxSummary getOutboxSummary(OutboxQuery query) {
        return outboxService.summarize(query);
    }

    @Override
    public int retryOutboxMessage(Long messageId) {
        return outboxService.retryMessage(messageId) ? 1 : 0;
    }

    @Override
    public int retryOutboxBatch(OutboxQuery query, int limit) {
        return outboxService.retryBatch(query, limit);
    }

    private void ensureMerchantOwnsOrder(Order order, String userType, Long merchantId) {
        if (!"merchant".equals(userType)) {
            return;
        }
        if (merchantId == null) {
            throw new BusinessException(OrderErrorCode.ORDER_FORBIDDEN);
        }
        List<Long> merchantSpuIds = loadMerchantSpuIds(merchantId);
        List<OrderItem> items = itemMapper.selectList(
                new LambdaQueryWrapper<OrderItem>().eq(OrderItem::getOrderId, order.getId()));
        if (!entirelyOwned(items, merchantId, merchantSpuIds)) {
            throw new BusinessException(OrderErrorCode.ORDER_FORBIDDEN);
        }
    }

    private OrderVO toVO(Order order, Map<Long, List<OrderItem>> itemsMap, Map<Long, FulfillmentSummaryVO> fulfillmentMap) {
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
        vo.setStatusText(statusText(order.getStatus()));
        vo.setInventoryReserved(Boolean.TRUE.equals(order.getInventoryReserved()));
        vo.setCompensationRefundPending(Integer.valueOf(OrderStatus.CANCELLED).equals(order.getStatus())
                && Boolean.TRUE.equals(order.getPaymentRefundRequired()));
        FulfillmentSummaryVO fulfillment = fulfillmentMap.get(order.getId());
        if (fulfillment != null) {
            vo.setFulfillmentStatus(fulfillment.getFulfillmentStatus());
            vo.setFulfillmentStatusText(fulfillment.getFulfillmentStatusText());
        }
        vo.setReceiverName(order.getReceiverName());
        vo.setReceiverPhone(order.getReceiverPhone());
        vo.setReceiverAddress(order.getReceiverAddress());
        vo.setCreatedAt(order.getCreatedAt());
        vo.setPaymentExpiresAt(paymentExpiresAt(order));

        List<OrderItem> items = itemsMap.getOrDefault(order.getId(), Collections.emptyList());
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

    private OrderSummaryVO toSummaryVO(Order order, List<OrderItem> items) {
        OrderSummaryVO summary = new OrderSummaryVO();
        summary.setOrderNo(order.getOrderNo());
        summary.setTotalAmount(order.getTotalAmount());
        summary.setStatus(order.getStatus());
        summary.setStatusText(statusText(order.getStatus()));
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

    private List<Long> loadMerchantSpuIds(Long merchantId) {
        try {
            Result<List<Long>> response = productSpuClient.getSpuIdsByMerchant(merchantId);
            return response.getData() != null ? response.getData() : Collections.emptyList();
        } catch (Exception e) {
            return Collections.emptyList();
        }
    }

    private boolean entirelyOwned(List<OrderItem> items, Long merchantId, List<Long> legacySpuIds) {
        return !items.isEmpty() && items.stream().allMatch(item -> belongsTo(item, merchantId, legacySpuIds));
    }

    private boolean belongsTo(OrderItem item, Long merchantId, List<Long> legacySpuIds) {
        return Boolean.TRUE.equals(item.getMerchantScopeRecorded())
                ? Objects.equals(merchantId, item.getMerchantId()) : legacySpuIds.contains(item.getSpuId());
    }

    private List<Long> loadMerchantOrderIds(Long merchantId, List<Long> spuIds) {
        LambdaQueryWrapper<OrderItem> scope = new LambdaQueryWrapper<OrderItem>()
                .eq(OrderItem::getMerchantId, merchantId);
        if (!spuIds.isEmpty()) {
            scope.or(legacy -> legacy.eq(OrderItem::getMerchantScopeRecorded, false).in(OrderItem::getSpuId, spuIds));
        }
        List<OrderItem> items = itemMapper.selectList(scope);
        return items.stream()
                .map(OrderItem::getOrderId)
                .filter(Objects::nonNull)
                .distinct()
                .collect(Collectors.toList());
    }

    private Map<Long, List<OrderItem>> loadItemsForOrders(List<Order> orders) {
        if (orders.isEmpty()) {
            return Collections.emptyMap();
        }
        List<Long> orderIds = orders.stream().map(Order::getId).collect(Collectors.toList());
        List<OrderItem> items = itemMapper.selectList(
                new LambdaQueryWrapper<OrderItem>().in(OrderItem::getOrderId, orderIds));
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

    private Map<Long, SkuBatchVO> loadSkuSnapshots(CreateOrderRequest request) {
        List<Long> skuIds = request.getItems().stream()
                .map(CreateOrderRequest.OrderItemRequest::getSkuId)
                .toList();
        if (skuIds.stream().anyMatch(Objects::isNull)) {
            throw new BusinessException(OrderErrorCode.ORDER_ITEMS_EMPTY);
        }

        List<SkuBatchVO> skuSnapshots;
        try {
            Result<List<SkuBatchVO>> response = productSpuClient.batchQuerySkus(skuIds);
            skuSnapshots = response.getData();
        } catch (Exception e) {
            throw new BusinessException(OrderErrorCode.ORDER_ITEMS_EMPTY);
        }
        if (skuSnapshots == null || skuSnapshots.size() != skuIds.size()) {
            throw new BusinessException(OrderErrorCode.ORDER_ITEMS_EMPTY);
        }

        Map<Long, SkuBatchVO> skuMap = new HashMap<>();
        for (SkuBatchVO snapshot : skuSnapshots) {
            if (snapshot == null || snapshot.getSkuId() == null || snapshot.getSpuId() == null || snapshot.getPrice() == null) {
                throw new BusinessException(OrderErrorCode.ORDER_ITEMS_EMPTY);
            }
            if (!Integer.valueOf(1).equals(snapshot.getSpuStatus()) || snapshot.getPrice().signum() < 0) {
                throw remoteBusinessException(null, OrderErrorCode.ORDER_ITEM_UNAVAILABLE.getCode(),
                        "商品已下架或不可购买，SKU " + snapshot.getSkuId());
            }
            skuMap.put(snapshot.getSkuId(), snapshot);
        }
        if (!skuMap.keySet().containsAll(skuIds)) {
            throw new BusinessException(OrderErrorCode.ORDER_ITEMS_EMPTY);
        }
        return skuMap;
    }

    private String snapshotItemName(SkuBatchVO sku) {
        String skuName = Objects.toString(sku.getSkuName(), "").strip();
        String spuName = Objects.toString(sku.getSpuName(), "").strip();
        String spec = formatSkuSpec(sku.getSpec());
        String name;
        if (spec.isEmpty() && !skuName.isEmpty()) {
            name = skuName;
        } else {
            String variant = spec.isEmpty() ? "规格 " + sku.getSkuId() : spec;
            name = Stream.of(spuName, skuName, variant)
                    .filter(part -> !part.isEmpty())
                    .distinct()
                    .collect(Collectors.joining(ITEM_NAME_SEPARATOR));
        }

        if (name.codePointCount(0, name.length()) <= ITEM_NAME_MAX_LENGTH) {
            return name;
        }
        // Keep the SKU identifiable if distinct specs share the part that fits in the column.
        String suffix = "…（SKU " + sku.getSkuId() + "）";
        int end = name.offsetByCodePoints(0, ITEM_NAME_MAX_LENGTH - suffix.length());
        return name.substring(0, end) + suffix;
    }

    private String formatSkuSpec(String spec) {
        if (spec == null || spec.isBlank()) {
            return "";
        }
        JsonNode attributes;
        try {
            attributes = SKU_SPEC_MAPPER.readTree(spec);
        } catch (JacksonException invalidSpec) {
            return "";
        }
        if (!attributes.isObject()) {
            return "";
        }

        StringJoiner labels = new StringJoiner(ITEM_NAME_SEPARATOR);
        for (Map.Entry<String, JsonNode> attribute : attributes.properties()) {
            String key = attribute.getKey().strip();
            JsonNode value = attribute.getValue();
            if (key.isEmpty() || !(value.isString() || value.isNumber() || value.isBoolean())) {
                continue;
            }
            String text = value.isString() ? value.stringValue().strip() : value.toString();
            if (!text.isEmpty()) {
                labels.add(key + "：" + text);
            }
        }
        return labels.toString();
    }

    private void validateStatusTransition(Integer currentStatus, Integer targetStatus) {
        if (Objects.equals(currentStatus, targetStatus)) {
            return;
        }
        if (currentStatus == null || targetStatus == null) {
            throw new BusinessException(OrderErrorCode.ORDER_FORBIDDEN);
        }
        if (currentStatus == OrderStatus.PENDING && targetStatus == OrderStatus.CANCELLED) {
            return;
        }
        throw new BusinessException(OrderErrorCode.ORDER_FORBIDDEN);
    }

    private int normalizeSummaryLimit(int limit) {
        if (limit <= 0) {
            return 5;
        }
        return Math.min(limit, 20);
    }

    private String reservePointsIfNeeded(Long userId, CreateOrderRequest request, String orderNo,
                                         PointsDeductionSnapshot deduction) {
        if (!Boolean.TRUE.equals(request.getUsePoints())) {
            return null;
        }
        if (deduction.pointsUsed() == null || deduction.pointsUsed() <= 0) {
            return null;
        }

        Result<MemberPointsReserveResponse> response = memberClient.reservePoints(new MemberPointsReserveRequest(
                userId,
                orderNo,
                "ORDER_DEDUCTION",
                deduction.pointsUsed(),
                "reserve:" + orderNo));
        if (response == null || response.getCode() != 200 || response.getData() == null
                || !Objects.equals(response.getData().getReservedPoints(), deduction.pointsUsed())
                || response.getData().getReservationNo() == null || response.getData().getReservationNo().isBlank()) {
            throw remoteBusinessException(response, OrderErrorCode.ORDER_FORBIDDEN.getCode(), "points reservation failed");
        }
        return response.getData().getReservationNo();
    }

    private PointsDeductionSnapshot calculatePointsDeduction(CreateOrderRequest request, BigDecimal originalTotal) {
        if (!Boolean.TRUE.equals(request.getUsePoints()) || request.getPointsToUse() == null || request.getPointsToUse() <= 0) {
            return new PointsDeductionSnapshot(0, BigDecimal.ZERO.setScale(2, RoundingMode.DOWN), pointsPerYuan);
        }
        if (!pointsDeductionEnabled || pointsPerYuan <= 0) {
            throw new BusinessException(OrderErrorCode.ORDER_FORBIDDEN);
        }
        if (request.getPointsToUse() % pointsPerYuan != 0) {
            throw new BusinessException(OrderErrorCode.ORDER_FORBIDDEN);
        }
        BigDecimal deductionAmount = BigDecimal.valueOf(request.getPointsToUse())
                .divide(BigDecimal.valueOf(pointsPerYuan), 2, RoundingMode.DOWN);
        if (deductionAmount.compareTo(BigDecimal.ZERO) <= 0 || deductionAmount.compareTo(originalTotal) > 0) {
            throw new BusinessException(OrderErrorCode.ORDER_FORBIDDEN);
        }
        return new PointsDeductionSnapshot(request.getPointsToUse(), deductionAmount, pointsPerYuan);
    }

    private void releaseReservedPointsQuietly(String reservationNo, String orderNo, String reason) {
        if (reservationNo == null || reservationNo.isBlank()) {
            return;
        }
        try {
            memberClient.releasePoints(reservationNo, new MemberPointsReservationReleaseRequest(
                    reservationNo,
                    reason,
                    "release:" + orderNo + ":" + reason));
        } catch (Exception ex) {
            log.warn("release reserved points failed: reservationNo={}, orderNo={}, reason={}",
                    reservationNo, orderNo, reason, ex);
        }
    }

    private BusinessException remoteBusinessException(Result<?> response, int defaultCode, String defaultMessage) {
        int code = response != null ? response.getCode() : defaultCode;
        String message = response != null && response.getMessage() != null ? response.getMessage() : defaultMessage;
        return new BusinessException(new ErrorCode() {
            @Override
            public int getCode() {
                return code;
            }

            @Override
            public String getMessage() {
                return message;
            }
        });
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

    private String statusText(Integer status) {
        return OrderStatus.text(status);
    }

    private OutboxMessageVO toOutboxVO(OutboxMessage message) {
        OutboxMessageVO vo = new OutboxMessageVO();
        vo.setId(message.getId());
        vo.setAggregateId(message.getAggregateId());
        vo.setTopic(message.getTopic());
        vo.setStatus(message.getStatus());
        vo.setRetryCount(message.getRetryCount());
        vo.setNextRetryAt(message.getNextRetryAt());
        vo.setLastError(message.getLastError());
        vo.setCreatedAt(message.getCreatedAt());
        return vo;
    }

    private String generateOrderNo() {
        return LocalDateTime.now().format(DateTimeFormatter.ofPattern("yyyyMMddHHmmss")) +
                String.format("%06d", Math.abs((int) (System.nanoTime() % 1_000_000)));
    }

    private record PointsDeductionSnapshot(Integer pointsUsed, BigDecimal deductionAmount, Integer pointsDeductionRatio) {
    }
}
