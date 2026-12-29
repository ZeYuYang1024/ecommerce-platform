package com.ecommerce.order.checkout;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.ecommerce.common.constant.OrderStatus;
import com.ecommerce.common.dto.CheckoutCartLine;
import com.ecommerce.common.dto.CouponVerifyVO;
import com.ecommerce.common.dto.OrderInventoryMessage;
import com.ecommerce.common.dto.OrderItemMessage;
import com.ecommerce.common.dto.SkuBatchVO;
import com.ecommerce.common.outbox.OutboxService;
import com.ecommerce.common.result.BusinessException;
import com.ecommerce.common.result.ErrorCode;
import com.ecommerce.common.result.Result;
import com.ecommerce.common.util.SnowflakeUtils;
import com.ecommerce.order.client.CartClient;
import com.ecommerce.order.client.CartClientFallback;
import com.ecommerce.order.client.CouponClient;
import com.ecommerce.order.client.MemberClient;
import com.ecommerce.order.client.ProductSpuClient;
import com.ecommerce.order.client.dto.CouponUseRequest;
import com.ecommerce.order.client.dto.CouponVerifyRequest;
import com.ecommerce.order.client.dto.MemberPointsReservationReleaseRequest;
import com.ecommerce.order.client.dto.MemberPointsReserveRequest;
import com.ecommerce.order.client.dto.MemberPointsReserveResponse;
import com.ecommerce.order.common.OrderErrorCode;
import com.ecommerce.order.dto.request.CreateOrderRequest;
import com.ecommerce.order.dto.response.OrderVO;
import com.ecommerce.order.entity.Order;
import com.ecommerce.order.entity.OrderItem;
import com.ecommerce.order.mapper.OrderItemMapper;
import com.ecommerce.order.mapper.OrderMapper;
import com.ecommerce.order.outbox.CouponReleaseOutboxService;
import com.ecommerce.order.query.BuyerOrderDetails;
import com.ecommerce.order.query.view.OrderViews;

import feign.FeignException;
import feign.RetryableException;

import lombok.RequiredArgsConstructor;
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
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.StringJoiner;
import java.util.stream.Collectors;
import java.util.stream.Stream;

@Slf4j
@Service
@RequiredArgsConstructor
class OrderCheckoutImpl implements OrderCheckout {

    private static final int ITEM_NAME_MAX_LENGTH = 256;
    private static final String ITEM_NAME_SEPARATOR = " · ";
    private static final JsonMapper SKU_SPEC_MAPPER =
            JsonMapper.builder().enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS).build();

    private final OrderMapper orderMapper;
    private final OrderItemMapper itemMapper;
    private final CartClient cartClient;
    private final CouponClient couponClient;
    private final ProductSpuClient productSpuClient;
    private final MemberClient memberClient;
    private final OutboxService outboxService;
    private final CouponReleaseOutboxService couponReleaseOutboxService;
    private final BuyerOrderDetails details;
    private final OrderViews views;

    @Value("${member.points.deduction.enabled:true}")
    private boolean pointsDeductionEnabled;

    @Value("${member.points.deduction.points-per-yuan:100}")
    private int pointsPerYuan;

    @Override
    @Transactional
    public OrderVO place(Long userId, CreateOrderRequest request) {
        if (request.getItems() == null || request.getItems().isEmpty()) {
            throw new BusinessException(OrderErrorCode.ORDER_ITEMS_EMPTY);
        }

        for (CreateOrderRequest.OrderItemRequest item : request.getItems()) {
            if (item == null
                    || item.getSkuId() == null
                    || item.getSkuId() <= 0
                    || item.getQuantity() == null
                    || item.getQuantity() <= 0) {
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

        BigDecimal couponDiscount =
                verifyCoupon(request.getUserCouponId(), userId, originalTotal, merchantSubtotals);
        BigDecimal amountAfterCoupon = originalTotal.subtract(couponDiscount);
        PointsDeductionSnapshot deduction = calculatePointsDeduction(request, amountAfterCoupon);

        Order order = new Order();
        order.setId(SnowflakeUtils.nextId());
        order.setOrderNo(
                LegacyScope.current() != null ? LegacyScope.current().orderNo() : requestId == null
                        ? generateOrderNo()
                        : "C"
                                + digest(userId + ":" + requestId)
                                        .substring(0, 31)
                                        .toUpperCase(java.util.Locale.ROOT));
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
            Order existing =
                    orderMapper.selectOne(checkoutScope(userId, requestId).last("FOR UPDATE"));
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

            outboxService.enqueue(
                    "order",
                    order.getOrderNo(),
                    "order-created",
                    new OrderInventoryMessage(
                            order.getOrderNo(),
                            SnowflakeUtils.nextIdStr(),
                            "order-created:" + order.getOrderNo(),
                            lockItems));

            String reservationNo =
                    reservePointsIfNeeded(userId, request, order.getOrderNo(), deduction);
            if (reservationNo != null) {
                order.setPointsReservationNo(reservationNo);
                orderMapper.setPointsReservation(order.getId(), reservationNo);
            }

            if (request.getUserCouponId() != null) {
                if (LegacyScope.current() == null) releaseCouponIfCheckoutRollsBack(request.getUserCouponId(), order.getOrderNo());
                Result<Void> used =
                        couponClient.use(
                                new CouponUseRequest(
                                        request.getUserCouponId(), order.getOrderNo()));
                if (used == null || used.getCode() != 200) {
                    throw remoteBusinessException(
                            used,
                            OrderErrorCode.ORDER_FORBIDDEN.getCode(),
                            "coupon reservation failed");
                }
            }

            return views.created(order);
        } catch (RuntimeException ex) {
            if (LegacyScope.current() == null) releaseReservedPointsQuietly(
                    order.getPointsReservationNo(), order.getOrderNo(), "ORDER_CREATE_FAILED");
            throw ex;
        }
    }

    private BigDecimal verifyCoupon(
            Long userCouponId,
            Long userId,
            BigDecimal originalTotal,
            Map<Long, BigDecimal> merchantSubtotals) {
        if (userCouponId == null) return BigDecimal.ZERO.setScale(2, RoundingMode.DOWN);
        Result<CouponVerifyVO> result =
                couponClient.verify(
                        new CouponVerifyRequest(
                                userCouponId, userId, originalTotal, merchantSubtotals));
        if (result == null
                || result.getCode() != 200
                || result.getData() == null
                || !result.getData().isValid()
                || result.getData().getDiscount() == null) {
            throw remoteBusinessException(
                    result != null && result.getCode() == 200 ? null : result,
                    OrderErrorCode.ORDER_FORBIDDEN.getCode(),
                    "coupon verification failed");
        }
        BigDecimal discount = result.getData().getDiscount();
        if (discount.signum() < 0
                || discount.compareTo(originalTotal) > 0
                || discount.stripTrailingZeros().scale() > 2) {
            throw new BusinessException(OrderErrorCode.ORDER_FORBIDDEN);
        }
        return discount;
    }

    private void enqueueCouponReleaseQuietly(Long userCouponId, String orderNo) {
        try {
            couponReleaseOutboxService.enqueue(userCouponId, orderNo);
        } catch (Exception ex) {
            log.warn(
                    "enqueue coupon release after checkout failure failed: userCouponId={}, orderNo={}",
                    userCouponId,
                    orderNo,
                    ex);
        }
    }

    private void releaseCouponIfCheckoutRollsBack(Long userCouponId, String orderNo) {
        if (!TransactionSynchronizationManager.isSynchronizationActive()) {
            return;
        }
        TransactionSynchronizationManager.registerSynchronization(
                new TransactionSynchronization() {
                    @Override
                    public void afterCompletion(int status) {
                        if (status == TransactionSynchronization.STATUS_ROLLED_BACK) {
                            enqueueCouponReleaseQuietly(userCouponId, orderNo);
                        }
                    }
                });
    }

    private LambdaQueryWrapper<Order> checkoutScope(Long userId, String requestId) {
        return new LambdaQueryWrapper<Order>()
                .eq(Order::getUserId, userId)
                .eq(Order::getClientRequestId, requestId);
    }

    @Override
    public OrderVO recover(Long userId, String requestId) {
        Order order = orderMapper.selectOne(checkoutScope(userId, requestId));
        if (order == null) {
            throw new BusinessException(OrderErrorCode.ORDER_NOT_FOUND);
        }
        OrderVO view = details.buyerDetail(userId, order.getId());
        view.setUserCouponId(order.getUserCouponId());
        return view;
    }

    @Override
    public Result<Void> cleanPurchasedCart(
            Long userId, String orderNo, List<CheckoutCartLine> lines) {
        OrderVO order = details.buyerDetailByNumber(userId, orderNo);
        if (Integer.valueOf(OrderStatus.CANCELLED).equals(order.getStatus())
                || Integer.valueOf(OrderStatus.REFUNDED).equals(order.getStatus()))
            return Result.ok();

        Map<Long, Integer> purchased = new HashMap<>();
        for (OrderVO.OrderItemVO item : order.getItems()) {
            purchased.merge(item.getSkuId(), item.getQuantity(), Math::addExact);
        }
        List<CheckoutCartLine> eligible = new ArrayList<>();
        for (CheckoutCartLine line : lines) {
            Integer quantity = purchased.remove(line.skuId());
            if (quantity != null) {
                eligible.add(
                        new CheckoutCartLine(
                                line.skuId(),
                                Math.min(quantity, line.quantity()),
                                line.lineId(),
                                line.addedCount()));
            }
        }
        if (eligible.isEmpty()) return Result.ok();
        try {
            return cartClient.removePurchased(userId, order.getId(), eligible);
        } catch (FeignException.FeignServerException | RetryableException failure) {
            // Without a circuit breaker Feign propagates 5xx and transport failures directly.
            log.warn(
                    "Cart cleanup failed for orderId={}, status={}",
                    order.getId(),
                    failure.status());
            return CartClientFallback.unavailable();
        }
    }

    private OrderVO existingCheckout(Order order, String fingerprint) {
        if (!Objects.equals(fingerprint, order.getCheckoutFingerprint())) {
            throw new BusinessException(OrderErrorCode.CHECKOUT_CONFLICT);
        }
        return views.replayed(order, itemMapper.findByOrderIds(List.of(order.getId())));
    }

    static String checkoutFingerprint(CreateOrderRequest request) {
        Map<Long, Long> quantities = new java.util.TreeMap<>();
        request.getItems()
                .forEach(
                        item ->
                                quantities.merge(
                                        item.getSkuId(),
                                        item.getQuantity().longValue(),
                                        Long::sum));
        return digest(
                List.of(
                                        request.getReceiverName(),
                                        request.getReceiverPhone(),
                                        request.getReceiverAddress())
                                .stream()
                                .map(value -> value.length() + ":" + value)
                                .collect(Collectors.joining())
                        + "|"
                        + (Boolean.TRUE.equals(request.getUsePoints())
                                ? request.getPointsToUse()
                                : 0)
                        + "|"
                        + request.getUserCouponId()
                        + "|"
                        + quantities);
    }

    static String digest(String value) {
        try {
            return HexFormat.of()
                    .formatHex(
                            MessageDigest.getInstance("SHA-256")
                                    .digest(value.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException unavailable) {
            throw new IllegalStateException(unavailable);
        }
    }

    private Map<Long, SkuBatchVO> loadSkuSnapshots(CreateOrderRequest request) {
        List<Long> skuIds =
                request.getItems().stream()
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
            if (snapshot == null
                    || snapshot.getSkuId() == null
                    || snapshot.getSpuId() == null
                    || snapshot.getPrice() == null) {
                throw new BusinessException(OrderErrorCode.ORDER_ITEMS_EMPTY);
            }
            if (!Integer.valueOf(1).equals(snapshot.getSpuStatus())
                    || snapshot.getPrice().signum() < 0
                    || snapshot.getPrice().stripTrailingZeros().scale() > 2) {
                throw remoteBusinessException(
                        null,
                        OrderErrorCode.ORDER_ITEM_UNAVAILABLE.getCode(),
                        "商品已下架或不可购买，SKU " + snapshot.getSkuId());
            }
            skuMap.put(snapshot.getSkuId(), snapshot);
        }
        if (!skuMap.keySet().containsAll(skuIds)) {
            throw new BusinessException(OrderErrorCode.ORDER_ITEMS_EMPTY);
        }
        return skuMap;
    }

    static String snapshotItemName(SkuBatchVO sku) {
        String skuName = Objects.toString(sku.getSkuName(), "").strip();
        String spuName = Objects.toString(sku.getSpuName(), "").strip();
        String spec = formatSkuSpec(sku.getSpec());
        String name;
        if (spec.isEmpty() && !skuName.isEmpty()) {
            name = skuName;
        } else {
            String variant = spec.isEmpty() ? "规格 " + sku.getSkuId() : spec;
            name =
                    Stream.of(spuName, skuName, variant)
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

    static String formatSkuSpec(String spec) {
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

    private String reservePointsIfNeeded(
            Long userId,
            CreateOrderRequest request,
            String orderNo,
            PointsDeductionSnapshot deduction) {
        if (!Boolean.TRUE.equals(request.getUsePoints())) {
            return null;
        }
        if (deduction.pointsUsed() == null || deduction.pointsUsed() <= 0) {
            return null;
        }

        Result<MemberPointsReserveResponse> response =
                memberClient.reservePoints(
                        new MemberPointsReserveRequest(
                                userId,
                                orderNo,
                                "ORDER_DEDUCTION",
                                deduction.pointsUsed(),
                                "reserve:" + orderNo));
        if (response == null
                || response.getCode() != 200
                || response.getData() == null
                || !"RESERVED".equals(response.getData().getStatus())
                || !Objects.equals(response.getData().getReservedPoints(), deduction.pointsUsed())
                || response.getData().getReservationNo() == null
                || response.getData().getReservationNo().isBlank()) {
            throw remoteBusinessException(
                    response != null && response.getCode() != 200 ? response : null,
                    OrderErrorCode.ORDER_FORBIDDEN.getCode(),
                    "points reservation failed");
        }
        return response.getData().getReservationNo();
    }

    private PointsDeductionSnapshot calculatePointsDeduction(
            CreateOrderRequest request, BigDecimal originalTotal) {
        if (!Boolean.TRUE.equals(request.getUsePoints())
                || request.getPointsToUse() == null
                || request.getPointsToUse() <= 0) {
            return new PointsDeductionSnapshot(
                    0, BigDecimal.ZERO.setScale(2, RoundingMode.DOWN), pointsPerYuan);
        }
        if (!pointsDeductionEnabled || pointsPerYuan <= 0) {
            throw new BusinessException(OrderErrorCode.ORDER_FORBIDDEN);
        }
        if (request.getPointsToUse() % pointsPerYuan != 0) {
            throw new BusinessException(OrderErrorCode.ORDER_FORBIDDEN);
        }
        BigDecimal deductionAmount =
                BigDecimal.valueOf(request.getPointsToUse())
                        .divide(BigDecimal.valueOf(pointsPerYuan), 2, RoundingMode.DOWN);
        if (deductionAmount.compareTo(BigDecimal.ZERO) <= 0
                || deductionAmount.compareTo(originalTotal) > 0) {
            throw new BusinessException(OrderErrorCode.ORDER_FORBIDDEN);
        }
        return new PointsDeductionSnapshot(
                request.getPointsToUse(), deductionAmount, pointsPerYuan);
    }

    private void releaseReservedPointsQuietly(String reservationNo, String orderNo, String reason) {
        if (reservationNo == null || reservationNo.isBlank()) {
            return;
        }
        try {
            Result<Void> result =
                    memberClient.releasePoints(
                            reservationNo,
                            new MemberPointsReservationReleaseRequest(
                                    reservationNo, reason, "release:" + orderNo + ":" + reason));
            if (result == null || result.getCode() != 200) {
                log.warn(
                        "reserved points release unconfirmed: reservationNo={}, orderNo={}, reason={}, code={}",
                        reservationNo,
                        orderNo,
                        reason,
                        result == null ? "null" : result.getCode());
            }
        } catch (Exception ex) {
            log.warn(
                    "release reserved points failed: reservationNo={}, orderNo={}, reason={}",
                    reservationNo,
                    orderNo,
                    reason,
                    ex);
        }
    }

    private BusinessException remoteBusinessException(
            Result<?> response, int defaultCode, String defaultMessage) {
        int code = response != null ? response.getCode() : defaultCode;
        String message =
                response != null && response.getMessage() != null
                        ? response.getMessage()
                        : defaultMessage;
        return new BusinessException(
                new ErrorCode() {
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

    static String generateOrderNo() {
        return LocalDateTime.now().format(DateTimeFormatter.ofPattern("yyyyMMddHHmmss"))
                + String.format("%06d", Math.abs((int) (System.nanoTime() % 1_000_000)));
    }

    private record PointsDeductionSnapshot(
            Integer pointsUsed, BigDecimal deductionAmount, Integer pointsDeductionRatio) {}
}
