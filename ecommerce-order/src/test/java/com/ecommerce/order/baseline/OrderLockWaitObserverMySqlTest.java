package com.ecommerce.order.baseline;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.junit.jupiter.api.parallel.Execution;
import org.junit.jupiter.api.parallel.ExecutionMode;
import org.junit.jupiter.api.parallel.ResourceLock;

import java.sql.Connection;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

@EnabledIfEnvironmentVariable(named = "ORDER_PHASE1_MYSQL_PORT", matches = ".+")
@Execution(ExecutionMode.SAME_THREAD)
@ResourceLock("order-phase1-sandbox")
class OrderLockWaitObserverMySqlTest extends OrderMySqlFixture {
    @Test
    void ignoresAnUnrelatedOrReversedLockWait() throws Exception {
        seed(LONG_ID, "UNRELATED-WAIT", PENDING, CREATED);
        var attempted = new CountDownLatch(1);
        var pool = Executors.newSingleThreadExecutor();
        var observers = independentJdbc.getDataSource();
        try (var blocker = observers.getConnection();
                var waiter = observers.getConnection();
                var idle = observers.getConnection()) {
            long blockerId = connectionId(blocker);
            long waiterId = connectionId(waiter);
            long idleId = connectionId(idle);
            blocker.setAutoCommit(false);
            waiter.setAutoCommit(false);
            try (var lock =
                    blocker.prepareStatement("SELECT id FROM `order` WHERE id=? FOR UPDATE")) {
                lock.setLong(1, LONG_ID);
                try (var rows = lock.executeQuery()) {
                    assertThat(rows.next()).isTrue();
                }
            }

            var write = pool.submit(() -> update(waiter, attempted));
            try {
                await(attempted);
                assertThat(awaitLockWait(waiterId, blockerId, write)).isTrue();
                assertThat(matchingLockWait(idleId, blockerId)).isFalse();
                assertThat(matchingLockWait(waiterId, idleId)).isFalse();
                assertThat(matchingLockWait(blockerId, waiterId)).isFalse();
                assertThat(write.isDone()).isFalse();
                System.out.printf(
                        "LOCK_WAIT_NEGATIVE actual=%d->%d idle=%d mismatches=3%n",
                        waiterId, blockerId, idleId);
            } finally {
                blocker.rollback();
            }
            assertThat(write.get(8, TimeUnit.SECONDS)).isEqualTo(1);
            assertThat(status(LONG_ID)).isEqualTo(PAID);
        } finally {
            pool.shutdownNow();
            assertThat(pool.awaitTermination(10, TimeUnit.SECONDS)).isTrue();
        }
    }

    private int update(Connection waiter, CountDownLatch attempted) throws Exception {
        try (var update = waiter.prepareStatement("UPDATE `order` SET status=? WHERE id=?")) {
            update.setInt(1, PAID);
            update.setLong(2, LONG_ID);
            update.setQueryTimeout(8);
            attempted.countDown();
            int rows = update.executeUpdate();
            waiter.commit();
            return rows;
        }
    }
}
