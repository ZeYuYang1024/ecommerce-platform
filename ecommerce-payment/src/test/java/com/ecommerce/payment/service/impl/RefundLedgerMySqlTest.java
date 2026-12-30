package com.ecommerce.payment.service.impl;

import com.baomidou.mybatisplus.core.MybatisConfiguration;
import com.baomidou.mybatisplus.core.toolkit.GlobalConfigUtils;
import com.baomidou.mybatisplus.spring.MybatisSqlSessionFactoryBean;
import com.ecommerce.common.checkout.CheckoutV2;
import com.ecommerce.common.checkout.CheckoutV2.*;
import com.ecommerce.common.config.MetaObjectHandlerConfig;
import com.ecommerce.common.config.MybatisPlusConfig;
import com.ecommerce.common.dto.AfterSaleRefundRequest;
import com.ecommerce.common.dto.CompensationRefundRequest;
import com.ecommerce.common.dto.OrderRefundedMessage;
import com.ecommerce.common.outbox.OutboxMapper;
import com.ecommerce.common.outbox.OutboxServiceImpl;
import com.ecommerce.common.result.Result;
import com.ecommerce.common.exception.GlobalExceptionHandler;
import com.ecommerce.payment.controller.PaymentController;
import com.ecommerce.payment.controller.CheckoutRefundController;
import com.ecommerce.common.dto.OrderInternalVO;
import com.ecommerce.payment.client.OrderClient;
import com.ecommerce.payment.dto.request.PayRequest;
import com.ecommerce.payment.entity.Payment;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;
import com.ecommerce.payment.mapper.PaymentMapper;
import com.ecommerce.payment.mapper.RefundMapper;
import com.ecommerce.payment.service.RefundLedger;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.mybatis.spring.SqlSessionTemplate;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.aop.framework.ProxyFactory;
import org.springframework.transaction.interceptor.TransactionInterceptor;
import org.springframework.transaction.annotation.AnnotationTransactionAttributeSource;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.json.JsonMapper;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.Executors;

import static org.assertj.core.api.Assertions.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@EnabledIfEnvironmentVariable(named = "PAYMENT_TEST_PORT", matches = "[0-9]{4,5}")
class RefundLedgerMySqlTest {
    private final String token = UUID.randomUUID().toString();
    private final OrderClient orders = mock(OrderClient.class);
    private JdbcTemplate jdbc;
    private PaymentServiceImpl service;
    private RefundLedger ledger;
    private TransactionTemplate transactions;

    @BeforeEach
    void setup() throws Exception {
        var ds = new DriverManagerDataSource("jdbc:mysql://127.0.0.1:" +
                System.getenv("PAYMENT_TEST_PORT") + "/payment_test", "root", "");
        jdbc = new JdbcTemplate(ds);
        var configuration = new MybatisConfiguration();
        var factory = new MybatisSqlSessionFactoryBean();
        factory.setDataSource(ds);
        factory.setConfiguration(configuration);
        factory.setPlugins(new MybatisPlusConfig().mybatisPlusInterceptor());
        factory.setGlobalConfig(GlobalConfigUtils.defaults()
                .setMetaObjectHandler(new MetaObjectHandlerConfig().metaObjectHandler()));
        var sessions = new SqlSessionTemplate(factory.getObject());
        configuration.addMapper(OutboxMapper.class);
        configuration.addMapper(RefundMapper.class);
        configuration.addMapper(PaymentMapper.class);
        var json = JsonMapper.builder().build();
        var outbox = new OutboxServiceImpl(sessions.getMapper(OutboxMapper.class), json::writeValueAsString);
        ledger = new RefundLedger(jdbc, json::writeValueAsString, (order, credential) -> {
            assertThat(TransactionSynchronizationManager.isActualTransactionActive()).isFalse();
            assertThat(credential).isEqualTo(token);
            if ("H".equals(order)) {
                return Result.ok(new Source(order, 701, Origin.HISTORICAL, Phase.CREATED, null,
                        null, null, null, Map.of(), null, 0));
            }
            return Result.ok(new Source(order, 701, Origin.V2, Phase.ACCEPTED, null, "intent",
                    order.equals("open") ? Decision.OPEN : Decision.COMMIT, 1L, Map.of(), null, 0));
        }, token, true, UUID.randomUUID().toString(), UUID.randomUUID().toString());
        service = new PaymentServiceImpl(sessions.getMapper(PaymentMapper.class),
                sessions.getMapper(RefundMapper.class), orders, outbox);
        var manager = new DataSourceTransactionManager(ds);
        transactions = new TransactionTemplate(manager);
        var interceptor = new TransactionInterceptor();
        interceptor.setTransactionManager(manager);
        interceptor.setTransactionAttributeSource(new AnnotationTransactionAttributeSource());
        var proxy = new ProxyFactory(ledger);
        proxy.addAdvice(interceptor);
        ledger = (RefundLedger) proxy.getProxy();
        service.configure(ledger, manager);
        jdbc.execute("DROP TRIGGER IF EXISTS reject_event");
        for (String table : new String[]{"checkout_refund_attempt","checkout_refund_evidence",
                "refund","payment","message_outbox"}) jdbc.update("DELETE FROM " + table);
        jdbc.update("""
                INSERT INTO payment(id,payment_no,order_no,order_id,user_id,amount,status)
                VALUES (1,'payA','A',1,701,17,1),(2,'payB','B',2,701,0,1)
                """);
    }

    @Test
    void buyerQueriesAreIsolatedOnBothRoutes() throws Exception {
        assertThat(jdbc.update("UPDATE payment SET user_id = 702 WHERE order_no = 'B'")).isOne();
        MockMvc mvc = MockMvcBuilders.standaloneSetup(new PaymentController(service))
                .setControllerAdvice(new GlobalExceptionHandler()).build();

        for (String route : new String[]{"/api/v1/payment/{orderNo}", "/api/v1/payment/orders/{orderNo}"}) {
            assertOwnPayment(mvc, route, 701, "A", "payA");
            assertOwnPayment(mvc, route, 702, "B", "payB");
            assertPaymentNotFound(mvc, route, 701, "B");
            assertPaymentNotFound(mvc, route, 702, "A");
            assertPaymentNotFound(mvc, route, 701, "missing");
            assertPaymentNotFound(mvc, route, 702, "missing");
        }
    }

    private void assertOwnPayment(MockMvc mvc, String route, int buyer, String order, String payment) throws Exception {
        mvc.perform(get(route, order).header("X-User-Id", buyer))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(200))
                .andExpect(jsonPath("$.data.userId").value(buyer))
                .andExpect(jsonPath("$.data.orderNo").value(order))
                .andExpect(jsonPath("$.data.paymentNo").value(payment));
    }

    private void assertPaymentNotFound(MockMvc mvc, String route, int buyer, String order) throws Exception {
        mvc.perform(get(route, order).header("X-User-Id", buyer))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(50010001))
                .andExpect(jsonPath("$.message").value("支付记录不存在"))
                .andExpect(jsonPath("$.data").doesNotHaveJsonPath());
    }

    private AfterSaleRefundRequest manual(String key, int amount) {
        return new AfterSaleRefundRequest(null, 1L, "A", 701L, "refund", 0, BigDecimal.valueOf(amount), key);
    }

    @Test
    void partialThenFullAndMultipleLinks() {
        service.refundAfterSale(manual("A:bad", 18));
        assertThat(ledger.page(null, 0, 100).items()).isEmpty();
        assertThat(count("checkout_refund_attempt")).isOne();
        service.refundAfterSale(manual("A:first", 3));
        service.refundAfterSale(manual("A:second", 4));
        service.refundAfterSale(manual("A:third", 10));
        var first = ledger.page("A", 0, 2);
        assertThat(first.items()).hasSize(2);
        assertThat(first.items().getLast().cumulativeRefundAmount()).isEqualByComparingTo("7");
        var last = ledger.page(null, Long.parseLong(first.nextCursor()), 2);
        assertThat(last.nextCursor()).isNull();
        assertThat(last.items().getFirst().refundType()).isEqualTo(RefundType.FULL);
        jdbc.update("UPDATE refund SET id=9223372036854775806 WHERE amount=3");
        service.refundCompensation(new CompensationRefundRequest("A", "cancel"));
        service.refundCompensation(new CompensationRefundRequest("A", "retry", true));
        service.refundAfterSale(new AfterSaleRefundRequest(9L, 1L, "A", 701L, "sale", 2, null));
        var full = ledger.page("A", 0, 100).items().getLast();
        assertThat(full.associations()).extracting(Association::origin)
                .containsExactly("MANUAL", "COMPENSATION", "AFTER_SALE");
        assertThat(full.originalMessage()).isEqualTo(jdbc.queryForObject(
                "SELECT payload_json FROM message_outbox WHERE aggregate_id='A:third'", String.class));
        assertThat(count("refund")).isEqualTo(3);
        assertThat(ledger.page("B", 0, 100).items()).isEmpty();
    }

    @Test
    void rollbackAndZero() {
        jdbc.execute("CREATE TRIGGER reject_event BEFORE INSERT ON message_outbox FOR EACH ROW " +
                "SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT='injected'");
        var request = new CompensationRefundRequest("B", "cancel");
        assertThatThrownBy(() -> service.refundCompensation(request)).isInstanceOf(RuntimeException.class);
        assertThat(count("refund") + count("checkout_refund_evidence") + count("checkout_refund_attempt")).isZero();
        assertThat(jdbc.queryForObject("SELECT status FROM payment WHERE id=2", Integer.class)).isOne();
        jdbc.execute("DROP TRIGGER reject_event");
        service.refundCompensation(request);
        var fact = ledger.page("B", 0, 100).items().getFirst();
        assertThat(fact.paidAmount()).isZero();
        assertThat(fact.refundType()).isEqualTo(RefundType.FULL);
    }

    @Test
    void concurrencyAndSource() throws Exception {
        assertThatThrownBy(() -> service.refundCompensation(new CompensationRefundRequest("open", "")))
                .isInstanceOf(IllegalStateException.class);
        assertThatThrownBy(() -> ledger.verify("A", 702L)).isInstanceOf(IllegalStateException.class);
        try (var pool = Executors.newFixedThreadPool(2)) {
            var one = pool.submit(() -> service.refundAfterSale(manual("A:m", 5)));
            var two = pool.submit(() -> service.refundAfterSale(manual("A:m", 5)));
            one.get();
            two.get();
        }
        assertThat(count("refund")).isOne();
        assertThat(count("checkout_refund_evidence")).isOne();
        assertThat(count("message_outbox")).isOne();
    }

    @Test
    void failedCompensationCanSucceedAndOutboxPurgeDoesNotRepeatPartial() {
        var retry = new CompensationRefundRequest("B", "cancel");
        jdbc.update("UPDATE payment SET status=0 WHERE id=2");
        assertThatThrownBy(() -> service.refundCompensation(retry))
                .isInstanceOf(com.ecommerce.common.result.BusinessException.class);
        assertThat(count("checkout_refund_attempt")).isOne();
        assertThat(count("message_outbox")).isZero();
        jdbc.update("UPDATE payment SET status=1 WHERE id=2");
        service.refundCompensation(retry);
        assertThat(count("checkout_refund_attempt")).isEqualTo(2);
        assertThat(ledger.page("B", 0, 10).items()).hasSize(1);
        service.refundAfterSale(manual("A:partial", 2));
        jdbc.update("DELETE FROM message_outbox");
        service.refundAfterSale(manual("A:partial", 2));
        assertThat(count("refund")).isEqualTo(2);
        assertThat(ledger.page("A", 0, 10).items()).hasSize(1);
    }

    @Test
    void captureAndManualFullBeforeOrderAcceptsPayment() {
        var order = new OrderInternalVO();
        order.setId(3L);
        order.setStatus(0);
        order.setTotalAmount(BigDecimal.TEN);
        order.setOrderNo("C");
        order.setUserId(701L);
        when(orders.getOrderByOrderNo("C", 701L)).thenReturn(Result.ok(order));
        var request = new PayRequest();
        request.setOrderNo("C");
        request.setAmount(BigDecimal.TEN);
        var payment = service.pay(701L, request);
        service.refundAfterSale(new AfterSaleRefundRequest(null, 3L, "C", 701L, "manual", 0,
                BigDecimal.TEN, "C:full"));
        var fact = ledger.page("C", 0, 100).items().getFirst();
        assertThat(fact.paymentNo()).isEqualTo(payment.getPaymentNo());
        assertThat(fact.associations()).containsExactly(new Association("C:full", null, "C:full", null, "MANUAL"));
        assertThat(fact.refundType()).isEqualTo(RefundType.FULL);
        assertThat(count("message_outbox")).isEqualTo(2);
    }

    @Test
    void afterSaleRetriesUseSeparateAttempts() {
        service.refundAfterSale(new AfterSaleRefundRequest(9L, 1L, "A", 701L, "sale", 1, BigDecimal.ONE));
        service.refundAfterSale(new AfterSaleRefundRequest(9L, 1L, "A", 701L, "sale", 2, null));
        assertThat(count("checkout_refund_attempt")).isEqualTo(2);
        var fact = ledger.page("A", 0, 100).items().getFirst();
        assertThat(fact.associations()).containsExactly(new Association("9:2", 9L, null, 2, "AFTER_SALE"));
    }

    @Test
    void accessAndBounds() {
        var controller = new CheckoutRefundController(ledger, "", token);
        var request = new MockHttpServletRequest();
        assertThat(controller.refunds(request, null, "0", "100").getStatusCode().value()).isEqualTo(403);
        request.addHeader(CheckoutV2.TOKEN, token);
        assertThat(controller.refunds(request, null, "0", "100").getStatusCode().value()).isEqualTo(200);
        assertThat(controller.refunds(request, null, "0", "501").getStatusCode().value()).isEqualTo(400);
        request.addHeader(CheckoutV2.TOKEN, token);
        assertThat(controller.refunds(request, null, "0", "100").getStatusCode().value()).isEqualTo(403);
    }

    @Test
    void cannotDowngradeAfterActivation() {
        assertThatThrownBy(() -> new RefundLedger(jdbc, null, null, "", false, "", ""))
                .isInstanceOf(IllegalStateException.class);
    }

    @Test
    void startupRejectsLostGuardAndIncompleteCredentials() {
        assertThatThrownBy(() -> new RefundLedger(jdbc, null, null, token, true, "", ""))
                .isInstanceOf(IllegalStateException.class);
        jdbc.update("DELETE FROM checkout_payment_gate");
        try {
            assertThatThrownBy(() -> new RefundLedger(jdbc, null, null, token, true,
                    UUID.randomUUID().toString(), UUID.randomUUID().toString()))
                    .isInstanceOf(IllegalStateException.class);
        } finally {
            jdbc.update("INSERT INTO checkout_payment_gate VALUES (1,1)");
        }
    }

    @Test
    void compensationWireContractSurvivesHistoricalReplay() {
        var json = JsonMapper.builder().build();
        service.refundCompensation(new CompensationRefundRequest("A", "inventory"));
        String original = jdbc.queryForObject("SELECT payload_json FROM message_outbox", String.class);
        var first = ledger.page(null, 0, 100).items().getFirst();
        assertThat(first.originalMessage()).isEqualTo(original);
        var message = json.readValue(original, com.ecommerce.common.dto.OrderRefundedMessage.class);
        assertThat(message.getIdempotencyKey()).isEqualTo("compensation-refund:A");
        assertThat(message.getAfterSaleId()).isNull();
        assertThat(message.getManualRefundKey()).isNull();
        assertThat(message.getRefundAttempt()).isNull();
        assertThat(message.getRefundNo()).isEqualTo(first.refundNo());
        assertThat(message.getUserId()).isEqualTo(701L);
        assertThat(message.getRefundAmount()).isEqualByComparingTo("17.00");
        assertThat(message.cumulativeAmount()).isEqualByComparingTo(first.paidAmount());
        assertThat(first.refundType()).isEqualTo(RefundType.FULL);
        assertThat(first.associations()).containsExactly(new Association("A", null, null, null, "COMPENSATION"));
        jdbc.update("UPDATE message_outbox SET status=2");
        service.refundCompensation(new CompensationRefundRequest("A", "historical replay", true));
        var page = json.readValue(json.writeValueAsString(ledger.page("A", 0, 100)), RefundPage.class);
        assertThat(page.items()).containsExactly(first);
        assertThat(count("refund")).isOne();
        assertThat(count("checkout_refund_attempt")).isOne();
    }

    @Test
    void historicalCaptureAndResetMarker() {
        jdbc.update("UPDATE payment SET order_no='H' WHERE id=1");
        service.refundCompensation(new CompensationRefundRequest("H", "late payment"));
        assertThat(ledger.page("H", 0, 10).items().getFirst().associations())
                .containsExactly(new Association("H", null, null, null, "COMPENSATION"));
        jdbc.update("UPDATE checkout_payment_gate SET guarded=0");
        try {
            assertThatThrownBy(() -> new RefundLedger(jdbc, null, null, token, true,
                    UUID.randomUUID().toString(), UUID.randomUUID().toString()))
                    .isInstanceOf(IllegalStateException.class);
        } finally {
            jdbc.update("UPDATE checkout_payment_gate SET guarded=1");
        }
    }

    @Test
    void conflictingRequestRollsBackNewEvidenceAndOriginalReplayIsIdempotent() {
        var payment = new Payment();
        payment.setPaymentNo("payA");
        payment.setAmount(BigDecimal.valueOf(17));
        var request = manual("A:conflict", 3);
        var event = new OrderRefundedMessage("R1", "A", 701L, request.amount(), "PARTIAL", "SUCCESS",
                LocalDateTime.of(2026, 12, 27, 12, 0), "payment-refund:A:R1", null, null,
                request.refundAttempt(), request.amount(), request.manualRefundKey());

        // The caller owns the transaction because record uses MANDATORY propagation.
        Runnable record = () -> transactions.executeWithoutResult(status ->
                ledger.record(payment, request.outcomeKey(), "MANUAL", event));
        record.run();
        String evidenceSql = "SELECT refund_no, original_message FROM checkout_refund_evidence";
        String attemptSql = "SELECT id, refund_no, original_message FROM checkout_refund_attempt";
        var evidence = jdbc.queryForMap(evidenceSql);
        var attempt = jdbc.queryForMap(attemptSql);
        assertThat(evidence).containsEntry("refund_no", "R1");
        assertThat(attempt).containsEntry("refund_no", "R1")
                .containsEntry("original_message", evidence.get("original_message"));

        Runnable assertOriginalOnly = () -> {
            assertThat(jdbc.queryForList(evidenceSql)).containsExactly(evidence);
            assertThat(jdbc.queryForList(attemptSql)).containsExactly(attempt);
        };
        event.setRefundNo("R2");
        assertThatThrownBy(record::run).isExactlyInstanceOf(IllegalStateException.class)
                .hasMessage("Conflicting refund request");
        assertOriginalOnly.run();

        event.setRefundNo("R1");
        record.run();
        assertOriginalOnly.run();
    }

    private int count(String table) {
        return jdbc.queryForObject("SELECT COUNT(*) FROM " + table, Integer.class);
    }
}
