package com.ecommerce.order.internalapi;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doCallRealMethod;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.baomidou.mybatisplus.core.MybatisConfiguration;
import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.metadata.TableInfoHelper;
import com.ecommerce.order.client.ProductSpuClient;
import com.ecommerce.order.entity.Order;
import com.ecommerce.order.lifecycle.policy.OrderPaymentWindow;
import com.ecommerce.order.mapper.OrderItemMapper;
import com.ecommerce.order.mapper.OrderMapper;
import com.ecommerce.order.query.scope.OrderMerchantScope;

import org.apache.ibatis.builder.MapperBuilderAssistant;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Captor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.math.BigDecimal;
import java.time.Duration;
import java.time.LocalDateTime;
import java.util.List;
import java.util.regex.Pattern;

@ExtendWith(MockitoExtension.class)
class ReconciliationWindowQueryTest {
    private static final String PARAM = "#\\{\\w+\\.paramNameValuePairs\\.(\\w+)\\}";
    private static final Pattern WINDOW =
            Pattern.compile("(?i)\\bcreated_at\\s+between\\s+" + PARAM + "\\s+and\\s+" + PARAM);

    @Mock private OrderMapper orderMapper;
    @Mock private OrderItemMapper itemMapper;
    @Mock private ProductSpuClient productSpuClient;
    @Captor private ArgumentCaptor<LambdaQueryWrapper<Order>> query;

    @Test
    void filtersAndSortsByCreationTimeButReturnsUpdateTime() {
        var assistant = new MapperBuilderAssistant(new MybatisConfiguration(), "order");
        assistant.setCurrentNamespace(OrderMapper.class.getName());
        TableInfoHelper.initTableInfo(assistant, Order.class);
        var api =
                new OrderInternalApiImpl(
                        orderMapper,
                        itemMapper,
                        productSpuClient,
                        new OrderMerchantScope(itemMapper, productSpuClient),
                        new OrderPaymentWindow(Duration.ofMinutes(30)));

        var start = LocalDateTime.of(2026, 5, 28, 10, 0);
        var end = start.plusHours(2);
        var updatedAt = end.plusHours(1);
        var order = new Order();
        order.setOrderNo("ORD-WINDOW");
        order.setTotalAmount(new BigDecimal("17.50"));
        order.setStatus(1);
        order.setCreatedAt(start.plusMinutes(30));
        order.setUpdatedAt(updatedAt);
        doCallRealMethod().when(orderMapper).findForReconciliation(any(), any());
        when(orderMapper.selectList(any())).thenReturn(List.of(order));

        var rows = api.reconciliationByCreatedAt(start, end);

        verify(orderMapper).selectList(query.capture());
        var wrapper = query.getValue();
        // Rendering the segment populates MyBatis-Plus's parameter map.
        var sql = wrapper.getSqlSegment();
        var bounds = WINDOW.matcher(sql);
        assertThat(bounds.find()).as("created_at BETWEEN in %s", sql).isTrue();
        var params = wrapper.getParamNameValuePairs();
        assertThat(params.get(bounds.group(1))).as("window start").isEqualTo(start);
        assertThat(params.get(bounds.group(2))).as("window end").isEqualTo(end);
        assertThat(sql).containsPattern("(?i)\\border\\s+by\\s+created_at\\s+asc\\b");

        assertThat(rows).hasSize(1);
        var row = rows.getFirst();
        assertThat(row.getOrderNo()).isEqualTo("ORD-WINDOW");
        assertThat(row.getAmount()).isEqualByComparingTo("17.50");
        assertThat(row.getStatus()).isEqualTo(1);
        assertThat(row.getUpdatedAt()).isEqualTo(updatedAt);
    }
}
