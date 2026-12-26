package com.ecommerce.order.aftersale.interop;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.ecommerce.order.entity.AfterSale;
import com.ecommerce.order.mapper.AfterSaleMapper;

import lombok.RequiredArgsConstructor;

import org.springframework.stereotype.Component;

@Component
@RequiredArgsConstructor
public class RefundShippingInterlock {
    private final AfterSaleMapper cases;

    /**
     * Checks the existing refund guard after the caller has locked the order in its transaction. A
     * manual refund key short-circuits the check. Otherwise this locks the case, if present.
     */
    public boolean blocksShipping(Long orderId, String manualRefundKey) {
        if (manualRefundKey != null) {
            return true;
        }
        AfterSale application =
                cases.selectOne(
                        new LambdaQueryWrapper<AfterSale>()
                                .eq(AfterSale::getOrderId, orderId)
                                .last("FOR UPDATE"));
        return application != null
                && (application.getStatus() == AfterSale.Status.PENDING
                        || application.getStatus() == AfterSale.Status.REFUNDING);
    }
}
