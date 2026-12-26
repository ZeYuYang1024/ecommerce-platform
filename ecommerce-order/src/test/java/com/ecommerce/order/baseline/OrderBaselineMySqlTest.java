package com.ecommerce.order.baseline;

import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;

import com.baomidou.mybatisplus.core.MybatisConfiguration;
import com.baomidou.mybatisplus.core.toolkit.GlobalConfigUtils;
import com.baomidou.mybatisplus.spring.MybatisSqlSessionFactoryBean;
import com.ecommerce.common.config.*;
import com.ecommerce.common.dto.*;
import com.ecommerce.common.exception.GlobalExceptionHandler;
import com.ecommerce.common.outbox.*;
import com.ecommerce.common.result.*;
import com.ecommerce.order.client.*;
import com.ecommerce.order.client.dto.*;
import com.ecommerce.order.consumer.*;
import com.ecommerce.order.controller.*;
import com.ecommerce.order.dto.request.*;
import com.ecommerce.order.internalapi.OrderInternalApi;
import com.ecommerce.order.mapper.*;
import com.ecommerce.order.outbox.CouponReleaseOutboxService;
import com.ecommerce.order.query.BuyerOrderDetails;
import com.ecommerce.order.query.OrderQueries;
import com.ecommerce.order.service.*;

import org.apache.ibatis.executor.Executor;
import org.apache.ibatis.mapping.MappedStatement;
import org.apache.ibatis.plugin.*;
import org.apache.ibatis.session.*;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.junit.jupiter.api.parallel.Execution;
import org.junit.jupiter.api.parallel.ExecutionMode;
import org.junit.jupiter.api.parallel.ResourceLock;
import org.mybatis.spring.SqlSessionTemplate;
import org.springframework.aop.support.AopUtils;
import org.springframework.context.annotation.*;
import org.springframework.http.MediaType;
import org.springframework.http.converter.HttpMessageConverter;
import org.springframework.http.converter.json.JacksonJsonHttpMessageConverter;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.*;
import org.springframework.jdbc.support.JdbcTransactionManager;
import org.springframework.mock.web.MockServletContext;
import org.springframework.test.web.servlet.*;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.EnableTransactionManagement;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.web.context.support.GenericWebApplicationContext;
import org.springframework.web.servlet.config.annotation.EnableWebMvc;
import org.springframework.web.servlet.config.annotation.WebMvcConfigurer;
import org.springframework.web.servlet.mvc.method.annotation.RequestMappingHandlerMapping;

import tools.jackson.databind.json.JsonMapper;

import java.math.*;
import java.time.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.*;
import java.util.function.*;

@Execution(ExecutionMode.SAME_THREAD)
@ResourceLock("order-phase1-sandbox")
@EnabledIfEnvironmentVariable(named = "ORDER_PHASE1_MYSQL_PORT", matches = ".+")
class OrderBaselineMySqlTest {
    static final int PENDING = 0, PAID = 1, CANCELLED = 4;
    static final long BUYER = 55, MERCHANT = 77, LONG_ID = 9007199254740993L;
    static final LocalDateTime CREATED = LocalDateTime.of(2025, 1, 2, 3, 4, 5);
    static final ThreadLocal<BiConsumer<String, Boolean>> hook = new ThreadLocal<>();
    static final List<String> links = new CopyOnWriteArrayList<>();
    static final AtomicInteger warehouseWrites = new AtomicInteger();
    static final AtomicInteger logisticsMode = new AtomicInteger();
    static final AtomicInteger couponMode = new AtomicInteger();
    static final AtomicInteger stockMode = new AtomicInteger();
    static DriverManagerDataSource ds;
    static JdbcTemplate jdbc;
    static OutboxService actualOutbox;
    static JsonMapper actualMapper;
    static OrderService orders;
    static AfterSaleService sales;
    static OrderMapper mapper;
    static OrderExpiryJob job;
    static OrderPaidConsumer paidConsumer;
    static OrderFulfillmentService fulfill;
    static SeckillOrderCreationService seckill;
    static MockMvc mvc;
    static GenericWebApplicationContext context;
    static TimeZone originalTimeZone;
    static boolean sandboxVerified;
    private static final GoldenJson golden = new GoldenJson();
    private static final JsonMapper JSON = JsonMapper.builder().build();

    @org.springframework.context.annotation.Configuration
    @EnableTransactionManagement(proxyTargetClass = true)
    public static class Tx {}

    @org.springframework.context.annotation.Configuration
    @EnableWebMvc
    @ComponentScan(
            basePackages = {
                "com.ecommerce.order.controller",
                "com.ecommerce.order.service",
                "com.ecommerce.order.consumer",
                "com.ecommerce.order.query",
                "com.ecommerce.order.internalapi",
                "com.ecommerce.order.lifecycle.policy"
            })
    public static class Web implements WebMvcConfigurer {
        private final JsonMapper mapper;

        public Web(JsonMapper mapper) {
            this.mapper = mapper;
        }

        @Override
        public void configureMessageConverters(List<HttpMessageConverter<?>> converters) {
            converters.add(new JacksonJsonHttpMessageConverter(mapper));
        }
    }

    @Intercepts({
        @Signature(
                type = Executor.class,
                method = "update",
                args = {MappedStatement.class, Object.class}),
        @Signature(
                type = Executor.class,
                method = "query",
                args = {
                    MappedStatement.class,
                    Object.class,
                    RowBounds.class,
                    org.apache.ibatis.session.ResultHandler.class
                })
    })
    public static class Trace implements Interceptor {
        public Object intercept(Invocation iv) throws Throwable {
            var ms = (MappedStatement) iv.getArgs()[0];
            String id = ms.getId(),
                    shortName = id.substring(id.lastIndexOf('.', id.lastIndexOf('.') - 1) + 1);
            var sql = ms.getBoundSql(iv.getArgs()[1]).getSql().replaceAll("\\s+", " ").trim();
            var label = shortName + " " + sql;
            boolean tx = TransactionSynchronizationManager.isActualTransactionActive();
            var connection = ((Executor) iv.getTarget()).getTransaction().getConnection();
            String conn = Integer.toHexString(System.identityHashCode(connection));
            System.out.printf(
                    "SQL thread=%s tx=%s conn=%s %s%n",
                    Thread.currentThread().getName(), tx, conn, label);
            links.add(Thread.currentThread().getName() + "|" + tx + "|" + conn + "|" + label);
            var callback = hook.get();
            if (callback != null) callback.accept(label, false);
            Object result = iv.proceed();
            if (result instanceof Integer n)
                System.out.printf(
                        "ROWS thread=%s conn=%s %s=%s%n",
                        Thread.currentThread().getName(), conn, shortName, n);
            if (callback != null) callback.accept(label, true);
            return result;
        }
    }

    static void require(boolean ok, String m) {
        if (!ok) throw new AssertionError(m);
    }

    static void eq(Object actual, Object expect, String label) {
        require(
                Objects.equals(actual, expect),
                label + " actual=" + actual + " expected=" + expect);
    }

    static Integer scalar(String sql, Object... args) {
        return jdbc.queryForObject(sql, Integer.class, args);
    }

    static int count(String table) {
        return scalar("SELECT COUNT(*) FROM " + table);
    }

    static int countTopic(String topic) {
        return scalar("SELECT COUNT(*) FROM message_outbox WHERE topic=?", topic);
    }

    static int status(long id) {
        return scalar("SELECT status FROM `order` WHERE id=?", id);
    }

    static String key(long id) {
        return jdbc.queryForObject(
                "SELECT manual_refund_key FROM `order` WHERE id=?", String.class, id);
    }

    static int business(Throwable e) {
        return e instanceof BusinessException b ? b.getErrorCode().getCode() : 0;
    }

    static Throwable failure(Runnable r) {
        try {
            r.run();
            return null;
        } catch (Throwable e) {
            return e;
        }
    }

    static void checkFailure(Runnable r, int code) {
        Throwable e = failure(r);
        require(e != null && business(e) == code, "business=" + code + " observed " + e);
    }

    static OrderPaidMessage payment(String no) {
        return new OrderPaidMessage(no, PAID, CREATED.plusMinutes(1));
    }

    @BeforeEach
    void reset() {
        clearFixtures();
        links.clear();
        golden.reset();
        logisticsMode.set(0);
        warehouseWrites.set(0);
        couponMode.set(0);
        stockMode.set(0);
    }

    static void seed(long id, String no, int status, LocalDateTime created) {
        jdbc.update(
                "INSERT INTO `order`(id,order_no,user_id,total_amount,original_amount,status,inventory_reserved,receiver_name,receiver_phone,receiver_address,created_at,updated_at,deleted) VALUES(?,?,?,?,?,?,TRUE,'Phase Zero','10000000000','Fixture address',?,?,0)",
                id,
                no,
                BUYER,
                new BigDecimal("20.00"),
                new BigDecimal("20.00"),
                status,
                created,
                created);
        item(id, no, 101, 201, MERCHANT, true, id + 101);
    }

    static void item(
            long orderId, String no, long sku, long spu, Long merchant, boolean recorded, long id) {
        jdbc.update(
                "INSERT INTO order_item(id,order_id,order_no,sku_id,spu_id,merchant_id,merchant_scope_recorded,name,price,quantity,total_price,created_at,updated_at,deleted) VALUES(?,?,?,?,?,?,?,'Fixture item',10,2,20,?,?,0)",
                id,
                orderId,
                no,
                sku,
                spu,
                merchant,
                recorded,
                CREATED,
                CREATED);
    }

    static CreateOrderRequest request(String req, boolean coupon) {
        var r = new CreateOrderRequest();
        r.setClientRequestId(req);
        r.setReceiverName("Phase Zero");
        r.setReceiverPhone("10000000000");
        r.setReceiverAddress("Fixture address");
        if (coupon) r.setUserCouponId(901L);
        var i = new CreateOrderRequest.OrderItemRequest();
        i.setSkuId(101L);
        i.setQuantity(2);
        r.setItems(List.of(i));
        return r;
    }

    static SkuBatchVO sku(long id) {
        var s = new SkuBatchVO();
        s.setSkuId(id);
        s.setSpuId(id + 100);
        s.setSpuStatus(1);
        s.setPrice(new BigDecimal("10.00"));
        s.setSkuName("Fixture item");
        s.setMerchantId(MERCHANT);
        return s;
    }

    @BeforeAll
    static void setup() throws Exception {
        var port = System.getenv("ORDER_PHASE1_MYSQL_PORT");
        var token = System.getenv("ORDER_PHASE1_MYSQL_TOKEN");
        require(
                token != null && token.matches("[a-f0-9]{48}"),
                "Run scripts/test-order-phase1-mysql.sh to create the isolated database");
        originalTimeZone = TimeZone.getDefault();
        TimeZone.setDefault(TimeZone.getTimeZone("UTC"));
        require(port.matches("[0-9]+") && !port.equals("3306"), "isolated ephemeral port required");
        ds =
                new DriverManagerDataSource(
                        "jdbc:mysql://127.0.0.1:"
                                + port
                                + "/ecommerce_order?connectionTimeZone=UTC",
                        System.getenv("ORDER_PHASE1_MYSQL_USER"),
                        System.getenv("ORDER_PHASE1_MYSQL_PASSWORD"));
        jdbc = new JdbcTemplate(ds);
        eq(jdbc.queryForObject("SELECT DATABASE()", String.class), "ecommerce_order", "schema");
        eq(
                scalar("SELECT COUNT(*) FROM order_phase1_sandbox.guard WHERE token=?", token),
                1,
                "isolated container marker");
        sandboxVerified = true;
        var conf = new MybatisConfiguration();
        conf.setMapUnderscoreToCamelCase(true);
        var factory = new MybatisSqlSessionFactoryBean();
        factory.setDataSource(ds);
        factory.setConfiguration(conf);
        var global =
                GlobalConfigUtils.defaults()
                        .setMetaObjectHandler(new MetaObjectHandlerConfig().metaObjectHandler());
        global.getDbConfig().setLogicDeleteField("deleted");
        global.getDbConfig().setLogicDeleteValue("1");
        global.getDbConfig().setLogicNotDeleteValue("0");
        factory.setGlobalConfig(global);
        factory.setPlugins(new MybatisPlusConfig().mybatisPlusInterceptor(), new Trace());
        var sessionFactory = factory.getObject();
        conf.addMappers("com.ecommerce.order.mapper");
        conf.addMapper(OutboxMapper.class);
        var session = new SqlSessionTemplate(sessionFactory);
        mapper = session.getMapper(OrderMapper.class);
        var items = session.getMapper(OrderItemMapper.class);
        var cases = session.getMapper(AfterSaleMapper.class);
        var claims = session.getMapper(ShippingClaimMapper.class);

        var product = mock(ProductSpuClient.class);
        when(product.batchQuerySkus(anyList()))
                .thenAnswer(
                        a ->
                                Result.ok(
                                        ((List<Long>) a.getArgument(0))
                                                .stream()
                                                        .map(OrderBaselineMySqlTest::sku)
                                                        .toList()));
        when(product.getSpuIdsByMerchant(anyLong())).thenReturn(Result.ok(List.of(201L, 202L)));
        var logistics = mock(LogisticsClient.class);
        when(logistics.getFulfillmentSummary(anyList()))
                .thenAnswer(
                        a -> {
                            if (logisticsMode.get() == 1)
                                throw new IllegalStateException("fixture logistics unavailable");
                            if (logisticsMode.get() == 2)
                                return Result.fail(503, "fixture evidence unavailable");
                            List<Long> ids = a.getArgument(0);
                            return Result.ok(
                                    ids.stream()
                                            .map(
                                                    id -> {
                                                        var v = new FulfillmentSummaryVO();
                                                        v.setOrderId(id);
                                                        v.setShippingCount(
                                                                logisticsMode.get() == 3 ? 1 : 0);
                                                        v.setFulfillmentStatus("WAITING_SHIP");
                                                        return v;
                                                    })
                                            .toList());
                        });
        when(logistics.getShippingByOrderId(anyLong()))
                .thenAnswer(
                        a -> {
                            if (logisticsMode.get() == 4)
                                throw new IllegalStateException("fixture tracking transport");
                            if (logisticsMode.get() == 5) {
                                ShippingOrderLookupVO shipment = new ShippingOrderLookupVO();
                                shipment.setId(801L);
                                return Result.ok(shipment);
                            }
                            return Result.fail(404, "fixture missing shipment");
                        });
        when(logistics.getTrackingByShippingId(801L))
                .thenAnswer(
                        call -> {
                            TrackingVO trace = new TrackingVO();
                            trace.setShippingNo("SHIP-801");
                            trace.setTrackingNo("TRACK-801");
                            return Result.ok(trace);
                        });
        var wh = mock(WarehouseShipmentClient.class);
        when(wh.cancelUnshipped(anyLong()))
                .thenAnswer(
                        a -> {
                            warehouseWrites.incrementAndGet();
                            return Result.ok(stockMode.get() == 0);
                        });
        var coupon = mock(CouponClient.class);
        var cv = new CouponVerifyVO();
        cv.setValid(true);
        cv.setDiscount(new BigDecimal("1.00"));
        when(coupon.verify(any())).thenReturn(Result.ok(cv));
        when(coupon.use(any()))
                .thenAnswer(
                        x ->
                                couponMode.get() == 1
                                        ? Result.fail(40010007, "fixture coupon reject")
                                        : Result.ok());

        var ctx = new GenericWebApplicationContext();
        context = ctx;
        ctx.getDefaultListableBeanFactory().setAllowCircularReferences(false);
        ctx.setServletContext(new MockServletContext());
        ctx.getBeanFactory()
                .setConversionService(
                        org.springframework.boot.convert.ApplicationConversionService
                                .getSharedInstance());
        new AnnotatedBeanDefinitionReader(ctx)
                .register(Tx.class, JacksonConfig.class, Web.class, GlobalExceptionHandler.class);
        ctx.registerBean(OrderMapper.class, () -> mapper);
        ctx.registerBean(OrderItemMapper.class, () -> items);
        ctx.registerBean(AfterSaleMapper.class, () -> cases);
        ctx.registerBean(ShippingClaimMapper.class, () -> claims);
        ctx.registerBean(ProductSpuClient.class, () -> product);
        ctx.registerBean(LogisticsClient.class, () -> logistics);
        ctx.registerBean(WarehouseShipmentClient.class, () -> wh);
        ctx.registerBean(CouponClient.class, () -> coupon);
        ctx.registerBean(CartClient.class, () -> mock(CartClient.class));
        ctx.registerBean(MemberClient.class, () -> mock(MemberClient.class));
        ctx.registerBean(PlatformTransactionManager.class, () -> new JdbcTransactionManager(ds));
        ctx.registerBean(
                OutboxService.class,
                () ->
                        new OutboxServiceImpl(
                                session.getMapper(OutboxMapper.class),
                                ctx.getBean(JsonMapper.class)::writeValueAsString));
        ctx.registerBean(
                CouponReleaseOutboxService.class,
                () -> new CouponReleaseOutboxService(ctx.getBean(OutboxService.class)));
        ctx.refresh();
        actualOutbox = ctx.getBean(OutboxService.class);
        actualMapper = ctx.getBean(JsonMapper.class);
        orders = ctx.getBean(OrderService.class);
        sales = ctx.getBean(AfterSaleService.class);
        fulfill = ctx.getBean(OrderFulfillmentService.class);
        seckill = ctx.getBean(SeckillOrderCreationService.class);
        require(
                org.springframework.aop.support.AopUtils.isAopProxy(orders)
                        && org.springframework.aop.support.AopUtils.isAopProxy(sales),
                "actual tx proxies");
        job = ctx.getBean(OrderExpiryJob.class);
        paidConsumer = ctx.getBean(OrderPaidConsumer.class);
        mvc = MockMvcBuilders.webAppContextSetup(ctx).build();
    }

    @AfterAll
    static void tearDown() {
        try {
            if (sandboxVerified) clearFixtures();
        } finally {
            if (context != null) context.close();
            if (originalTimeZone != null) TimeZone.setDefault(originalTimeZone);
        }
    }

    private static void clearFixtures() {
        for (String table :
                List.of(
                        "order_shipping_claim",
                        "order_after_sale",
                        "message_outbox",
                        "order_item",
                        "`order`")) {
            jdbc.update("DELETE FROM " + table);
        }
    }

    static void await(CountDownLatch gate) {
        try {
            require(gate.await(8, TimeUnit.SECONDS), "latch timed out");
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new AssertionError(e);
        }
    }

    static record Race(Throwable winner, Throwable loser) {}

    static Race race(
            Runnable winner,
            Predicate<String> holdAfter,
            Runnable loser,
            Predicate<String> signalBefore)
            throws Exception {
        CountDownLatch entered = new CountDownLatch(1),
                release = new CountDownLatch(1),
                attempted = new CountDownLatch(1);
        AtomicBoolean once = new AtomicBoolean(), seen = new AtomicBoolean();
        ExecutorService pool = Executors.newFixedThreadPool(2);
        try {
            var a =
                    pool.submit(
                            () -> {
                                Thread.currentThread().setName("race-winner");
                                hook.set(
                                        (s, after) -> {
                                            if (after
                                                    && holdAfter.test(s)
                                                    && once.compareAndSet(false, true)) {
                                                entered.countDown();
                                                await(release);
                                            }
                                        });
                                try {
                                    return failure(winner);
                                } finally {
                                    hook.remove();
                                }
                            });
            await(entered);
            var b =
                    pool.submit(
                            () -> {
                                Thread.currentThread().setName("race-loser");
                                hook.set(
                                        (s, after) -> {
                                            if (!after
                                                    && signalBefore.test(s)
                                                    && seen.compareAndSet(false, true))
                                                attempted.countDown();
                                        });
                                try {
                                    return failure(loser);
                                } finally {
                                    hook.remove();
                                }
                            });
            try {
                await(attempted);
                long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(4);
                boolean waiting = false;
                while (System.nanoTime() < deadline) {
                    if (scalar("SELECT COUNT(*) FROM performance_schema.data_lock_waits") > 0) {
                        waiting = true;
                        break;
                    }
                    if (b.isDone()) break;
                }
                require(waiting, "MySQL did not show a row-lock wait");
                System.out.println("LOCK_WAIT observed=1");
            } finally {
                release.countDown();
            }
            return new Race(a.get(8, TimeUnit.SECONDS), b.get(8, TimeUnit.SECONDS));
        } finally {
            release.countDown();
            pool.shutdownNow();
            require(pool.awaitTermination(10, TimeUnit.SECONDS), "race workers did not stop");
        }
    }

    static String http(String name, MockHttpServletRequestBuilder req, int status, int code)
            throws Exception {
        var response = mvc.perform(req).andReturn().getResponse();
        String body = response.getContentAsString(java.nio.charset.StandardCharsets.UTF_8);
        golden.assertMatch("http/" + name, body);
        eq(response.getStatus(), status, name + " status");
        eq(JsonMapper.builder().build().readTree(body).get("code").asInt(), code, name + " code");
        return body;
    }

    static MockHttpServletRequestBuilder u(MockHttpServletRequestBuilder req) {
        return req.header("X-User-Id", BUYER).header("X-User-Type", "user");
    }

    static MockHttpServletRequestBuilder json(MockHttpServletRequestBuilder req, String body) {
        return req.contentType(MediaType.APPLICATION_JSON).content(body);
    }

    @Test
    void queryBeansAreUniqueAndReadsDoNotStartTransactions() throws Exception {
        eq(context.getBeansOfType(OrderQueries.class).size(), 1, "buyer query bean");
        eq(
                context.getBeansOfType(OrderQueries.Management.class).size(),
                1,
                "management query bean");
        eq(context.getBeansOfType(BuyerOrderDetails.class).size(), 1, "buyer details bean");
        eq(context.getBeansOfType(OrderInternalApi.class).size(), 1, "internal API bean");
        require(
                context.getBean(OrderQueries.class)
                        == context.getBean(OrderQueries.Management.class),
                "both query interfaces use the same implementation");
        require(
                !AopUtils.isAopProxy(context.getBean(OrderQueries.class))
                        && !AopUtils.isAopProxy(context.getBean(OrderInternalApi.class)),
                "read capabilities have no proxy");
        mvc.perform(get("/api/v1/orders").header("X-User-Id", BUYER))
                .andExpect(result -> eq(result.getResponse().getStatus(), 200, "buyer list HTTP"));
        mvc.perform(
                        get("/api/v1/internal/orders/no/MISSING")
                                .param("userId", String.valueOf(BUYER)))
                .andExpect(
                        result ->
                                eq(result.getResponse().getStatus(), 200, "internal missing HTTP"));
        require(
                links.size() >= 2
                        && links.stream().allMatch(link -> link.split("\\|", 3)[1].equals("false")),
                "standalone reads use no transaction: " + links);
    }

    @Test
    void paymentWinsAgainstBuyerCancellation() throws Exception {
        seed(LONG_ID, "PAY-CANCEL", PENDING, CREATED);
        var r =
                race(
                        () -> paidConsumer.onMessage(payment("PAY-CANCEL")),
                        s -> s.contains("OrderMapper.update "),
                        () -> orders.cancelOrder(BUYER, LONG_ID),
                        s -> s.contains("OrderMapper.update "));
        eq(r.winner(), null, "payment");
        eq(business(r.loser()), 40010002, "cancel loser");
        eq(status(LONG_ID), PAID, "paid status");
        eq(countTopic("recommendation-signal"), 1, "recommendation");
        eq(countTopic("order-cancelled"), 0, "no cancel");
        require(
                links.stream()
                        .anyMatch(
                                x ->
                                        x.startsWith("race-winner|false|")
                                                && x.contains("OrderMapper.selectList")
                                                && !x.contains("FOR UPDATE")),
                "pre-read out of transaction");
        require(
                links.stream()
                        .anyMatch(
                                x -> x.startsWith("race-winner|true|") && x.contains("FOR UPDATE")),
                "locked read in transaction");
        assertStored("recommendation-signal");
    }

    @Test
    void expiryWinsAndCompensatesLatePayment() throws Exception {
        seed(LONG_ID, "PAY-EXPIRE", PENDING, CREATED);
        var r =
                race(
                        () -> orders.expirePendingOrder(LONG_ID),
                        s -> s.contains("OrderMapper.update "),
                        () -> paidConsumer.onMessage(payment("PAY-EXPIRE")),
                        s -> s.contains("FOR UPDATE"));
        eq(r.winner(), null, "expiry");
        eq(r.loser(), null, "late payout processing");
        eq(status(LONG_ID), CANCELLED, "cancelled");
        eq(countTopic("order-cancelled"), 1, "cancel event");
        eq(countTopic("order-refund-required"), 1, "compensation");
        assertStored("order-cancelled");
        assertStored("order-refund-required");
    }

    @Test
    void claimWinsAgainstAfterSaleApplication() throws Exception {
        seed(LONG_ID, "CLAIM-APPLY", PAID, CREATED);
        var r =
                race(
                        () -> sales.claimShipping(LONG_ID, "SHIP-A", 800L, true),
                        s -> s.contains("ShippingClaimMapper.claim "),
                        () -> sales.apply(BUYER, "CLAIM-APPLY", "fixture"),
                        s -> s.contains("FOR UPDATE"));
        eq(r.winner(), null, "claim");
        eq(business(r.loser()), 40010010, "sale");
        eq(count("order_shipping_claim"), 1, "claim rows");
        eq(count("order_after_sale"), 0, "case rows");
        eq(count("message_outbox"), 0, "events");
    }

    @Test
    void manualRefundWinsAgainstClaim() throws Exception {
        seed(LONG_ID, "CLAIM-MANUAL", PAID, CREATED);
        var r =
                race(
                        () ->
                                sales.requestManualRefund(
                                        "CLAIM-MANUAL",
                                        new ManualRefundCommand("m-01", "fixture", null, false)),
                        s -> s.contains("OutboxMapper.insert "),
                        () -> sales.claimShipping(LONG_ID, "SHIP-M", 800L, true),
                        s -> s.contains("FOR UPDATE"));
        eq(r.winner(), null, "manual refund");
        eq(business(r.loser()), 40010013, "claim rejected");
        eq(key(LONG_ID), "CLAIM-MANUAL:m-01", "manual key");
        eq(count("order_shipping_claim"), 0, "claim rows");
        eq(countTopic("after-sale-refund-requested"), 1, "refund request");
        assertStored("after-sale-refund-requested");
    }

    @Test
    void checkoutCommitsAndRollsBackAllThreeWrites() throws Exception {
        var success = orders.createOrder(BUYER, request("ok-01", false));
        eq(count("`order`"), 1, "orders");
        eq(count("order_item"), 1, "items");
        eq(countTopic("order-created"), 1, "event");
        eq(success.getItems().size(), 0, "first response");
        hook.set(
                (s, a) -> {
                    if (a && s.contains("OutboxMapper.insert "))
                        throw new IllegalStateException("probe abort after all three INSERTs");
                });
        try {
            Throwable abort = failure(() -> orders.createOrder(BUYER, request("fail-01", false)));
            require(abort != null, "injected failure");
            Throwable cause = abort;
            while (cause.getCause() != null) cause = cause.getCause();
            require(
                    cause instanceof IllegalStateException
                            && cause.getMessage().equals("probe abort after all three INSERTs"),
                    "observed cause=" + abort + " / " + cause);
        } finally {
            hook.remove();
        }
        eq(count("`order`"), 1, "rollback orders");
        eq(count("order_item"), 1, "rollback items");
        eq(countTopic("order-created"), 1, "rollback event");
        assertStored("order-created");
    }

    @Test
    void manualRefundRejectionCommitsOnce() throws Exception {
        seed(LONG_ID, "MANUAL-REJECT", PAID, CREATED);
        for (int i = 0; i < 2; i++)
            checkFailure(
                    () ->
                            sales.requestManualRefund(
                                    "MANUAL-REJECT",
                                    new ManualRefundCommand(
                                            "same", "fixture", new BigDecimal("999.00"), false)),
                    40010023);
        eq(countTopic("manual-refund-rejected"), 1, "one rejection");
        eq(
                scalar("SELECT status FROM message_outbox WHERE topic='manual-refund-rejected'"),
                2,
                "already SENT");
        eq(sales.manualRefundState("MANUAL-REJECT", "same"), "REJECTED", "query state");
        eq(key(LONG_ID), null, "no reservation key");
        assertStored("manual-refund-rejected");
    }

    @Test
    void couponReleaseCommitsInRequiresNew() throws Exception {
        couponMode.set(1);
        checkFailure(() -> orders.createOrder(BUYER, request("coupon-fail", true)), 40010007);
        eq(count("`order`"), 0, "rollback orders");
        eq(count("order_item"), 0, "rollback items");
        eq(countTopic("order-created"), 0, "rollback outbox");
        eq(countTopic("coupon-release"), 1, "release committed");
        var connections =
                links.stream()
                        .filter(x -> x.contains("OutboxMapper.insert "))
                        .map(x -> x.split("\\|")[2])
                        .distinct()
                        .toList();
        require(
                connections.size() == 2,
                "checkout and callback use distinct connections " + connections);
        require(
                links.stream()
                        .filter(x -> x.contains("OutboxMapper.insert "))
                        .allMatch(x -> x.startsWith("main|true|")),
                "both actual transactions");
        assertStored("coupon-release");
    }

    @Test
    void paymentPreReadsBeforeTransactionalLock() throws Exception {
        seed(LONG_ID, "PRE-READ", PENDING, CREATED);
        paidConsumer.onMessage(payment("PRE-READ"));
        eq(status(LONG_ID), PAID, "state");
        var before =
                links.stream()
                        .filter(
                                x ->
                                        x.contains("OrderMapper.selectList ")
                                                && !x.contains("FOR UPDATE"))
                        .findFirst()
                        .orElseThrow();
        var after =
                links.stream()
                        .filter(
                                x ->
                                        x.contains("OrderMapper.selectList ")
                                                && x.contains("FOR UPDATE"))
                        .findFirst()
                        .orElseThrow();
        require(
                before.startsWith("main|false|")
                        && after.startsWith("main|true|")
                        && links.indexOf(before) < links.indexOf(after),
                "read then lock");
    }

    @Test
    void expiryAppliesIndependentTransactions() throws Exception {
        seed(LONG_ID, "EXPIRE-FIRST", PENDING, CREATED);
        seed(LONG_ID + 1, "EXPIRE-SECOND", PENDING, CREATED.plusSeconds(1));
        AtomicInteger updates = new AtomicInteger();
        hook.set(
                (s, a) -> {
                    if (!a && s.contains("OutboxMapper.insert ") && updates.getAndIncrement() == 0)
                        throw new IllegalStateException("first order only");
                });
        try {
            job.closeExpiredOrders();
        } finally {
            hook.remove();
        }
        eq(status(LONG_ID), PENDING, "first rolled back");
        eq(status(LONG_ID + 1), CANCELLED, "second independently committed");
        eq(countTopic("order-cancelled"), 1, "second only");
        require(
                links.stream()
                        .anyMatch(
                                x ->
                                        x.startsWith("main|false|")
                                                && x.contains("OrderMapper.findExpiredPending")),
                "outside scan");
    }

    @Test
    void buyerStatusReconcilesShippingEvidence() throws Exception {
        seed(LONG_ID, "EVIDENCE", PAID, CREATED);
        jdbc.update(
                "INSERT INTO order_shipping_claim(order_id,shipping_no,shipping_id,managed,expires_at) VALUES(?,'EVIDENCE-A',801,TRUE,?)",
                LONG_ID,
                CREATED);
        logisticsMode.set(2);
        require(
                failure(() -> sales.buyerStatus(BUYER, "EVIDENCE"))
                        instanceof IllegalStateException,
                "evidence unavailable propagates");
        eq(count("order_shipping_claim"), 1, "failure keeps claim");
        eq(warehouseWrites.get(), 0, "no remote cancel on missing evidence");
        logisticsMode.set(0);
        require(sales.buyerStatus(BUYER, "EVIDENCE").canApply(), "sale eligible after cleanup");
        eq(count("order_shipping_claim"), 0, "expired claim deleted");
        eq(warehouseWrites.get(), 1, "warehouse cancel invoked");
        require(
                links.stream()
                        .anyMatch(
                                x ->
                                        x.startsWith("main|false|")
                                                && x.contains(
                                                        "ShippingClaimMapper.releaseExpired")),
                "delete with no outer tx");
        jdbc.update(
                "INSERT INTO order_shipping_claim(order_id,shipping_no,shipping_id,managed,expires_at) VALUES(?,'EVIDENCE-B',802,TRUE,?)",
                LONG_ID,
                CREATED);
        stockMode.set(1);
        require(
                !sales.buyerStatus(BUYER, "EVIDENCE").canApply(),
                "warehouse shipped conservatively blocks sale");
        eq(
                scalar("SELECT COUNT(*) FROM order_shipping_claim WHERE expires_at IS NULL"),
                1,
                "confirmed evidence");
    }

    @Test
    void buyerCancellationWinsAndCompensatesLatePayment() throws Exception {
        seed(LONG_ID, "CANCEL-WINS", PENDING, CREATED);
        var r =
                race(
                        () -> orders.cancelOrder(BUYER, LONG_ID),
                        s -> s.contains("OrderMapper.update "),
                        () -> paidConsumer.onMessage(payment("CANCEL-WINS")),
                        s -> s.contains("FOR UPDATE"));
        eq(r.winner(), null, "cancel");
        eq(r.loser(), null, "late payment");
        eq(status(LONG_ID), CANCELLED, "state");
        eq(countTopic("order-cancelled"), 1, "cancel");
        eq(countTopic("order-refund-required"), 1, "late compensation");
        eq(countTopic("recommendation-signal"), 0, "not paid");
    }

    @Test
    void paymentWinsAgainstExpiry() throws Exception {
        seed(LONG_ID, "PAY-WINS", PENDING, CREATED);
        var r =
                race(
                        () -> paidConsumer.onMessage(payment("PAY-WINS")),
                        s -> s.contains("OrderMapper.update "),
                        () -> orders.expirePendingOrder(LONG_ID),
                        s -> s.contains("OrderMapper.update "));
        eq(r.winner(), null, "paid");
        eq(r.loser(), null, "expiry no-op");
        eq(status(LONG_ID), PAID, "state");
        eq(countTopic("order-cancelled"), 0, "not cancelled");
    }

    @Test
    void afterSaleApplicationWinsAgainstClaim() throws Exception {
        seed(LONG_ID, "APPLY-WINS", PAID, CREATED);
        var r =
                race(
                        () -> sales.apply(BUYER, "APPLY-WINS", "fixture"),
                        s -> s.contains("AfterSaleMapper.insert "),
                        () -> sales.claimShipping(LONG_ID, "SHIP-LATE", 800L, true),
                        s -> s.contains("FOR UPDATE"));
        eq(r.winner(), null, "after sale");
        eq(business(r.loser()), 40010013, "claim blocked");
        eq(count("order_shipping_claim"), 0, "no claim");
        eq(count("order_after_sale"), 1, "case exists");
    }

    @Test
    void claimWinsAgainstManualRefund() throws Exception {
        seed(LONG_ID, "MANUAL-LATE", PAID, CREATED);
        var r =
                race(
                        () -> sales.claimShipping(LONG_ID, "SHIP-EARLY", 800L, true),
                        s -> s.contains("ShippingClaimMapper.claim "),
                        () ->
                                sales.requestManualRefund(
                                        "MANUAL-LATE",
                                        new ManualRefundCommand("late", "fixture", null, false)),
                        s -> s.contains("FOR UPDATE"));
        eq(r.winner(), null, "shipping");
        eq(business(r.loser()), 40010023, "manual rejected");
        eq(count("order_shipping_claim"), 1, "one claim");
        eq(countTopic("manual-refund-rejected"), 1, "durable rejection");
    }

    @Test
    void checkoutAndInternalSnapshotsMatchGolden() throws Exception {
        String req = JSON.writeValueAsString(request("gold-01", false));
        String a = http("checkout-first", json(u(post("/api/v1/orders")), req), 200, 200);
        String b = http("checkout-replay", json(u(post("/api/v1/orders")), req), 200, 200);
        String c = http("checkout-recover", u(get("/api/v1/orders/checkout/gold-01")), 200, 200);
        eq(JSON.readTree(a).get("data").get("items").size(), 0, "first details");
        eq(JSON.readTree(b).get("data").get("items").size(), 1, "repeat details");
        eq(JSON.readTree(c).get("data").get("items").size(), 1, "recover details");
        var first = JSON.readTree(a).get("data");
        var details = JSON.readTree(c).get("data");
        eq(
                details.get("createdAt"),
                first.get("createdAt"),
                "checkout recovery retains creation time");
        var format = java.time.format.DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss");
        eq(
                LocalDateTime.parse(first.get("paymentExpiresAt").asText(), format),
                LocalDateTime.parse(first.get("createdAt").asText(), format).plusMinutes(30),
                "payment window");
        eq(countTopic("order-created"), 1, "no repeated creation");
        String no = JSON.readTree(a).get("data").get("orderNo").stringValue();
        http("buyer-order", u(get("/api/v1/orders/no/{no}", no)), 200, 200);
        http("buyer-summary", u(get("/api/v1/orders/summaries")), 200, 200);
        http(
                "payment-projection",
                get("/api/v1/internal/orders/no/{no}", no).param("userId", Long.toString(BUYER)),
                200,
                200);
        http("member-projection", get("/api/v1/internal/orders/no/{no}/member", no), 200, 200);
        http(
                "payment-other-buyer",
                get("/api/v1/internal/orders/no/{no}", no).param("userId", "42"),
                200,
                404);
        var m =
                new SeckillOrderMessage(
                        "SECKILL-GOLD",
                        "gold-seckill",
                        "fixture-digest",
                        88L,
                        BUYER,
                        101L,
                        201L,
                        MERCHANT,
                        "Fixture",
                        new BigDecimal("10"),
                        "Fixture",
                        "10000",
                        "Fixture address");
        seckill.create(m);
        seckill.create(m);
        http("seckill-recover", u(get("/api/v1/orders/checkout/gold-seckill")), 200, 200);
        long id =
                jdbc.queryForObject(
                        "SELECT id FROM `order` WHERE order_no='SECKILL-GOLD'", Long.class);
        orders.cancelOrder(BUYER, id);
        eq(countTopic("seckill-stock-release"), 1, "one seckill release");
        assertStored("seckill-stock-release");
    }

    @Test
    void merchantAndReconciliationProjectionsMatchGolden() throws Exception {
        seed(LONG_ID, "MIXED-HISTORY", 3, CREATED);
        item(LONG_ID, "MIXED-HISTORY", 102, 202, null, false, LONG_ID + 102);
        item(LONG_ID, "MIXED-HISTORY", 103, 203, 88L, true, LONG_ID + 103);
        http(
                "ship-mixed-history",
                get("/api/v1/internal/orders/{id}/shipping-snapshot", LONG_ID),
                200,
                200);
        http(
                "review-eligible",
                get("/api/v1/internal/orders/{id}/review-eligible", LONG_ID)
                        .param("userId", Long.toString(BUYER))
                        .param("spuId", "201"),
                200,
                200);
        http(
                "review-wrong-buyer",
                get("/api/v1/internal/orders/{id}/review-eligible", LONG_ID)
                        .param("userId", "42")
                        .param("spuId", "201"),
                200,
                200);
        http(
                "merchant-mixed",
                get("/api/v1/admin/merchant/orders").header("X-Merchant-Id", MERCHANT),
                200,
                200);
        http(
                "merchant-ownership-mixed",
                get("/api/v1/internal/orders/merchant/owns-entire-order")
                        .param("merchantId", Long.toString(MERCHANT))
                        .param("orderNo", "MIXED-HISTORY"),
                200,
                200);
        http(
                "order-recon",
                get("/api/v1/admin/orders/recon")
                        .param("start", "2025-01-02T00:00:00")
                        .param("end", "2025-01-03T00:00:00"),
                200,
                200);
        http(
                "order-recon-bad-date",
                get("/api/v1/admin/orders/recon").param("start", "bad").param("end", ""),
                200,
                400);
        http(
                "batch-recon",
                json(
                        post("/api/v1/internal/orders/reconciliation"),
                        "[\"MIXED-HISTORY\",\"missing\"]"),
                200,
                200);
        http(
                "batch-recon-empty",
                json(post("/api/v1/internal/orders/reconciliation"), "[]"),
                200,
                400);
        logisticsMode.set(1);
        http("buyer-list-summary-failure", u(get("/api/v1/orders")), 200, 200);
        logisticsMode.set(0);
        http("tracking-no-shipment", u(get("/api/v1/orders/no/MIXED-HISTORY/logistics")), 200, 404);
        logisticsMode.set(4);
        http(
                "tracking-transport-error",
                u(get("/api/v1/orders/no/MIXED-HISTORY/logistics")),
                500,
                500);
    }

    @Test
    void afterSaleAndOutboxMatchGolden() throws Exception {
        seed(LONG_ID, "CASE-ORDER", PAID, CREATED);
        http("case-none", u(get("/api/v1/orders/no/CASE-ORDER/after-sale")), 200, 200);
        var body =
                http(
                        "case-apply",
                        json(
                                u(post("/api/v1/orders/no/CASE-ORDER/after-sale")),
                                "{\"reason\":\"fixture refund\"}"),
                        200,
                        200);
        long id = Long.parseLong(JSON.readTree(body).get("data").get("id").stringValue());
        http("case-buyer", u(get("/api/v1/orders/no/CASE-ORDER/after-sale")), 200, 200);
        http("case-page", get("/api/v1/admin/orders/after-sales"), 200, 200);
        http(
                "case-approve",
                json(
                        put("/api/v1/admin/orders/after-sales/{id}/review", id),
                        "{\"approved\":true}"),
                200,
                200);
        var f =
                new OrderRefundedMessage(
                        "F-01",
                        "CASE-ORDER",
                        BUYER,
                        new BigDecimal("20"),
                        "FULL",
                        "FAILED",
                        CREATED,
                        null);
        f.setAfterSaleId(id);
        f.setRefundAttempt(1);
        f.setFailureReason("fixture failure");
        sales.finish(f);
        http("case-failed", u(get("/api/v1/orders/no/CASE-ORDER/after-sale")), 200, 200);
        http(
                "case-retry",
                post("/api/v1/admin/orders/after-sales/{id}/retry", id)
                        .header("X-User-Type", "platform_admin"),
                200,
                200);
        var done =
                new OrderRefundedMessage(
                        "R-01",
                        "CASE-ORDER",
                        BUYER,
                        new BigDecimal("20"),
                        "FULL",
                        "SUCCESS",
                        CREATED,
                        null);
        done.setAfterSaleId(id);
        done.setRefundAttempt(2);
        sales.finish(done);
        eq(countTopic("after-sale-stock-release"), 1, "refund release");
        http("case-final", u(get("/api/v1/orders/no/CASE-ORDER/after-sale")), 200, 200);
        seed(LONG_ID + 1, "MANUAL-GOLD", PAID, CREATED);
        http(
                "manual-refund-reject",
                json(
                        post("/api/v1/internal/orders/MANUAL-GOLD/manual-refunds"),
                        "{\"requestId\":\"deny\",\"reason\":\"fixture\",\"amount\":99,\"afterShipment\":false}"),
                200,
                40010023);
        http(
                "manual-refund-state",
                get("/api/v1/internal/orders/MANUAL-GOLD/manual-refunds/deny"),
                200,
                200);
        fulfill.advance(LONG_ID + 1, false, true);
        eq(countTopic("order-stock-consumed"), 1, "fulfillment stock consumption");
        http("outbox-list", get("/api/v1/admin/orders/outbox"), 200, 200);
        http(
                "outbox-summary",
                get("/api/v1/admin/orders/outbox/summary").param("status", "2"),
                200,
                200);
        http(
                "outbox-batch-invalid",
                json(post("/api/v1/admin/orders/outbox/retry-batch"), "{\"limit\":5,\"status\":2}"),
                400,
                400);
        http(
                "outbox-retry-none",
                json(post("/api/v1/admin/orders/outbox/retry"), "{\"messageId\":999}"),
                200,
                200);
        http(
                "outbox-retry-batch",
                json(
                        post("/api/v1/admin/orders/outbox/retry-batch"),
                        "{\"limit\":5,\"topic\":\"order-stock-consumed\"}"),
                200,
                200);
        assertStored("after-sale-stock-release");
        assertStored("order-stock-consumed");
    }

    @Test
    void publisherWireMatchesGolden() throws Exception {
        long id = 100;
        for (String topic : MQ_TOPICS) {
            var sample = golden.read("mq/" + topic);
            jdbc.update(
                    """
                    INSERT INTO message_outbox (id,aggregate_type,aggregate_id,topic,payload_json,status,next_retry_at)
                    VALUES(?,?,?,?,?,?,?)
                    """,
                    id++,
                    sample.get("aggregateType").asText(),
                    sample.get("aggregateId").asText(),
                    topic,
                    sample.get("payload").toString(),
                    sample.get("status").intValue(),
                    CREATED);
        }
        var messages = new TreeMap<String, String>();
        var producer = mock(org.apache.rocketmq.client.producer.DefaultMQProducer.class);
        when(producer.getSendMsgTimeout()).thenReturn(3000);
        when(producer.send(any(org.apache.rocketmq.common.message.Message.class), anyLong()))
                .thenAnswer(
                        call -> {
                            org.apache.rocketmq.common.message.Message message =
                                    call.getArgument(0);
                            messages.put(
                                    message.getTopic(),
                                    new String(
                                            message.getBody(),
                                            java.nio.charset.StandardCharsets.UTF_8));
                            var ack = new org.apache.rocketmq.client.producer.SendResult();
                            ack.setSendStatus(
                                    org.apache.rocketmq.client.producer.SendStatus.SEND_OK);
                            return ack;
                        });
        var template = new org.apache.rocketmq.spring.core.RocketMQTemplate();
        template.setProducer(producer);
        template.setMessageConverter(
                new org.apache.rocketmq.spring.support.RocketMQMessageConverter()
                        .getMessageConverter());
        new com.ecommerce.order.outbox.OrderOutboxPublisher(
                        actualOutbox, template, actualMapper, 50)
                .publishPending();
        for (var entry : messages.entrySet()) {
            golden.assertExact(
                    golden.read("mq/" + entry.getKey()).get("wire"),
                    golden.parse(entry.getValue()),
                    entry.getKey());
        }
        eq(messages.size(), 9, "expected broker handoffs to producer test double");
        require(!messages.containsKey("manual-refund-rejected"), "rejection memo must not publish");
        eq(
                scalar("SELECT COUNT(*) FROM message_outbox WHERE status=2"),
                10,
                "nine acknowledgements plus memo SENT");
    }

    @Test
    void buyerDetailsAndTrackingPreserveAuthorizationAndFailureCodes() throws Exception {
        seed(LONG_ID, "TRACKABLE", PAID, CREATED);
        logisticsMode.set(5);
        var tracking =
                response(u(get("/api/v1/orders/no/TRACKABLE/logistics")), 200, 200).get("data");
        eq(tracking.get("shippingNo").asText(), "SHIP-801", "tracking shipment");
        eq(tracking.get("trackingNo").asText(), "TRACK-801", "tracking number");

        response(get("/api/v1/orders/{id}", LONG_ID).header("X-User-Id", 42), 200, 40010007);
        response(u(get("/api/v1/orders/{id}", 888)), 200, 40010001);
        response(get("/api/v1/orders/no/TRACKABLE").header("X-User-Id", 42), 200, 40010001);
        response(get("/api/v1/internal/orders/no/ABSENT").param("userId", "55"), 200, 404);
    }

    @Test
    void orderPagesAndReconciliationPreserveTimeBoundsAndSoftDeletion() throws Exception {
        seed(LONG_ID, "EARLIEST", PAID, CREATED);
        seed(LONG_ID + 1, "LATEST", PAID, CREATED.plusHours(1));
        seed(LONG_ID + 2, "DELETED", PAID, CREATED.plusHours(2));
        jdbc.update("UPDATE `order` SET deleted=1 WHERE id=?", LONG_ID + 2);
        var page =
                response(u(get("/api/v1/orders").param("size", "1").param("status", "1")), 200, 200)
                        .get("data");
        eq(page.get("total").asText(), "2", "soft-deleted order excluded");
        require(
                page.get("total").isString() && page.get("current").isString(),
                "page fields remain strings");
        eq(page.get("records").get(0).get("orderNo").asText(), "LATEST", "descending order");
        var boundary =
                response(
                                get("/api/v1/admin/orders/recon")
                                        .param("start", CREATED.toString())
                                        .param("end", CREATED.toString()),
                                200,
                                200)
                        .get("data");
        eq(boundary.size(), 1, "BETWEEN includes both endpoints");
        eq(boundary.get(0).get("orderNo").asText(), "EARLIEST", "boundary row");
        var open =
                response(
                                get("/api/v1/admin/orders/recon")
                                        .param("start", CREATED.plusHours(1).toString())
                                        .param("end", ""),
                                200,
                                200)
                        .get("data");
        eq(open.size(), 2, "single supplied endpoint does not filter");
        eq(open.get(0).get("orderNo").asText(), "EARLIEST", "ascending reconciliation");
        response(get("/api/v1/internal/orders/{id}/shipping-snapshot", LONG_ID + 2), 200, 404);
    }

    @Test
    void merchantAndShippingUseDifferentRulesForRecordedPlatformAndHistoricalSku()
            throws Exception {
        seed(LONG_ID, "WHOLE-MERCHANT", 3, CREATED);
        eq(
                response(
                                get("/api/v1/internal/orders/merchant/owns-entire-order")
                                        .param("merchantId", "77")
                                        .param("orderNo", "WHOLE-MERCHANT"),
                                200,
                                200)
                        .get("data")
                        .asBoolean(),
                true,
                "entire merchant order");
        var numbers =
                response(
                                get("/api/v1/internal/orders/merchant/order-nos")
                                        .param("merchantId", "77"),
                                200,
                                200)
                        .get("data");
        eq(numbers.get(0).asText(), "WHOLE-MERCHANT", "finance includes entire merchant order");

        item(LONG_ID, "WHOLE-MERCHANT", 102, 202, null, true, LONG_ID + 102);
        item(LONG_ID, "WHOLE-MERCHANT", 103, 203, null, false, LONG_ID + 103);
        var snapshot =
                response(get("/api/v1/internal/orders/{id}/shipping-snapshot", LONG_ID), 200, 200)
                        .get("data");
        var shippingMerchants = new HashMap<String, tools.jackson.databind.JsonNode>();
        snapshot.get("items")
                .forEach(
                        row ->
                                shippingMerchants.put(
                                        row.get("skuId").asText(), row.get("merchantId")));
        require(shippingMerchants.get("102").isNull(), "recorded platform ownership preserved");
        eq(shippingMerchants.get("103").asText(), "77", "legacy snapshot resolves by SKU");
        var list =
                response(
                                get("/api/v1/admin/merchant/orders")
                                        .header("X-Merchant-Id", MERCHANT),
                                200,
                                200)
                        .get("data")
                        .get("records")
                        .get(0);
        eq(
                list.get("items").size(),
                1,
                "merchant uses SPU compatibility, not snapshot SKU enrichment");
        eq(list.get("items").get(0).get("skuId").asText(), "101", "authorized visible item");
        require(
                list.get("receiverPhone").isNull() && !list.get("merchantManaged").asBoolean(),
                "mixed order masking");
        require(
                links.stream()
                        .anyMatch(
                                sql ->
                                        sql.contains("merchant_scope_recorded = ?")
                                                && sql.contains("spu_id IN")),
                "legacy merchant SQL actually executed");
        eq(
                response(
                                get("/api/v1/internal/orders/{id}/review-eligible", LONG_ID)
                                        .param("userId", "55")
                                        .param("spuId", "999"),
                                200,
                                200)
                        .get("data")
                        .asBoolean(),
                false,
                "SPU not present");
        jdbc.update("UPDATE `order` SET status=1 WHERE id=?", LONG_ID);
        eq(
                response(
                                get("/api/v1/internal/orders/{id}/review-eligible", LONG_ID)
                                        .param("userId", "55")
                                        .param("spuId", "201"),
                                200,
                                200)
                        .get("data")
                        .asBoolean(),
                false,
                "only completed orders can be reviewed");
    }

    private static tools.jackson.databind.JsonNode response(
            MockHttpServletRequestBuilder request, int status, int code) throws Exception {
        var result = mvc.perform(request).andReturn().getResponse();
        eq(result.getStatus(), status, "HTTP status");
        var body = golden.parse(result.getContentAsString(java.nio.charset.StandardCharsets.UTF_8));
        eq(body.get("code").intValue(), code, "business code");
        return body;
    }

    private static final List<String> MQ_TOPICS =
            List.of(
                    "after-sale-refund-requested",
                    "after-sale-stock-release",
                    "coupon-release",
                    "manual-refund-rejected",
                    "order-cancelled",
                    "order-created",
                    "order-refund-required",
                    "order-stock-consumed",
                    "recommendation-signal",
                    "seckill-stock-release");

    private static void assertStored(String topic) {
        var sample = golden.read("mq/" + topic);
        var rows =
                jdbc.queryForList(
                        """
                SELECT aggregate_type, aggregate_id, status, payload_json
                FROM message_outbox WHERE topic=?
                """,
                        topic);
        eq(rows.size(), 1, topic + " stored rows");
        var row = rows.getFirst();
        eq(
                row.get("aggregate_type"),
                sample.get("aggregateType").asText(),
                topic + " aggregate type");
        eq(row.get("aggregate_id"), sample.get("aggregateId").asText(), topic + " aggregate id");
        eq(row.get("status"), sample.get("status").intValue(), topic + " state");
        golden.assertMatch(
                sample.get("payload"), golden.parse(row.get("payload_json").toString()), topic);
    }

    @Test
    void mvcRegistersExactlyTheBaselineRoutes() throws Exception {
        var registered = new TreeSet<String>();
        var mappings = context.getBean(RequestMappingHandlerMapping.class).getHandlerMethods();
        mappings.forEach(
                (route, handler) -> {
                    if (!handler.getBeanType()
                            .getPackageName()
                            .equals("com.ecommerce.order.controller")) return;
                    for (var method : route.getMethodsCondition().getMethods()) {
                        for (String path : route.getPatternValues()) {
                            require(
                                    registered.add(method + " " + path),
                                    "duplicate route " + method + " " + path);
                        }
                    }
                });
        eq(registered, new TreeSet<>(GoldenJson.lines("routes.txt")), "HTTP method/path set");
    }
}
