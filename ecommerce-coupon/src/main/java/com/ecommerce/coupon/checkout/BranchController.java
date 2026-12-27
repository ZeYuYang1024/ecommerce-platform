package com.ecommerce.coupon.checkout;

import com.ecommerce.common.checkout.CheckoutV2.*;
import com.ecommerce.common.result.Result;
import jakarta.servlet.http.HttpServletRequest;
import lombok.RequiredArgsConstructor;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.web.bind.annotation.*;

import static com.ecommerce.common.checkout.CheckoutV2.*;
import static com.ecommerce.coupon.checkout.CouponLedger.check;

@RestController
@RequiredArgsConstructor
@ConditionalOnProperty(name="checkout.v2.enabled", havingValue="true")
public class BranchController {
    private final CheckoutAuth auth;
    private final CouponLedger ledger;
    private final CouponBranches branches;
    private final LegacyCoupons legacy;

    @PostMapping(QUOTE)
    public Result<Quote> quote(HttpServletRequest request,@RequestBody QuoteRequest body) {
        auth.require(request,"quote");
        return Result.ok(ledger.quote(body));
    }

    @PostMapping(BRANCH + "/prepare")
    public Result<Receipt> prepare(HttpServletRequest request,@PathVariable("key") String key,@RequestBody Prepare body) {
        auth.require(request,"prepare");
        check(key.equals(body.identity().branchKey()));
        return Result.ok(branches.prepare(body));
    }

    @PostMapping(BRANCH + "/abort")
    public Result<Receipt> abort(HttpServletRequest request,@PathVariable("key") String key,@RequestBody Abort body) {
        auth.require(request,"abort");
        check(key.equals(body.identity().branchKey()));
        return Result.ok(branches.abort(body));
    }

    @GetMapping(BRANCH)
    public Result<Receipt> get(HttpServletRequest request,@PathVariable("key") String key) {
        auth.require(request,"get");
        return Result.ok(branches.get(key));
    }

    @PostMapping(OUTCOME)
    public Result<Ack> apply(HttpServletRequest request,@PathVariable("orderNo") String no,@RequestBody Outcome body) {
        auth.require(request,"outcome");
        check(no.equals(body.orderNo()));
        return Result.ok(branches.apply(body));
    }

    @PostMapping(ROOT + "/legacy/seal")
    public Result<LegacyCommand> seal(HttpServletRequest request,@RequestBody LegacyCommand body) {
        auth.require(request,"seal");
        return Result.ok(legacy.seal(body));
    }
}
