package com.ecommerce.order.aftersale;

import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.ecommerce.common.dto.ManualRefundCommand;
import com.ecommerce.common.dto.OrderRefundedMessage;
import com.ecommerce.order.entity.AfterSale;

import java.math.BigDecimal;

public interface OrderAfterSales {
    record BuyerStatus(boolean canApply, AfterSale application, BigDecimal refundableAmount) {}

    BuyerStatus buyerStatus(Long buyerId, String orderNo);

    AfterSale apply(Long buyerId, String orderNo, String reason);

    Page<AfterSale> list(Long merchantId, AfterSale.Status status, int page, int size);

    AfterSale review(Long merchantId, Long caseId, boolean approved, String note);

    AfterSale retryRefund(Long caseId);

    interface Manual {
        void requestManualRefund(String orderNo, ManualRefundCommand command);

        String manualRefundState(String orderNo, String requestId);
    }

    interface Outcomes {
        void finish(OrderRefundedMessage result);
    }
}
