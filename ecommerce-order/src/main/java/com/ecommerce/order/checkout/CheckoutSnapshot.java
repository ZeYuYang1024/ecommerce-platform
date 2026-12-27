package com.ecommerce.order.checkout;

import static com.ecommerce.common.checkout.CheckoutV2.*;
import static com.ecommerce.order.checkout.LegacyScope.*;

import com.ecommerce.common.checkout.CheckoutV2.*;
import com.ecommerce.common.constant.OrderStatus;
import com.ecommerce.common.dto.SkuBatchVO;
import com.ecommerce.common.result.Result;
import com.ecommerce.common.util.SnowflakeUtils;
import com.ecommerce.order.client.*;
import com.ecommerce.order.dto.request.CreateOrderRequest;
import com.ecommerce.order.entity.*;
import com.ecommerce.order.settlement.ActiveCheckout;

import lombok.RequiredArgsConstructor;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import tools.jackson.databind.json.JsonMapper;

import java.math.BigDecimal;
import java.security.SecureRandom;
import java.time.Instant;
import java.util.*;

import javax.crypto.Cipher;
import javax.crypto.spec.*;

record CheckoutSnapshot(
        Order order,
        List<OrderItem> items,
        Map<Long, BigDecimal> totals,
        boolean enabled,
        Prepare points,
        Prepare coupon,
        Instant quoted,
        Instant deadline) {
    int mask() {
        return (points == null ? 0 : 1) + (coupon == null ? 0 : 2);
    }

    Prepare branch(Asset a) {
        return a == Asset.POINTS ? points : coupon;
    }
}

@Component
@ActiveCheckout
@RequiredArgsConstructor
class Quotes {
    private final ProductSpuClient products;
    private final CheckoutPeers.Coupon coupons;
    private final LegacyScope config;
    private final JsonMapper codec = JsonMapper.builder().build();
    private final SecureRandom random = new SecureRandom();

    @Value("${member.points.deduction.enabled:true}")
    boolean enabled;

    @Value("${member.points.deduction.points-per-yuan:100}")
    int ratio;

    @Value("${checkout.v2.snapshot-key}")
    String secret;

    static <T> T data(Result<T> result) {
        check(result != null && result.getCode() == 200 && result.getData() != null);
        return result.getData();
    }

    static class Rejected extends RuntimeException {
        Rejected(String reason) {
            super(reason);
        }
    }

    CheckoutSnapshot quote(Source source, CreateOrderRequest request, String fp, Instant start) {
        var ids =
                request.getItems().stream()
                        .map(CreateOrderRequest.OrderItemRequest::getSkuId)
                        .distinct()
                        .toList();
        Map<Long, SkuBatchVO> skus = new HashMap<>();
        for (var sku : data(products.batchQuerySkus(ids))) {
            check(
                    sku.getSkuId() != null
                            && sku.getSpuId() != null
                            && sku.getSpuId() > 0
                            && sku.getPrice().signum() >= 0
                            && Integer.valueOf(1).equals(sku.getSpuStatus())
                            && skus.put(sku.getSkuId(), sku) == null);
        }
        check(skus.keySet().equals(new HashSet<>(ids)));
        Order o = new Order();
        o.setId(SnowflakeUtils.nextId());
        o.setOrderNo(source.orderNo());
        o.setClientRequestId(request.getClientRequestId());
        o.setCheckoutFingerprint(fp);
        o.setUserId(source.userId());
        o.setStatus(OrderStatus.PENDING);
        o.setReceiverName(request.getReceiverName());
        o.setReceiverPhone(request.getReceiverPhone());
        o.setReceiverAddress(request.getReceiverAddress());
        var lines = new ArrayList<OrderItem>();
        var totals = new TreeMap<Long, BigDecimal>();
        BigDecimal sum = BigDecimal.ZERO.setScale(2);
        for (var line : request.getItems()) {
            var sku = skus.get(line.getSkuId());
            OrderItem item = new OrderItem();
            item.setId(SnowflakeUtils.nextId());
            item.setOrderId(o.getId());
            item.setOrderNo(o.getOrderNo());
            item.setSkuId(sku.getSkuId());
            item.setSpuId(sku.getSpuId());
            item.setMerchantId(sku.getMerchantId());
            item.setMerchantScopeRecorded(true);
            item.setName(OrderCheckoutImpl.snapshotItemName(sku));
            item.setImage(sku.getImage());
            item.setPrice(sku.getPrice().setScale(2));
            item.setQuantity(line.getQuantity());
            item.setTotalPrice(item.getPrice().multiply(BigDecimal.valueOf(line.getQuantity())));
            sum = sum.add(item.getTotalPrice());
            if (item.getMerchantId() != null)
                totals.merge(item.getMerchantId(), item.getTotalPrice(), BigDecimal::add);
            lines.add(item);
        }
        Instant end = start.plusSeconds(60);
        Quote q = null;
        if (source.userCouponId() != null) {
            var req = new QuoteRequest(source.userId(), source.userCouponId(), sum, totals);
            var result = coupons.quote(config.token("coupon", "quote"), req);
            if (result != null
                    && Set.of(70010004, 70010005, 70010006, 70010007, 70010008, 70010011)
                            .contains(result.getCode()))
                throw new Rejected("COUPON_" + result.getCode());
            q = data(result);
            check(req.equals(q.request()));
            if (end.isAfter(q.validUntil())) end = q.validUntil();
        }
        int n = source.points();
        check(ratio > 0);
        if (n > 0 && (!enabled || n % ratio != 0)) throw new Rejected("POINTS_INVALID");
        o.setOriginalAmount(sum);
        o.setCouponDiscountAmount(q == null ? BigDecimal.ZERO.setScale(2) : q.discount());
        o.setUserCouponId(source.userCouponId());
        o.setPointsUsed(n);
        o.setPointsDeductionRatio(ratio);
        o.setPointsDeductionAmount(BigDecimal.valueOf(n / ratio).setScale(2));
        o.setTotalAmount(
                sum.subtract(o.getCouponDiscountAmount()).subtract(o.getPointsDeductionAmount()));
        if (o.getTotalAmount().signum() < 0) throw new Rejected("POINTS_INVALID");
        if (o.getTotalAmount().signum() == 0 && n == 0) throw new Rejected("ZERO_WITHOUT_POINTS");
        return new CheckoutSnapshot(
                o,
                lines,
                totals,
                enabled,
                n == 0 ? null : prepare(source, new Points("ORDER_DEDUCTION", n), null),
                q == null ? null : prepare(source, null, q),
                start,
                end);
    }

    private Prepare prepare(Source s, Points p, Quote q) {
        return new Prepare(identify(s.intentId(), s.orderNo(), s.userId(), p, q), p, q);
    }

    record Sealed(byte[] bytes, String hash) {}

    Sealed seal(String id, CheckoutSnapshot snap) {
        byte[] plain = codec.writeValueAsBytes(snap);
        byte[] nonce = new byte[12];
        random.nextBytes(nonce);
        byte[] encrypted = crypt(id, nonce, plain, Cipher.ENCRYPT_MODE);
        return new Sealed(
                java.nio.ByteBuffer.allocate(12 + encrypted.length)
                        .put(nonce)
                        .put(encrypted)
                        .array(),
                hash(List.of(Base64.getEncoder().encodeToString(plain))));
    }

    CheckoutSnapshot open(String id, byte[] bytes, String digest) {
        byte[] plain =
                crypt(
                        id,
                        Arrays.copyOf(bytes, 12),
                        Arrays.copyOfRange(bytes, 12, bytes.length),
                        Cipher.DECRYPT_MODE);
        check(hash(List.of(Base64.getEncoder().encodeToString(plain))).equals(digest));
        return codec.readValue(plain, CheckoutSnapshot.class);
    }

    private byte[] crypt(String id, byte[] nonce, byte[] input, int mode) {
        try {
            byte[] key = Base64.getUrlDecoder().decode(secret);
            check(key.length == 32);
            Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
            cipher.init(mode, new SecretKeySpec(key, "AES"), new GCMParameterSpec(128, nonce));
            cipher.updateAAD(id.getBytes(java.nio.charset.StandardCharsets.US_ASCII));
            return cipher.doFinal(input);
        } catch (java.security.GeneralSecurityException e) {
            throw new UnknownCheckout();
        }
    }
}
