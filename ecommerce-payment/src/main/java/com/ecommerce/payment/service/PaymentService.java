package com.ecommerce.payment.service;

import com.ecommerce.common.dto.AfterSaleRefundRequest;
import com.ecommerce.common.dto.CompensationRefundRequest;

import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.ecommerce.common.outbox.OutboxQuery;
import com.ecommerce.common.outbox.OutboxSummary;
import com.ecommerce.payment.dto.request.PayRequest;
import com.ecommerce.payment.dto.request.RefundRequest;
import com.ecommerce.payment.dto.response.OutboxMessageVO;
import com.ecommerce.payment.dto.response.PaymentVO;
import com.ecommerce.payment.dto.response.ManualRefundResult;

public interface PaymentService {
    PaymentVO pay(Long userId, PayRequest request);
    PaymentVO queryByOrderNo(String orderNo);
    PaymentVO queryByOrderNoForUser(Long userId, String orderNo);
    PaymentVO refund(String orderNo, RefundRequest request);

    PaymentVO refundAfterShipment(String orderNo, RefundRequest request);
    ManualRefundResult manualRefundResult(String orderNo, String requestId);
    ManualRefundResult manualRefundResultByMerchant(Long merchantId, String orderNo, String requestId);

    void refundAfterSale(AfterSaleRefundRequest request);

    void refundCompensation(CompensationRefundRequest request);
    Page<PaymentVO> listAll(Integer status, int page, int size);
    Page<PaymentVO> listByMerchant(Long merchantId, Integer status, int page, int size);
    PaymentVO refundByMerchant(Long merchantId, String orderNo, RefundRequest request);
    Page<OutboxMessageVO> listOutbox(OutboxQuery query, int page, int size);
    OutboxSummary getOutboxSummary(OutboxQuery query);
    int retryOutboxMessage(Long messageId);
    int retryOutboxBatch(OutboxQuery query, int limit);
}
