package com.ecommerce.order.client;

import static com.ecommerce.common.checkout.CheckoutV2.*;

import com.ecommerce.common.checkout.CheckoutV2.*;
import com.ecommerce.common.result.Result;

import org.springframework.cloud.openfeign.FeignClient;
import org.springframework.web.bind.annotation.*;

public interface CheckoutPeers {
    @PostMapping(BRANCH + "/prepare")
    Result<Receipt> prepare(
            @RequestHeader(TOKEN) String token,
            @PathVariable("key") String key,
            @RequestBody Prepare body);

    @PostMapping(BRANCH + "/abort")
    Result<Receipt> abort(
            @RequestHeader(TOKEN) String token,
            @PathVariable("key") String key,
            @RequestBody Abort body);

    @PostMapping(OUTCOME)
    Result<Ack> notifyOutcome(
            @RequestHeader(TOKEN) String token,
            @PathVariable("orderNo") String no,
            @RequestBody Outcome body);

    @PostMapping(ROOT + "/legacy/seal")
    Result<LegacyCommand> seal(@RequestHeader(TOKEN) String token, @RequestBody LegacyCommand body);

    @FeignClient(name = "ecommerce-member", contextId = "checkoutMember")
    interface Member extends CheckoutPeers {}

    @FeignClient(name = "ecommerce-coupon", contextId = "checkoutCoupon")
    interface Coupon extends CheckoutPeers {
        @PostMapping(QUOTE)
        Result<Quote> quote(@RequestHeader(TOKEN) String token, @RequestBody QuoteRequest body);
    }

    @FeignClient(name = "ecommerce-payment", contextId = "checkoutPayment")
    interface Payment {
        @GetMapping(REFUNDS)
        Result<RefundPage> refunds(
                @RequestHeader(TOKEN) String token,
                @RequestParam("orderNo") String no,
                @RequestParam("cursor") String cursor,
                @RequestParam("limit") int limit);
    }
}
