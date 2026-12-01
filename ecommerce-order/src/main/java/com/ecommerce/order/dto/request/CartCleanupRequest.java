package com.ecommerce.order.dto.request;

import com.ecommerce.common.dto.CheckoutCartLine;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.NotNull;

import java.util.List;

public record CartCleanupRequest(@NotEmpty List<@NotNull @Valid CheckoutCartLine> lines) {
}
