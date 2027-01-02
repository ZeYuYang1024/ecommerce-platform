package com.ecommerce.coupon.checkout;

import com.ecommerce.common.checkout.CheckoutV2.*;
import com.ecommerce.common.result.BusinessException;
import com.ecommerce.common.result.Result;
import com.ecommerce.coupon.service.impl.CouponServiceImpl;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.*;
import org.springframework.mock.env.MockEnvironment;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.transaction.annotation.EnableTransactionManagement;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.server.ResponseStatusException;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.*;
import java.util.concurrent.*;

import static com.ecommerce.common.checkout.CheckoutV2.*;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

@EnabledIfEnvironmentVariable(named="COUPON_SANDBOX_PORT", matches="[0-9]{1,5}")
class CouponCheckoutMySqlTest {
    @EnableTransactionManagement
    static class Transactions {}

    private AnnotationConfigApplicationContext context;
    private CouponLedger ledger;
    private CouponBranches branches;
    private JdbcTemplate db;
    private LegacyCoupons legacy;
    private OrderFacts facts;
    private final String token = UUID.randomUUID().toString();
    private final MockEnvironment env = new MockEnvironment().withProperty("checkout.v2.enabled","true")
            .withProperty("checkout.v2.tokens.coupon-order-source",token)
            .withProperty("checkout.v2.tokens.coupon-order-outcome",token);
    private final QuoteRequest request = new QuoteRequest(701,901,new BigDecimal("20"),Map.of(7L,new BigDecimal("10")));

    @BeforeEach
    void setup() {
        var ds = new DriverManagerDataSource("jdbc:mysql://127.0.0.1:" + System.getenv("COUPON_SANDBOX_PORT")
                + "/ecommerce_coupon?allowPublicKeyRetrieval=true&useSSL=false&serverTimezone=Asia/Shanghai",
                "coupon_it",System.getenv("COUPON_SANDBOX_PASSWORD"));
        db = new JdbcTemplate(ds);
        assertEquals(System.getenv("COUPON_SANDBOX_TOKEN"),db.queryForObject("SELECT token FROM sandbox_guard",String.class));
        for (String table : List.of("checkout_branch","checkout_legacy_coupon","checkout_coupon_inbox")) {
            db.update("DELETE FROM " + table);
        }
        db.update("UPDATE checkout_coupon_gate SET release_enabled=1");
        db.update("UPDATE user_coupon SET status=0,order_no=NULL,used_at=NULL WHERE id=901");
        db.update("""
                UPDATE coupon_template SET status=1,merchant_id=NULL,discount_amount=1,min_amount=0,
                type='FLAT',discount_rate=NULL,end_time=NULL WHERE id=1
                """);
        context = new AnnotationConfigApplicationContext();
        context.setEnvironment(env);
        var manager = new DataSourceTransactionManager(ds);
        context.registerBean(JdbcTemplate.class,() -> db);
        context.registerBean(DataSourceTransactionManager.class,() -> manager);
        context.register(Transactions.class,CouponLedger.class,CouponBranches.class);
        context.refresh();
        ledger = context.getBean(CouponLedger.class);
        branches = context.getBean(CouponBranches.class);
        facts = mock(OrderFacts.class);
        legacy = new LegacyCoupons(db,new TransactionTemplate(manager),ledger,facts,env);
    }

    @AfterEach
    void stop() {
        if (context != null) context.close();
    }

    private Prepare prepare(String no, Quote q) {
        return new Prepare(identify(no,no,701,null,q),null,q);
    }

    private Outcome outcome(String no,long revision,Target target,boolean refund) {
        boolean cancelled = target == Target.CANCELLED_AFTER_PAY || target == Target.CANCELLED_UNPAID;
        boolean paid = target == Target.PAID || target == Target.CANCELLED_AFTER_PAY;
        return new Outcome(no,no,701,revision,target,paid,cancelled,cancelled,901L,200,new BigDecimal("17"),
                refund ? "MANUAL" : null,refund ? new BigDecimal("17") : BigDecimal.ZERO,refund,
                refund ? Set.of("r1") : Set.of());
    }

    @Test
    void lockRepricesAndPreservesRejectionAndTombstone() {
        db.update("UPDATE coupon_template SET merchant_id=7,type='DISCOUNT',discount_rate=0.85");
        Quote q = ledger.quote(request);
        assertEquals(new BigDecimal("1.50"),q.discount());
        var p = prepare("A",q);
        db.update("UPDATE coupon_template SET min_amount=1");
        var rejection = branches.prepare(p);
        assertEquals(State.REJECTED,rejection.state());
        db.update("UPDATE coupon_template SET min_amount=0");
        assertEquals(rejection,branches.prepare(p));
        var abort = new Abort(p.identity(),2);
        assertTrue(branches.abort(abort).seals(abort));
        assertEquals(State.ABORTED,branches.prepare(p).state());
        var b = prepare("B",q);
        var empty = new Abort(b.identity(),1);
        assertTrue(branches.abort(empty).seals(empty));
        assertEquals(State.ABORTED,branches.prepare(b).state());
        assertEquals(0,ledger.binding(901,false).status());
        db.update("UPDATE coupon_template SET end_time=UTC_TIMESTAMP()+INTERVAL 8 HOUR");
        assertEquals(State.REJECTED,branches.prepare(prepare("C",q)).state());
        assertThrows(BusinessException.class,() -> ledger.quote(request));
    }

    @Test
    void raceAndReplay() throws Exception {
        Quote q = ledger.quote(request);
        var a = prepare("A",q);
        var b = prepare("B",q);
        try (var pool = Executors.newFixedThreadPool(3)) {
            var start = new CyclicBarrier(3);
            var results = List.of(a,b,a).stream().map(p -> pool.submit(() -> {
                start.await(5,TimeUnit.SECONDS);
                return branches.prepare(p);
            })).toList();
            Receipt first = results.getFirst().get(10,TimeUnit.SECONDS);
            assertEquals(first,results.getLast().get());
            Receipt second = results.get(1).get();
            assertEquals(Set.of(State.HELD,State.REJECTED),Set.of(first.state(),second.state()));
            var winner = first.state() == State.HELD ? a : b;
            assertTrue(branches.prepare(winner).confirms(winner));
            assertEquals(winner.identity().orderNo(),ledger.binding(901,false).order());
            var other = new Prepare(identify("other",winner.identity().orderNo(),701,null,q),null,q);
            assertThrows(ResponseStatusException.class,() -> branches.prepare(other));
            var abort = new Abort(winner.identity(),2);
            db.update("UPDATE checkout_coupon_gate SET release_enabled=0");
            assertThrows(ResponseStatusException.class,() -> branches.abort(abort));
            db.update("UPDATE checkout_coupon_gate SET release_enabled=1");
            assertTrue(branches.abort(abort).seals(abort));
            assertNull(ledger.binding(901,false).used());
        }
    }

    @Test
    void lastCancellationSurvivesReuseAndStaleMessages() {
        var p = prepare("A",ledger.quote(request));
        branches.prepare(p);
        var last = outcome("A",5,Target.CANCELLED_AFTER_PAY,true);
        var ack = branches.apply(last);
        assertTrue(ack.confirms(last,Asset.COUPON));
        assertNull(ledger.binding(901,false).order());
        var b = prepare("B",ledger.quote(request));
        branches.prepare(b);
        assertEquals(ack,branches.apply(last));
        branches.apply(outcome("A",2,Target.PAID,false));
        assertThrows(ResponseStatusException.class,() -> branches.apply(outcome("A",5,Target.PAID,true)));
        assertThrows(ResponseStatusException.class,() -> branches.abort(new Abort(p.identity(),1)));
        branches.apply(outcome("B",3,Target.MANUAL_FULL_BEFORE_ACCEPT,true));
        assertEquals("B",ledger.binding(901,false).order());
        assertEquals(State.SPENT,branches.get(b.identity().branchKey()).state());
        var raw = new CouponServiceImpl(null,null,db);
        assertThrows(BusinessException.class,() -> raw.release(901L,"B"));
        assertThrows(BusinessException.class,() -> raw.use(901L,"B"));
    }

    @Test
    void writeFailureAndDriftNeverProduceProof() {
        var p = prepare("A",ledger.quote(request));
        db.execute("CREATE TRIGGER fail_write BEFORE UPDATE ON checkout_branch FOR EACH ROW "
                + "SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT='injected'");
        try {
            assertThrows(org.springframework.dao.DataAccessException.class,() -> branches.prepare(p));
        } finally {
            db.execute("DROP TRIGGER fail_write");
        }
        assertNull(ledger.binding(901,false).order());
        assertEquals(0,db.queryForObject("SELECT COUNT(*) FROM checkout_branch",Integer.class));
        branches.prepare(p);
        db.update("UPDATE user_coupon SET order_no='Other'");
        assertThrows(ResponseStatusException.class,() -> branches.abort(new Abort(p.identity(),2)));
        assertEquals(State.HELD,branches.get(p.identity().branchKey()).state());
    }

    private Source source(String no,Phase phase) {
        String hash = hash(List.of("legacy-v1",no,"701","g","COUPON","901","901"));
        return new Source(no,701,Origin.LEGACY,phase,"g",null,null,null,Map.of(Asset.COUPON,hash),901L,0);
    }

    @Test
    void staleReadyCannotPassSealAndUnknownMessagesWait() {
        for (String no : List.of("A","B")) {
            var ready = source(no,Phase.LEGACY_READY);
            var failed = source(no,Phase.FAILED);
            when(facts.source(no,token)).thenReturn(Result.ok(ready));
            if (no.equals("A")) legacy.use(no,901,"g");
            var c = LegacyCoupons.command(failed,"g");
            when(facts.source(no,token)).thenReturn(Result.ok(failed));
            assertEquals(c,legacy.seal(c));
            when(facts.source(no,token)).thenReturn(Result.ok(ready));
            assertThrows(ResponseStatusException.class,() -> legacy.use(no,901,"g"));
        }
        legacy.enqueue("C",901);
        legacy.retry();
        assertEquals("PENDING",db.queryForObject("SELECT state FROM checkout_coupon_inbox",String.class));
        when(facts.source("C",token)).thenReturn(Result.ok(source("C",Phase.LEGACY_READY)));
        legacy.use("C",901,"g");
        when(facts.source("C",token)).thenReturn(Result.ok(source("C",Phase.CREATED)));
        var snapshot = new com.ecommerce.common.dto.OrderMemberVO();
        snapshot.setOrderNo("C");
        snapshot.setUserId(701L);
        snapshot.setStatus(5);
        when(facts.snapshot("C")).thenReturn(Result.ok(snapshot));
        when(facts.outcome("C",token)).thenReturn(Result.ok(outcome("C",3,Target.CANCELLED_UNPAID,false)));
        db.update("UPDATE checkout_coupon_inbox SET next_try=NOW()");
        legacy.retry();
        assertEquals("DONE",db.queryForObject("SELECT state FROM checkout_coupon_inbox",String.class));
        assertNull(ledger.binding(901,false).order());
    }

    private record Inbox(String state, int attempts, LocalDateTime nextTry) {}

    private Inbox inbox(String no) {
        return db.queryForObject("""
                SELECT state,attempts,next_try FROM checkout_coupon_inbox WHERE order_no=? AND resource_id=901
                """,(rs,n) -> new Inbox(rs.getString(1),rs.getInt(2),rs.getObject(3,LocalDateTime.class)),no);
    }

    @Test
    void retryIsolatesFailuresAndDuplicateEnqueuePreservesBackoffAndCompletion() {
        when(facts.source("success",token)).thenReturn(Result.ok(source("success",Phase.LEGACY_READY)));
        legacy.use("success",901,"g");
        var held = ledger.binding(901,false);
        assertEquals(1,held.status());
        assertEquals("success",held.order());
        when(facts.source("failure",token)).thenThrow(new IllegalStateException("source unavailable"));
        when(facts.source("success",token)).thenReturn(Result.ok(source("success",Phase.CREATED)));
        var snapshot = new com.ecommerce.common.dto.OrderMemberVO();
        snapshot.setOrderNo("success");
        snapshot.setUserId(701L);
        snapshot.setStatus(com.ecommerce.common.constant.OrderStatus.CANCELLED);
        when(facts.snapshot("success")).thenReturn(Result.ok(snapshot));
        clearInvocations(facts);

        for (String no : List.of("success","failure","future","done")) legacy.enqueue(no,901);
        db.update("""
                UPDATE checkout_coupon_inbox SET attempts=2,
                    state=IF(order_no='done','DONE','PENDING'),
                    next_try=CASE order_no
                        WHEN 'failure' THEN NOW(6)-INTERVAL 2 MINUTE
                        WHEN 'success' THEN NOW(6)-INTERVAL 1 MINUTE
                        WHEN 'future' THEN NOW(6)+INTERVAL 1 HOUR
                        WHEN 'done' THEN NOW(6)-INTERVAL 3 MINUTE END
                WHERE resource_id=901
                """);
        var future = inbox("future");
        var done = inbox("done");
        String deadline = "SELECT NOW(6)+INTERVAL 30 SECOND";
        var earliest = db.queryForObject(deadline,LocalDateTime.class);
        legacy.retry();
        var latest = db.queryForObject(deadline,LocalDateTime.class);

        var calls = inOrder(facts);
        calls.verify(facts).source("failure",token);
        calls.verify(facts).source("success",token);
        calls.verify(facts).snapshot("success");
        verifyNoMoreInteractions(facts);
        var failure = inbox("failure");
        var success = inbox("success");
        assertEquals("PENDING",failure.state());
        assertEquals(3,failure.attempts());
        assertFalse(failure.nextTry().isBefore(earliest));
        assertFalse(failure.nextTry().isAfter(latest));
        assertEquals("DONE",success.state());
        assertEquals(3,success.attempts());
        var released = ledger.binding(901,false);
        assertEquals(0,released.status());
        assertNull(released.order());
        assertEquals(future,inbox("future"));
        assertEquals(done,inbox("done"));

        legacy.enqueue("failure",901);
        legacy.enqueue("success",901);
        assertEquals(failure,inbox("failure"));
        assertEquals(success,inbox("success"));
    }

    @Test
    void missingWrongOperationOrDuplicateCredentialsDenied() {
        var auth = new CheckoutAuth(env.withProperty("checkout.v2.tokens.order-coupon-prepare",token));
        var http = new MockHttpServletRequest();
        assertThrows(ResponseStatusException.class,() -> auth.require(http,"prepare"));
        http.addHeader(TOKEN,token);
        auth.require(http,"prepare");
        assertThrows(ResponseStatusException.class,() -> auth.require(http,"abort"));
        http.addHeader(TOKEN,token);
        assertThrows(ResponseStatusException.class,() -> auth.require(http,"prepare"));
    }

    @Test
    void realHttpAndFeignUseDedicatedTokens() throws Exception {
        var mockOrder = com.sun.net.httpserver.HttpServer.create(new java.net.InetSocketAddress("127.0.0.1",0),0);
        var json = tools.jackson.databind.json.JsonMapper.builder().build();
        mockOrder.createContext(ROOT + "/sources/L",exchange -> {
            byte[] bytes = json.writeValueAsBytes(Result.ok(source("L",Phase.LEGACY_READY)));
            exchange.getResponseHeaders().set("Content-Type","application/json");
            exchange.sendResponseHeaders(token.equals(exchange.getRequestHeaders().getFirst(TOKEN)) ? 200 : 403,bytes.length);
            try (var out = exchange.getResponseBody()) { out.write(bytes); }
        });
        mockOrder.start();
        var app = new org.springframework.boot.SpringApplication(com.ecommerce.coupon.CouponApplication.class);
        String url = ((DriverManagerDataSource) db.getDataSource()).getUrl();
        try (var server = app.run("--server.port=0","--server.address=127.0.0.1",
                "--spring.cloud.nacos.discovery.enabled=false","--spring.cloud.discovery.enabled=false",
                "--spring.boot.admin.client.enabled=false","--spring.cloud.service-registry.auto-registration.enabled=false",
                "--spring.autoconfigure.exclude=org.apache.rocketmq.spring.autoconfigure.RocketMQAutoConfiguration",
                "--spring.datasource.url=" + url,"--spring.datasource.username=coupon_it",
                "--spring.datasource.password=${COUPON_SANDBOX_PASSWORD}",
                "--checkout.v2.enabled=true","--checkout.v2.order-url=http://127.0.0.1:" + mockOrder.getAddress().getPort(),
                "--checkout.v2.tokens.order-coupon-legacy=" + token,"--checkout.v2.tokens.coupon-order-source=" + token,
                "--checkout.v2.tokens.order-coupon-quote=" + token,"--checkout.v2.tokens.order-coupon-prepare=" + token)) {
            String base = "http://127.0.0.1:" + server.getEnvironment().getProperty("local.server.port");
            try (var client = java.net.http.HttpClient.newHttpClient()) {
                var response = java.net.http.HttpResponse.BodyHandlers.ofString();
                var quote = post(base + QUOTE,json.writeValueAsString(request));
                assertEquals(403,client.send(quote.build(),response).statusCode());
                var result = client.send(quote.header(TOKEN,token).build(),response);
                assertEquals(200,result.statusCode());
                Quote q = json.treeToValue(json.readTree(result.body()).get("data"),Quote.class);
                assertEquals(ledger.quote(request),q);
                var p = prepare("A",q);
                var prepare = post(base + ROOT + "/branches/" + p.identity().branchKey() + "/prepare",
                        json.writeValueAsString(p)).header(TOKEN,token);
                var held = client.send(prepare.build(),response);
                assertEquals(200,held.statusCode());
                assertTrue(json.treeToValue(json.readTree(held.body()).get("data"),Receipt.class).confirms(p));
                branches.abort(new Abort(p.identity(),1));
                var use = post(base + "/api/v1/internal/coupons/use","{\"userCouponId\":901,\"orderNo\":\"L\"}")
                        .header(TOKEN,token);
                assertEquals(403,client.send(use.build(),response).statusCode());
                var applied = client.send(use.header("X-Checkout-Generation","g").build(),response);
                assertEquals(200,applied.statusCode());
                assertEquals("L",ledger.binding(901,false).order());
            }
        } finally {
            mockOrder.stop(0);
        }
    }

    private java.net.http.HttpRequest.Builder post(String url,String body) {
        return java.net.http.HttpRequest.newBuilder(java.net.URI.create(url)).timeout(java.time.Duration.ofSeconds(10))
                .header("Content-Type","application/json").POST(java.net.http.HttpRequest.BodyPublishers.ofString(body));
    }

    @Test
    void forgedPriceWrongOwnerAndPureCouponZeroRejected() {
        var q = ledger.quote(request);
        var forged = new Quote(request,q.templateId(),q.ruleHash(),BigDecimal.TEN,q.validUntil());
        assertEquals(State.REJECTED,branches.prepare(prepare("wrongPrice",forged)).state());
        var wrong = new QuoteRequest(702,901,BigDecimal.TEN,Map.of());
        assertThrows(BusinessException.class,() -> ledger.quote(wrong));
        db.update("UPDATE coupon_template SET discount_amount=25");
        assertEquals(State.REJECTED,branches.prepare(prepare("zero",ledger.quote(request))).state());
        assertEquals(0,ledger.binding(901,false).status());
    }

    @Test
    void legacyCannotTouchV2EvenWithCorrectOrderAndCoupon() {
        var a = prepare("A",ledger.quote(request));
        branches.prepare(a);
        var s = new Source("A",701,Origin.V2,Phase.ACCEPTED,null,"A",Decision.COMMIT,1L,
                Map.of(Asset.COUPON,a.identity().payloadHash()),901L,0);
        when(facts.source("A",token)).thenReturn(Result.ok(s));
        assertThrows(ResponseStatusException.class,() -> legacy.release("A",901,"g"));
        assertThrows(ResponseStatusException.class,() -> legacy.use("A",901,"g"));
        legacy.enqueue("A",901);
        legacy.retry();
        assertEquals("A",ledger.binding(901,false).order());
        assertEquals(State.HELD,branches.get(a.identity().branchKey()).state());
    }

    @Test
    void cancelledLegacyReplayDoesNotFreeNewBinding() {
        when(facts.source("L",token)).thenReturn(Result.ok(source("L",Phase.LEGACY_READY)));
        assertThrows(ResponseStatusException.class,() -> legacy.use("L",901,"wrong"));
        legacy.use("L",901,"g");
        var snapshot = new com.ecommerce.common.dto.OrderMemberVO();
        snapshot.setOrderNo("L");
        snapshot.setUserId(701L);
        snapshot.setStatus(4);
        when(facts.snapshot("L")).thenReturn(Result.ok(snapshot));
        when(facts.source("L",token)).thenReturn(Result.ok(source("L",Phase.CREATED)));
        legacy.release("L",901,"g");
        branches.prepare(prepare("B",ledger.quote(request)));
        legacy.release("L",901,"g");
        assertEquals("B",ledger.binding(901,false).order());
    }
}
