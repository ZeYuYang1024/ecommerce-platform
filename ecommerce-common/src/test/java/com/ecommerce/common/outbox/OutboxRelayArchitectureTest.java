package com.ecommerce.common.outbox;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

import java.io.PrintWriter;
import java.io.StringWriter;
import java.nio.file.Path;
import java.util.List;
import java.util.spi.ToolProvider;

class OutboxRelayArchitectureTest {

    @Test
    void commonClasspathDoesNotCarryAnyRocketMqSdk() {
        var loader = DefaultOutboxRelay.class.getClassLoader();
        assertThat(loader.getResource("org/apache/rocketmq/client/producer/SendResult.class"))
                .isNull();
        assertThat(loader.getResource("org/apache/rocketmq/spring/core/RocketMQTemplate.class"))
                .isNull();
    }

    @Test
    void coreBytecodeOnlyRefersToCommonTypesAndNoFrameworkTypes() throws Exception {
        var classes =
                Path.of(
                        DefaultOutboxRelay.class
                                .getProtectionDomain()
                                .getCodeSource()
                                .getLocation()
                                .toURI());
        var jdeps = ToolProvider.findFirst("jdeps").orElseThrow();
        var output = new StringWriter();
        var log = new PrintWriter(output);
        for (Class<?> type :
                List.of(
                        DefaultOutboxRelay.class,
                        OutboxInterruption.class,
                        OutboxTransport.class,
                        OutboxPayloadReader.class,
                        TopicRegistry.class,
                        RelayRunResult.class)) {
            var classFile = classes.resolve(type.getName().replace('.', '/') + ".class");
            assertThat(jdeps.run(log, log, "-verbose:class", "-filter:none", classFile.toString()))
                    .as(output.toString())
                    .isZero();
        }
        assertThat(output.toString())
                .contains("com.ecommerce.common.outbox.OutboxService", "java.lang.Object")
                .doesNotContain(
                        "org.springframework.",
                        "org.apache.rocketmq.",
                        "org.apache.ibatis.",
                        "com.baomidou.",
                        "org.apache.kafka.");
        assertThat(
                        output.toString()
                                .lines()
                                .filter(
                                        line ->
                                                line.contains(" -> com.ecommerce.")
                                                        && !line.contains(
                                                                " -> com.ecommerce.common.")))
                .isEmpty();
    }
}
