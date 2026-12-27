package com.ecommerce.member.checkout;

import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

@RestControllerAdvice(assignableTypes=com.ecommerce.member.controller.internal.MemberInternalController.class)
@org.springframework.core.annotation.Order(0)
public class CheckoutErrors {
    @ExceptionHandler(CheckoutDriver.Denied.class)
    ResponseEntity<Void> denied() { return ResponseEntity.status(403).build(); }
    @ExceptionHandler(MemberLedger.Conflict.class)
    ResponseEntity<Void> conflict() { return ResponseEntity.status(409).build(); }
}
