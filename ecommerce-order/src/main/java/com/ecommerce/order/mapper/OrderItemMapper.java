package com.ecommerce.order.mapper;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.ecommerce.order.entity.OrderItem;

import java.util.List;

public interface OrderItemMapper extends BaseMapper<OrderItem> {
    default List<OrderItem> findByOrderIds(List<Long> orderIds) {
        return selectList(new LambdaQueryWrapper<OrderItem>().in(OrderItem::getOrderId, orderIds));
    }
}
