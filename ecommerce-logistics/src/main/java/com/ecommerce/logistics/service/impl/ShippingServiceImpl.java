package com.ecommerce.logistics.service.impl;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.metadata.IPage;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.ecommerce.common.constant.OrderStatus;
import com.ecommerce.common.constant.WarehouseStockMode;
import com.ecommerce.common.dto.OrderDeliveredMessage;
import com.ecommerce.common.dto.OrderInternalVO;
import com.ecommerce.common.dto.ShippingDispatchedMessage;
import com.ecommerce.common.dto.ShippingExceptionMessage;
import com.ecommerce.common.outbox.OutboxService;
import com.ecommerce.common.result.BusinessException;
import com.ecommerce.common.result.Result;
import com.ecommerce.common.tenant.MerchantTenantSupport;
import com.ecommerce.common.util.SnowflakeUtils;
import com.ecommerce.logistics.client.OrderClient;
import com.ecommerce.logistics.client.WarehouseClient;
import com.ecommerce.logistics.client.dto.WarehouseInfoVO;
import com.ecommerce.logistics.common.FulfillmentStatus;
import com.ecommerce.logistics.common.LogisticsErrorCode;
import com.ecommerce.logistics.common.ShippingStatus;
import com.ecommerce.logistics.common.ManagedOutboundState;
import com.ecommerce.logistics.dto.request.CreateShippingRequest;
import com.ecommerce.logistics.dto.response.FulfillmentSummaryVO;
import com.ecommerce.logistics.dto.response.ShippingOrderVO;
import com.ecommerce.logistics.dto.response.TrackingVO;
import com.ecommerce.logistics.entity.LogisticsProvider;
import com.ecommerce.logistics.entity.ShippingOrder;
import com.ecommerce.logistics.entity.ShippingOrderItem;
import com.ecommerce.logistics.entity.TrackingRecord;
import com.ecommerce.logistics.mapper.LogisticsProviderMapper;
import com.ecommerce.logistics.mapper.ShippingOrderItemMapper;
import com.ecommerce.logistics.mapper.ShippingOrderMapper;
import com.ecommerce.logistics.mapper.TrackingRecordMapper;
import com.ecommerce.logistics.provider.AggregationProvider;
import com.ecommerce.logistics.provider.dto.TrackingQueryResponse;
import com.fasterxml.jackson.annotation.JsonAlias;
import com.ecommerce.logistics.service.ShippingService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.util.DigestUtils;
import tools.jackson.databind.json.JsonMapper;

import java.nio.charset.StandardCharsets;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.*;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.stream.Collectors;

@Slf4j
@Service
@RequiredArgsConstructor
public class ShippingServiceImpl implements ShippingService {

    private final ShippingOrderMapper shippingOrderMapper;
    private final ShippingOrderItemMapper shippingOrderItemMapper;
    private final LogisticsProviderMapper providerMapper;
    private final TrackingRecordMapper trackingRecordMapper;
    private final OutboxService outboxService;
    private final AggregationProvider aggregationProvider;
    private final WarehouseClient warehouseClient;
    private final OrderClient orderClient;
    private final JsonMapper jsonMapper;

    @Value("${logistics.tracking.cache-minutes:30}")
    private int trackingCacheMinutes;

    private static final DateTimeFormatter NO_SUFFIX = DateTimeFormatter.ofPattern("yyyyMMddHHmmss");
    private static final AtomicInteger shippingNoCounter = new AtomicInteger(
            (int) (System.currentTimeMillis() % 100000));

    @Override
    @Transactional(timeout = 120)
    public ShippingOrderVO createShipping(CreateShippingRequest request, String userType, Long merchantId) {
        // idempotency check
        ShippingOrder existing = shippingOrderMapper.selectOne(
                new LambdaQueryWrapper<ShippingOrder>()
                        .eq(ShippingOrder::getOrderId, request.getOrderId())
                        .eq(ShippingOrder::getClientRequestId, request.getClientRequestId()));
        if (existing != null) {
            MerchantTenantSupport.requireOwnerAccess(merchantId, existing.getMerchantId(), LogisticsErrorCode.SHIPPING_FORBIDDEN);
            return toVO(existing);
        }

        LogisticsProvider provider = providerMapper.selectById(request.getProviderId());
        if (provider == null || provider.getStatus() != 1) {
            throw new BusinessException(LogisticsErrorCode.PROVIDER_NOT_FOUND);
        }

        // duplicate trackingNo check
        if (shippingOrderMapper.exists(new LambdaQueryWrapper<ShippingOrder>()
                .eq(ShippingOrder::getProviderId, request.getProviderId())
                .eq(ShippingOrder::getTrackingNo, request.getTrackingNo())
                .ne(ShippingOrder::getShippingStatus, ShippingStatus.CANCELLED))) {
            throw new BusinessException(LogisticsErrorCode.SHIPPING_DUPLICATE);
        }

        // prevent duplicate order items from being shipped
        List<ShippingOrderItem> allShipped = shippingOrderItemMapper.selectList(
                new LambdaQueryWrapper<ShippingOrderItem>()
                        .inSql(ShippingOrderItem::getShippingId, "SELECT id FROM shipping_order WHERE deleted = 0 AND shipping_status <> "
                                + ShippingStatus.CANCELLED)
                        .in(ShippingOrderItem::getOrderItemId,
                                request.getItems().stream().map(CreateShippingRequest.ShippingItemRequest::getOrderItemId).toList()));
        if (!allShipped.isEmpty()) {
            throw new BusinessException(LogisticsErrorCode.QUANTITY_EXCEEDS_ORDER);
        }

        OrderInternalVO orderSnapshot = loadOrderSnapshot(request.getOrderId());
        validateOrderForShipping(orderSnapshot);
        validateWholeOrderItems(orderSnapshot, request.getItems());

        String shippingNo = "SH" + LocalDateTime.now().format(NO_SUFFIX) + String.format("%05d", shippingNoCounter.getAndUpdate(n -> (n + 1) % 100000));

        WarehouseInfoVO warehouse = loadWarehouse(request.getWarehouseId());
        if (warehouse != null) {
            MerchantTenantSupport.requireOwnerAccess(
                    merchantId, warehouse.getMerchantId(), LogisticsErrorCode.WAREHOUSE_FORBIDDEN);
        }
        boolean managedWarehouse = isManagedWarehouse(warehouse);
        List<Long> owners = orderSnapshot.getItems().stream()
                .map(OrderInternalVO.OrderItemSnapshot::getMerchantId).distinct().toList();
        Long resolvedMerchantId = owners.size() == 1 ? owners.getFirst() : null;
        MerchantTenantSupport.requireOwnerAccess(merchantId, resolvedMerchantId, LogisticsErrorCode.SHIPPING_FORBIDDEN);
        if (warehouse != null && warehouse.getMerchantId() != null
                && (owners.size() != 1 || !Objects.equals(warehouse.getMerchantId(), resolvedMerchantId))) {
            throw new BusinessException(LogisticsErrorCode.WAREHOUSE_FORBIDDEN);
        }
        long shippingId = SnowflakeUtils.nextId();
        claimShipping(request.getOrderId(), shippingNo, shippingId, managedWarehouse);

        ShippingOrder order = new ShippingOrder();
        order.setId(shippingId);
        order.setShippingNo(shippingNo);
        order.setClientRequestId(request.getClientRequestId());
        order.setOrderId(request.getOrderId());
        order.setOrderNo(orderSnapshot.getOrderNo());
        order.setWarehouseId(request.getWarehouseId());
        order.setProviderId(request.getProviderId());
        order.setProviderCode(provider.getProviderCode());
        order.setTrackingNo(request.getTrackingNo());
        order.setDispatchType(0);
        order.setSourceType(request.getSourceType() != null ? request.getSourceType() : 0);
        order.setPackageWeight(request.getPackageWeight() != null ? request.getPackageWeight() : 0);
        order.setPackageSize(request.getPackageSize());
        order.setMerchantId(resolvedMerchantId);
        order.setVersion(0);
        order.setWholeOrder(true);

        // Managed warehouse: create outbound and wait for outbound-shipped event.
        // Light warehouse: dispatch immediately.
        if (managedWarehouse) {
            order.setShippingStatus(ShippingStatus.PENDING);
            order.setOutboundState(ManagedOutboundState.REQUESTED);
        } else {
            order.setShippingStatus(ShippingStatus.DISPATCHED);
            order.setShippedAt(LocalDateTime.now());
        }
        shippingOrderMapper.insert(order);

        for (CreateShippingRequest.ShippingItemRequest itemReq : request.getItems()) {
            ShippingOrderItem item = new ShippingOrderItem();
            item.setShippingId(order.getId());
            item.setOrderItemId(itemReq.getOrderItemId());
            item.setSkuId(itemReq.getSkuId());
            item.setQuantity(itemReq.getQuantity());
            shippingOrderItemMapper.insert(item);
        }

        if (!managedWarehouse) {
            ShippingDispatchedMessage msg = new ShippingDispatchedMessage();
            msg.setShippingId(order.getId());
            msg.setOrderId(order.getOrderId());
            msg.setOrderNo(order.getOrderNo());
            msg.setTrackingNo(order.getTrackingNo());
            msg.setShippingStatus(order.getShippingStatus());
            msg.setWholeOrder(true);
            msg.setUserId(orderSnapshot.getUserId());
            msg.setMerchantId(resolvedMerchantId);
            msg.setTransactionId("logistics-dispatch-" + shippingNo);
            msg.setIdempotencyKey("shipping-dispatched:" + shippingNo);
            msg.setOccurredAt(LocalDateTime.now());
            outboxService.enqueue("shipping", shippingNo, "shipping-dispatched", msg);
        }

        log.info("Shipping order created: shippingNo={}, orderId={}, trackingNo={}, warehouseManaged={}",
                shippingNo, request.getOrderId(), request.getTrackingNo(), managedWarehouse);
        return toVO(order);
    }

    private void claimShipping(Long orderId, String shippingNo, Long shippingId, boolean managedWarehouse) {
        requireShippingClaim(orderId, shippingNo, shippingId, managedWarehouse);
        if (!TransactionSynchronizationManager.isSynchronizationActive()) return;

        TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
            @Override
            public void beforeCommit(boolean readOnly) {
                requireShippingClaim(orderId, shippingNo, shippingId, managedWarehouse);
            }

            @Override
            public void afterCommit() {
                try {
                    Result<Void> confirmed = orderClient.confirmShipping(orderId, shippingNo);
                    if (confirmed == null || confirmed.getCode() != 200) {
                        log.warn("Shipment claim confirmation will be retried after its lease expires: {}", shippingNo);
                    }
                } catch (RuntimeException failure) {
                    log.warn("Shipment claim confirmation will be retried after its lease expires: {}", shippingNo, failure);
                }
            }

            @Override
            public void afterCompletion(int status) {
                if (status != STATUS_ROLLED_BACK) return;
                try {
                    orderClient.releaseShipping(orderId, shippingNo);
                } catch (RuntimeException failure) {
                    log.warn("Rolled-back shipment claim {} will be checked after its lease expires", shippingNo, failure);
                }
            }
        });
    }

    private void requireShippingClaim(Long orderId, String shippingNo, Long shippingId, boolean managedWarehouse) {
        Result<Void> result = orderClient.claimShipping(orderId, shippingNo, shippingId, managedWarehouse);
        if (result == null || result.getCode() != 200) {
            throw new BusinessException(LogisticsErrorCode.SHIPPING_BLOCKED);
        }
    }

    @Override
    public IPage<ShippingOrderVO> listShipping(int page, int size, String orderNo, Integer shippingStatus, Long merchantId) {
        LambdaQueryWrapper<ShippingOrder> wrapper = new LambdaQueryWrapper<>();
        if (orderNo != null && !orderNo.isEmpty()) wrapper.eq(ShippingOrder::getOrderNo, orderNo);
        if (shippingStatus != null) wrapper.eq(ShippingOrder::getShippingStatus, shippingStatus);
        if (merchantId != null) wrapper.eq(ShippingOrder::getMerchantId, merchantId);
        wrapper.orderByDesc(ShippingOrder::getCreatedAt, ShippingOrder::getId);

        Page<ShippingOrder> p = new Page<>(page, size);
        IPage<ShippingOrder> result = shippingOrderMapper.selectPage(p, wrapper);

        // Batch-fetch items and providers to avoid N+1 queries in toVO
        if (!result.getRecords().isEmpty()) {
            List<Long> shippingIds = result.getRecords().stream()
                    .map(ShippingOrder::getId).collect(Collectors.toList());
            List<ShippingOrderItem> allItems = shippingOrderItemMapper.selectList(
                    new LambdaQueryWrapper<ShippingOrderItem>().in(ShippingOrderItem::getShippingId, shippingIds));
            Map<Long, List<ShippingOrderItem>> itemsByShippingId = allItems.stream()
                    .collect(Collectors.groupingBy(ShippingOrderItem::getShippingId));

            Set<Long> providerIds = result.getRecords().stream()
                    .map(ShippingOrder::getProviderId).collect(Collectors.toSet());
            Map<Long, LogisticsProvider> providerMap = providerMapper.selectBatchIds(providerIds).stream()
                    .collect(Collectors.toMap(LogisticsProvider::getId, p2 -> p2));

            return result.convert(order -> toVO(order, itemsByShippingId, providerMap));
        }

        return result.convert(this::toVO);
    }

    @Override
    public ShippingOrderVO getShipping(Long id, String userType, Long merchantId) {
        ShippingOrder order = shippingOrderMapper.selectById(id);
        if (order == null) throw new BusinessException(LogisticsErrorCode.SHIPPING_NOT_FOUND);
        MerchantTenantSupport.requireOwnerAccess(
                merchantId, order.getMerchantId(), LogisticsErrorCode.SHIPPING_FORBIDDEN);
        return toVO(order);
    }

    @Override
    public ShippingOrderVO getShippingByOrderId(Long orderId) {
        ShippingOrder order = shippingOrderMapper.selectOne(
                new LambdaQueryWrapper<ShippingOrder>().eq(ShippingOrder::getOrderId, orderId)
                        .ne(ShippingOrder::getShippingStatus, ShippingStatus.CANCELLED)
                        .orderByDesc(ShippingOrder::getCreatedAt).last("LIMIT 1"));
        if (order == null) throw new BusinessException(LogisticsErrorCode.SHIPPING_NOT_FOUND);
        return toVO(order);
    }

    @Override
    public TrackingVO getTracking(Long shippingId, Long merchantId) {
        ShippingOrder order = shippingOrderMapper.selectById(shippingId);
        if (order == null) throw new BusinessException(LogisticsErrorCode.SHIPPING_NOT_FOUND);
        MerchantTenantSupport.requireOwnerAccess(
                merchantId, order.getMerchantId(), LogisticsErrorCode.SHIPPING_FORBIDDEN);

        List<TrackingRecord> localTracks = trackingRecordMapper.selectList(
                new LambdaQueryWrapper<TrackingRecord>()
                        .eq(TrackingRecord::getShippingId, shippingId)
                        .orderByDesc(TrackingRecord::getTraceTime));

        // refresh from remote if local tracks are empty or stale
        boolean needRefresh = localTracks.isEmpty();
        if (!localTracks.isEmpty()) {
            LocalDateTime latest = localTracks.get(0).getTraceTime();
            needRefresh = latest.plusMinutes(trackingCacheMinutes).isBefore(LocalDateTime.now());
        }

        if (needRefresh) {
            try {
                TrackingQueryResponse resp = aggregationProvider.queryTracking(
                        order.getTrackingNo(), resolveAggregationTrackingCode(order));
                if (resp != null && resp.isSuccess() && resp.getTraces() != null) {
                    for (TrackingQueryResponse.TraceItem t : resp.getTraces()) {
                        String traceHash = DigestUtils.md5DigestAsHex(
                                (order.getTrackingNo() + t.getTime().toString() + t.getDesc()).getBytes(StandardCharsets.UTF_8));
                        if (trackingRecordMapper.exists(new LambdaQueryWrapper<TrackingRecord>()
                                .eq(TrackingRecord::getShippingId, shippingId)
                                .eq(TrackingRecord::getTraceHash, traceHash))) {
                            continue;
                        }
                        TrackingRecord record = new TrackingRecord();
                        record.setShippingId(shippingId);
                        record.setProviderCode(order.getProviderCode());
                        record.setTrackingNo(order.getTrackingNo());
                        record.setTraceHash(traceHash);
                        record.setTraceTime(t.getTime());
                        record.setTraceDesc(t.getDesc());
                        record.setTraceStatus(t.getStatus());
                        record.setLocation(t.getLocation());
                        trackingRecordMapper.insert(record);
                    }
                    // reload local tracks after refresh
                    localTracks = trackingRecordMapper.selectList(
                            new LambdaQueryWrapper<TrackingRecord>()
                                    .eq(TrackingRecord::getShippingId, shippingId)
                                    .orderByDesc(TrackingRecord::getTraceTime));
                }
            } catch (Exception e) {
                log.warn("Failed to refresh tracking from provider: shippingId={}", shippingId, e);
            }
        }

        return buildTrackingVO(order, localTracks);
    }

    @Override
    public TrackingVO getTrackingByTrackingNo(String trackingNo, String providerCode, Long merchantId) {
        ShippingOrder order = shippingOrderMapper.selectOne(
                new LambdaQueryWrapper<ShippingOrder>()
                        .eq(ShippingOrder::getTrackingNo, trackingNo)
                        .ne(ShippingOrder::getShippingStatus, ShippingStatus.CANCELLED)
                        .eq(ShippingOrder::getProviderCode, providerCode)
                        .orderByDesc(ShippingOrder::getCreatedAt).last("LIMIT 1"));
        if (order == null) throw new BusinessException(LogisticsErrorCode.SHIPPING_NOT_FOUND);
        MerchantTenantSupport.requireOwnerAccess(
                merchantId, order.getMerchantId(), LogisticsErrorCode.SHIPPING_FORBIDDEN);
        return getTracking(order.getId(), merchantId);
    }

    @Override
    public List<FulfillmentSummaryVO> getFulfillmentSummary(List<Long> orderIds) {
        if (orderIds == null || orderIds.isEmpty()) return Collections.emptyList();

        List<ShippingOrder> orders = shippingOrderMapper.selectList(
                new LambdaQueryWrapper<ShippingOrder>().in(ShippingOrder::getOrderId, orderIds)
                        .ne(ShippingOrder::getShippingStatus, ShippingStatus.CANCELLED));

        Map<Long, List<ShippingOrder>> grouped = orders.stream()
                .collect(Collectors.groupingBy(ShippingOrder::getOrderId));

        return orderIds.stream().map(orderId -> {
            FulfillmentSummaryVO vo = new FulfillmentSummaryVO();
            vo.setOrderId(orderId);
            List<ShippingOrder> shippings = grouped.getOrDefault(orderId, Collections.emptyList());
            if (shippings.isEmpty()) {
                vo.setFulfillmentStatus(FulfillmentStatus.WAITING_SHIP);
            } else {
                boolean hasException = shippings.stream().anyMatch(s ->
                        s.getShippingStatus() == ShippingStatus.EXCEPTION
                                || s.getShippingStatus() == ShippingStatus.RETURNED);
                boolean allSigned = shippings.stream().allMatch(s -> s.getShippingStatus() == ShippingStatus.SIGNED);
                boolean allDispatched = shippings.stream().allMatch(s ->
                        s.getShippingStatus() == ShippingStatus.DISPATCHED
                                || s.getShippingStatus() == ShippingStatus.IN_TRANSIT
                                || s.getShippingStatus() == ShippingStatus.DELIVERING
                                || s.getShippingStatus() == ShippingStatus.SIGNED);

                boolean awaitingOutbound = shippings.stream().allMatch(s -> s.getShippingStatus() == ShippingStatus.PENDING);
                if (awaitingOutbound) vo.setFulfillmentStatus(FulfillmentStatus.PENDING_OUTBOUND);
                else if (hasException) vo.setFulfillmentStatus(FulfillmentStatus.EXCEPTION);
                else if (allSigned) vo.setFulfillmentStatus(FulfillmentStatus.DELIVERED);
                else if (allDispatched) vo.setFulfillmentStatus(FulfillmentStatus.DISPATCHED);
                else vo.setFulfillmentStatus(FulfillmentStatus.PARTIALLY_DISPATCHED);
            }
            vo.setFulfillmentStatusText(FulfillmentStatus.text(vo.getFulfillmentStatus()));
            vo.setShippingCount(shippings.size());
            vo.setDeliveredCount((int) shippings.stream().filter(s -> s.getShippingStatus() == ShippingStatus.SIGNED).count());

            ShippingOrder latestShipping = shippings.stream()
                    .filter(s -> s.getLastTraceDesc() != null)
                    .max(Comparator.comparing(ShippingOrder::getLastTraceTime, Comparator.nullsLast(Comparator.naturalOrder())))
                    .orElse(null);
            if (latestShipping != null) {
                vo.setLatestTraceDesc(latestShipping.getLastTraceDesc());
                vo.setLatestTraceTime(latestShipping.getLastTraceTime());
            }
            return vo;
        }).toList();
    }

    @Override
    @Transactional
    public void processCallback(String aggregationProviderCode, String rawBody, String signature) {
        log.info("Logistics callback received: aggregationProvider={}, body={}, signature={}",
                aggregationProviderCode, rawBody, signature);
        if (!aggregationProvider.verifyCallbackSignature(aggregationProviderCode, rawBody, signature)) {
            throw new BusinessException(LogisticsErrorCode.CALLBACK_SIGNATURE_INVALID);
        }
        CallbackPayload payload = parseCallbackPayload(rawBody);
        if (payload == null || payload.getTrackingNo() == null || payload.getStatus() == null) {
            return;
        }
        String carrierCode = resolveCarrierCode(payload, aggregationProviderCode);
        if (carrierCode == null) {
            log.warn("Ignore callback without carrier code: aggregationProvider={}, trackingNo={}",
                    aggregationProviderCode, payload.getTrackingNo());
            return;
        }

        ShippingOrder order = shippingOrderMapper.selectOne(
                new LambdaQueryWrapper<ShippingOrder>()
                        .eq(ShippingOrder::getTrackingNo, payload.getTrackingNo())
                        .gt(ShippingOrder::getShippingStatus, ShippingStatus.PENDING)
                        .ne(ShippingOrder::getShippingStatus, ShippingStatus.CANCELLED)
                        .eq(ShippingOrder::getProviderCode, carrierCode)
                        .orderByDesc(ShippingOrder::getCreatedAt)
                        .last("LIMIT 1 FOR UPDATE"));
        if (order == null) {
            log.warn("Ignore callback for unknown shipping: aggregationProvider={}, carrierCode={}, trackingNo={}",
                    aggregationProviderCode, carrierCode, payload.getTrackingNo());
            return;
        }

        persistTrackingRecord(order, carrierCode, rawBody, payload);
        updateShippingStatusFromCallback(order, payload);
    }

    @Override
    public String generateWaybill(Long shippingId, Long merchantId) {
        ShippingOrder order = shippingOrderMapper.selectById(shippingId);
        if (order == null) throw new BusinessException(LogisticsErrorCode.SHIPPING_NOT_FOUND);
        MerchantTenantSupport.requireOwnerAccess(
                merchantId, order.getMerchantId(), LogisticsErrorCode.SHIPPING_FORBIDDEN);

        // Call aggregation provider to get waybill
        // Phase 3 stub: generate a mock waybill URL
        String waybillUrl = "https://waybill.example.com/" + order.getTrackingNo() + ".pdf";
        order.setWaybillUrl(waybillUrl);
        shippingOrderMapper.updateById(order);
        log.info("Waybill generated: shippingId={}, url={}", shippingId, waybillUrl);
        return waybillUrl;
    }

    @Override
    @Transactional(timeout = 120)
    public List<ShippingOrderVO> batchShip(com.ecommerce.logistics.dto.request.BatchShipRequest request, String userType, Long merchantId) {
        List<ShippingOrderVO> results = new java.util.ArrayList<>();
        for (com.ecommerce.logistics.dto.request.BatchShipRequest.BatchShipItem item : request.getItems()) {
            OrderInternalVO orderSnapshot;
            try {
                orderSnapshot = loadOrderSnapshot(item.getOrderId());
            } catch (BusinessException e) {
                log.warn("Batch ship failed for orderId={}: {}", item.getOrderId(), e.getMessage());
                ShippingOrderVO errVo = new ShippingOrderVO();
                errVo.setOrderId(item.getOrderId());
                errVo.setOutboundError(e.getMessage());
                results.add(errVo);
                continue;
            }

            CreateShippingRequest shipReq = new CreateShippingRequest();
            shipReq.setOrderId(item.getOrderId());
            shipReq.setProviderId(item.getProviderId());
            shipReq.setWarehouseId(item.getWarehouseId());
            shipReq.setTrackingNo(item.getTrackingNo());
            shipReq.setPackageWeight(item.getPackageWeight());
            shipReq.setClientRequestId(item.getClientRequestId() != null ? item.getClientRequestId()
                    : "batch-" + item.getOrderId() + "-" + System.currentTimeMillis());
            shipReq.setItems(orderSnapshot.getItems() == null ? Collections.emptyList() : orderSnapshot.getItems().stream().map(orderItem -> {
                CreateShippingRequest.ShippingItemRequest shippingItem = new CreateShippingRequest.ShippingItemRequest();
                shippingItem.setOrderItemId(orderItem.getOrderItemId());
                shippingItem.setSkuId(orderItem.getSkuId());
                shippingItem.setQuantity(orderItem.getQuantity());
                return shippingItem;
            }).toList());

            try {
                ShippingOrderVO vo = createShipping(shipReq, userType, merchantId);
                results.add(vo);
            } catch (BusinessException e) {
                log.warn("Batch ship failed for orderId={}: {}", item.getOrderId(), e.getMessage());
                ShippingOrderVO errVo = new ShippingOrderVO();
                errVo.setOrderId(item.getOrderId());
                errVo.setOutboundError(e.getMessage());
                results.add(errVo);
            }
        }
        return results;
    }

    private ShippingOrderVO toVO(ShippingOrder order) {
        ShippingOrderVO vo = new ShippingOrderVO();
        vo.setId(order.getId());
        vo.setShippingNo(order.getShippingNo());
        vo.setOrderId(order.getOrderId());
        vo.setOrderNo(order.getOrderNo());
        vo.setWarehouseId(order.getWarehouseId());
        vo.setProviderId(order.getProviderId());
        vo.setProviderCode(order.getProviderCode());
        vo.setTrackingNo(order.getTrackingNo());
        vo.setShippingStatus(order.getShippingStatus());
        vo.setShippingStatusText(order.getWarehouseId() != null && order.getShippingStatus() == ShippingStatus.PENDING
                ? "待出库" : ShippingStatus.text(order.getShippingStatus()));
        vo.setOutboundError(order.getOutboundError());
        vo.setOutboundState(order.getOutboundState() == null ? null : order.getOutboundState().name());
        vo.setDispatchType(order.getDispatchType());
        vo.setSourceType(order.getSourceType());
        vo.setShippingFee(order.getShippingFee());
        vo.setPackageWeight(order.getPackageWeight());
        vo.setPackageSize(order.getPackageSize());
        vo.setWaybillUrl(order.getWaybillUrl());
        vo.setLastTraceTime(order.getLastTraceTime());
        vo.setLastTraceDesc(order.getLastTraceDesc());
        vo.setShippedAt(order.getShippedAt());
        vo.setSignedAt(order.getSignedAt());
        vo.setCreatedAt(order.getCreatedAt());

        List<ShippingOrderItem> items = shippingOrderItemMapper.selectList(
                new LambdaQueryWrapper<ShippingOrderItem>().eq(ShippingOrderItem::getShippingId, order.getId()));
        vo.setItems(items.stream().map(i -> {
            ShippingOrderVO.ShippingItemVO iv = new ShippingOrderVO.ShippingItemVO();
            iv.setId(i.getId());
            iv.setOrderItemId(i.getOrderItemId());
            iv.setSkuId(i.getSkuId());
            iv.setQuantity(i.getQuantity());
            return iv;
        }).toList());

        LogisticsProvider provider = providerMapper.selectById(order.getProviderId());
        if (provider != null) vo.setProviderName(provider.getProviderName());

        return vo;
    }

    private ShippingOrderVO toVO(ShippingOrder order, Map<Long, List<ShippingOrderItem>> itemsByShippingId, Map<Long, LogisticsProvider> providerMap) {
        ShippingOrderVO vo = new ShippingOrderVO();
        vo.setId(order.getId());
        vo.setShippingNo(order.getShippingNo());
        vo.setOrderId(order.getOrderId());
        vo.setOrderNo(order.getOrderNo());
        vo.setWarehouseId(order.getWarehouseId());
        vo.setProviderId(order.getProviderId());
        vo.setProviderCode(order.getProviderCode());
        vo.setTrackingNo(order.getTrackingNo());
        vo.setShippingStatus(order.getShippingStatus());
        vo.setShippingStatusText(order.getWarehouseId() != null && order.getShippingStatus() == ShippingStatus.PENDING
                ? "待出库" : ShippingStatus.text(order.getShippingStatus()));
        vo.setOutboundError(order.getOutboundError());
        vo.setOutboundState(order.getOutboundState() == null ? null : order.getOutboundState().name());
        vo.setDispatchType(order.getDispatchType());
        vo.setSourceType(order.getSourceType());
        vo.setShippingFee(order.getShippingFee());
        vo.setPackageWeight(order.getPackageWeight());
        vo.setPackageSize(order.getPackageSize());
        vo.setWaybillUrl(order.getWaybillUrl());
        vo.setLastTraceTime(order.getLastTraceTime());
        vo.setLastTraceDesc(order.getLastTraceDesc());
        vo.setShippedAt(order.getShippedAt());
        vo.setSignedAt(order.getSignedAt());
        vo.setCreatedAt(order.getCreatedAt());

        List<ShippingOrderItem> items = itemsByShippingId.getOrDefault(order.getId(), Collections.emptyList());
        vo.setItems(items.stream().map(i -> {
            ShippingOrderVO.ShippingItemVO iv = new ShippingOrderVO.ShippingItemVO();
            iv.setId(i.getId());
            iv.setOrderItemId(i.getOrderItemId());
            iv.setSkuId(i.getSkuId());
            iv.setQuantity(i.getQuantity());
            return iv;
        }).toList());

        LogisticsProvider provider = providerMap.get(order.getProviderId());
        if (provider != null) vo.setProviderName(provider.getProviderName());

        return vo;
    }

    private TrackingVO buildTrackingVO(ShippingOrder order, List<TrackingRecord> tracks) {
        TrackingVO vo = new TrackingVO();
        vo.setShippingNo(order.getShippingNo());
        vo.setProviderCode(order.getProviderCode());
        vo.setTrackingNo(order.getTrackingNo());
        vo.setShippingStatus(order.getShippingStatus());
        vo.setShippingStatusText(ShippingStatus.text(order.getShippingStatus()));

        LogisticsProvider provider = providerMapper.selectById(order.getProviderId());
        if (provider != null) vo.setProviderName(provider.getProviderName());

        vo.setTracks(tracks.stream().map(t -> {
            TrackingVO.TraceNode node = new TrackingVO.TraceNode();
            node.setTime(t.getTraceTime());
            node.setDesc(t.getTraceDesc());
            node.setLocation(t.getLocation());
            node.setEventType(t.getEventType());
            return node;
        }).toList());
        return vo;
    }

    private WarehouseInfoVO loadWarehouse(Long warehouseId) {
        if (warehouseId == null) {
            return null;
        }
        try {
            Result<WarehouseInfoVO> result = warehouseClient.getWarehouse(warehouseId);
            if (result == null || result.getCode() != 200 || result.getData() == null) {
                throw new BusinessException(LogisticsErrorCode.WAREHOUSE_OUTBOUND_FAILED);
            }
            if (!Integer.valueOf(1).equals(result.getData().getStatus()) && result.getData().getStatus() != null) {
                throw new BusinessException(LogisticsErrorCode.WAREHOUSE_OUTBOUND_FAILED);
            }
            return result.getData();
        } catch (BusinessException e) {
            throw e;
        } catch (Exception e) {
            log.error("Failed to query warehouse info: warehouseId={}", warehouseId, e);
            throw new BusinessException(LogisticsErrorCode.WAREHOUSE_OUTBOUND_FAILED);
        }
    }

    private boolean isManagedWarehouse(WarehouseInfoVO warehouse) {
        return warehouse != null && java.util.Objects.equals(warehouse.getStockMode(), WarehouseStockMode.MANAGED);
    }

    private OrderInternalVO loadOrderSnapshot(Long orderId) {
        try {
            Result<OrderInternalVO> result = orderClient.getShippingSnapshot(orderId);
            if (result == null || result.getCode() != 200 || result.getData() == null) {
                throw new BusinessException(LogisticsErrorCode.ORDER_NOT_FOUND);
            }
            return result.getData();
        } catch (BusinessException e) {
            throw e;
        } catch (Exception e) {
            log.error("Failed to query order snapshot: orderId={}", orderId, e);
            throw new BusinessException(LogisticsErrorCode.ORDER_NOT_FOUND);
        }
    }

    private void validateWholeOrderItems(OrderInternalVO snapshot,
                                         List<CreateShippingRequest.ShippingItemRequest> requested) {
        if (snapshot.getItems() == null || snapshot.getItems().isEmpty()
                || requested.size() != snapshot.getItems().size()) {
            throw new BusinessException(LogisticsErrorCode.WHOLE_ORDER_REQUIRED);
        }
        Map<Long, OrderInternalVO.OrderItemSnapshot> remaining = snapshot.getItems().stream()
                .collect(Collectors.toMap(OrderInternalVO.OrderItemSnapshot::getOrderItemId, item -> item));
        for (CreateShippingRequest.ShippingItemRequest item : requested) {
            OrderInternalVO.OrderItemSnapshot expected = remaining.remove(item.getOrderItemId());
            if (expected == null || !Objects.equals(expected.getSkuId(), item.getSkuId())
                    || !Objects.equals(expected.getQuantity(), item.getQuantity())
                    || item.getQuantity() == null || item.getQuantity() <= 0) {
                throw new BusinessException(LogisticsErrorCode.WHOLE_ORDER_REQUIRED);
            }
        }
    }

    private void validateOrderForShipping(OrderInternalVO orderSnapshot) {
        if (orderSnapshot.getStatus() == null) {
            throw new BusinessException(LogisticsErrorCode.ORDER_NOT_FOUND);
        }
        if (orderSnapshot.getStatus() != OrderStatus.PAID) {
            throw new BusinessException(LogisticsErrorCode.ORDER_NOT_PAID);
        }
    }

    private CallbackPayload parseCallbackPayload(String rawBody) {
        try {
            return jsonMapper.readValue(rawBody, CallbackPayload.class);
        } catch (Exception e) {
            log.warn("Ignore callback with unparsable payload: body={}", rawBody, e);
            return null;
        }
    }

    private String resolveAggregationTrackingCode(ShippingOrder order) {
        LogisticsProvider provider = providerMapper.selectById(order.getProviderId());
        if (provider != null && provider.getAggregationCode() != null && !provider.getAggregationCode().isBlank()) {
            return provider.getAggregationCode();
        }
        return order.getProviderCode();
    }

    private String resolveCarrierCode(CallbackPayload payload, String fallbackProviderCode) {
        if (payload.getExpressCode() != null && !payload.getExpressCode().isBlank()) {
            return payload.getExpressCode();
        }
        if (payload.getProviderCode() != null && !payload.getProviderCode().isBlank()) {
            return payload.getProviderCode();
        }
        if (fallbackProviderCode != null && !fallbackProviderCode.isBlank()) {
            return fallbackProviderCode;
        }
        return null;
    }

    private void persistTrackingRecord(ShippingOrder order, String providerCode, String rawBody, CallbackPayload payload) {
        LocalDateTime traceTime = payload.resolveTime();
        String traceDesc = payload.getDesc() != null ? payload.getDesc() : payload.getStatus();
        String traceHash = DigestUtils.md5DigestAsHex(
                (order.getTrackingNo() + traceTime + traceDesc).getBytes(StandardCharsets.UTF_8));
        if (trackingRecordMapper.exists(new LambdaQueryWrapper<TrackingRecord>()
                .eq(TrackingRecord::getShippingId, order.getId())
                .eq(TrackingRecord::getTraceHash, traceHash))) {
            return;
        }

        TrackingRecord record = new TrackingRecord();
        record.setShippingId(order.getId());
        record.setProviderCode(providerCode);
        record.setTrackingNo(order.getTrackingNo());
        record.setTraceHash(traceHash);
        record.setTraceTime(traceTime);
        record.setTraceDesc(traceDesc);
        record.setTraceStatus(payload.getStatus());
        record.setEventType(payload.getStatus());
        record.setLocation(payload.getLocation());
        record.setRawData(rawBody);
        trackingRecordMapper.insert(record);
    }

    private void updateShippingStatusFromCallback(ShippingOrder order, CallbackPayload payload) {
        LocalDateTime traceTime = payload.resolveTime();
        String traceDesc = payload.getDesc() != null ? payload.getDesc() : payload.getStatus();
        String status = payload.getStatus().trim().toUpperCase(java.util.Locale.ROOT);
        if ((order.getLastTraceTime() != null && !traceTime.isAfter(order.getLastTraceTime()))
                || (Integer.valueOf(ShippingStatus.SIGNED).equals(order.getShippingStatus())
                    && !"SIGNED".equals(status))
                || (Integer.valueOf(ShippingStatus.RETURNED).equals(order.getShippingStatus())
                    && !"RETURNED".equals(status))) return;
        order.setLastTraceTime(traceTime);
        order.setLastTraceDesc(traceDesc);

        switch (status) {
            case "SIGNED", "DELIVERED" -> {
                order.setShippingStatus(ShippingStatus.SIGNED);
                order.setSignedAt(traceTime);
                updateShippingFromCallback(order);
                publishOrderDeliveredIfAllSigned(order, traceTime);
            }
            case "PICKED_UP", "ACCEPTED", "DISPATCHED", "HANDED_OVER" -> {
                order.setShippingStatus(ShippingStatus.DISPATCHED);
                updateShippingFromCallback(order);
            }
            case "IN_TRANSIT", "TRANSIT", "DEPARTURE", "ARRIVAL" -> {
                order.setShippingStatus(ShippingStatus.IN_TRANSIT);
                updateShippingFromCallback(order);
            }
            case "DELIVERING", "OUT_FOR_DELIVERY" -> {
                order.setShippingStatus(ShippingStatus.DELIVERING);
                updateShippingFromCallback(order);
            }
            case "EXCEPTION" -> {
                order.setShippingStatus(ShippingStatus.EXCEPTION);
                updateShippingFromCallback(order);
                publishShippingException(order, traceDesc);
            }
            case "RETURNED" -> {
                order.setShippingStatus(ShippingStatus.RETURNED);
                updateShippingFromCallback(order);
            }
            default -> updateShippingFromCallback(order);
        }
    }

    private void updateShippingFromCallback(ShippingOrder order) {
        if (shippingOrderMapper.updateById(order) == 0) {
            throw new IllegalStateException("Shipment changed concurrently: " + order.getId());
        }
    }

    private void publishOrderDeliveredIfAllSigned(ShippingOrder order, LocalDateTime signedAt) {
        List<ShippingOrder> shipments = shippingOrderMapper.selectList(
                new LambdaQueryWrapper<ShippingOrder>().eq(ShippingOrder::getOrderId, order.getOrderId())
                        .ne(ShippingOrder::getShippingStatus, ShippingStatus.CANCELLED));
        boolean allSigned = !shipments.isEmpty() && shipments.stream()
                .allMatch(shipping -> shipping.getShippingStatus() == ShippingStatus.SIGNED);
        if (!allSigned) {
            return;
        }
        OrderInternalVO orderSnapshot = loadOrderSnapshot(order.getOrderId());
        if (!coversAllOrderItems(orderSnapshot, shipments)) return;

        OrderDeliveredMessage message = new OrderDeliveredMessage();
        message.setShippingId(order.getId());
        message.setOrderId(order.getOrderId());
        message.setOrderNo(order.getOrderNo());
        message.setUserId(orderSnapshot.getUserId());
        message.setTransactionId("logistics-delivered-" + order.getOrderNo());
        message.setIdempotencyKey("order-delivered:" + order.getOrderNo());
        message.setSignedAt(signedAt);
        message.setWholeOrder(shipments.stream().anyMatch(shipping -> Boolean.TRUE.equals(shipping.getWholeOrder())));
        message.setOccurredAt(signedAt);
        outboxService.enqueue("shipping", order.getOrderNo(), "order-delivered", message);
    }

    private boolean coversAllOrderItems(OrderInternalVO snapshot, List<ShippingOrder> shipments) {
        if (snapshot.getItems() == null || snapshot.getItems().isEmpty()) return false;
        List<ShippingOrderItem> shippedItems = shippingOrderItemMapper.selectList(
                new LambdaQueryWrapper<ShippingOrderItem>().in(ShippingOrderItem::getShippingId,
                        shipments.stream().map(ShippingOrder::getId).toList()));
        Map<Long, Integer> shipped = shippedItems.stream().collect(Collectors.toMap(
                ShippingOrderItem::getOrderItemId, ShippingOrderItem::getQuantity, Integer::sum));
        return shipped.size() == snapshot.getItems().size() && snapshot.getItems().stream()
                .allMatch(item -> Objects.equals(item.getQuantity(), shipped.get(item.getOrderItemId())));
    }

    private void publishShippingException(ShippingOrder order, String exceptionDesc) {
        ShippingExceptionMessage message = new ShippingExceptionMessage();
        message.setShippingId(order.getId());
        message.setOrderId(order.getOrderId());
        message.setOrderNo(order.getOrderNo());
        message.setTrackingNo(order.getTrackingNo());
        message.setExceptionDesc(exceptionDesc);
        message.setTransactionId("shipping-exception-" + order.getShippingNo());
        message.setIdempotencyKey("shipping-exception:" + order.getShippingNo());
        message.setOccurredAt(LocalDateTime.now());
        outboxService.enqueue("shipping", order.getShippingNo(), "shipping-exception", message);
    }

    @lombok.Data
    private static class CallbackPayload {
        private static final DateTimeFormatter CALLBACK_TIME = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss");
        private String trackingNo;
        @JsonAlias("shipperCode")
        private String expressCode;
        @JsonAlias("carrierCode")
        private String providerCode;
        private String status;
        private String time;
        private String desc;
        private String location;

        LocalDateTime resolveTime() {
            if (time == null || time.isBlank()) {
                return LocalDateTime.now();
            }
            try {
                return LocalDateTime.parse(time, CALLBACK_TIME);
            } catch (Exception e) {
                return LocalDateTime.now();
            }
        }
    }

}
