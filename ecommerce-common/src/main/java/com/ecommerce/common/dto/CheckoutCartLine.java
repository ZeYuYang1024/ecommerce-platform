package com.ecommerce.common.dto;

import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Positive;
import jakarta.validation.constraints.PositiveOrZero;
import jakarta.validation.constraints.Size;

public record CheckoutCartLine(
        @NotNull @Positive Long skuId,
        @NotNull @Positive Integer quantity,
        @NotNull @Size(max = 36) String lineId,
        @NotNull @PositiveOrZero Long addedCount) {
}
