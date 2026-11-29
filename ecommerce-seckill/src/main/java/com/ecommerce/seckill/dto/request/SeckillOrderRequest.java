package com.ecommerce.seckill.dto.request;

import lombok.Data;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Positive;
import jakarta.validation.constraints.Size;

@Data
public class SeckillOrderRequest {
    @NotNull
    @Positive
    private Long itemId;

    @NotBlank
    @Pattern(regexp = "[a-z0-9_-]{1,48}")
    private String clientRequestId;

    @NotBlank
    @Size(max = 64)
    private String receiverName;

    @NotBlank
    @Size(max = 20)
    @Pattern(regexp = "[0-9+() -]{6,20}")
    private String receiverPhone;

    @NotBlank
    @Size(max = 256)
    private String receiverAddress;
}
