package com.ecommerce.order.lifecycle.policy;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import java.time.Duration;
import java.time.LocalDateTime;

@Component
public class OrderPaymentWindow {
    private final Duration window;

    public OrderPaymentWindow(@Value("${order.payment-window:30m}") Duration window) {
        this.window = window;
    }

    public LocalDateTime expiresAt(LocalDateTime createdAt) {
        return createdAt == null ? null : createdAt.plus(window);
    }

    public boolean hasExpired(LocalDateTime createdAt, LocalDateTime time) {
        LocalDateTime deadline = expiresAt(createdAt);
        return deadline != null && !time.isBefore(deadline);
    }

    public LocalDateTime expiryCutoff(LocalDateTime time) {
        return time.minus(window);
    }
}
