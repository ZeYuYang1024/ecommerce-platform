package com.ecommerce.order.query;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.verify;

import com.baomidou.mybatisplus.core.MybatisConfiguration;
import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.metadata.TableInfoHelper;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.ecommerce.order.client.LogisticsClient;
import com.ecommerce.order.entity.Order;
import com.ecommerce.order.mapper.OrderItemMapper;
import com.ecommerce.order.mapper.OrderMapper;
import com.ecommerce.order.query.scope.OrderMerchantScope;
import com.ecommerce.order.query.view.OrderViews;

import org.apache.ibatis.builder.MapperBuilderAssistant;
import org.mockito.ArgumentCaptor;

public final class OrderQueriesFixture {
    private OrderQueriesFixture() {
    }

    public static OrderQueries create(OrderMapper orders, OrderItemMapper items, LogisticsClient logistics,
                                      OrderMerchantScope merchantScope, OrderViews views) {
        return new OrderQueriesImpl(orders, items, logistics, merchantScope, views);
    }

    static void assertStableOrder(OrderMapper mapper) {
        if (TableInfoHelper.getTableInfo(Order.class) == null) {
            TableInfoHelper.initTableInfo(new MapperBuilderAssistant(new MybatisConfiguration(), ""), Order.class);
        }
        var wrapper = ArgumentCaptor.forClass(LambdaQueryWrapper.class);
        verify(mapper).selectPage(any(Page.class), wrapper.capture());
        assertThat(wrapper.getValue().getExpression().getOrderBy().getSqlSegment()
                .replaceAll("\\s*,\\s*", ", ").trim())
                .isEqualTo("ORDER BY created_at DESC, id DESC");
    }
}
