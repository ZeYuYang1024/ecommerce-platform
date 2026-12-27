package com.ecommerce.gateway;

import org.junit.jupiter.api.Test;
import org.springframework.boot.env.YamlPropertySourceLoader;
import org.springframework.core.env.EnumerablePropertySource;
import org.springframework.core.io.ClassPathResource;
import org.springframework.http.server.PathContainer;
import org.springframework.web.util.pattern.PathPattern;
import org.springframework.web.util.pattern.PathPatternParser;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

class GatewayRouteConfigTest {

    @Test
    void applicationYamlShouldIncludeMerchantAdminRoutes() throws IOException {
        String yaml = new String(
                new ClassPathResource("application.yml").getInputStream().readAllBytes(),
                StandardCharsets.UTF_8
        );

        assertThat(yaml)
                .contains("/api/v1/admin/inventory/**")
                .contains("/api/v1/admin/merchant/inventory/**")
                .contains("/api/v1/admin/merchant/products/**")
                .contains("/api/v1/admin/merchant/brands/**")
                .contains("/api/v1/admin/merchant/reviews/**")
                .contains("/api/v1/admin/merchant/coupons/**")
                .contains("/api/v1/admin/merchant/seckill/**")
                .contains("/api/v1/admin/merchant/payment/**")
                .contains("/api/v1/admin/merchant/reconciliation/**")
                .contains("/api/v1/admin/merchant/settlement/**")
                .contains("/api/v1/admin/merchant/knowledge/**");
    }

    @Test
    void applicationYamlShouldNotExposeInternalServiceRoutes() throws IOException {
        String yaml = new String(
                new ClassPathResource("application.yml").getInputStream().readAllBytes(),
                StandardCharsets.UTF_8
        );

        assertThat(yaml)
                .doesNotContain("/api/v1/internal/inventory/**")
                .doesNotContain("/api/v1/internal/orders/**")
                .doesNotContain("/api/v1/internal/spu-ids");
    }

    @Test
    void orderPublicAndAdminPathsResolveWhileInternalProjectionsAreUnroutable() throws IOException {
        var sources = new YamlPropertySourceLoader().load("gateway", new ClassPathResource("application.yml"));
        var parser = new PathPatternParser();
        var matcherGroups = sources.stream()
                .filter(EnumerablePropertySource.class::isInstance)
                .map(source -> (EnumerablePropertySource<?>) source)
                .flatMap(source -> Arrays.stream(source.getPropertyNames())
                        .filter(key -> key.contains(".routes[") && key.contains(".predicates["))
                        .filter(key -> String.valueOf(source.getProperty(key)).startsWith("Path="))
                        .map(key -> {
                            String route = key.substring(0, key.indexOf(".predicates["));
                            String uri = String.valueOf(source.getProperty(route + ".uri"));
                            List<PathPattern> paths = Arrays.stream(String.valueOf(source.getProperty(key))
                                            .substring("Path=".length()).split(","))
                                    .map(parser::parse).toList();
                            return new RoutePaths(uri, paths);
                        }))
                .toList();
        assertThat(matcherGroups).isNotEmpty();
        for (String path : List.of("/api/v1/orders", "/api/v1/orders/42", "/api/v1/orders/summaries",
                "/api/v1/orders/no/ORDER-1", "/api/v1/orders/no/ORDER-1/logistics", "/api/v1/admin/orders",
                "/api/v1/admin/merchant/orders", "/api/v1/admin/orders/recon")) {
            assertThat(matcherGroups.stream().filter(group -> group.matches(path)).map(RoutePaths::uri).toList())
                    .as(path).containsExactly("lb://ecommerce-order");
        }
        for (String path : List.of("/internal/checkout/v2/branches/k/prepare", "/internal/checkout/v2/branches/k/abort",
                "/internal/checkout/v2/branches/k", "/internal/checkout/v2/coupons/quote",
                "/internal/checkout/v2/sources/C1", "/internal/checkout/v2/outcomes/C1",
                "/internal/checkout/v2/refunds", "/api/v1/internal/checkout/v2/refunds",
                "/api/v1/internal/orders/no/ORDER-1",
                "/api/v1/internal/orders/no/ORDER-1/member", "/api/v1/internal/orders/42/shipping-snapshot",
                "/api/v1/internal/orders/42/review-eligible", "/api/v1/internal/orders/merchant/order-nos",
                "/api/v1/internal/orders/merchant/owns-entire-order", "/api/v1/internal/orders/reconciliation")) {
            assertThat(matcherGroups).as(path).noneMatch(group -> group.matches(path));
        }
    }

    private record RoutePaths(String uri, List<PathPattern> paths) {
        boolean matches(String value) {
            PathContainer path = PathContainer.parsePath(value);
            return paths.stream().anyMatch(pattern -> pattern.matches(path));
        }
    }
}
