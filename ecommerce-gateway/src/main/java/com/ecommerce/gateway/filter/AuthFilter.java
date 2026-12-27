package com.ecommerce.gateway.filter;

import com.ecommerce.common.util.JwtUtils;
import io.jsonwebtoken.Claims;
import io.jsonwebtoken.ExpiredJwtException;
import org.springframework.cloud.gateway.filter.GatewayFilterChain;
import org.springframework.cloud.gateway.filter.GlobalFilter;
import org.springframework.core.Ordered;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;
import org.springframework.web.server.ServerWebExchange;
import reactor.core.publisher.Mono;

import java.util.Arrays;
import java.util.List;
import java.util.Set;

@Component
public class AuthFilter implements GlobalFilter, Ordered {

    private static final List<String> AUTH_WHITELIST = Arrays.asList(
            "/api/v1/auth/login",
            "/api/v1/auth/register",
            "/api/v1/auth/admin/login",
            "/api/v1/merchants/register"
    );

    private static final List<String> PUBLIC_GET_PREFIXES = Arrays.asList(
            "/api/v1/products",
            "/api/v1/categories",
            "/api/v1/reviews",
            "/api/v1/files",
            "/api/v1/search"
    );

    private static final String COUPONS_PATH = "/api/v1/coupons";
    private static final String USER_ID_HEADER = "X-User-Id";
    private static final String USER_TYPE_HEADER = "X-User-Type";
    private static final String MERCHANT_ID_HEADER = "X-Merchant-Id";
    private static final Set<String> WRITE_METHODS = Set.of("POST", "PUT", "DELETE", "PATCH");

    @Override
    public Mono<Void> filter(ServerWebExchange exchange, GatewayFilterChain chain) {
        String path = exchange.getRequest().getURI().getPath();
        // Reject service credentials even on anonymous routes, before forwarding any headers.
        if (exchange.getRequest().getHeaders().containsHeader(com.ecommerce.common.checkout.CheckoutV2.TOKEN)
                || path.contains("/internal/checkout/")) {
            exchange.getResponse().setStatusCode(HttpStatus.FORBIDDEN);
            return exchange.getResponse().setComplete();
        }
        String method = exchange.getRequest().getMethod().name();

        if (AUTH_WHITELIST.stream().anyMatch(path::startsWith)) {
            return chain.filter(exchange);
        }

        boolean isAdminPath = path.startsWith("/api/v1/admin");
        String authHeader = exchange.getRequest().getHeaders().getFirst(HttpHeaders.AUTHORIZATION);
        if (!isAdminPath && "GET".equalsIgnoreCase(method)) {
            // The legacy list uses the authenticated identity when the caller supplies a token.
            if ((COUPONS_PATH + "/available").equals(path) || (COUPONS_PATH.equals(path) && authHeader == null)
                    || "/api/v1/recommendations/popular".equals(path)) {
                ServerWebExchange anonymous = exchange.mutate()
                        .request(request -> request.headers(this::removeIdentityHeaders))
                        .build();
                return chain.filter(anonymous);
            }
            for (String prefix : PUBLIC_GET_PREFIXES) {
                if (path.startsWith(prefix)) {
                    return chain.filter(exchange);
                }
            }
        }

        if (authHeader == null || !authHeader.startsWith("Bearer ")) {
            exchange.getResponse().setStatusCode(HttpStatus.UNAUTHORIZED);
            return exchange.getResponse().setComplete();
        }

        try {
            String token = authHeader.substring(7);
            Claims claims = JwtUtils.parse(token);
            Long userId = Long.valueOf(claims.getSubject());
            String userType = claims.get("type", String.class);
            Object merchantIdClaim = claims.get("merchantId");
            Long merchantId = merchantIdClaim instanceof Number number ? number.longValue() : null;

            exchange = exchange.mutate()
                    .request(request -> request.headers(headers -> {
                        removeIdentityHeaders(headers);
                        headers.set(USER_ID_HEADER, String.valueOf(userId));
                        headers.set(USER_TYPE_HEADER, userType != null ? userType : "user");
                        if (merchantId != null) {
                            headers.set(MERCHANT_ID_HEADER, String.valueOf(merchantId));
                        }
                    }))
                    .build();

            if (isAdminPath && !"admin".equals(claims.get("role"))) {
                exchange.getResponse().setStatusCode(HttpStatus.FORBIDDEN);
                return exchange.getResponse().setComplete();
            }
            if (isAdminPath && !isAllowedAdminRoute(userType, method, path)) {
                exchange.getResponse().setStatusCode(HttpStatus.FORBIDDEN);
                return exchange.getResponse().setComplete();
            }
            if (isAdminPath && !hasAdminPermission(claims, path)) {
                exchange.getResponse().setStatusCode(HttpStatus.FORBIDDEN);
                return exchange.getResponse().setComplete();
            }
        } catch (ExpiredJwtException e) {
            exchange.getResponse().setStatusCode(HttpStatus.UNAUTHORIZED);
            return exchange.getResponse().setComplete();
        } catch (Exception e) {
            exchange.getResponse().setStatusCode(HttpStatus.UNAUTHORIZED);
            return exchange.getResponse().setComplete();
        }

        return chain.filter(exchange);
    }

    @Override
    public int getOrder() {
        return -100;
    }

    private void removeIdentityHeaders(HttpHeaders headers) {
        headers.remove(USER_ID_HEADER);
        headers.remove(USER_TYPE_HEADER);
        headers.remove(MERCHANT_ID_HEADER);
    }

    private boolean isAllowedAdminRoute(String userType, String method, String path) {
        if (userType == null || "super_admin".equals(userType) || "platform_admin".equals(userType)) {
            return true;
        }
        if ("merchant".equals(userType)) {
            return path.startsWith("/api/v1/admin/merchant/")
                    || (path.matches("^/api/v1/admin/merchants/[^/]+$") && isMerchantSelfServiceMethod(method));
        }
        if ("ops".equals(userType)) {
            return path.startsWith("/api/v1/admin/dashboard")
                    || path.startsWith("/api/v1/admin/knowledge")
                    || path.startsWith("/api/v1/admin/payment")
                    || path.startsWith("/api/v1/admin/reconciliation")
                    || path.startsWith("/api/v1/admin/settlements")
                    || path.startsWith("/api/v1/admin/brands")
                    || (path.equals("/api/v1/admin/orders") && !WRITE_METHODS.contains(method.toUpperCase()))
                    || path.startsWith("/api/v1/admin/orders/recon");
        }
        return false;
    }

    private boolean isMerchantSelfServiceMethod(String method) {
        return "GET".equalsIgnoreCase(method) || "PUT".equalsIgnoreCase(method);
    }

    private boolean hasAdminPermission(Claims claims, String path) {
        String requiredPermission = requiredPermission(path);
        if (requiredPermission == null) {
            return false;
        }
        Object permissionsClaim = claims.get("permissions");
        if (!(permissionsClaim instanceof List<?> permissions)) {
            return false;
        }
        return permissions.contains(requiredPermission);
    }

    private String requiredPermission(String path) {
        if (path.startsWith("/api/v1/admin/dashboard")) return "dashboard";
        if (path.startsWith("/api/v1/admin/merchants") || path.equals("/api/v1/admin/merchant-account")) {
            return "merchants";
        }
        if (path.startsWith("/api/v1/admin/products") || path.startsWith("/api/v1/admin/merchant/products")) {
            return "products";
        }
        if (path.startsWith("/api/v1/admin/categories")) return "categories";
        if (path.startsWith("/api/v1/admin/brands") || path.startsWith("/api/v1/admin/merchant/brands")) {
            return "brands";
        }
        if (path.startsWith("/api/v1/admin/reviews") || path.startsWith("/api/v1/admin/merchant/reviews")) {
            return "reviews";
        }
        if (path.startsWith("/api/v1/admin/inventory") || path.startsWith("/api/v1/admin/merchant/inventory")) {
            return "inventory";
        }
        if (path.startsWith("/api/v1/admin/orders") || path.startsWith("/api/v1/admin/merchant/orders")) {
            return "orders";
        }
        if (path.startsWith("/api/v1/admin/payment") || path.startsWith("/api/v1/admin/merchant/payment")) {
            return "payments";
        }
        if (path.startsWith("/api/v1/admin/reconciliation")
                || path.startsWith("/api/v1/admin/merchant/reconciliation")) return "reconciliation";
        if (path.startsWith("/api/v1/admin/settlements")
                || path.startsWith("/api/v1/admin/merchant/settlement")) return "settlement";
        if (path.startsWith("/api/v1/admin/users/")) return "roles";
        if (path.equals("/api/v1/admin/users")) return "users";
        if (path.startsWith("/api/v1/admin/admin-users") || path.startsWith("/api/v1/admin/roles")) {
            return "roles";
        }
        if (path.startsWith("/api/v1/admin/permissions")) return "permissions";
        if (path.startsWith("/api/v1/admin/knowledge")
                || path.startsWith("/api/v1/admin/merchant/knowledge")) return "knowledge";
        if (path.startsWith("/api/v1/admin/coupons")
                || path.startsWith("/api/v1/admin/merchant/coupons")) return "coupons";
        if (path.startsWith("/api/v1/admin/seckill")
                || path.startsWith("/api/v1/admin/merchant/seckill")) return "seckill";
        if (path.startsWith("/api/v1/admin/logistics")) return "logistics";
        if (path.startsWith("/api/v1/admin/warehouse")) return "warehouse";
        if (path.startsWith("/api/v1/admin/member")) return "member";
        if (path.startsWith("/api/v1/admin/search")) return "search";
        if (path.startsWith("/api/v1/admin/notification")) return "notification";
        return null;
    }
}
