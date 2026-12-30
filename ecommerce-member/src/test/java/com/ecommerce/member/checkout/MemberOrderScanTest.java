package com.ecommerce.member.checkout;

import com.ecommerce.common.checkout.CheckoutV2.*;
import com.ecommerce.common.result.Result;
import com.ecommerce.member.client.CheckoutOrders;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.mock.env.MockEnvironment;
import org.springframework.transaction.TransactionStatus;
import tools.jackson.databind.ObjectMapper;

import java.sql.Timestamp;
import java.util.*;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

@EnabledIfEnvironmentVariable(named="MEMBER_DOCKER_PORT", matches="[0-9]+")
class MemberOrderScanTest {
    private static final List<String> LANES = List.of("event", "legacy", "branch", "finance");
    private final String prefix = UUID.randomUUID().toString().substring(0, 8);
    private final String token = UUID.randomUUID().toString();
    private final DriverManagerDataSource dataSource = new DriverManagerDataSource(
            "jdbc:mysql://127.0.0.1:" + System.getenv("MEMBER_DOCKER_PORT") + "/ecommerce_member?useSSL=false",
            "root", "");
    private final JdbcTemplate db = new JdbcTemplate(dataSource);
    private final DataSourceTransactionManager transactions = new DataSourceTransactionManager(dataSource);
    private TransactionStatus transaction;
    private final CheckoutOrders orders = mock(CheckoutOrders.class);
    private final CheckoutDriver driver = new CheckoutDriver(
            new MockEnvironment().withProperty("checkout.v2.tokens.member-order-source", token),
            null, null, orders, null, null, null, null, db, new ObjectMapper());
    private final List<String> attempts = new ArrayList<>();
    private String failing;
    private long reservationId;

    private record Progress(String cursor, long scanned, Timestamp updated) {}
    private Map<String, Progress> saved;
    private Progress refund;

    private Map<String, Progress> progress() {
        Map<String, Progress> rows = new HashMap<>();
        db.query("SELECT lane,position_key,scanned,updated_at FROM checkout_scan", rs -> {
            rows.put(rs.getString(1), new Progress(rs.getString(2), rs.getLong(3), rs.getTimestamp(4)));
        });
        return rows;
    }

    @BeforeEach void isolate() {
        // On the disposable member DB, hide any earlier ledger fixtures for this transaction only.
        transaction = transactions.getTransaction(null);
        saved = progress();
        for (String table : List.of("checkout_wakeup", "points_reservation", "checkout_branch", "member_order_finance")) {
            db.update("DELETE FROM " + table);
        }
        for (String lane : LANES) {
            db.update("UPDATE checkout_scan SET position_key=NULL,scanned=? WHERE lane=?", initial(lane), lane);
        }
        db.update("UPDATE checkout_scan SET position_key='20',scanned=17 WHERE lane='refund'");
        refund = progress().get("refund");
        assertNotNull(refund);
        when(orders.source(any(), any())).thenAnswer(call -> {
            String order = call.getArgument(0);
            assertEquals(token, call.getArgument(1));
            attempts.add(order);
            if (order.equals(failing)) throw new IllegalStateException("injected source failure");
            // REGISTERED has no decision yet, so replay leaves the candidates intact for wraparound.
            var source = assertDoesNotThrow(() -> new Source(order, 701, Origin.V2, Phase.REGISTERED,
                    null, order, null, null, Map.of(), null, 0));
            return Result.ok(source);
        });
    }

    @AfterEach void restore() {
        if (transaction != null) {
            transactions.rollback(transaction);
            assertEquals(saved, progress());
        }
    }

    private long initial(String lane) {
        return 10L * (1 + LANES.indexOf(lane));
    }

    private String order(String lane, int number) {
        return prefix + lane + "%03d".formatted(number);
    }

    private void event(String order, String type) {
        db.update("INSERT INTO checkout_wakeup(order_no,event_type,payload) VALUES (?,?,'{}')", order, type);
    }

    private void reservation(String order, String scene, String status, String key) {
        String no = order + scene;
        db.update("""
                INSERT INTO points_reservation(id,reservation_no,user_id,order_no,scene_type,reserved_points,
                    status,idempotency_key,checkout_key) VALUES (?,?,701,?,?,1,?,?,?)
                """, ++reservationId, no, order, scene, status, no, key);
    }

    private void branch(String order, String state) {
        db.update("""
                INSERT INTO checkout_branch(branch_key,order_no,user_id,identity_json,state)
                VALUES (?,?,701,'{}',?)
                """, order, order, state);
    }

    private void finance(String order, int revision, boolean refunded) {
        db.update("INSERT INTO member_order_finance(order_no,applied_revision,fully_refunded) VALUES (?,?,?)",
                order, revision, refunded);
    }

    private String candidate(String lane, int number) {
        String order = order(lane, number);
        switch (lane) {
            case "event" -> event(order, "Created");
            case "legacy" -> reservation(order, "A", "RESERVED", null);
            case "branch" -> branch(order, "HELD");
            case "finance" -> finance(order, 1, false);
            default -> fail(lane);
        }
        return order;
    }

    private Map<String, Progress> scan() {
        attempts.clear();
        driver.scanOrders();
        var rows = progress();
        assertEquals(refund, rows.get("refund"));
        return rows;
    }

    private void assertLane(Map<String, Progress> rows, String lane, String cursor, int count) {
        assertEquals(cursor, rows.get(lane).cursor(), lane);
        assertEquals(initial(lane) + count, rows.get(lane).scanned(), lane);
    }

    @Test void independentExclusiveCursorsAndFailureDoesNotBlockOtherLanes() {
        var expected = new ArrayList<String>();
        for (String lane : LANES) {
            candidate(lane, 1);
            String cursor = candidate(lane, 2);
            db.update("UPDATE checkout_scan SET position_key=? WHERE lane=?", cursor, lane);
            expected.add(candidate(lane, 3));
        }
        failing = expected.getFirst();
        var rows = scan();
        assertEquals(expected, attempts);
        for (String lane : LANES) assertLane(rows, lane, null, 1);
    }

    @Test void emptyPagesResetCursorsWithoutIncreasingCounts() {
        for (String lane : LANES) {
            db.update("UPDATE checkout_scan SET position_key=? WHERE lane=?", order(lane, 1), lane);
        }
        var rows = scan();
        assertTrue(attempts.isEmpty());
        for (String lane : LANES) assertLane(rows, lane, null, 0);
    }

    @ParameterizedTest
    @ValueSource(strings={"event", "legacy", "branch", "finance"})
    void filtersAndContinuesPastPersistentFailureUntilWraparound(String lane) {
        String last = candidate(lane, 6);
        failing = candidate(lane, 1);
        String middle = order(lane, 3);
        switch (lane) {
            case "event" -> {
                event(failing, "Paid");
                candidate(lane, 3);
            }
            case "legacy" -> {
                reservation(failing, "B", "RESERVED", null);
                reservation(order(lane, 2), "A", "RESERVED", prefix);
                candidate(lane, 3);
                reservation(order(lane, 4), "A", "CONSUMED", null);
                reservation(order(lane, 5), "A", "RELEASED", null);
            }
            case "branch" -> {
                branch(order(lane, 2), "ABORTED");
                branch(middle, "SPENT");
            }
            case "finance" -> {
                finance(order(lane, 2), 0, false);
                finance(middle, 2, false);
                finance(order(lane, 4), 1, true);
                finance(order(lane, 5), -1, false);
            }
        }
        var expected = List.of(failing, middle, last);
        int count = 0;
        while (count < expected.size()) {
            count += checkPage(lane, expected.subList(count, expected.size()), count);
        }
        checkPage(lane, expected, count);
    }

    // Each lane has its own time budget. A partial page must resume after its last attempt.
    private int checkPage(String lane, List<String> remaining, int count) {
        var rows = scan();
        int size = attempts.size();
        assertTrue(size > 0 && size <= remaining.size(), attempts::toString);
        assertEquals(remaining.subList(0, size), attempts);
        String cursor = size == remaining.size() && size < 100 ? null : attempts.getLast();
        assertLane(rows, lane, cursor, count + size);
        for (String other : LANES) {
            if (!other.equals(lane)) assertLane(rows, other, null, 0);
        }
        return size;
    }

    @Test void exactlyOneHundredEvents() {
        var expected = new ArrayList<String>();
        for (int i = 1; i <= 100; i++) expected.add(candidate("event", i));
        int count = 0;
        while (count < expected.size()) {
            count += checkPage("event", expected.subList(count, expected.size()), count);
        }
        if (attempts.size() == 100) {
            var rows = scan();
            assertTrue(attempts.isEmpty());
            assertLane(rows, "event", null, 100);
        }
    }
}
