package com.ecommerce.common.dto;

import org.junit.jupiter.api.Test;
import tools.jackson.databind.json.JsonMapper;

import static org.assertj.core.api.Assertions.assertThat;

class MessageJsonContractTest {
    private final JsonMapper mapper = JsonMapper.builder().build();

    @Test
    void currentMessagesKeepTheirJsonFieldsAndValues() {
        check(CouponReleaseMessage.class, """
                {"userCouponId":1,"orderNo":"orderNo"}""");
        check(MerchantApprovedMessage.class, """
                {"merchantId":1,"merchantName":"merchantName","approvalEventId":"123"}""");
        check(MerchantClosedMessage.class, """
                {"merchantId":1}""");
        check(OrderDeliveredMessage.class, """
                {"shippingId":1,"orderId":2,"orderNo":"orderNo","userId":4,"transactionId":"transactionId",
                 "idempotencyKey":"idempotencyKey","signedAt":"2026-01-02 03:04:05","occurredAt":"2026-01-02 03:04:05",
                 "wholeOrder":true}""");
        check(OrderInventoryMessage.class, """
                {"orderNo":"orderNo","transactionId":"transactionId","idempotencyKey":"idempotencyKey",
                 "items":[{"skuId":1,"quantity":2}]}""");
        check(OrderItemMessage.class, """
                {"skuId":1,"quantity":2}""");
        check(OrderPaidMessage.class, """
                {"orderNo":"orderNo","status":2,"paidAt":"2026-01-02 03:04:05","transactionId":"transactionId",
                 "idempotencyKey":"idempotencyKey","errorMessage":"errorMessage"}""");
        check(OrderRefundedMessage.class, """
                {"refundNo":"refundNo","orderNo":"orderNo","userId":3,"refundAmount":12.34,
                 "refundType":"refundType","refundStatus":"refundStatus","occurredAt":"2026-01-02 03:04:05",
                 "idempotencyKey":"idempotencyKey","afterSaleId":9,"failureReason":"failureReason",
                 "refundAttempt":2,"cumulativeRefundAmount":12.34,"manualRefundKey":"manualRefundKey"}""");
        check(OutboundShippedMessage.class, """
                {"shippingId":1,"outboundId":2,"orderId":3,"orderNo":"orderNo","warehouseId":5,
                 "transactionId":"transactionId","idempotencyKey":"idempotencyKey","occurredAt":"2026-01-02 03:04:05"}""");
        check(ProductCreatedMessage.class, """
                {"spuId":1,"skuId":2}""");
        check(ProductSearchSyncMessage.class, """
                {"spuId":1,"action":"UPSERT"}""");
        check(ReviewCreatedMessage.class, """
                {"reviewId":1,"userId":2,"orderId":3,"hasImages":true}""");
        check(SeckillOrderMessage.class, """
                {"orderNo":"orderNo","clientRequestId":"clientRequestId","checkoutFingerprint":"checkoutFingerprint",
                 "itemId":4,"userId":5,"skuId":6,"spuId":7,"merchantId":8,"itemName":"itemName",
                 "seckillPrice":12.34,"receiverName":"receiverName","receiverPhone":"receiverPhone",
                 "receiverAddress":"receiverAddress"}""");
        check(SeckillStockReleaseMessage.class, """
                {"itemId":1,"orderNo":"orderNo"}""");
        check(ShippingDispatchedMessage.class, """
                {"shippingId":1,"orderId":2,"orderNo":"orderNo","trackingNo":"trackingNo",
                 "shippingStatus":2,"userId":6,"merchantId":7,"transactionId":"transactionId",
                 "idempotencyKey":"idempotencyKey","occurredAt":"2026-01-02 03:04:05","wholeOrder":true}""");
        check(ShippingExceptionMessage.class, """
                {"shippingId":1,"orderId":2,"orderNo":"orderNo","trackingNo":"trackingNo",
                 "exceptionDesc":"exceptionDesc","transactionId":"transactionId","idempotencyKey":"idempotencyKey",
                 "occurredAt":"2026-01-02 03:04:05"}""");
        check(WarehouseStockChangedMessage.class, """
                {"skuId":1,"warehouseId":2,"physicalQty":2,"availableQty":2,"lockedQty":2,
                 "changeType":"changeType","changeQty":2,"transactionId":"transactionId",
                 "idempotencyKey":"idempotencyKey","occurredAt":"2026-01-02 03:04:05"}""");
    }

    private void check(Class<?> type, String json) {
        Object dto = mapper.readValue(json, type);
        String encoded = mapper.writeValueAsString(dto);
        assertThat(mapper.readTree(encoded)).as(type.getSimpleName()).isEqualTo(mapper.readTree(json));
        assertThat(mapper.readValue(encoded, type)).isEqualTo(dto);
    }

    @Test
    void legacyMessagesAllowMissingMetadata() {
        var inventory = mapper.readValue("""
                {"orderNo":"O1","items":[{"skuId":1,"quantity":2}]}""", OrderInventoryMessage.class);
        assertThat(inventory).isEqualTo(new OrderInventoryMessage("O1", java.util.List.of(new OrderItemMessage(1L, 2))));
        var paid = mapper.readValue("""
                {"orderNo":"O1","status":1,"paidAt":null}""", OrderPaidMessage.class);
        assertThat(paid).isEqualTo(new OrderPaidMessage("O1", 1, null));
        var refund = mapper.readValue("""
                {"orderNo":"O1","refundNo":"R1","refundAmount":12.34}""", OrderRefundedMessage.class);
        assertThat(refund.getCumulativeRefundAmount()).isNull();
        assertThat(refund.cumulativeAmount()).isEqualByComparingTo("12.34");
        check(MerchantApprovedMessage.class, """
                {"merchantId":1,"merchantName":"shop"}""");
    }
}
