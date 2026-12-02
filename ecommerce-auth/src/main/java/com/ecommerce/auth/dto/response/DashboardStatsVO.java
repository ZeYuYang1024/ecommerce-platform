package com.ecommerce.auth.dto.response;

import com.fasterxml.jackson.annotation.JsonInclude;

import lombok.Data;

@Data
@JsonInclude(JsonInclude.Include.NON_NULL)
public class DashboardStatsVO {
    private Long userCount;
    private Long merchantCount;
    private Long pendingAuditCount;
    private Long productCount;
}
