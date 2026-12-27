package com.ecommerce.order.settlement;

import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;

import java.lang.annotation.*;

@Target(ElementType.TYPE)
@Retention(RetentionPolicy.RUNTIME)
@ConditionalOnProperty(name = "checkout.v2.enabled", havingValue = "true")
public @interface ActiveCheckout {}
