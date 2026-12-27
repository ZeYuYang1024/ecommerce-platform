package com.ecommerce.common.checkout;

import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Instant;
import java.util.*;

/** Internal JSON contract. Constructor checks apply on both sides of HTTP. */
public final class CheckoutV2 {
    private CheckoutV2() {}
    public static final String ROOT = "/internal/checkout/v2";
    public static final String BRANCH = ROOT + "/branches/{key}";
    public static final String QUOTE = ROOT + "/coupons/quote";
    public static final String SOURCE = ROOT + "/sources/{orderNo}";
    public static final String OUTCOME = ROOT + "/outcomes/{orderNo}";
    public static final String REFUNDS = ROOT + "/refunds";
    public static final String TOKEN = "X-Checkout-Token";

    /** Supply only the configured secret for the permitted caller and operation. */
    public static boolean authorized(String expected, String supplied) {
        return expected != null && expected.matches("[!-~&&[^,]]{32,256}")
                && supplied != null && MessageDigest.isEqual(bytes(expected), bytes(supplied));
    }

    public enum Asset { POINTS, COUPON }
    public enum State { HELD, REJECTED, ABORTED, SPENT, RELEASED, RESTORED }
    public enum Origin { LEGACY, V2, SECKILL, HISTORICAL }
    public enum Phase { REGISTERED, ACCEPTED, CLOSED, LEGACY_READY, CREATED, FAILED }
    public enum Decision { OPEN, COMMIT, ABORT }
    public enum Target { WAITING, PAID, CANCELLED_UNPAID, CANCELLED_AFTER_PAY, MANUAL_FULL_BEFORE_ACCEPT }
    public enum RefundType { PARTIAL, FULL }

    public static String key(String intentId, Asset asset) {
        check(intentId != null && intentId.matches("[A-Za-z0-9_-]{1,64}") && asset != null);
        return "v2:" + intentId + ":" + asset;
    }

    public record Identity(int protocol, String branchKey, String intentId, String orderNo,
                           long userId, Asset asset, String resourceId, String payloadHash) {
        public Identity {
            check(protocol == 2 && key(intentId, asset).equals(branchKey) && userId > 0);
            required(orderNo, resourceId);
            digest(payloadHash);
        }
    }

    public record CouponRule(long templateId, Long merchantId, String type, BigDecimal minAmount,
                             BigDecimal discountAmount, BigDecimal discountRate, Instant startTime,
                             Instant endTime, int status) {
        public CouponRule {
            required(type);
            check(templateId > 0 && (merchantId == null || merchantId > 0));
            if (minAmount != null) minAmount = money(minAmount);
            if (discountAmount != null) discountAmount = money(discountAmount);
            if (discountRate != null) check(discountRate.signum() >= 0 && Math.abs((long) discountRate.scale()) <= 128);
        }

        public String ruleHash() {
            return hash(Arrays.asList("coupon-rule-v2", Long.toString(templateId), Objects.toString(merchantId, null),
                    type, Objects.toString(minAmount, null), Objects.toString(discountAmount, null),
                    discountRate == null ? null : discountRate.stripTrailingZeros().toPlainString(),
                    Objects.toString(startTime, null), Objects.toString(endTime, null), Integer.toString(status)));
        }
    }

    public record QuoteRequest(long userId, long userCouponId, BigDecimal originalTotal,
                               Map<Long, BigDecimal> merchantSubtotals) {
        public QuoteRequest {
            check(userId > 0 && userCouponId > 0);
            originalTotal = money(originalTotal);
            TreeMap<Long, BigDecimal> sorted = new TreeMap<>();
            merchantSubtotals.forEach((id, value) -> {
                check(id > 0);
                sorted.put(id, money(value));
            });
            check(sorted.values().stream().reduce(BigDecimal.ZERO, BigDecimal::add).compareTo(originalTotal) <= 0);
            merchantSubtotals = Collections.unmodifiableSortedMap(sorted);
        }
    }

    public record Quote(QuoteRequest request, long templateId, String ruleHash,
                        BigDecimal discount, Instant validUntil) {
        public Quote {
            discount = money(discount);
            check(templateId > 0 && validUntil != null && discount.compareTo(request.originalTotal) <= 0);
            digest(ruleHash);
        }
    }

    public record Points(String scene, int points) {
        public Points {
            required(scene);
            check(points > 0);
        }
    }

    public record Prepare(Identity identity, Points points, Quote coupon) {
        public Prepare {
            check(identity.equals(identify(identity.intentId, identity.orderNo, identity.userId, points, coupon)));
        }
    }

    public static Identity identify(String intentId, String orderNo, long userId, Points points, Quote coupon) {
        check((points == null) != (coupon == null));
        Asset asset = points != null ? Asset.POINTS : Asset.COUPON;
        String resource = points != null ? Long.toString(userId) : Long.toString(coupon.request.userCouponId);
        String branch = key(intentId, asset);
        List<String> fields = new ArrayList<>(List.of("2", branch, intentId, orderNo,
                Long.toString(userId), asset.name(), resource));
        if (points != null) {
            Collections.addAll(fields, points.scene, Integer.toString(points.points));
        } else {
            check(coupon.request.userId == userId);
            Collections.addAll(fields, Long.toString(coupon.templateId), coupon.ruleHash,
                    coupon.request.originalTotal.toPlainString(), coupon.discount.toPlainString(),
                    coupon.validUntil.toString());
            coupon.request.merchantSubtotals.forEach((id, amount) ->
                    Collections.addAll(fields, id.toString(), amount.toPlainString()));
        }
        return new Identity(2, branch, intentId, orderNo, userId, asset, resource, hash(fields));
    }

    /** Ordered, length-prefixed UTF-8 fields. Null and empty are distinct. */
    public static byte[] canonical(List<String> fields) {
        var out = new java.io.ByteArrayOutputStream();
        for (String field : fields) {
            byte[] value = field == null ? null : bytes(field);
            out.writeBytes(bytes((value == null ? -1 : value.length) + ":"));
            if (value != null) out.writeBytes(value);
        }
        return out.toByteArray();
    }

    public static String hash(List<String> fields) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(canonical(fields)));
        } catch (NoSuchAlgorithmException ex) {
            throw new IllegalStateException(ex);
        }
    }

    public record Abort(Identity identity, long decisionVersion) {
        public Abort { check(identity != null && decisionVersion > 0); }
    }

    public record Receipt(Identity identity, State state, String code, String receiptNo,
                          Long templateId, BigDecimal discount, Instant usedAt, Long decisionVersion) {
        public Receipt {
            required(code);
            check(identity != null && state != null);
            if (state != State.REJECTED) required(receiptNo);
            if (state == State.ABORTED) check(decisionVersion != null && decisionVersion > 0);
            if (identity.asset == Asset.COUPON && state == State.HELD) {
                check(templateId != null && templateId > 0 && usedAt != null);
                discount = money(discount);
            }
        }

        public boolean confirms(Prepare sent) {
            return identity.equals(sent.identity) && state == State.HELD && (sent.coupon == null ||
                    (templateId == sent.coupon.templateId && discount.equals(sent.coupon.discount)
                            && usedAt.isBefore(sent.coupon.validUntil)));
        }

        public boolean seals(Abort sent) {
            return identity.equals(sent.identity) && state == State.ABORTED && decisionVersion == sent.decisionVersion;
        }
    }

    public record LegacyCommand(String orderNo, long userId, String generation, Asset asset,
                                String resourceId, String payloadHash) {
        public LegacyCommand {
            required(orderNo, generation, resourceId);
            check(userId > 0 && asset != null);
            digest(payloadHash);
        }
    }

    public record Source(String orderNo, long userId, Origin origin, Phase phase, String generation,
                         String intentId, Decision decision, Long decisionVersion,
                         Map<Asset, String> assetHashes, Long userCouponId, int points) {
        public Source {
            required(orderNo);
            check(userId > 0 && origin != null && phase != null && points >= 0);
            assetHashes = Map.copyOf(assetHashes);
            assetHashes.values().forEach(CheckoutV2::digest);
            check(userCouponId == null || userCouponId > 0);
            if (origin == Origin.V2) {
                required(intentId);
                check(switch (phase) {
                    case REGISTERED -> decision == null;
                    case ACCEPTED -> decision != null;
                    case CLOSED -> decision == Decision.ABORT;
                    default -> false;
                });
                if (decision != null) check(decisionVersion != null && decisionVersion >= 0);
            } else {
                check(decision == null);
                if (origin == Origin.LEGACY) {
                    required(generation);
                    check(phase == Phase.LEGACY_READY || phase == Phase.CREATED || phase == Phase.FAILED);
                } else check(phase == Phase.CREATED);
            }
        }

        public boolean matchesLegacy(LegacyCommand command, Phase expected) {
            return origin == Origin.LEGACY && phase == expected && generation.equals(command.generation)
                    && orderNo.equals(command.orderNo) && userId == command.userId
                    && command.payloadHash.equals(assetHashes.get(command.asset))
                    && (command.asset == Asset.POINTS ? points > 0 && command.resourceId.equals(Long.toString(userId))
                    : userCouponId != null && command.resourceId.equals(userCouponId.toString()));
        }
    }

    public record Outcome(String orderNo, String intentId, long userId, long revision, Target target,
                          Boolean acceptedPaid, Boolean cancelledOnce, Boolean releaseCoupon,
                          Long userCouponId, Integer points, BigDecimal paidAmount, String refundOrigin,
                          BigDecimal refundTotal, Boolean fullSuccess, Set<String> refundNos) {
        public Outcome {
            required(orderNo, intentId);
            check(userId > 0 && revision > 0 && target != null && points != null && points >= 0);
            check(userCouponId == null || userCouponId > 0);
            paidAmount = money(paidAmount);
            refundTotal = money(refundTotal);
            refundNos = Set.copyOf(refundNos);
            refundNos.forEach(n -> required(n));
            boolean cancelled = target == Target.CANCELLED_AFTER_PAY || target == Target.CANCELLED_UNPAID;
            check(Boolean.valueOf(cancelled).equals(cancelledOnce)
                    && Boolean.valueOf(cancelled && userCouponId != null).equals(releaseCoupon)
                    && Boolean.valueOf(target == Target.PAID || target == Target.CANCELLED_AFTER_PAY).equals(acceptedPaid));
            check(fullSuccess != null && refundTotal.compareTo(paidAmount) <= 0);
            if (paidAmount.signum() == 0) check(points > 0);
            if (refundNos.isEmpty()) check(!fullSuccess && refundTotal.signum() == 0);
            else {
                required(refundOrigin);
                check(fullSuccess == (refundTotal.compareTo(paidAmount) == 0));
                check(paidAmount.signum() == 0 || refundTotal.signum() > 0);
            }
            check(target != Target.MANUAL_FULL_BEFORE_ACCEPT || fullSuccess);
            check(target != Target.WAITING || !fullSuccess);
        }
    }

    public record Ack(String orderNo, String intentId, long userId, Asset asset, long revision, String receiptNo) {
        public Ack {
            required(orderNo, intentId, receiptNo);
            check(userId > 0 && revision > 0 && asset != null);
        }
        public boolean confirms(Outcome sent, Asset expected) {
            return orderNo.equals(sent.orderNo) && intentId.equals(sent.intentId) && userId == sent.userId
                    && asset == expected && revision == sent.revision;
        }
    }

    public record Association(String requestKey, Long afterSaleId, String manualRefundKey,
                              Integer refundAttempt, String origin) {
        public Association {
            required(requestKey, origin);
            check(afterSaleId == null || afterSaleId > 0);
            check(refundAttempt == null || refundAttempt > 0);
        }
    }

    /** Only committed successes appear in this feed. */
    public record RefundEvidence(String paymentNo, String refundNo, String orderNo, long userId,
                                 BigDecimal paidAmount, BigDecimal refundAmount, BigDecimal cumulativeRefundAmount,
                                 RefundType refundType, String refundStatus, Instant occurredAt,
                                 List<Association> associations, String originalMessage) {
        public RefundEvidence {
            required(paymentNo, refundNo, orderNo, originalMessage);
            check(userId > 0 && "SUCCESS".equals(refundStatus) && occurredAt != null && refundType != null);
            associations = List.copyOf(associations);
            check(!associations.isEmpty());
            paidAmount = money(paidAmount);
            refundAmount = money(refundAmount);
            cumulativeRefundAmount = money(cumulativeRefundAmount);
            check(refundAmount.compareTo(cumulativeRefundAmount) <= 0
                    && cumulativeRefundAmount.compareTo(paidAmount) <= 0
                    && (refundAmount.signum() > 0 || paidAmount.signum() == 0)
                    && (refundType == RefundType.FULL) == (paidAmount.compareTo(cumulativeRefundAmount) == 0));
        }

        public boolean matches(String order, long buyer, BigDecimal paid, BigDecimal amount, Association request) {
            return orderNo.equals(order) && userId == buyer && paidAmount.compareTo(paid) == 0
                    && refundAmount.compareTo(amount) == 0 && associations.contains(request);
        }
    }

    /** Compare a complete, de-duplicated success set after checking associations at the consumer. */
    public static boolean reconciles(Outcome target, Collection<RefundEvidence> successes) {
        Set<String> seen = new HashSet<>();
        BigDecimal sum = BigDecimal.ZERO;
        boolean full = false;
        for (RefundEvidence evidence : successes) {
            if (!seen.add(evidence.refundNo) || !target.orderNo.equals(evidence.orderNo)
                    || target.userId != evidence.userId || !target.paidAmount.equals(evidence.paidAmount)) return false;
            sum = sum.add(evidence.refundAmount);
            if (evidence.refundType == RefundType.FULL) {
                if (full) return false;
                full = true;
            }
        }
        return seen.equals(target.refundNos) && sum.compareTo(target.refundTotal) == 0 && full == target.fullSuccess;
    }

    public record RefundPage(List<RefundEvidence> items, String nextCursor) {
        public RefundPage { items = List.copyOf(items); }
    }

    private static void required(String... values) {
        for (String value : values) check(value != null && !value.isBlank());
    }

    private static void digest(String value) {
        check(value != null && value.matches("[0-9a-f]{64}"));
    }

    private static BigDecimal money(BigDecimal value) {
        check(value != null && value.signum() >= 0 && value.scale() <= 128 && value.scale() >= -128);
        return value.setScale(2, java.math.RoundingMode.UNNECESSARY);
    }

    private static byte[] bytes(String value) {
        check(StandardCharsets.UTF_8.newEncoder().canEncode(value));
        return value.getBytes(StandardCharsets.UTF_8);
    }

    private static void check(boolean condition) {
        if (!condition) throw new IllegalArgumentException("Invalid checkout v2 contract");
    }
}
