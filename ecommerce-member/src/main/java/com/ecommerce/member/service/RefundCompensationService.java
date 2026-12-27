package com.ecommerce.member.service;

import com.ecommerce.common.dto.OrderMemberVO;
import com.ecommerce.member.dto.request.internal.RefundCompensationRequest;
import com.ecommerce.member.dto.response.internal.RefundCompensationResult;

public interface RefundCompensationService {
    RefundCompensationResult compensate(RefundCompensationRequest request);

    void applyVerified(com.ecommerce.common.checkout.CheckoutV2.Outcome target);
    void settlePendingPartialRefund(OrderMemberVO paidOrder);
}
