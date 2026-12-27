package com.ecommerce.order.checkout;

import static com.ecommerce.common.checkout.CheckoutV2.*;

import com.ecommerce.common.checkout.CheckoutV2.*;
import com.ecommerce.common.result.Result;
import com.ecommerce.order.dto.request.CreateOrderRequest;
import com.ecommerce.order.settlement.ActiveCheckout;
import com.zaxxer.hikari.*;

import jakarta.annotation.PreDestroy;
import jakarta.validation.Valid;
import jakarta.validation.constraints.*;

import lombok.RequiredArgsConstructor;

import org.springframework.core.env.Environment;
import org.springframework.http.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.web.bind.annotation.*;

import java.util.*;
import java.util.concurrent.*;

@RestController
@ActiveCheckout
@RequiredArgsConstructor
class CheckoutApi {
    static final String PATH = "/api/v1/orders/checkout-attempts";
    private final RoutedCheckout checkout;

    record Issue(
            @NotNull @Pattern(regexp = "[A-Za-z0-9_-]{1,128}") String issueNonce,
            @Valid @NotNull CreateOrderRequest request) {}

    @PostMapping(PATH)
    Result<RoutedCheckout.Attempt> issue(
            @RequestHeader("X-User-Id") long buyer, @Valid @RequestBody Issue issue) {
        return Result.ok(checkout.issue(buyer, issue.issueNonce(), issue.request()));
    }

    @GetMapping(PATH + "/{key}")
    Result<RoutedCheckout.Attempt> get(
            @RequestHeader("X-User-Id") long buyer, @PathVariable String key) {
        return Result.ok(checkout.attempt(buyer, key, false));
    }

    @PostMapping(PATH + "/{key}/close")
    Result<RoutedCheckout.Attempt> close(
            @RequestHeader("X-User-Id") long buyer, @PathVariable String key) {
        return Result.ok(checkout.attempt(buyer, key, true));
    }
}

@RestController
@ActiveCheckout
class CheckoutInternal {
    private final Environment env;
    private final CheckoutDriver driver;
    private final HikariDataSource pool = new HikariDataSource();
    private final JdbcTemplate reads = new JdbcTemplate(pool);
    private final ExecutorService executor =
            new ThreadPoolExecutor(4, 4, 0, TimeUnit.SECONDS, new ArrayBlockingQueue<>(8));

    CheckoutInternal(Environment env, CheckoutDriver driver) {
        this.env = env;
        this.driver = driver;
        pool.setJdbcUrl(env.getRequiredProperty("spring.datasource.url"));
        pool.setUsername(env.getRequiredProperty("spring.datasource.username"));
        pool.setPassword(env.getRequiredProperty("spring.datasource.password"));
        pool.setMaximumPoolSize(4);
        pool.setConnectionTimeout(500);
        pool.setReadOnly(true);
        reads.setQueryTimeout(1);
    }

    @PreDestroy
    void close() {
        executor.shutdownNow();
        pool.close();
    }

    private boolean allowed(HttpHeaders headers, String op, String... callers) {
        List<String> values = headers.get(TOKEN);
        return values != null
                && values.size() == 1
                && Arrays.stream(callers)
                        .anyMatch(
                                c ->
                                        authorized(
                                                env.getProperty(
                                                        "checkout.v2.tokens." + c + "-order-" + op),
                                                values.getFirst()));
    }

    @GetMapping(SOURCE)
    CompletableFuture<ResponseEntity<Result<Source>>> source(
            @RequestHeader HttpHeaders headers, @PathVariable String orderNo) {
        if (!allowed(headers, "source", "member", "coupon", "payment"))
            return CompletableFuture.completedFuture(ResponseEntity.status(403).build());
        return CompletableFuture.supplyAsync(
                        () -> {
                            var rows =
                                    reads.queryForList(
                                            RoutedCheckout.READ + " where r.order_no=?", orderNo);
                            if (rows.isEmpty())
                                return ResponseEntity.notFound().<Result<Source>>build();
                            return ResponseEntity.ok(
                                    Result.ok(LegacyScope.source(rows.getFirst())));
                        },
                        executor)
                .orTimeout(1800, TimeUnit.MILLISECONDS);
    }

    @GetMapping(OUTCOME)
    ResponseEntity<Result<Outcome>> outcome(
            @RequestHeader HttpHeaders headers, @PathVariable String orderNo) {
        if (!allowed(headers, "outcome", "member", "coupon"))
            return ResponseEntity.status(403).build();
        try {
            return ResponseEntity.ok(Result.ok(driver.outcome(orderNo)));
        } catch (org.springframework.dao.EmptyResultDataAccessException missing) {
            return ResponseEntity.notFound().build();
        }
    }
}

@RestControllerAdvice
@ActiveCheckout
@org.springframework.core.annotation.Order(0)
class CheckoutErrors {
    @ExceptionHandler({
        UnknownCheckout.class,
        org.springframework.dao.DataAccessException.class,
        org.springframework.transaction.TransactionException.class
    })
    ResponseEntity<Result<Void>> unavailable() {
        return ResponseEntity.status(503).body(Result.fail(503, "Checkout result unknown"));
    }
}
