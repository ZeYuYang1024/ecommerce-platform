package com.ecommerce.order.client;

import com.ecommerce.common.config.JacksonConfig;
import com.ecommerce.common.result.Result;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PutMapping;
import tools.jackson.databind.json.JsonMapper;

import java.nio.file.Files;
import java.nio.file.Path;

import static org.assertj.core.api.Assertions.assertThat;

class CancelUnshippedConsumerTest {

    @Test
    void requiresShippingIdOnInternalPut() throws Exception {
        var method = WarehouseShipmentClient.class.getMethod("cancelUnshipped", Long.class);
        assertThat(method.getAnnotation(PutMapping.class).value())
                .containsExactly("/api/v1/internal/warehouse/outbounds/shipping/{shippingId}/cancel-unshipped");
        var variable = method.getParameters()[0].getAnnotation(PathVariable.class);
        assertThat(variable.value()).isEqualTo("shippingId");
        assertThat(variable.required()).isTrue();
    }

    @ParameterizedTest
    @CsvSource({"releasable,true", "retained,false"})
    void decodesWarehouseDecision(String scenario, boolean expected) throws Exception {
        var sample = Path.of(System.getProperty("basedir", "."), "..", "ecommerce-warehouse",
                "src/test/resources/contracts/cancel-unshipped-v1.json");
        var method = WarehouseShipmentClient.class.getMethod("cancelUnshipped", Long.class);
        try (var context = new AnnotationConfigApplicationContext(JacksonConfig.class)) {
            var mapper = context.getBean(JsonMapper.class);
            var type = mapper.constructType(method.getGenericReturnType());
            assertThat(type.getRawClass()).isEqualTo(Result.class);
            assertThat(type.containedType(0).getRawClass()).isEqualTo(Boolean.class);
            var envelope = mapper.readTree(Files.readAllBytes(sample)).required(scenario);
            Result<Boolean> response = mapper.readerFor(type).readValue(envelope);
            assertThat(response.getCode()).isEqualTo(200);
            assertThat(response.getData()).isEqualTo(expected);
        }
    }
}
