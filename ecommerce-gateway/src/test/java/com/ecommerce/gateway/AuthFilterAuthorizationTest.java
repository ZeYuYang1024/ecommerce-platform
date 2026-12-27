package com.ecommerce.gateway;

import com.ecommerce.common.util.JwtUtils;
import com.ecommerce.gateway.filter.AuthFilter;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.cloud.gateway.filter.GatewayFilterChain;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.mock.http.server.reactive.MockServerHttpRequest;
import org.springframework.mock.web.server.MockServerWebExchange;
import org.springframework.web.server.ServerWebExchange;
import reactor.core.publisher.Mono;

import static org.assertj.core.api.Assertions.assertThat;

class AuthFilterAuthorizationTest {

    private final AuthFilter filter = new AuthFilter();

    @ParameterizedTest
    @ValueSource(strings = {"/api/v1/auth/login", "/api/v1/products", "/api/v1/orders"})
    void rejectsCheckoutCredentialsBeforeAnyForwarding(String path) {
        RecordingChain chain = new RecordingChain();
        var exchange = MockServerWebExchange.from(MockServerHttpRequest.get(path)
                .header("x-checkout-token", "forged"));
        filter.filter(exchange, chain).block();
        assertThat(chain.invoked).isFalse();
        assertThat(exchange.getResponse().getStatusCode()).isEqualTo(HttpStatus.FORBIDDEN);
    }

    @Test
    void merchantAdminShouldBeForbiddenFromKnowledgeAdminRoutes() {
        RecordingChain chain = new RecordingChain();
        MockServerWebExchange exchange = exchange("POST", "/api/v1/admin/knowledge/chat",
                adminToken(1L, "merchant", 100L, "knowledge"));

        filter.filter(exchange, chain).block();

        assertThat(exchange.getResponse().getStatusCode()).isEqualTo(HttpStatus.FORBIDDEN);
        assertThat(chain.invoked).isFalse();
    }

    @Test
    void merchantAdminShouldBeAllowedToReachMerchantRoutes() {
        RecordingChain chain = new RecordingChain();
        MockServerWebExchange exchange = exchange("GET", "/api/v1/admin/merchant/orders",
                adminToken(1L, "merchant", 100L, "orders"));

        filter.filter(exchange, chain).block();

        assertThat(chain.invoked).isTrue();
        assertThat(exchange.getResponse().getStatusCode()).isNull();
    }

    @Test
    void opsAdminShouldBeAllowedToReachKnowledgeAdminRoutes() {
        RecordingChain chain = new RecordingChain();
        MockServerWebExchange exchange = exchange("POST", "/api/v1/admin/knowledge/chat",
                adminToken(2L, "ops", null, "knowledge"));

        filter.filter(exchange, chain).block();

        assertThat(chain.invoked).isTrue();
        assertThat(exchange.getResponse().getStatusCode()).isNull();
    }

    @Test
    void opsAdminShouldBeForbiddenFromRbacRoutes() {
        RecordingChain chain = new RecordingChain();
        MockServerWebExchange exchange = exchange("PUT", "/api/v1/admin/users/1/roles",
                adminToken(2L, "ops", null, "roles"));

        filter.filter(exchange, chain).block();

        assertThat(exchange.getResponse().getStatusCode()).isEqualTo(HttpStatus.FORBIDDEN);
        assertThat(chain.invoked).isFalse();
    }

    @Test
    void adminWithoutAssignedPermissionShouldBeForbidden() {
        RecordingChain chain = new RecordingChain();
        MockServerWebExchange exchange = exchange("GET", "/api/v1/admin/orders",
                adminToken(4L, "super_admin", null));

        filter.filter(exchange, chain).block();

        assertThat(exchange.getResponse().getStatusCode()).isEqualTo(HttpStatus.FORBIDDEN);
        assertThat(chain.invoked).isFalse();
    }

    @Test
    void superAdminWithAssignedPermissionShouldBeAllowed() {
        RecordingChain chain = new RecordingChain();
        MockServerWebExchange exchange = exchange("GET", "/api/v1/admin/orders",
                adminToken(4L, "super_admin", null, "orders"));

        filter.filter(exchange, chain).block();

        assertThat(chain.invoked).isTrue();
    }

    @ParameterizedTest
    @CsvSource({
            "/api/v1/admin/logistics/templates,logistics",
            "/api/v1/admin/warehouse/list,warehouse",
            "/api/v1/admin/warehouses/list,warehouse",
            "/api/v1/admin/member/members,member",
            "/api/v1/admin/search/index,search",
            "/api/v1/admin/notification/templates,notification"
    })
    void superAdminCanReachMappedAdminRouteGroups(String path, String permission) {
        RecordingChain chain = new RecordingChain();
        MockServerWebExchange exchange = exchange("GET", path,
                adminToken(4L, "super_admin", null, permission));

        filter.filter(exchange, chain).block();

        assertThat(chain.invoked).isTrue();
    }

    @Test
    void merchantAdminShouldBeForbiddenFromPlatformCategoryRoutes() {
        RecordingChain chain = new RecordingChain();
        MockServerWebExchange exchange = exchange("GET", "/api/v1/admin/categories",
                adminToken(3L, "merchant", 2001L, "categories"));

        filter.filter(exchange, chain).block();

        assertThat(exchange.getResponse().getStatusCode()).isEqualTo(HttpStatus.FORBIDDEN);
        assertThat(chain.invoked).isFalse();
    }

    @Test
    void merchantAdminShouldBeAllowedToReachMerchantInventoryRoutes() {
        RecordingChain chain = new RecordingChain();
        MockServerWebExchange exchange = exchange("GET", "/api/v1/admin/merchant/inventory",
                adminToken(3L, "merchant", 2001L, "inventory"));

        filter.filter(exchange, chain).block();

        assertThat(chain.invoked).isTrue();
        assertThat(exchange.getResponse().getStatusCode()).isNull();
    }

    @Test
    void merchantAdminShouldBeAllowedToReachMerchantProductRoutes() {
        RecordingChain chain = new RecordingChain();
        MockServerWebExchange exchange = exchange("GET", "/api/v1/admin/merchant/products",
                adminToken(3L, "merchant", 2001L, "products"));

        filter.filter(exchange, chain).block();

        assertThat(chain.invoked).isTrue();
        assertThat(exchange.getResponse().getStatusCode()).isNull();
    }

    @Test
    void merchantAdminShouldBeAllowedToReachMerchantReviewRoutes() {
        RecordingChain chain = new RecordingChain();
        MockServerWebExchange exchange = exchange("GET", "/api/v1/admin/merchant/reviews",
                adminToken(3L, "merchant", 2001L, "reviews"));

        filter.filter(exchange, chain).block();

        assertThat(chain.invoked).isTrue();
        assertThat(exchange.getResponse().getStatusCode()).isNull();
    }

    @Test
    void merchantAdminShouldBeAllowedToReachMerchantCouponRoutes() {
        RecordingChain chain = new RecordingChain();
        MockServerWebExchange exchange = exchange("GET", "/api/v1/admin/merchant/coupons",
                adminToken(3L, "merchant", 2001L, "coupons"));

        filter.filter(exchange, chain).block();

        assertThat(chain.invoked).isTrue();
        assertThat(exchange.getResponse().getStatusCode()).isNull();
    }

    @Test
    void merchantAdminShouldBeAllowedToReachMerchantSeckillRoutes() {
        RecordingChain chain = new RecordingChain();
        MockServerWebExchange exchange = exchange("GET", "/api/v1/admin/merchant/seckill/sessions",
                adminToken(3L, "merchant", 2001L, "seckill"));

        filter.filter(exchange, chain).block();

        assertThat(chain.invoked).isTrue();
        assertThat(exchange.getResponse().getStatusCode()).isNull();
    }

    @Test
    void merchantAdminShouldBeAllowedToReachOwnMerchantDetailRoute() {
        RecordingChain chain = new RecordingChain();
        MockServerWebExchange exchange = exchange("GET", "/api/v1/admin/merchants/2001",
                adminToken(3L, "merchant", 2001L, "merchants"));

        filter.filter(exchange, chain).block();

        assertThat(chain.invoked).isTrue();
        assertThat(exchange.getResponse().getStatusCode()).isNull();
    }

    @Test
    void merchantAdminShouldBeForbiddenFromPlatformProductRoutes() {
        RecordingChain chain = new RecordingChain();
        MockServerWebExchange exchange = exchange("GET", "/api/v1/admin/products",
                adminToken(3L, "merchant", 2001L, "products"));

        filter.filter(exchange, chain).block();

        assertThat(exchange.getResponse().getStatusCode()).isEqualTo(HttpStatus.FORBIDDEN);
        assertThat(chain.invoked).isFalse();
    }

    @ParameterizedTest
    @ValueSource(strings = {"/api/v1/coupons", "/api/v1/coupons/available"})
    void guestsCanReadAvailableCouponsWithoutInjectingAnIdentity(String path) {
        RecordingChain chain = new RecordingChain();
        MockServerWebExchange exchange = MockServerWebExchange.from(
                MockServerHttpRequest.get(path).header("X-User-Id", "999"));

        filter.filter(exchange, chain).block();

        assertThat(chain.invoked).isTrue();
        assertThat(chain.headers.getFirst("X-User-Id")).isNull();
    }

    @ParameterizedTest
    @ValueSource(strings = {"/api/v1/coupons/mine", "/api/v1/coupons/mine/summaries",
            "/api/v1/coupons/available/extra"})
    void privateCouponRoutesRequireAuthentication(String path) {
        RecordingChain chain = new RecordingChain();
        MockServerWebExchange exchange = MockServerWebExchange.from(
                MockServerHttpRequest.get(path).header("X-User-Id", "999"));

        filter.filter(exchange, chain).block();

        assertThat(exchange.getResponse().getStatusCode()).isEqualTo(HttpStatus.UNAUTHORIZED);
        assertThat(chain.invoked).isFalse();
    }

    @ParameterizedTest
    @ValueSource(strings = {"/api/v1/coupons", "/api/v1/coupons/mine", "/api/v1/coupons/mine/summaries"})
    void authenticatedCouponReadsUseOnlyTheJwtIdentity(String path) {
        RecordingChain chain = new RecordingChain();
        MockServerWebExchange exchange = MockServerWebExchange.from(MockServerHttpRequest.get(path)
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + JwtUtils.generate(42L, "customer", "user", "user", null))
                .header("X-User-Id", "999", "1000")
                .header("X-Merchant-Id", "999"));

        filter.filter(exchange, chain).block();

        assertThat(chain.invoked).isTrue();
        assertThat(chain.headers.get("X-User-Id")).containsExactly("42");
        assertThat(chain.headers.getFirst("X-Merchant-Id")).isNull();
    }

    @ParameterizedTest
    @CsvSource({
        "GET,/api/v1/admin/orders/outbox",
        "GET,/api/v1/admin/orders/outbox/summary",
        "POST,/api/v1/admin/orders/outbox/retry",
        "POST,/api/v1/admin/orders/outbox/retry-batch"
    })
    void orderOutboxRoutesRequirePlatformOrderPermission(String method, String path) {
        for (String role : java.util.List.of("super_admin", "platform_admin")) {
            var authorized = exchange(method, path, adminToken(1L, role, null, "orders"));
            var chain = new RecordingChain();
            filter.filter(authorized, chain).block();
            assertThat(chain.invoked).isTrue();
            assertThat(authorized.getResponse().getStatusCode()).isNull();
        }

        assertOutboxForbidden(method, path, adminToken(2L, "platform_admin", null));
        assertOutboxForbidden(method, path, adminToken(3L, "merchant", 100L, "orders"));
        assertOutboxForbidden(method, path, adminToken(4L, "ops", null, "orders"));
        assertOutboxForbidden(method, path,
                JwtUtils.generateWithPermissions(5L, "buyer", "user", "user", null, java.util.List.of("orders")));

        var guest = MockServerWebExchange.from(MockServerHttpRequest.method(HttpMethod.valueOf(method), path));
        var guestChain = new RecordingChain();
        filter.filter(guest, guestChain).block();
        assertThat(guest.getResponse().getStatusCode()).isEqualTo(HttpStatus.UNAUTHORIZED);
        assertThat(guestChain.invoked).isFalse();
    }

    private void assertOutboxForbidden(String method, String path, String token) {
        var exchange = exchange(method, path, token);
        var chain = new RecordingChain();
        filter.filter(exchange, chain).block();
        assertThat(exchange.getResponse().getStatusCode()).isEqualTo(HttpStatus.FORBIDDEN);
        assertThat(chain.invoked).isFalse();
    }

    private MockServerWebExchange exchange(String method, String path, String token) {
        MockServerHttpRequest request = MockServerHttpRequest.method(HttpMethod.valueOf(method), path)
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + token)
                .build();
        return MockServerWebExchange.from(request);
    }

    private String adminToken(Long userId, String type, Long merchantId, String... permissions) {
        return JwtUtils.generateWithPermissions(userId, type, "admin", type, merchantId,
                java.util.List.of(permissions));
    }

    private static final class RecordingChain implements GatewayFilterChain {
        private boolean invoked;
        private HttpHeaders headers;

        @Override
        public Mono<Void> filter(ServerWebExchange exchange) {
            this.invoked = true;
            this.headers = exchange.getRequest().getHeaders();
            return Mono.empty();
        }
    }
}
