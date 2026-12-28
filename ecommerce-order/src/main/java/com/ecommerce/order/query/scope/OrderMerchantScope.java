package com.ecommerce.order.query.scope;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.ecommerce.common.result.BusinessException;
import com.ecommerce.common.result.Result;
import com.ecommerce.order.client.ProductSpuClient;
import com.ecommerce.order.common.OrderErrorCode;
import com.ecommerce.order.entity.OrderItem;
import com.ecommerce.order.mapper.OrderItemMapper;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

import java.util.Collections;
import java.util.List;
import java.util.Objects;
import java.util.stream.Collectors;

/** The SPU fallback used by merchant order views and whole-order operations. */
@Component
@RequiredArgsConstructor
public class OrderMerchantScope {
    private final OrderItemMapper itemMapper;
    private final ProductSpuClient productSpuClient;

    public void requireEntireOwnership(Long merchantId, Long orderId) {
        if (merchantId == null) {
            throw new BusinessException(OrderErrorCode.ORDER_FORBIDDEN);
        }
        List<Long> merchantSpuIds = loadMerchantSpuIds(merchantId);
        List<OrderItem> items = itemMapper.selectList(
                new LambdaQueryWrapper<OrderItem>().eq(OrderItem::getOrderId, orderId));
        if (!entirelyOwned(items, merchantId, merchantSpuIds)) {
            throw new BusinessException(OrderErrorCode.ORDER_FORBIDDEN);
        }
    }

    public List<Long> loadMerchantSpuIds(Long merchantId) {
        try {
            Result<List<Long>> response = productSpuClient.getSpuIdsByMerchant(merchantId);
            if (response == null || response.getCode() != 200 || response.getData() == null) {
                return Collections.emptyList();
            }
            return response.getData().stream().filter(Objects::nonNull).toList();
        } catch (Exception e) {
            return Collections.emptyList();
        }
    }

    public boolean entirelyOwned(List<OrderItem> items, Long merchantId, List<Long> legacySpuIds) {
        return !items.isEmpty() && items.stream().allMatch(item -> belongsTo(item, merchantId, legacySpuIds));
    }

    public boolean belongsTo(OrderItem item, Long merchantId, List<Long> legacySpuIds) {
        return Boolean.TRUE.equals(item.getMerchantScopeRecorded())
                ? Objects.equals(merchantId, item.getMerchantId())
                : item.getSpuId() != null && legacySpuIds.contains(item.getSpuId());
    }

    public List<Long> loadMerchantOrderIds(Long merchantId, List<Long> spuIds) {
        LambdaQueryWrapper<OrderItem> scope = new LambdaQueryWrapper<OrderItem>()
                .eq(OrderItem::getMerchantScopeRecorded, true)
                .eq(OrderItem::getMerchantId, merchantId);
        if (!spuIds.isEmpty()) {
            scope.or(legacy -> legacy.eq(OrderItem::getMerchantScopeRecorded, false).in(OrderItem::getSpuId, spuIds));
        }
        List<OrderItem> items = itemMapper.selectList(scope);
        return items.stream()
                .map(OrderItem::getOrderId)
                .filter(Objects::nonNull)
                .distinct()
                .collect(Collectors.toList());
    }
}
