package com.ecommerce.order.architecture;

import static org.assertj.core.api.Assertions.assertThat;

import com.ecommerce.common.dto.OrderPaidMessage;
import com.ecommerce.inventory.mapper.StockMapper;
import com.ecommerce.order.client.dto.FulfillmentSummaryVO;
import com.ecommerce.order.consumer.OrderPaidConsumer;
import com.ecommerce.order.controller.OrderController;
import com.ecommerce.order.outbox.OrderOutboxPublisher;
import com.ecommerce.order.outboxoperations.OrderOutboxOperations;
import com.ecommerce.payment.client.OrderClient;
import com.ecommerce.payment.mapper.PaymentMapper;

import org.apache.rocketmq.spring.core.RocketMQTemplate;
import org.junit.jupiter.api.Test;
import org.springframework.core.type.classreading.SimpleMetadataReaderFactory;

import java.io.IOException;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;

class OrderDependencyRulesTest {
    private final OrderDependencyRules rules =
            new OrderDependencyRules(new SimpleMetadataReaderFactory());

    @Test
    void acyclicAndSamePackageReferencesPass() {
        var graph =
                new OrderPackageGraph(
                        Map.of(
                                "first/A", Set.of("first/B", "second/B"),
                                "second/B", Set.of("third/C")));
        assertThat(graph.cyclicEdges()).isEmpty();
    }

    @Test
    void detectsBothEdgesOfATwoPackageCycle() {
        var graph =
                new OrderPackageGraph(
                        Map.of(
                                "claims/Writer", Set.of("evidence/Verifier"),
                                "evidence/Verifier", Set.of("claims/Cleanup")));
        assertThat(graph.cyclicEdges())
                .containsExactly(
                        "claims -> evidence via [claims.Writer]",
                        "evidence -> claims via [evidence.Verifier]");
    }

    @Test
    void detectsAllEdgesOfAMultiPackageCycleWithoutIncludingItsExit() {
        var graph =
                new OrderPackageGraph(
                        Map.of(
                                "first/A", Set.of("second/B"),
                                "second/B", Set.of("third/C"),
                                "third/C", Set.of("first/A", "outside/D")));
        assertThat(graph.cyclicEdges())
                .containsExactly(
                        "first -> second via [first.A]",
                        "second -> third via [second.B]",
                        "third -> first via [third.C]");
    }

    @Test
    void detectsForbiddenAdapterDirectionsEvenOnAnAcyclicGraph() throws IOException {
        var illegal =
                Map.of(
                        "com/ecommerce/order/query/Read",
                        Set.of(
                                name(OrderController.class),
                                name(OrderPaidConsumer.class),
                                "com/ecommerce/order/lifecycle/OrderLifecycle"),
                        "com/ecommerce/order/checkout/Write",
                        Set.of(name(RocketMQTemplate.class)),
                        name(OrderOutboxPublisher.class),
                        Set.of(name(OrderOutboxOperations.class)));
        assertThat(new OrderPackageGraph(illegal).cyclicEdges()).isEmpty();
        for (var source : illegal.entrySet()) {
            for (String reference : source.getValue()) {
                assertThat(rules.forbidden(source.getKey(), reference))
                        .as("%s -> %s", source.getKey(), reference)
                        .isTrue();
            }
        }
        assertThat(
                        rules.forbidden(
                                "com/ecommerce/order/query/Read",
                                "com/ecommerce/order/lifecycle/policy/OrderPaymentWindow"))
                .isFalse();
    }

    @Test
    void distinguishesExternalMapperAndFeignPortsFromContractTypes() throws IOException {
        for (Class<?> adapter : List.of(OrderController.class, OrderPaidConsumer.class)) {
            for (Class<?> port :
                    List.of(StockMapper.class, PaymentMapper.class, OrderClient.class)) {
                assertThat(rules.forbidden(name(adapter), name(port))).as(port.getName()).isTrue();
            }
            for (Class<?> dto : List.of(OrderPaidMessage.class, FulfillmentSummaryVO.class)) {
                assertThat(rules.forbidden(name(adapter), name(dto))).as(dto.getName()).isFalse();
            }
        }
    }

    @Test
    void readsInheritedFieldConstructorReturnAnnotationAndBodyReferences() throws IOException {
        var types = references(InfrastructureExample.class);
        assertThat(types)
                .contains(
                        name(Parent.class),
                        name(Runnable.class),
                        name(StockMapper.class),
                        name(PaymentMapper.class),
                        name(OrderClient.class),
                        name(FulfillmentSummaryVO.class),
                        name(OrderPaidMessage.class),
                        name(ExampleAnnotation.class),
                        name(java.math.BigDecimal.class));
        assertThat(types).doesNotContain("example/JustAString");
        assertThat(references(GenericOnly.class)).contains(name(StockMapper.class));
    }

    private static Set<String> references(Class<?> type) throws IOException {
        try (var stream = type.getResourceAsStream("/" + name(type) + ".class")) {
            return new TreeSet<>(ClassDependencies.read(stream.readAllBytes()));
        }
    }

    private static String name(Class<?> type) {
        return type.getName().replace('.', '/');
    }

    private static class Parent {}

    private @interface ExampleAnnotation {
        Class<?> value();
    }

    @ExampleAnnotation(OrderPaidMessage.class)
    private static final class InfrastructureExample extends Parent implements Runnable {
        private final StockMapper stock;

        InfrastructureExample(StockMapper stock, PaymentMapper payment) {
            this.stock = stock;
        }

        List<FulfillmentSummaryVO> method(OrderClient client) {
            return List.of();
        }

        @Override
        public void run() {
            java.math.BigDecimal.valueOf(1);
            java.util.Objects.requireNonNull("Lexample/JustAString;");
        }
    }

    private record GenericOnly(List<StockMapper> fields) {}
}
