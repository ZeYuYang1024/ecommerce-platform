package com.ecommerce.order.client;

import com.ecommerce.common.config.JacksonConfig;
import com.ecommerce.common.result.Result;
import com.ecommerce.order.client.dto.TrackingVO;
import feign.Feign;
import feign.Request;
import feign.Response;
import org.junit.jupiter.api.Test;
import org.springframework.cloud.openfeign.support.SpringMvcContract;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDateTime;
import java.util.ArrayList;

import static org.assertj.core.api.Assertions.assertThat;

class TrackingConsumerTest {

    @Test
    void decodesOrderedTracksWithAndWithoutUnknownFields() throws Exception {
        var method = LogisticsClient.class.getMethod("getTrackingByShippingId", Long.class);
        assertThat(method.getAnnotation(GetMapping.class).value())
                .containsExactly("/api/v1/internal/logistics/tracking/shipping/{shippingId}");
        var variable = method.getParameters()[0].getAnnotation(PathVariable.class);
        assertThat(variable.value()).isEqualTo("shippingId");
        assertThat(variable.required()).isTrue();

        var sample = Path.of(System.getProperty("basedir", "."), "..", "ecommerce-logistics",
                "src/test/resources/contracts/tracking-v1.json");
        try (var context = new AnnotationConfigApplicationContext(JacksonConfig.class)) {
            var mapper = context.getBean(JsonMapper.class);
            var type = mapper.constructType(method.getGenericReturnType());
            var bytes = Files.readAllBytes(sample);
            assertTracking(mapper.readValue(bytes, type));

            var extended = mapper.readTree(bytes);
            ((ObjectNode) extended.required("data")).put("providerPhone", "12345");
            ((ObjectNode) extended.at("/data/tracks/0")).put("stationCode", "SH01");
            var extendedBytes = mapper.writeValueAsBytes(extended);
            assertTracking(mapper.readValue(extendedBytes, type));

            assertTrackingViaFeign(mapper, bytes);
            assertTrackingViaFeign(mapper, extendedBytes);
        }
    }

    private static void assertTrackingViaFeign(JsonMapper mapper, byte[] json) {
        var requests = new ArrayList<Request>();
        var client = Feign.builder()
                .contract(new SpringMvcContract())
                .client((request, options) -> {
                    requests.add(request);
                    return Response.builder().request(request).status(200).reason("OK").body(json).build();
                })
                .decoder((response, type) -> mapper.readValue(
                        response.body().asInputStream(), mapper.constructType(type)))
                .target(LogisticsClient.class, "http://ecommerce-logistics");

        var result = client.getTrackingByShippingId(9007199254740995L);

        assertThat(requests).hasSize(1);
        var request = requests.getFirst();
        assertThat(request.httpMethod()).isEqualTo(Request.HttpMethod.GET);
        assertThat(request.url()).isEqualTo(
                "http://ecommerce-logistics/api/v1/internal/logistics/tracking/shipping/9007199254740995");
        assertThat(request.body()).isNull();
        assertTracking(result);
    }

    private static void assertTracking(Result<TrackingVO> result) {
        assertThat(result.getCode()).isEqualTo(200);
        assertThat(result.getMessage()).isEqualTo("success");
        var data = result.getData();
        assertThat(data.getShippingNo()).isEqualTo("SHIP-08");
        assertThat(data.getProviderName()).isEqualTo("顺丰速运");
        assertThat(data.getProviderCode()).isEqualTo("SF");
        assertThat(data.getTrackingNo()).isEqualTo("SF080001");
        assertThat(data.getShippingStatus()).isEqualTo(2);
        assertThat(data.getShippingStatusText()).isEqualTo("运输中");
        assertThat(data.getTracks()).hasSize(2);
        var latest = data.getTracks().get(0);
        assertThat(latest.getTime()).isEqualTo(LocalDateTime.of(2026, 6, 8, 14, 23, 45));
        assertThat(latest.getDesc()).isEqualTo("已到达上海分拨中心");
        assertThat(latest.getLocation()).isEqualTo("上海");
        assertThat(latest.getEventType()).isEqualTo("ARRIVED");
        var first = data.getTracks().get(1);
        assertThat(first.getTime()).isEqualTo(LocalDateTime.of(2026, 6, 8, 8, 12, 34));
        assertThat(first.getDesc()).isEqualTo("已揽收");
        assertThat(first.getLocation()).isNull();
        assertThat(first.getEventType()).isEqualTo("PICKED_UP");
    }
}
