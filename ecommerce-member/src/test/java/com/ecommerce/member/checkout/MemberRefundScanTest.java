package com.ecommerce.member.checkout;

import com.ecommerce.common.checkout.CheckoutV2.*;
import com.ecommerce.common.result.Result;
import com.ecommerce.member.client.CheckoutPayments;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.mock.env.MockEnvironment;
import tools.jackson.databind.ObjectMapper;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.*;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

@EnabledIfEnvironmentVariable(named="MEMBER_DOCKER_PORT", matches="[0-9]+")
class MemberRefundScanTest {
    private final String prefix = "scan" + UUID.randomUUID().toString().replace("-", "").substring(0, 12);
    private final String token = UUID.randomUUID().toString();
    private final JdbcTemplate db = new JdbcTemplate(new DriverManagerDataSource(
            "jdbc:mysql://127.0.0.1:" + System.getenv("MEMBER_DOCKER_PORT") + "/ecommerce_member?useSSL=false",
            "root", ""));
    private final CheckoutPayments payments = mock(CheckoutPayments.class);
    private final ObjectMapper json = new ObjectMapper();
    private final CheckoutDriver driver = new CheckoutDriver(
            new MockEnvironment().withProperty("checkout.v2.tokens.member-payment-refund", token),
            null, null, null, payments, null, null, null, db, json);

    private record Progress(String cursor, long scanned, java.sql.Timestamp updated) {}
    private Progress saved;

    private Progress progress() {
        return db.queryForObject("SELECT position_key,scanned,updated_at FROM checkout_scan WHERE lane='refund'",
                (rs, i) -> new Progress(rs.getString(1), rs.getLong(2), rs.getTimestamp(3)));
    }

    private void assertProgress(String cursor, long scanned) {
        var actual = progress();
        assertEquals(cursor, actual.cursor());
        assertEquals(scanned, actual.scanned());
    }

    @BeforeEach void start() {
        saved = progress();
        db.update("UPDATE checkout_scan SET position_key='20',scanned=17 WHERE lane='refund'");
    }

    @AfterEach void restore() {
        try {
            db.update("DELETE FROM checkout_wakeup WHERE order_no LIKE ?", prefix + "%");
            db.update("DELETE FROM checkout_refund WHERE refund_no LIKE ?", prefix + "%");
            db.update("DELETE FROM member_order_finance WHERE order_no LIKE ?", prefix + "%");
        } finally {
            if (saved != null) {
                db.update("UPDATE checkout_scan SET position_key=?,scanned=?,updated_at=? WHERE lane='refund'",
                        saved.cursor(), saved.scanned(), saved.updated());
            }
        }
    }

    private RefundEvidence refund(String order, String number) {
        String no = prefix + number;
        String payload = json.writeValueAsString(Map.of("orderNo", prefix + order, "refundNo", no,
                "idempotencyKey", "payment-refund:" + prefix + order + ":" + no));
        return new RefundEvidence("pay", no, prefix + order, 701, BigDecimal.TEN, BigDecimal.ONE,
                BigDecimal.ONE, RefundType.PARTIAL, "SUCCESS", Instant.EPOCH,
                List.of(new Association(no, null, null, null, "manual")), payload);
    }

    private record Wakeup(String order, String type, tools.jackson.databind.JsonNode payload) {}

    private Wakeup message(RefundEvidence e) {
        return new Wakeup(e.orderNo(), "OrderRefundedMessage", json.readTree(e.originalMessage()));
    }

    private void assertQueue(Wakeup... expected) {
        var rows = db.query("""
                SELECT order_no,event_type,payload FROM checkout_wakeup
                WHERE order_no LIKE ? ORDER BY id
                """, (rs, i) -> new Wakeup(rs.getString(1), rs.getString(2), json.readTree(rs.getString(3))),
                prefix + "%");
        assertEquals(List.of(expected), rows);
    }

    @Test void filtersAndDeduplicatesBeforeAdvancingByWholePage() {
        var partial = refund("A", "one");
        var revised = refund("B", "two");
        var legacy = refund("C", "three");
        var existing = refund("D", "four");
        var sibling = refund("D", "five");
        var pending = refund("E", "six");
        db.update("""
                INSERT INTO member_order_finance(order_no,fully_refunded,applied_revision)
                VALUES (?,0,0),(?,1,1),(?,1,0)
                """, partial.orderNo(), revised.orderNo(), legacy.orderNo());
        db.update("INSERT INTO checkout_refund(refund_no,order_no,evidence,applied) VALUES (?,?,'{}',0)",
                pending.refundNo(), pending.orderNo());
        db.update("""
                INSERT INTO checkout_wakeup(order_no,event_type,payload)
                VALUES (?,'OrderRefundedMessage',?),(?,'OtherEvent',?),(?,'OrderRefundedMessage',?)
                """, existing.orderNo(), existing.originalMessage(), sibling.orderNo(), sibling.originalMessage(),
                prefix + "other", pending.originalMessage());

        var items = new ArrayList<>(List.of(partial, revised, legacy, existing, sibling, pending));
        // A nonterminal payment page contains exactly the requested limit.
        while (items.size() < 100) {
            var applied = refund("F", "done" + items.size());
            db.update("INSERT INTO checkout_refund(refund_no,order_no,evidence,applied) VALUES (?,?,'{}',1)",
                    applied.refundNo(), prefix + "other");
            items.add(applied);
        }
        when(payments.refunds(null, "20", 100, token)).thenReturn(Result.ok(new RefundPage(items, "145")));
        driver.scanRefunds();
        verify(payments).refunds(null, "20", 100, token);
        assertProgress("145", 117);
        assertQueue(message(existing),
                new Wakeup(sibling.orderNo(), "OtherEvent", json.readTree(sibling.originalMessage())),
                new Wakeup(prefix + "other", "OrderRefundedMessage", json.readTree(pending.originalMessage())),
                message(partial), message(revised), message(sibling), message(pending));

        when(payments.refunds(null, "145", 100, token)).thenReturn(Result.ok(new RefundPage(List.of(), null)));
        driver.scanRefunds();
        verify(payments).refunds(null, "145", 100, token);
        verifyNoMoreInteractions(payments);
        assertProgress(null, 117);
    }

    @Test void retriesPartiallyCommittedFinalPageWithoutDuplicates() {
        var first = refund("A", "one");
        var second = refund("B", "two");
        when(payments.refunds(null, "20", 100, token))
                .thenReturn(Result.ok(new RefundPage(List.of(first, second), null)));
        db.execute("""
                CREATE TRIGGER %s BEFORE INSERT ON checkout_wakeup FOR EACH ROW
                BEGIN
                    IF NEW.order_no='%s' THEN
                        SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT='injected refund failure';
                    END IF;
                END
                """.formatted(prefix, second.orderNo()));
        try {
            var failure = assertThrows(DataAccessException.class, driver::scanRefunds);
            assertTrue(failure.getMostSpecificCause().getMessage().contains("injected refund failure"));
            assertQueue(message(first));
            assertProgress("20", 17);
        } finally {
            db.execute("DROP TRIGGER " + prefix);
        }
        driver.scanRefunds();
        verify(payments, times(2)).refunds(null, "20", 100, token);
        verifyNoMoreInteractions(payments);
        assertQueue(message(first), message(second));
        assertProgress(null, 19);
    }

    @Test void stalePageKeepsWakeupAndPreservesNewerProgress() {
        var item = refund("A", "one");
        when(payments.refunds(null, "20", 100, token)).thenAnswer(invocation -> {
            db.update("UPDATE checkout_scan SET position_key='300',scanned=250 WHERE lane='refund'");
            return Result.ok(new RefundPage(List.of(item), null));
        });
        driver.scanRefunds();
        verify(payments).refunds(null, "20", 100, token);
        verifyNoMoreInteractions(payments);
        assertQueue(message(item));
        assertProgress("300", 250);
    }
}
