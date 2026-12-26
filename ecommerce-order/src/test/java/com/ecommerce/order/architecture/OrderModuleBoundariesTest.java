package com.ecommerce.order.architecture;

import com.ecommerce.order.client.CartClient;
import com.ecommerce.order.consumer.OrderPaidConsumer;
import org.junit.jupiter.api.Test;
import org.springframework.asm.ClassReader;
import org.springframework.core.io.Resource;
import org.springframework.core.io.support.PathMatchingResourcePatternResolver;
import org.springframework.core.type.classreading.SimpleMetadataReaderFactory;
import org.springframework.scheduling.annotation.Scheduled;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.stream.Collectors;

import static org.assertj.core.api.Assertions.assertThat;

class OrderModuleBoundariesTest {
    private static final String ORDER_PACKAGE = "com/ecommerce/order/";
    private final PathMatchingResourcePatternResolver resources =
            new PathMatchingResourcePatternResolver(CartClient.class.getClassLoader());

    @Test
    void allProductionPackagesAreAcyclic() throws IOException {
        var graph = new OrderPackageGraph(productionDependencies());
        if (Boolean.getBoolean("order.architecture.graph")) {
            graph.dependencyEdges().forEach(edge -> System.out.println("PACKAGE_EDGE " + edge));
        }
        assertThat(graph.cyclicEdges()).as("cross-package edges in cycles").isEmpty();
    }

    @Test
    void productionDependenciesRespectBusinessAndAdapterBoundaries() throws IOException {
        var rules = new OrderDependencyRules(new SimpleMetadataReaderFactory(resources));
        List<String> violations = new ArrayList<>();
        for (var entry : productionDependencies().entrySet()) {
            for (String reference : entry.getValue()) {
                if (rules.forbidden(entry.getKey(), reference)) {
                    violations.add(entry.getKey() + " -> " + reference);
                }
            }
        }
        assertThat(violations).isEmpty();
    }

    @Test
    void queryModulesDoNotDependOnWriteModules() throws IOException {
        for (String module : Set.of("query", "internalapi")) {
            for (Resource type : productionClasses(module + "/**/*.class")) {
                assertThat(references(type)).as(type.getFilename()).noneMatch(name ->
                        name.startsWith(ORDER_PACKAGE + "checkout/")
                                || name.startsWith(ORDER_PACKAGE + "aftersale/")
                                || name.startsWith(ORDER_PACKAGE + "fulfillment/")
                                || name.startsWith(ORDER_PACKAGE + "outboxoperations/")
                                || name.startsWith(ORDER_PACKAGE + "service/"));
            }
        }
    }

    @Test
    void checkoutUsesPurePaymentPolicyAndBuyerViewsAcrossModules() throws IOException {
        for (Resource type : productionClasses("checkout/**/*.class")) {
            assertThat(references(type)).as(type.getFilename()).noneMatch(name ->
                    name.startsWith(ORDER_PACKAGE + "controller/")
                            || name.startsWith(ORDER_PACKAGE + "service/")
                            || name.startsWith(ORDER_PACKAGE + "aftersale/")
                            || name.startsWith(ORDER_PACKAGE + "fulfillment/")
                            || name.startsWith(ORDER_PACKAGE + "internalapi/")
                            || name.startsWith(ORDER_PACKAGE + "outboxoperations/"));
        }
    }

    @Test
    void lifecycleAndItsAdaptersKeepBusinessDependenciesInTheModule() throws IOException {
        for (Resource type : productionClasses("lifecycle/**/*.class")) {
            assertThat(references(type)).as(type.getFilename()).noneMatch(name ->
                    name.startsWith(ORDER_PACKAGE + "controller/")
                            || name.startsWith(ORDER_PACKAGE + "service/")
                            || name.startsWith(ORDER_PACKAGE + "checkout/")
                            || name.startsWith(ORDER_PACKAGE + "aftersale/")
                            || name.startsWith(ORDER_PACKAGE + "fulfillment/"));
        }
        for (String module : Set.of("query", "internalapi", "checkout")) {
            for (Resource type : productionClasses(module + "/**/*.class")) {
                assertThat(references(type)).as(type.getFilename()).noneMatch(name ->
                        name.startsWith(ORDER_PACKAGE + "lifecycle/")
                                && !name.startsWith(ORDER_PACKAGE + "lifecycle/policy/"));
            }
        }
        for (String consumer : Set.of("OrderPaidConsumer", "StockReservedConsumer")) {
            for (Resource type : productionClasses("consumer/" + consumer + ".class")) {
                assertThat(references(type)).as(type.getFilename())
                        .noneMatch(name -> name.startsWith(ORDER_PACKAGE + "mapper/"));
            }
        }
    }

    @Test
    void afterSalesAndFulfillmentAdaptersDependOnCapabilityInterfaces() throws IOException {
        for (String module : Set.of("aftersale", "fulfillment")) {
            for (Resource type : productionClasses(module + "/**/*.class")) {
                assertThat(references(type)).as(type.getFilename()).noneMatch(name ->
                        name.startsWith(ORDER_PACKAGE + "controller/"));
            }
        }
        assertCapability("controller/AfterSaleController.class",
                "aftersale/OrderAfterSales", "aftersale/OrderAfterSales$Manual", "fulfillment/OrderFulfillment$Claims");
        assertCapability("consumer/AfterSaleRefundedConsumer.class", "aftersale/OrderAfterSales$Outcomes");
        assertCapability("consumer/ShippingDispatchedConsumer.class", "fulfillment/OrderFulfillment$Events");
        assertCapability("consumer/OrderDeliveredConsumer.class", "fulfillment/OrderFulfillment$Events");
        assertCapability("fulfillment/ShippingClaimCleanupJob.class", "fulfillment/evidence/ClaimCleanup");
        assertCapability("consumer/OrderPaidConsumer.class", "lifecycle/OrderLifecycle$Events");
        assertCapability("consumer/StockReservedConsumer.class", "lifecycle/OrderLifecycle$Events");
        assertCapability("consumer/SeckillOrderConsumer.class", "checkout/OrderCheckout$SeckillIntake");
        assertCapability("lifecycle/OrderExpiryJob.class", "lifecycle/OrderLifecycle$Expiry");
        assertCapability("controller/AdminOrderController.class", "outboxoperations/OrderOutboxOperations");
        for (Resource consumer : productionClasses("consumer/*Consumer.class")) {
            assertThat(references(consumer)).as(consumer.getFilename())
                    .noneMatch(name -> name.startsWith(ORDER_PACKAGE + "mapper/"));
        }
    }

    @Test
    void fulfillmentOwnsClaimsAndUsesOnlyThePublishedRefundGuard() throws IOException {
        assertCapability("fulfillment/OrderFulfillmentClaims.class", "aftersale/interop/RefundShippingInterlock",
                "fulfillment/evidence/ShippingEvidence", "mapper/ShippingClaimMapper");
        for (Resource type : productionClasses("fulfillment/**/*.class")) {
            assertThat(references(type)).as(type.getFilename()).doesNotContain(
                    ORDER_PACKAGE + "service/AfterSaleService",
                    ORDER_PACKAGE + "mapper/AfterSaleMapper");
        }
        for (Resource type : productionClasses("service/AfterSaleService.class")) {
            assertThat(references(type)).contains(
                    ORDER_PACKAGE + "fulfillment/evidence/ShippingEvidence",
                    ORDER_PACKAGE + "aftersale/interop/RefundShippingInterlock")
                    .noneMatch(name -> name.equals(ORDER_PACKAGE + "mapper/ShippingClaimMapper")
                            || name.startsWith(ORDER_PACKAGE + "fulfillment/OrderFulfillment"));
        }
        for (Resource type : productionClasses("aftersale/interop/**/*.class")) {
            assertThat(references(type)).as(type.getFilename()).noneMatch(name ->
                    name.startsWith(ORDER_PACKAGE + "fulfillment/")
                            || name.startsWith(ORDER_PACKAGE + "client/")
                            || name.equals(ORDER_PACKAGE + "service/AfterSaleService")
                            || name.equals(ORDER_PACKAGE + "mapper/OrderMapper"));
        }
    }

    @Test
    void retiredFacadeAndReaperHaveNoProductionClassOrBytecodeReference() throws IOException {
        Set<String> retired = Set.of("service/OrderService", "service/impl/OrderServiceImpl",
                "service/ShippingClaimReaper");
        for (Resource type : productionClasses("**/*.class")) {
            assertThat(references(type)).as(type.getFilename())
                    .noneMatch(name -> retired.contains(name.substring(ORDER_PACKAGE.length())));
            assertThat(type.getFilename()).isNotIn("OrderService.class", "OrderServiceImpl.class",
                    "ShippingClaimReaper.class");
        }
    }

    @Test
    void outboxOperationsAndShippingEvidenceStayIndependentOfBusinessEntrypoints() throws IOException {
        for (Resource type : productionClasses("outboxoperations/**/*.class")) {
            assertThat(references(type)).as(type.getFilename()).allMatch(name ->
                    name.startsWith(ORDER_PACKAGE + "outboxoperations/")
                            || name.equals(ORDER_PACKAGE + "dto/response/OutboxMessageVO"));
        }
        for (Resource type : productionClasses("outbox/**/*.class")) {
            assertThat(references(type)).as(type.getFilename())
                    .noneMatch(name -> name.startsWith(ORDER_PACKAGE + "outboxoperations/"));
        }
        for (Resource type : productionClasses("fulfillment/evidence/**/*.class")) {
            assertThat(references(type)).as(type.getFilename()).allMatch(name ->
                    name.startsWith(ORDER_PACKAGE + "fulfillment/evidence/")
                            || name.startsWith(ORDER_PACKAGE + "client/")
                            || name.startsWith(ORDER_PACKAGE + "mapper/ShippingClaimMapper")
                            || name.equals(ORDER_PACKAGE + "common/OrderErrorCode"));
        }
    }

    @Test
    void scheduledEntryPointsAreDeclaredOnlyOnceInProductionBytecode() throws IOException {
        var readers = new SimpleMetadataReaderFactory(resources);
        List<String> schedules = new ArrayList<>();
        for (Resource type : productionClasses("**/*.class")) {
            readers.getMetadataReader(type).getAnnotationMetadata()
                    .getAnnotatedMethods(Scheduled.class.getName())
                    .forEach(method -> schedules.add(method.getDeclaringClassName() + "#" + method.getMethodName()));
        }
        assertThat(schedules).containsExactlyInAnyOrder(
                "com.ecommerce.order.lifecycle.OrderExpiryJob#closeExpiredOrders",
                "com.ecommerce.order.fulfillment.ShippingClaimCleanupJob#cleanup",
                "com.ecommerce.order.outbox.OrderOutboxPublisher#publishPending");
    }

    private void assertCapability(String classFile, String... capabilities) throws IOException {
        for (Resource type : productionClasses(classFile)) {
            Set<String> names = references(type);
            for (String capability : capabilities) {
                assertThat(names).as(classFile).contains(ORDER_PACKAGE + capability);
            }
            assertThat(names).as(classFile).doesNotContain(
                    ORDER_PACKAGE + "service/AfterSaleService",
                    ORDER_PACKAGE + "service/OrderFulfillmentService");
        }
    }

    @Test
    void existingPublisherAndConsumersAreStillPresent() throws IOException {
        assertThat(productionClasses("outbox/OrderOutboxPublisher.class")).hasSize(1);
        assertThat(productionClasses("consumer/*Consumer.class"))
                .extracting(Resource::getFilename)
                .containsExactlyInAnyOrder(OrderPaidConsumer.class.getSimpleName() + ".class",
                        "AfterSaleRefundedConsumer.class", "OrderDeliveredConsumer.class",
                        "ShippingDispatchedConsumer.class", "SeckillOrderConsumer.class", "StockReservedConsumer.class");
    }

    private Resource[] productionClasses(String pattern) throws IOException {
        // This class lives in test-classes. Resolve against a production class so stale test bytecode
        // in a sibling package cannot be treated as part of the application.
        String origin = CartClient.class.getProtectionDomain().getCodeSource().getLocation().toExternalForm();
        Resource[] matches = resources.getResources(origin + ORDER_PACKAGE + pattern);
        assertThat(matches).as(pattern).isNotEmpty();
        return matches;
    }

    private Map<String, Set<String>> productionDependencies() throws IOException {
        Map<String, Set<String>> dependencies = new TreeMap<>();
        for (Resource type : productionClasses("**/*.class")) {
            byte[] bytes = type.getContentAsByteArray();
            dependencies.put(new ClassReader(bytes).getClassName(), ClassDependencies.read(bytes));
        }
        return dependencies;
    }

    private Set<String> references(Resource type) throws IOException {
        return ClassDependencies.read(type.getContentAsByteArray()).stream()
                .filter(name -> name.startsWith(ORDER_PACKAGE))
                .collect(Collectors.toSet());
    }
}
