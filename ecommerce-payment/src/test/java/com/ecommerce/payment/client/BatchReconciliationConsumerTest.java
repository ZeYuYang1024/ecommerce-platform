package com.ecommerce.payment.client;

import com.ecommerce.common.config.JacksonConfig;
import com.ecommerce.common.dto.ReconOrderVO;
import com.ecommerce.common.result.Result;
import feign.Client;
import feign.Feign;
import feign.Request;
import feign.Response;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.cloud.openfeign.support.FeignHttpMessageConverters;
import org.springframework.cloud.openfeign.support.HttpMessageConverterCustomizer;
import org.springframework.cloud.openfeign.support.SpringDecoder;
import org.springframework.cloud.openfeign.support.SpringEncoder;
import org.springframework.cloud.openfeign.support.SpringMvcContract;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.converter.json.JacksonJsonHttpMessageConverter;
import tools.jackson.databind.json.JsonMapper;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

class BatchReconciliationConsumerTest {
    private static final Path CONTRACTS = Path.of("../ecommerce-order/src/test/resources/contracts");
    private final AnnotationConfigApplicationContext context = new AnnotationConfigApplicationContext();
    private JsonMapper mapper;

    @BeforeEach
    void setUp() {
        context.register(JacksonConfig.class, FeignHttpMessageConverters.class);
        context.registerBean(HttpMessageConverterCustomizer.class, () -> converters ->
                converters.addFirst(new JacksonJsonHttpMessageConverter(context.getBean(JsonMapper.class))));
        context.refresh();
        mapper = context.getBean(JsonMapper.class);
    }

    @AfterEach
    void tearDown() {
        context.close();
    }

    @ParameterizedTest
    @ValueSource(strings = {"mixed", "empty"})
    void reconcilesByOrderNumbers(String scenario) throws IOException {
        var contract = mapper.readTree(Files.readAllBytes(CONTRACTS.resolve("batch-reconciliation-v1.json")));
        assertThat(contract.required("method").stringValue()).isEqualTo("POST");
        assertThat(contract.required("path").stringValue()).isEqualTo("/api/v1/internal/orders/reconciliation");
        var example = contract.required(scenario);
        boolean mixed = scenario.equals("mixed");
        var numbers = mixed ? List.of("00123", "9007199254740993") : List.of("00123");
        var body = example.required("response");
        assertThat(body.required("code")).isEqualTo(mapper.getNodeFactory().numberNode(200));
        var data = body.required("data");
        assertThat(data.isArray()).isTrue();
        assertThat(data.size()).isEqualTo(mixed ? 1 : 0);
        if (mixed) {
            var row = data.required(0);
            assertThat(row.required("orderNo").isString()).isTrue();
            assertThat(row.required("amount").isFloatingPointNumber()).isTrue();
            assertThat(row.required("status").isIntegralNumber()).isTrue();
            assertThat(row.required("updatedAt").stringValue()).isEqualTo("2026-03-04 15:06:07");
        }

        var client = orderClient((request, options) -> {
            assertThat(request.httpMethod()).isEqualTo(Request.HttpMethod.POST);
            assertThat(request.url()).isEqualTo("http://order" + contract.required("path").stringValue());
            var contentTypes = request.headers().entrySet().stream()
                    .filter(entry -> HttpHeaders.CONTENT_TYPE.equalsIgnoreCase(entry.getKey()))
                    .flatMap(entry -> entry.getValue().stream()).toList();
            assertThat(contentTypes).singleElement().satisfies(value ->
                    assertThat(MediaType.APPLICATION_JSON.equalsTypeAndSubtype(MediaType.parseMediaType(value))).isTrue());
            var encoded = mapper.readTree(request.body());
            assertThat(encoded).isEqualTo(example.required("request"));
            assertThat(encoded).isEqualTo(mapper.valueToTree(numbers));
            return response(request, mapper.writeValueAsBytes(body));
        });

        Result<List<ReconOrderVO>> result = client.getOrdersByNumberForRecon(numbers);
        assertThat(result.getCode()).isEqualTo(200);
        assertThat(result.getMessage()).isEqualTo("success");
        if (mixed) {
            assertThat(result.getData()).singleElement().satisfies(row -> {
                assertThat(row.getOrderNo()).isEqualTo("9007199254740993");
                assertThat(row.getAmount()).isEqualByComparingTo("123.45");
                assertThat(row.getStatus()).isEqualTo(2);
                assertThat(row.getUpdatedAt()).isEqualTo(LocalDateTime.of(2026, 3, 4, 15, 6, 7));
            });
        } else {
            assertThat(result.getData()).isEmpty();
        }
    }

    private OrderClient orderClient(Client transport) {
        var converters = context.getBeanProvider(FeignHttpMessageConverters.class);
        return Feign.builder().contract(new SpringMvcContract())
                .encoder(new SpringEncoder(converters))
                .decoder(new SpringDecoder(converters))
                .client(transport).target(OrderClient.class, "http://order");
    }

    private static Response response(Request request, byte[] body) {
        return Response.builder().request(request).status(200)
                .headers(Map.of(HttpHeaders.CONTENT_TYPE, List.of(MediaType.APPLICATION_JSON_VALUE)))
                .body(body).build();
    }
}
