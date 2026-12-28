package com.ecommerce.order.baseline;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;

import com.ecommerce.common.result.BusinessException;
import com.ecommerce.common.result.Result;
import com.ecommerce.order.client.ProductSpuClient;
import com.ecommerce.order.common.OrderErrorCode;
import com.ecommerce.order.entity.OrderItem;
import com.ecommerce.order.query.OrderQueries;
import com.ecommerce.order.query.scope.OrderMerchantScope;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.junit.jupiter.api.parallel.Execution;
import org.junit.jupiter.api.parallel.ExecutionMode;
import org.junit.jupiter.api.parallel.ResourceLock;

import java.util.Arrays;
import java.util.List;

@Execution(ExecutionMode.SAME_THREAD)
@ResourceLock("order-phase1-sandbox")
@EnabledIfEnvironmentVariable(named = "ORDER_PHASE1_MYSQL_PORT", matches = ".+")
class OrderMerchantScopeMySqlTest extends OrderMySqlFixture {
    private void legacy(long id, long spu, Long residualMerchant) {
        seed(id, "OLD-" + id, PAID, CREATED.plusSeconds(id));
        jdbc.update(
                "UPDATE order_item SET merchant_scope_recorded=false, merchant_id=?, spu_id=? WHERE order_id=?",
                residualMerchant, spu, id);
    }

    private void assertForbidden(long orderId) {
        var scope = context.getBean(OrderMerchantScope.class);
        assertThatExceptionOfType(BusinessException.class)
                .isThrownBy(() -> scope.requireEntireOwnership(MERCHANT, orderId))
                .extracting(BusinessException::getErrorCode)
                .isEqualTo(OrderErrorCode.ORDER_FORBIDDEN);
    }

    private void assertFirstPage(long total, String number) {
        var page = context.getBean(OrderQueries.Management.class).merchantOrders(MERCHANT, 1, 1, null);
        assertThat(page.getTotal()).isEqualTo(total);
        assertThat(page.getRecords()).singleElement().satisfies(order -> {
            assertThat(order.getOrderNo()).isEqualTo(number);
            assertThat(order.getItems()).hasSize(1);
        });
    }

    @Test
    void failedLookupWithMatchingDataCannotAuthorizeLegacyOrder() {
        seed(1, "OWN", PAID, CREATED);
        legacy(2, 201, null);
        var failure = Result.ok(List.of(201L));
        failure.setCode(500);
        doReturn(failure).when(context.getBean(ProductSpuClient.class)).getSpuIdsByMerchant(MERCHANT);
        var scope = context.getBean(OrderMerchantScope.class);
        scope.requireEntireOwnership(MERCHANT, 1L);
        assertForbidden(2L);
        assertFirstPage(1, "OWN");
    }

    @Test
    void residualMerchantCannotDisplaceAuthorizedOrders() {
        seed(1, "OWN", PAID, CREATED);
        legacy(2, 201, 88L);
        legacy(3, 999, MERCHANT);
        seed(4, "OTHER", PAID, CREATED.plusSeconds(4));
        jdbc.update("UPDATE order_item SET merchant_id=88 WHERE order_id=4");
        var product = context.getBean(ProductSpuClient.class);
        doReturn(Result.ok(List.of(201L))).when(product).getSpuIdsByMerchant(MERCHANT);
        var scope = context.getBean(OrderMerchantScope.class);
        scope.requireEntireOwnership(MERCHANT, 2L);
        assertForbidden(4L);
        assertFirstPage(2, "OLD-2");

        doReturn(Result.ok(List.of())).when(product).getSpuIdsByMerchant(MERCHANT);
        assertFirstPage(1, "OWN");
    }

    @Test
    void missingLookupDataAndTimeoutLeaveOnlySnapshotAccess() {
        seed(1, "OWN", PAID, CREATED);
        legacy(2, 201, MERCHANT);
        var product = context.getBean(ProductSpuClient.class);
        for (Result<List<Long>> response : Arrays.<Result<List<Long>>>asList(null, Result.ok(null))) {
            doReturn(response).when(product).getSpuIdsByMerchant(MERCHANT);
            assertFirstPage(1, "OWN");
            assertForbidden(2L);
        }
        doThrow(new RuntimeException("timeout")).when(product).getSpuIdsByMerchant(MERCHANT);
        assertFirstPage(1, "OWN");
        assertForbidden(2L);
    }

    @Test
    void mixedOrderShowsOnlyOwnedItemAndDeniesWholeOrder() {
        seed(1, "MIX", PAID, CREATED);
        item(1, "MIX", 102, 201, null, false, 103);
        doThrow(new RuntimeException("timeout"))
                .when(context.getBean(ProductSpuClient.class)).getSpuIdsByMerchant(MERCHANT);
        assertFirstPage(1, "MIX");
        assertForbidden(1L);
    }

    @Test
    void nullSpuCannotGrantOwnership() {
        var ids = Arrays.asList(null, 201L);
        doReturn(Result.ok(ids)).when(context.getBean(ProductSpuClient.class))
                .getSpuIdsByMerchant(MERCHANT);
        var scope = context.getBean(OrderMerchantScope.class);
        assertThat(scope.loadMerchantSpuIds(MERCHANT)).containsExactly(201L);
        assertThat(scope.belongsTo(new OrderItem(), MERCHANT, ids)).isFalse();
    }
}
