package com.ecommerce.order.internalapi;

import com.ecommerce.common.dto.OrderInternalVO;
import com.ecommerce.common.dto.OrderMemberVO;
import com.ecommerce.common.dto.ReconOrderVO;
import com.ecommerce.common.result.Result;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;

public interface OrderInternalApi {
    Optional<OrderInternalVO> paymentSnapshot(String orderNo, Long buyerId);
    Optional<OrderInternalVO> shippingSnapshot(Long orderId);
    Optional<OrderMemberVO> memberSnapshot(String orderNo);
    boolean reviewEligible(Long orderId, Long buyerId, Long spuId);
    List<String> merchantOrderNumbers(Long merchantId);
    boolean merchantOwnsEntireOrder(Long merchantId, String orderNo);
    List<ReconOrderVO> reconciliationByCreatedAt(LocalDateTime start, LocalDateTime end);
    Result<List<ReconOrderVO>> reconciliationByOrderNumbers(List<String> orderNos);
}
