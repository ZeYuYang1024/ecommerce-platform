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
import com.ecommerce.order.checkout.OrderCheckout;
import com.ecommerce.order.client.*;
import com.ecommerce.order.client.dto.*;
import com.ecommerce.order.consumer.*;
import com.ecommerce.order.controller.*;
import com.ecommerce.order.dto.request.*;
import com.ecommerce.order.entity.Order;
import com.ecommerce.order.lifecycle.OrderExpiryJob;
import com.ecommerce.order.lifecycle.OrderLifecycle;
import com.ecommerce.order.mapper.*;
import com.ecommerce.order.service.AfterSaleService;
import com.ecommerce.order.service.OrderFulfillmentService;

import org.apache.rocketmq.spring.core.RocketMQTemplate;
import org.apache.ibatis.executor.Executor;
import org.apache.ibatis.mapping.MappedStatement;
import org.apache.ibatis.plugin.*;
import org.apache.ibatis.session.*;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.TestInfo;
import org.mybatis.spring.SqlSessionTemplate;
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

import tools.jackson.databind.json.JsonMapper;

import java.math.*;
import java.sql.Connection;
import java.sql.SQLException;
import java.time.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.*;
import java.util.concurrent.locks.LockSupport;
import java.util.function.*;

public abstract class OrderMySqlFixture {
    static final int PENDING = 0, PAID = 1, CANCELLED = 4;
    protected static final long BUYER = 55, MERCHANT = 77, LONG_ID = 9007199254740993L;
    static final LocalDateTime CREATED = LocalDateTime.of(2025, 1, 2, 3, 4, 5);
    protected static final ThreadLocal<Consumer<Order>> beforeOrderInsert = new ThreadLocal<>();
    protected static final ThreadLocal<BiConsumer<String, Boolean>> hook = new ThreadLocal<>();
    protected static final List<String> links = new CopyOnWriteArrayList<>();
    protected static final List<String> evidenceCalls = new CopyOnWriteArrayList<>();
    private static final List<Write> writes = new CopyOnWriteArrayList<>();
    private static final ThreadLocal<TraceGate> raceGate = new ThreadLocal<>();
    private static String currentTest;

    @FunctionalInterface
    private interface TraceGate {
        void observe(Connection connection, String statement, boolean after);
    }

    private record LockEndpoint(long connectionId, String statement) {}


    private record Write(String statement, int rows) {}

    protected static List<Integer> updateCounts(String statement) {
        return writes.stream()
                .filter(write -> write.statement().equals(statement))
                .map(Write::rows)
                .toList();
    }

    protected static final AtomicInteger warehouseWrites = new AtomicInteger();
    protected static final AtomicInteger logisticsMode = new AtomicInteger();
    static final AtomicInteger couponMode = new AtomicInteger();
    protected static final AtomicInteger stockMode = new AtomicInteger();
    static DriverManagerDataSource ds;
    protected static JdbcTemplate jdbc;
    protected static JdbcTemplate independentJdbc;
    static OutboxService actualOutbox;
    static JsonMapper actualMapper;
    protected static OrderCheckout checkout;
    protected static OrderLifecycle lifecycle;
    protected static OrderLifecycle.Expiry expiry;
    static AfterSaleService sales;
    static OrderMapper mapper;
    protected static OrderExpiryJob job;
    protected static OrderPaidConsumer paidConsumer;
    static OrderFulfillmentService fulfill;
    protected static OrderCheckout.SeckillIntake seckill;
    protected static MockMvc mvc;
    protected static GenericWebApplicationContext context;
    static TimeZone originalTimeZone;
    static boolean sandboxVerified;
    static final GoldenJson golden = new GoldenJson();
    static final JsonMapper JSON = JsonMapper.builder().build();

    @org.springframework.context.annotation.Configuration
    @EnableTransactionManagement(proxyTargetClass = true)
    public static class Tx {}

    @org.springframework.context.annotation.Configuration
    @EnableWebMvc
    @ComponentScan(
            basePackages = {
                "com.ecommerce.order.controller",
                "com.ecommerce.order.checkout",
                "com.ecommerce.order.service",
                "com.ecommerce.order.consumer",
                "com.ecommerce.order.aftersale.interop",
                "com.ecommerce.order.fulfillment",
                "com.ecommerce.order.query",
                "com.ecommerce.order.internalapi",
                "com.ecommerce.order.lifecycle",
                "com.ecommerce.order.outbox",
                "com.ecommerce.order.outboxoperations"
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
            var gate = raceGate.get();
            if (gate != null) gate.observe(connection, label, false);
            var beforeInsert = beforeOrderInsert.get();
            if (beforeInsert != null
                    && shortName.equals("OrderMapper.insert")
                    && iv.getArgs()[1] instanceof Order order) {
                beforeInsert.accept(order);
            }
            Object result = iv.proceed();
            if (result instanceof Integer n) {
                if (ms.getSqlCommandType() != org.apache.ibatis.mapping.SqlCommandType.SELECT) {
                    writes.add(new Write(shortName, n));
                }
                System.out.printf(
                        "ROWS thread=%s conn=%s %s=%s%n",
                        Thread.currentThread().getName(), conn, shortName, n);
            }
            if (callback != null) callback.accept(label, true);
            if (gate != null) gate.observe(connection, label, true);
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

    protected static int count(String table) {
        return scalar("SELECT COUNT(*) FROM " + table);
    }

    protected static int countTopic(String topic) {
        return scalar("SELECT COUNT(*) FROM message_outbox WHERE topic=?", topic);
    }

    protected static int status(long id) {
        return scalar("SELECT status FROM `order` WHERE id=?", id);
    }

    static String key(long id) {
        return jdbc.queryForObject(
                "SELECT manual_refund_key FROM `order` WHERE id=?", String.class, id);
    }

    static int business(Throwable e) {
        return e instanceof BusinessException b ? b.getErrorCode().getCode() : 0;
    }

    protected static Throwable failure(Runnable r) {
        try {
            r.run();
            return null;
        } catch (Throwable e) {
            return e;
        }
    }

    protected static void checkFailure(Runnable r, int code) {
        Throwable e = failure(r);
        require(e != null && business(e) == code, "business=" + code + " observed " + e);
    }

    static OrderPaidMessage payment(String no) {
        return new OrderPaidMessage(no, PAID, CREATED.plusMinutes(1));
    }

    @BeforeEach
    protected void reset(TestInfo test) {
        currentTest = test.getTestClass().orElseThrow().getSimpleName() + "." + test.getDisplayName();
        clearFixtures();
        links.clear();
        writes.clear();
        evidenceCalls.clear();
        beforeOrderInsert.remove();
        hook.remove();
        golden.reset();
        logisticsMode.set(0);
        warehouseWrites.set(0);
        couponMode.set(0);
        stockMode.set(0);
    }

    protected static void seed(long id, String no, int status, LocalDateTime created) {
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

    protected static void item(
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

    protected static CreateOrderRequest request(String req, boolean coupon) {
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

    protected static SkuBatchVO sku(long id) {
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
    static void setup(org.junit.jupiter.api.TestInfo test) throws Exception {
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
        // A distinct DataSource key keeps observer queries outside the application's bound
        // transaction.
        independentJdbc =
                new JdbcTemplate(
                        new DriverManagerDataSource(
                                ds.getUrl(), ds.getUsername(), ds.getPassword()));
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
                                                .stream().map(OrderMySqlFixture::sku).toList()));
        when(product.getSpuIdsByMerchant(anyLong())).thenReturn(Result.ok(List.of(201L, 202L)));
        var logistics = mock(LogisticsClient.class);
        when(logistics.getFulfillmentSummary(anyList()))
                .thenAnswer(
                        a -> {
                            evidenceCalls.add(
                                    "logistics:"
                                            + TransactionSynchronizationManager
                                                    .isActualTransactionActive());
                            if (logisticsMode.get() == 1)
                                throw new IllegalStateException("fixture logistics unavailable");
                            if (logisticsMode.get() == 2)
                                return Result.fail(503, "fixture evidence unavailable");
                            if (logisticsMode.get() == 6) return null;
                            if (logisticsMode.get() == 7) return Result.ok(null);
                            if (logisticsMode.get() == 8) return Result.ok(List.of());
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
                            evidenceCalls.add(
                                    "warehouse:"
                                            + TransactionSynchronizationManager
                                                    .isActualTransactionActive());
                            warehouseWrites.incrementAndGet();
                            return switch (stockMode.get()) {
                                case 2 -> Result.fail(503, "fixture warehouse unavailable");
                                case 3 -> Result.ok(null);
                                case 4 -> throw new IllegalStateException("fixture warehouse transport");
                                case 5 -> null;
                                default -> Result.ok(stockMode.get() == 0);
                            };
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
        if (test.getTestClass().orElseThrow() == CheckoutV2MySqlTest.class) CheckoutV2MySqlTest.configure(ctx);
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
        ctx.registerBean(RocketMQTemplate.class, () -> mock(RocketMQTemplate.class));
        ctx.refresh();
        actualOutbox = ctx.getBean(OutboxService.class);
        actualMapper = ctx.getBean(JsonMapper.class);
        checkout = ctx.getBean(OrderCheckout.class);
        lifecycle = ctx.getBean(OrderLifecycle.class);
        expiry = ctx.getBean(OrderLifecycle.Expiry.class);
        sales = ctx.getBean(AfterSaleService.class);
        fulfill = ctx.getBean(OrderFulfillmentService.class);
        seckill = ctx.getBean(OrderCheckout.SeckillIntake.class);
        require(
                org.springframework.aop.support.AopUtils.isAopProxy(
                                ctx.getBean(OrderLifecycle.class))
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
            sandboxVerified = false;
            context = null;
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

    static long connectionId(Connection connection) {
        try (var statement = connection.createStatement();
                var rows = statement.executeQuery("SELECT CONNECTION_ID()")) {
            require(rows.next(), "MySQL did not report a connection ID");
            return rows.getLong(1);
        } catch (SQLException e) {
            throw new AssertionError("Cannot identify the JDBC connection executing the lock statement", e);
        }
    }

    static boolean matchingLockWait(long requester, long blocker) {
        return Boolean.TRUE.equals(independentJdbc.queryForObject(
                "CALL order_phase1_sandbox.match_innodb_wait(?, ?)",
                Boolean.class,
                requester,
                blocker));
    }

    static boolean awaitLockWait(long requester, long blocker, Future<?> waiter) {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(4);
        while (!waiter.isDone() && !Thread.currentThread().isInterrupted()
                && System.nanoTime() < deadline) {
            if (matchingLockWait(requester, blocker)) return true;
            // Allow InnoDB transaction metadata to refresh before sampling it again.
            LockSupport.parkNanos(TimeUnit.MILLISECONDS.toNanos(150));
        }
        return false;
    }

    protected static record Race(Throwable winner, Throwable loser) {}

    protected static Race race(
            Runnable winner,
            Predicate<String> holdAfter,
            Runnable loser,
            Predicate<String> signalBefore)
            throws Exception {
        var entered = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        var attempted = new CountDownLatch(1);
        var blocking = new AtomicReference<LockEndpoint>();
        var requesting = new AtomicReference<LockEndpoint>();
        ExecutorService pool = Executors.newFixedThreadPool(2);
        try {
            var a = raceWorker(pool, "race-winner", winner, (connection, sql, after) -> {
                if (after && blocking.get() == null && holdAfter.test(sql)) {
                    blocking.set(new LockEndpoint(connectionId(connection), sql));
                    entered.countDown();
                    await(release);
                }
            });
            await(entered);
            var b = raceWorker(pool, "race-loser", loser, (connection, sql, after) -> {
                if (!after && requesting.get() == null && signalBefore.test(sql)) {
                    requesting.set(new LockEndpoint(connectionId(connection), sql));
                    attempted.countDown();
                }
            });
            try {
                await(attempted);
                var waiter = requesting.get();
                var blocker = blocking.get();
                if (!awaitLockWait(waiter.connectionId(), blocker.connectionId(), b)) {
                    throw new AssertionError(
                            "No matching InnoDB wait for " + currentTest + " requester=" + waiter
                                    + " blocker=" + blocker + " waiterFinished=" + b.isDone()
                                    + " waits=" + independentJdbc.queryForList(
                                            "SELECT * FROM performance_schema.data_lock_waits"));
                }
                System.out.printf(
                        "LOCK_WAIT observed=1 test=%s requester=%d blocker=%d waitingSql=%s holdingSql=%s%n",
                        currentTest, waiter.connectionId(), blocker.connectionId(),
                        waiter.statement(), blocker.statement());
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

    private static Future<Throwable> raceWorker(
            ExecutorService pool, String name, Runnable action, TraceGate gate) {
        return pool.submit(() -> {
            Thread.currentThread().setName(name);
            raceGate.set(gate);
            try {
                return failure(action);
            } finally {
                raceGate.remove();
            }
        });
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
}
