package com.ecommerce.common.dto;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.annotation.JsonSetter;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.io.Serializable;

@Data
@NoArgsConstructor
public class MerchantApprovedMessage implements Serializable {
    private static final long serialVersionUID = 1L;

    private Long merchantId;
    private String merchantName;
    @JsonInclude(JsonInclude.Include.NON_NULL)
    private String approvalEventId;

    public MerchantApprovedMessage(Long merchantId, String merchantName) {
        this(merchantId, merchantName, null);
    }

    public MerchantApprovedMessage(Long merchantId, String merchantName, String approvalEventId) {
        this.merchantId = merchantId;
        this.merchantName = merchantName;
        setApprovalEventId(approvalEventId);
    }

    // Use Object so both Jackson versions expose a numeric token instead of coercing it to text.
    @JsonSetter("approvalEventId")
    public void setApprovalEventId(Object value) {
        if (value == null) {
            approvalEventId = null;
        } else if (value instanceof String text) {
            approvalEventId = requireApprovalEventId(text);
        } else {
            throw new IllegalArgumentException("INVALID_APPROVAL_EVENT_ID");
        }
    }

    public static String requireApprovalEventId(String value) {
        if (value == null || !value.matches("[1-9][0-9]{0,18}")) {
            throw new IllegalArgumentException("INVALID_APPROVAL_EVENT_ID");
        }
        try {
            Long.parseLong(value);
        } catch (NumberFormatException invalid) {
            throw new IllegalArgumentException("INVALID_APPROVAL_EVENT_ID");
        }
        return value;
    }
}
