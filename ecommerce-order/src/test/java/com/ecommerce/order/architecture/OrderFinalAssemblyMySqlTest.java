package com.ecommerce.order.architecture;

import static org.assertj.core.api.Assertions.assertThat;

import com.ecommerce.order.OrderApplication;
import com.ecommerce.order.aftersale.OrderAfterSales;
import com.ecommerce.order.baseline.OrderMySqlFixture;
import com.ecommerce.order.checkout.OrderCheckout;
import com.ecommerce.order.fulfillment.OrderFulfillment;
import com.ecommerce.order.fulfillment.evidence.ClaimCleanup;
import com.ecommerce.order.fulfillment.evidence.ShippingEvidence;
import com.ecommerce.order.internalapi.OrderInternalApi;
import com.ecommerce.order.lifecycle.OrderLifecycle;
import com.ecommerce.order.outbox.CouponReleaseOutboxService;
import com.ecommerce.order.outbox.OrderOutboxPublisher;
import com.ecommerce.order.outboxoperations.OrderOutboxOperations;
import com.ecommerce.order.query.BuyerOrderDetails;
import com.ecommerce.order.query.OrderQueries;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.junit.jupiter.api.parallel.Execution;
import org.junit.jupiter.api.parallel.ExecutionMode;
import org.junit.jupiter.api.parallel.ResourceLock;
import org.springframework.aop.support.AopUtils;
import org.springframework.scheduling.annotation.EnableScheduling;
import org.springframework.scheduling.annotation.ScheduledAnnotationBeanPostProcessor;
import org.springframework.scheduling.config.ScheduledTask;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.interceptor.TransactionAttributeSource;

@Execution(ExecutionMode.SAME_THREAD)
@ResourceLock("order-phase1-sandbox")
@EnabledIfEnvironmentVariable(named = "ORDER_PHASE1_MYSQL_PORT", matches = ".+")
class OrderFinalAssemblyMySqlTest extends OrderMySqlFixture {
    @Test
    void finalCapabilitiesResolveToTheirSingleOwnersAndOriginalProxies() throws Exception {
        assertThat(context.getDefaultListableBeanFactory().isAllowCircularReferences()).isFalse();

        var queries = single(OrderQueries.class);
        assertThat(queries)
                .isSameAs(single(OrderQueries.Management.class))
                .isSameAs(single(BuyerOrderDetails.class));
        assertThat(AopUtils.isAopProxy(queries)).isFalse();
        assertThat(AopUtils.isAopProxy(single(OrderInternalApi.class))).isFalse();
        assertThat(AopUtils.isAopProxy(single(OrderCheckout.class))).isTrue();
        assertThat(AopUtils.isAopProxy(single(OrderCheckout.SeckillIntake.class))).isTrue();
        var writes = single(OrderLifecycle.class);
        assertThat(writes).isSameAs(single(OrderLifecycle.Expiry.class));
        assertThat(AopUtils.isAopProxy(writes)).isTrue();
        assertThat(AopUtils.isAopProxy(single(OrderLifecycle.Events.class))).isFalse();
        var sale = single(OrderAfterSales.class);
        assertThat(sale)
                .isSameAs(single(OrderAfterSales.Manual.class))
                .isSameAs(single(OrderAfterSales.Outcomes.class));
        assertThat(AopUtils.isAopProxy(sale)).isTrue();
        assertThat(AopUtils.isAopProxy(single(OrderFulfillment.Events.class))).isFalse();
        assertThat(AopUtils.isAopProxy(single(OrderFulfillment.Claims.class))).isTrue();
        var evidence = single(ShippingEvidence.class);
        assertThat(evidence).isSameAs(single(ClaimCleanup.class));
        assertThat(AopUtils.isAopProxy(evidence)).isFalse();

        var operations = single(OrderOutboxOperations.class);
        assertThat(AopUtils.isAopProxy(operations)).isFalse();
        assertThat(AopUtils.isAopProxy(single(OrderOutboxPublisher.class))).isFalse();
        var attributes = context.getBean(TransactionAttributeSource.class);
        for (var method : OrderOutboxOperations.class.getMethods()) {
            assertThat(
                            attributes.getTransactionAttribute(
                                    method, AopUtils.getTargetClass(operations)))
                    .as(method.getName())
                    .isNull();
        }
        var compensation = single(CouponReleaseOutboxService.class);
        assertThat(
                        attributes
                                .getTransactionAttribute(
                                        CouponReleaseOutboxService.class.getMethod(
                                                "enqueue", Long.class, String.class),
                                        AopUtils.getTargetClass(compensation))
                                .getPropagationBehavior())
                .isEqualTo(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
    }

    @Test
    void springDiscoversExactlyTheExistingThreeScheduledTasks() {
        assertThat(OrderApplication.class).hasAnnotation(EnableScheduling.class);
        var processor = new ScheduledAnnotationBeanPostProcessor();
        processor.setEmbeddedValueResolver(context.getBeanFactory()::resolveEmbeddedValue);
        try {
            // Collect Spring's registrations without starting a scheduler.
            context.getBeansOfType(Object.class)
                    .forEach(
                            (name, bean) -> {
                                if (AopUtils.getTargetClass(bean)
                                        .getPackageName()
                                        .startsWith("com.ecommerce.order.")) {
                                    processor.postProcessAfterInitialization(bean, name);
                                }
                            });
            assertThat(processor.getScheduledTasks())
                    .extracting(ScheduledTask::toString)
                    .containsExactlyInAnyOrder(
                            "com.ecommerce.order.lifecycle.OrderExpiryJob.closeExpiredOrders",
                            "com.ecommerce.order.outbox.OrderOutboxPublisher.publishPending",
                            "com.ecommerce.order.fulfillment.ShippingClaimCleanupJob.cleanup");
        } finally {
            processor.destroy();
        }
    }

    private static <T> T single(Class<T> capability) {
        assertThat(context.getBeansOfType(capability)).as(capability.getName()).hasSize(1);
        return context.getBean(capability);
    }
}
