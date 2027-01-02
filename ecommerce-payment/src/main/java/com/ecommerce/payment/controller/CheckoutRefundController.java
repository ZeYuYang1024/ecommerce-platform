package com.ecommerce.payment.controller;

import com.ecommerce.common.checkout.CheckoutV2;
import com.ecommerce.common.checkout.CheckoutV2.RefundPage;
import com.ecommerce.common.result.Result;
import com.ecommerce.payment.service.RefundLedger;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.Collections;

@RestController
public class CheckoutRefundController {
    private final RefundLedger ledger;
    private final String orderToken;
    private final String memberToken;

    public CheckoutRefundController(RefundLedger ledger,
            @Value("${checkout.v2.tokens.order-payment-refund:}") String orderToken,
            @Value("${checkout.v2.tokens.member-payment-refund:}") String memberToken) {
        this.ledger = ledger;
        this.orderToken = orderToken;
        this.memberToken = memberToken;
    }

    @GetMapping(CheckoutV2.REFUNDS)
    public ResponseEntity<Result<RefundPage>> refunds(HttpServletRequest request,
            @RequestParam(required = false) String orderNo,
            @RequestParam(defaultValue = "0") String cursor,
            @RequestParam(defaultValue = "100") String limit) {
        var tokens = Collections.list(request.getHeaders(CheckoutV2.TOKEN));
        if (tokens.size() != 1 || !(CheckoutV2.authorized(orderToken, tokens.getFirst())
                || CheckoutV2.authorized(memberToken, tokens.getFirst()))) {
            return ResponseEntity.status(403).build();
        }
        if (isRepeated(request, "orderNo") || isRepeated(request, "cursor") || isRepeated(request, "limit")) {
            return ResponseEntity.badRequest().build();
        }
        if (orderNo != null && (orderNo.isBlank() || orderNo.length() > 32)
                || !cursor.matches("[0-9]{1,19}") || !limit.matches("[1-9][0-9]{0,2}")) {
            return ResponseEntity.badRequest().build();
        }
        long offset;
        try {
            offset = Long.parseLong(cursor);
        } catch (NumberFormatException invalid) {
            return ResponseEntity.badRequest().build();
        }
        int size = Integer.parseInt(limit);
        if (size > 500) return ResponseEntity.badRequest().build();
        return ResponseEntity.ok(Result.ok(ledger.page(orderNo, offset, size)));
    }

    private static boolean isRepeated(HttpServletRequest request, String name) {
        String[] values = request.getParameterValues(name);
        String[] aliases = request.getParameterValues(name + "[]");
        return (values == null ? 0 : values.length) + (aliases == null ? 0 : aliases.length) > 1;
    }
}
