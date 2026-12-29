package com.ecommerce.order.client;

import com.ecommerce.common.config.JacksonConfig;
import com.ecommerce.order.client.dto.MemberPointsReservationReleaseRequest;
import com.ecommerce.common.result.Result;
import feign.Feign;
import feign.Request;
import feign.Response;
import org.junit.jupiter.api.Test;
import org.springframework.cloud.openfeign.support.FeignHttpMessageConverters;
import org.springframework.cloud.openfeign.support.HttpMessageConverterCustomizer;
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
import java.util.ArrayList;

import static org.assertj.core.api.Assertions.assertThat;

class PointsReleaseConsumerTest {
    @Test
    void sendsReleaseAfterOrderCreationFailure() throws IOException {
        var sample = Path.of("../ecommerce-member/src/test/resources/contracts/points-release-v1.json");
        try (var context = new AnnotationConfigApplicationContext()) {
            context.register(JacksonConfig.class, FeignHttpMessageConverters.class);
            context.registerBean(HttpMessageConverterCustomizer.class, () -> converters ->
                    converters.addFirst(new JacksonJsonHttpMessageConverter(context.getBean(JsonMapper.class))));
            context.refresh();

            var mapper = context.getBean(JsonMapper.class);
            var requests = new ArrayList<Request>();
            var client = Feign.builder()
                    .contract(new SpringMvcContract())
                    .encoder(new SpringEncoder(context.getBeanProvider(FeignHttpMessageConverters.class)))
                    .client((request, options) -> {
                        requests.add(request);
                        return Response.builder().request(request).status(200).reason("OK").build();
                    })
                    .decoder((response, type) -> Result.ok())
                    .target(MemberClient.class, "http://ecommerce-member");

            var reservationNo = "PR1901234567890123456";
            client.releasePoints(reservationNo, new MemberPointsReservationReleaseRequest(
                    reservationNo, "ORDER_CREATE_FAILED", "release:20261229123000123456:ORDER_CREATE_FAILED"));

            assertThat(requests).hasSize(1);
            var request = requests.getFirst();
            assertThat(request.httpMethod()).isEqualTo(Request.HttpMethod.POST);
            assertThat(request.url()).isEqualTo(
                    "http://ecommerce-member/api/v1/internal/member/points/reservations/PR1901234567890123456/release");
            assertThat(mapper.readTree(request.body())).isEqualTo(mapper.readTree(Files.readAllBytes(sample)));
            assertThat(request.headers().get(HttpHeaders.CONTENT_TYPE)).singleElement().satisfies(value ->
                    assertThat(MediaType.APPLICATION_JSON.includes(MediaType.parseMediaType(value)))
                            .as("Expected application/json Content-Type, got %s", value).isTrue());
        }
    }
}
