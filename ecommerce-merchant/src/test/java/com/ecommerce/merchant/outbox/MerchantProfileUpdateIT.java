package com.ecommerce.merchant.outbox;

import static com.ecommerce.merchant.outbox.MerchantPilot.APPROVED;
import static com.ecommerce.merchant.outbox.MerchantPilot.CLOSED;
import static com.ecommerce.merchant.outbox.MerchantPilot.SHOP_ID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import static java.util.concurrent.TimeUnit.SECONDS;

import com.ecommerce.common.result.BusinessException;
import com.ecommerce.merchant.common.MerchantErrorCode;
import com.ecommerce.merchant.dto.request.MerchantAuditRequest;
import com.ecommerce.merchant.dto.request.MerchantUpdateRequest;
import com.ecommerce.merchant.entity.Merchant;

import org.apache.ibatis.executor.statement.StatementHandler;
import org.apache.ibatis.plugin.Interceptor;
import org.apache.ibatis.plugin.Intercepts;
import org.apache.ibatis.plugin.Invocation;
import org.apache.ibatis.plugin.Signature;
import org.apache.ibatis.session.ResultHandler;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import java.sql.Statement;
import java.time.LocalDateTime;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;

class MerchantProfileUpdateIT {
    private static final LocalDateTime ORIGINAL_CREATED = LocalDateTime.of(2025, 1, 1, 10, 0);
    private static final LocalDateTime ORIGINAL_UPDATED = ORIGINAL_CREATED.plusDays(1);
    private static final String PROFILE_THREAD = "merchant-profile-update";
    private static final String AUDIT_THREAD = "merchant-profile-audit";

    @ParameterizedTest(name = "status {0}, audit {1}")
    @CsvSource({"0, 1, 1, 1, 0", "0, 2, 1, 0, 0", "0, 3, 1, 0, 1", "1, 3, 2, 1, 1"})
    void profileUpdateCannotOverwriteCommittedAudit(
            int initialStatus, int action, int auditCount, int approvals, int closures)
            throws Exception {
        var gate = new ProfileSqlGate();
        try (var pilot = new MerchantPilot(gate);
                var profileThread =
                        Executors.newSingleThreadExecutor(
                                Thread.ofPlatform().name(PROFILE_THREAD).factory());
                var auditThread =
                        Executors.newSingleThreadExecutor(
                                Thread.ofPlatform().name(AUDIT_THREAD).factory())) {
            seed(pilot, SHOP_ID, initialStatus);
            var request = changedProfile();
            var profile = profileThread.submit(() -> pilot.merchants.update(SHOP_ID, request));
            Snapshot committed;
            try {
                gate.awaitProfileUpdate();
                var profileRead = gate.profileRead();
                assertThat(profileRead.status()).isEqualTo(initialStatus);
                assertThat(profileRead.transaction()).isFalse();
                assertThat(gate.profileUpdate.transaction()).isFalse();
                assertThat(gate.profileUpdate.autoCommit()).isTrue();

                var audit = new MerchantAuditRequest();
                audit.setAction(action);
                audit.setComment("phase41b1 audit decision");
                var decision = auditThread.submit(() -> pilot.merchants.audit(SHOP_ID, audit, 91L));
                assertThat(decision.get(10, SECONDS).getStatus()).isEqualTo(action);

                committed = snapshot(pilot);
                trace("after audit commit", committed);
                assertThat(committed.status()).isEqualTo(action);
                assertThat(committed.reason()).isEqualTo(audit.getComment());
                assertCounts(committed, auditCount, approvals, closures);
                var auditWrites = gate.auditWrites();
                assertThat(auditWrites)
                        .hasSize(action == 2 ? 2 : 3)
                        .allSatisfy(
                                write -> {
                                    assertThat(write.transaction()).isTrue();
                                    assertThat(write.autoCommit()).isFalse();
                                    assertThat(write.rows()).isEqualTo(1);
                                });
                long auditConnection = auditWrites.getFirst().connection();
                assertThat(auditWrites).allMatch(write -> write.connection() == auditConnection);
                assertThat(auditConnection)
                        .isNotIn(
                                profileRead.connection(),
                                gate.profileUpdate.connection(),
                                committed.connection());
                assertThat(committed.connection())
                        .isNotIn(profileRead.connection(), gate.profileUpdate.connection());
            } finally {
                gate.releaseProfileUpdate();
            }

            var result = profile.get(10, SECONDS);
            assertThat(result.getName()).isEqualTo(request.getName());
            assertThat(result.getLogo()).isEqualTo(request.getLogo());
            assertThat(result.getContactName()).isEqualTo(request.getContactName());
            assertThat(result.getContactPhone()).isEqualTo(request.getContactPhone());
            assertThat(result.getBusinessLicense()).isEqualTo(request.getBusinessLicense());

            var persisted = snapshot(pilot);
            trace("after profile commit", persisted);
            assertThat(persisted.status())
                    .as("approval status after the stale profile update commits")
                    .isEqualTo(action);
            String assignments = gate.profileUpdateSql.split(" WHERE ", 2)[0];
            assertThat(assignments).doesNotContain("status", "reason", "created_at", "deleted");
            assertThat(gate.profileUpdateSql).contains("deleted=0");
            assertThat(persisted.reason()).isEqualTo(committed.reason());
            assertThat(persisted.updatedAt()).isEqualTo(committed.updatedAt());
            assertThat(persisted.createdAt()).isEqualTo(ORIGINAL_CREATED);
            assertThat(persisted.name()).isEqualTo(request.getName());
            assertThat(persisted.logo()).isEqualTo(request.getLogo());
            assertThat(persisted.contactName()).isEqualTo(request.getContactName());
            assertThat(persisted.contactPhone()).isEqualTo(request.getContactPhone());
            assertThat(persisted.businessLicense()).isEqualTo(request.getBusinessLicense());
            assertCounts(persisted, auditCount, approvals, closures);

            assertThatThrownBy(() -> pilot.audit(SHOP_ID, 1))
                    .isInstanceOfSatisfying(
                            BusinessException.class,
                            error ->
                                    assertThat(error.getErrorCode())
                                            .isEqualTo(MerchantErrorCode.MERCHANT_NOT_PENDING));
            var afterRetry = snapshot(pilot);
            trace("after repeated approval", afterRetry);
            assertThat(afterRetry.status()).isEqualTo(action);
            assertCounts(afterRetry, auditCount, approvals, closures);
        }
    }

    @ParameterizedTest(name = "profile write with status {0}")
    @ValueSource(ints = {0, 1})
    void profileKeepsOriginalTimestampAndNullSemantics(int status) throws Exception {
        try (var pilot = new MerchantPilot()) {
            seed(pilot, SHOP_ID, status);
            var request = changedProfile();
            request.setLogo(null);
            request.setContactName("");
            request.setContactPhone(null);

            var result = pilot.merchants.update(SHOP_ID, request);

            assertThat(result.getId()).isEqualTo(SHOP_ID);
            assertThat(result.getStatus()).isEqualTo(status);
            assertThat(result.getName()).isEqualTo(request.getName());
            assertThat(result.getLogo()).isNull();
            assertThat(result.getContactName()).isEmpty();
            assertThat(result.getContactPhone()).isNull();
            assertThat(result.getBusinessLicense()).isEqualTo(request.getBusinessLicense());
            assertThat(result.getCreatedAt()).isEqualTo(ORIGINAL_CREATED);
            var persisted = snapshot(pilot);
            trace("normal profile update", persisted);
            assertThat(persisted.status()).isEqualTo(status);
            assertThat(persisted.createdAt()).isEqualTo(ORIGINAL_CREATED);
            assertThat(persisted.updatedAt()).isEqualTo(ORIGINAL_UPDATED);
            assertThat(persisted.name()).isEqualTo(request.getName());
            assertThat(persisted.logo()).isEqualTo("original-logo");
            assertThat(persisted.contactName()).isEmpty();
            assertThat(persisted.contactPhone()).isEqualTo("original-contact");
            assertThat(persisted.businessLicense()).isEqualTo(request.getBusinessLicense());
            assertCounts(persisted, status, status, 0);
        }
    }

    @Test
    void profilePreservesTimestampFillForLegacyNull() throws Exception {
        try (var pilot = new MerchantPilot()) {
            seed(pilot, SHOP_ID, 0);
            pilot.jdbc.update("UPDATE merchant SET updated_at=NULL WHERE id=?", SHOP_ID);
            assertThat(snapshot(pilot).updatedAt()).isNull();

            LocalDateTime before = LocalDateTime.now().minusSeconds(1);
            pilot.merchants.update(SHOP_ID, changedProfile());
            LocalDateTime after = LocalDateTime.now().plusSeconds(1);

            var persisted = snapshot(pilot);
            trace("legacy null timestamp", persisted);
            assertThat(persisted.updatedAt()).isBetween(before, after);
        }
    }

    @Test
    void missingAndLogicallyDeletedMerchantsKeepOriginalError() throws Exception {
        try (var pilot = new MerchantPilot()) {
            seed(pilot, SHOP_ID, 0);
            pilot.jdbc.update("UPDATE merchant SET deleted=1 WHERE id=?", SHOP_ID);
            for (long id : List.of(SHOP_ID, SHOP_ID + 1)) {
                assertThatThrownBy(() -> pilot.merchants.update(id, changedProfile()))
                        .isInstanceOfSatisfying(
                                BusinessException.class,
                                error ->
                                        assertThat(error.getErrorCode())
                                                .isEqualTo(MerchantErrorCode.MERCHANT_NOT_FOUND));
            }
            var persisted = snapshot(pilot);
            assertThat(persisted.name()).isEqualTo("original-shop");
            assertCounts(persisted, 0, 0, 0);
        }
    }

    private static MerchantUpdateRequest changedProfile() {
        var request = new MerchantUpdateRequest();
        request.setName("updated-shop");
        request.setLogo("updated-logo");
        request.setContactName("updated-contact");
        request.setContactPhone("updated-phone");
        request.setBusinessLicense("updated-license");
        return request;
    }

    private static void seed(MerchantPilot pilot, long id, int initialStatus) {
        pilot.jdbc.update(
                """
INSERT INTO merchant
  (id, name, logo, contact_name, contact_phone, business_license, status, created_at, updated_at)
VALUES (?, 'original-shop', 'original-logo', 'original-name', 'original-contact',
        'original-license', 0, ?, ?)
""",
                id,
                ORIGINAL_CREATED,
                ORIGINAL_UPDATED);
        if (initialStatus == 1) {
            pilot.audit(id, 1);
            pilot.jdbc.update("UPDATE merchant SET updated_at=? WHERE id=?", ORIGINAL_UPDATED, id);
        }
    }

    private static Snapshot snapshot(MerchantPilot pilot) {
        return pilot.jdbc.queryForObject(
                """
SELECT CONNECTION_ID() observer,
       m.name, m.logo, m.contact_name, m.contact_phone, m.business_license,
       m.status, m.reason, m.created_at, m.updated_at,
       (SELECT COUNT(*) FROM merchant_audit a WHERE a.merchant_id=m.id AND a.deleted=0) audits,
       (SELECT COUNT(*) FROM message_outbox o WHERE o.aggregate_type='merchant'
        AND o.aggregate_id=? AND o.topic=?) approvals,
       (SELECT COUNT(*) FROM message_outbox o WHERE o.aggregate_type='merchant'
        AND o.aggregate_id=? AND o.topic=?) closures
FROM merchant m WHERE m.id=?
""",
                (RowMapper<Snapshot>)
                        (rs, row) ->
                                new Snapshot(
                                        rs.getLong("observer"),
                                        rs.getString("name"),
                                        rs.getString("logo"),
                                        rs.getString("contact_name"),
                                        rs.getString("contact_phone"),
                                        rs.getString("business_license"),
                                        rs.getInt("status"),
                                        rs.getString("reason"),
                                        rs.getObject("created_at", LocalDateTime.class),
                                        rs.getObject("updated_at", LocalDateTime.class),
                                        rs.getInt("audits"),
                                        rs.getInt("approvals"),
                                        rs.getInt("closures")),
                Long.toString(SHOP_ID),
                APPROVED,
                Long.toString(SHOP_ID),
                CLOSED,
                SHOP_ID);
    }

    private static void assertCounts(Snapshot snapshot, int audits, int approvals, int closures) {
        assertThat(snapshot.audits()).isEqualTo(audits);
        assertThat(snapshot.approvals()).isEqualTo(approvals);
        assertThat(snapshot.closures()).isEqualTo(closures);
    }

    private static void trace(String phase, Snapshot snapshot) {
        System.out.printf(
                "MERCHANT_PROFILE phase=%s observer=%d status=%d audits=%d approvals=%d closures=%d"
                    + " updatedAt=%s%n",
                phase,
                snapshot.connection(),
                snapshot.status(),
                snapshot.audits(),
                snapshot.approvals(),
                snapshot.closures(),
                snapshot.updatedAt());
    }

    private record Snapshot(
            long connection,
            String name,
            String logo,
            String contactName,
            String contactPhone,
            String businessLicense,
            int status,
            String reason,
            LocalDateTime createdAt,
            LocalDateTime updatedAt,
            int audits,
            int approvals,
            int closures) {}

    @Intercepts({
        @Signature(
                type = StatementHandler.class,
                method = "query",
                args = {Statement.class, ResultHandler.class}),
        @Signature(
                type = StatementHandler.class,
                method = "update",
                args = {Statement.class})
    })
    static final class ProfileSqlGate implements Interceptor {
        private final CountDownLatch beforeProfileUpdate = new CountDownLatch(1);
        private final CountDownLatch releaseProfileUpdate = new CountDownLatch(1);
        private final List<Sql> auditWrites = new CopyOnWriteArrayList<>();
        private volatile Sql profileRead;
        private volatile Sql profileUpdate;
        private volatile String profileUpdateSql;

        @Override
        public Object intercept(Invocation call) throws Throwable {
            String thread = Thread.currentThread().getName();
            if (!thread.equals(PROFILE_THREAD) && !thread.equals(AUDIT_THREAD)) {
                return call.proceed();
            }
            var handler = (StatementHandler) call.getTarget();
            String sql = handler.getBoundSql().getSql().replaceAll("\\s+", " ").strip();
            var connection = ((Statement) call.getArgs()[0]).getConnection();
            long connectionId;
            try (var id = connection.createStatement();
                    var result = id.executeQuery("SELECT CONNECTION_ID()")) {
                assertThat(result.next()).isTrue();
                connectionId = result.getLong(1);
            }
            boolean transaction = TransactionSynchronizationManager.isActualTransactionActive();
            boolean autoCommit = connection.getAutoCommit();
            if (thread.equals(PROFILE_THREAD) && sql.startsWith("UPDATE merchant SET ")) {
                profileUpdateSql = sql;
                profileUpdate = new Sql(connectionId, transaction, autoCommit, -1, -1);
                log(thread, sql, profileUpdate);
                beforeProfileUpdate.countDown();
                assertThat(releaseProfileUpdate.await(15, SECONDS))
                        .as("release from observer after the audit commits")
                        .isTrue();
            }
            Object value = call.proceed();
            if (thread.equals(PROFILE_THREAD)
                    && value instanceof List<?> rows
                    && rows.size() == 1
                    && rows.getFirst() instanceof Merchant merchant) {
                profileRead =
                        new Sql(connectionId, transaction, autoCommit, merchant.getStatus(), 1);
                log(thread, sql, profileRead);
            } else if (value instanceof Integer changed) {
                var write = new Sql(connectionId, transaction, autoCommit, -1, changed);
                if (thread.equals(AUDIT_THREAD)) {
                    auditWrites.add(write);
                }
                log(thread, sql, write);
            }
            return value;
        }

        void awaitProfileUpdate() throws InterruptedException {
            assertThat(beforeProfileUpdate.await(10, SECONDS))
                    .as("profile UPDATE reached the gate after reading the merchant")
                    .isTrue();
        }

        void releaseProfileUpdate() {
            releaseProfileUpdate.countDown();
        }

        Sql profileRead() {
            assertThat(profileRead).as("original merchant SELECT").isNotNull();
            return profileRead;
        }

        List<Sql> auditWrites() {
            return List.copyOf(auditWrites);
        }

        private static void log(String thread, String sql, Sql observed) {
            System.out.printf("MERCHANT_PROFILE_SQL thread=%s %s sql=%s%n", thread, observed, sql);
        }

        record Sql(
                long connection, boolean transaction, boolean autoCommit, int status, int rows) {}
    }
}
