package com.ecommerce.common.outbox;

import com.baomidou.mybatisplus.core.MybatisConfiguration;
import com.baomidou.mybatisplus.core.toolkit.GlobalConfigUtils;
import com.baomidou.mybatisplus.spring.MybatisSqlSessionFactoryBean;
import com.ecommerce.common.config.MetaObjectHandlerConfig;
import com.ecommerce.common.config.MybatisPlusConfig;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.RepeatedTest;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.mybatis.spring.SqlSessionTemplate;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import tools.jackson.databind.json.JsonMapper;

import java.time.Clock;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.Executors;

import static java.util.concurrent.TimeUnit.SECONDS;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

@EnabledIfEnvironmentVariable(named = "OUTBOX_PHASE1_MYSQL_URL", matches = ".+")
class OutboxServiceMySqlIntegrationTest {

    private static final Clock CLOCK = Clock.fixed(Instant.parse("2026-05-28T10:00:00.950Z"), ZoneOffset.UTC);
    private static final LocalDateTime NOW = LocalDateTime.of(2026, 5, 28, 10, 0);
    private static final String TOPIC = "test-outbox-event";

    private static JdbcTemplate jdbc;
    private static OutboxMapper mapper;

    @BeforeAll
    static void connectToDedicatedDatabase() throws Exception {
        String url = System.getenv("OUTBOX_PHASE1_MYSQL_URL");
        if (!url.matches("jdbc:mysql://127\\.0\\.0\\.1:[0-9]+/outbox_phase1_test")) {
            throw new IllegalArgumentException("Use a dedicated loopback MySQL database named outbox_phase1_test");
        }
        var dataSource = new DriverManagerDataSource(url,
                System.getenv("OUTBOX_PHASE1_MYSQL_USER"), System.getenv("OUTBOX_PHASE1_MYSQL_PASSWORD"));
        jdbc = new JdbcTemplate(dataSource);
        assertThat(jdbc.queryForObject("SELECT DATABASE()", String.class)).isEqualTo("outbox_phase1_test");

        var configuration = new MybatisConfiguration();
        var factory = new MybatisSqlSessionFactoryBean();
        factory.setDataSource(dataSource);
        factory.setConfiguration(configuration);
        factory.setPlugins(new MybatisPlusConfig().mybatisPlusInterceptor());
        factory.setGlobalConfig(GlobalConfigUtils.defaults()
                .setMetaObjectHandler(new MetaObjectHandlerConfig().metaObjectHandler()));
        var sessionFactory = factory.getObject();
        configuration.addMapper(OutboxMapper.class);
        mapper = new SqlSessionTemplate(sessionFactory).getMapper(OutboxMapper.class);
    }

    @BeforeEach
    void clearFixtures() {
        jdbc.update("DELETE FROM message_outbox");
    }

    @RepeatedTest(10)
    void twoInstancesLoadingTheSameCandidateCanOnlyClaimItOnce() throws Exception {
        OutboxService first = service(CLOCK);
        OutboxService second = service(CLOCK);
        first.enqueue("test", "concurrent", TOPIC, Map.of("id", 1));
        var barrier = new CyclicBarrier(2);

        try (var executor = Executors.newFixedThreadPool(2)) {
            var a = executor.submit(() -> claimAfterBothRead(first, barrier));
            var b = executor.submit(() -> claimAfterBothRead(second, barrier));
            List<OutboxLease> leases = List.of(a.get(10, SECONDS), b.get(10, SECONDS))
                    .stream().flatMap(Optional::stream).toList();

            assertThat(leases).hasSize(1);
            OutboxLease winner = leases.getFirst();
            OutboxMessage row = find(first, "concurrent");
            assertThat(winner).isEqualTo(new OutboxLease(row.getId(), NOW.plusSeconds(120), 0));
            assertThat(row.getNextRetryAt()).isEqualTo(winner.leaseUntil());
            assertThat(row.getStatus()).isEqualTo(OutboxStatus.SENDING.getCode());
            assertThat(second.loadPendingBatch(1)).isEmpty();
        }
    }

    @Test
    void expiredLeaseCanBeReclaimedAndAllStaleCompletionPathsLoseTheCas() {
        OutboxService first = service(CLOCK);
        seed(1, "reclaim", OutboxStatus.FAILED, 2, 20, NOW, "old error");
        OutboxLease previous = claim(first);

        OutboxService beforeExpiry = service(Clock.fixed(CLOCK.instant().plusSeconds(119), ZoneOffset.UTC));
        assertThat(beforeExpiry.loadPendingBatch(1)).isEmpty();

        OutboxService second = service(Clock.fixed(Instant.parse("2026-05-28T10:02:00Z"), ZoneOffset.UTC));
        OutboxLease current = claim(second);
        assertThat(current.leaseUntil()).isEqualTo(NOW.plusSeconds(240));
        assertThat(current.retryCount()).isEqualTo(2);
        assertThat(first.markSent(previous)).isFalse();
        assertThat(first.markFailed(previous, "stale")).isFalse();
        assertThat(first.markPermanentlyFailed(previous, "stale")).isFalse();
        assertThat(second.markSent(new OutboxLease(current.messageId(), current.leaseUntil(), 1))).isFalse();
        assertThat(second.markSent(new OutboxLease(999L, current.leaseUntil(), current.retryCount()))).isFalse();

        OutboxMessage row = find(second, "reclaim");
        assertThat(row.getNextRetryAt()).isEqualTo(current.leaseUntil());
        assertThat(row.getRetryCount()).isEqualTo(2);
        assertThat(row.getLastError()).isEqualTo("old error");
        assertThat(second.markSent(current)).isTrue();
        assertThat(find(second, "reclaim").getStatus()).isEqualTo(OutboxStatus.SENT.getCode());
        assertThat(find(second, "reclaim").getLastError()).isNull();
        assertThat(second.markSent(current)).isFalse();
    }

    @Test
    void holderCanCompleteAfterTheDeadlineIfTheRowHasNotBeenReclaimed() {
        OutboxService owner = service(CLOCK);
        owner.enqueue("test", "unreclaimed", TOPIC, Map.of());
        OutboxLease lease = claim(owner);

        OutboxService later = service(Clock.fixed(CLOCK.instant().plusSeconds(121), ZoneOffset.UTC));
        assertThat(later.markSent(lease)).isTrue();
        assertThat(find(later, "unreclaimed").getStatus()).isEqualTo(OutboxStatus.SENT.getCode());
    }

    @ParameterizedTest
    @CsvSource({"0,1,5", "1,2,10", "8,9,300", "19,20,300"})
    void retryableFailureWritesJavaBackoffAndClearsAnOldError(int oldCount, int newCount, int delay) {
        OutboxService service = service(CLOCK);
        seed(2, "backoff", OutboxStatus.FAILED, oldCount, 20, NOW, "old error");
        OutboxLease lease = claim(service);

        assertThat(service.markFailed(lease, null)).isTrue();

        OutboxMessage row = find(service, "backoff");
        assertThat(row.getStatus()).isEqualTo(OutboxStatus.FAILED.getCode());
        assertThat(row.getRetryCount()).isEqualTo(newCount);
        assertThat(row.getNextRetryAt()).isEqualTo(NOW.plusSeconds(delay));
        assertThat(row.getLastError()).isNull();
        assertThat(service.loadPendingBatch(1)).isEmpty();
        assertThat(service.markFailed(lease, "stale")).isFalse();
    }

    @Test
    void permanentFailureUsesTheStoredRetryLimitAndCanBeManuallyRecovered() {
        OutboxService service = service(CLOCK);
        seed(3, "bad-payload", OutboxStatus.FAILED, 1, 4, NOW, "previous failure");
        OutboxLease lease = claim(service);

        assertThat(service.markPermanentlyFailed(lease, "invalid payload")).isTrue();
        assertThat(service.loadPendingBatch(1)).isEmpty();

        OutboxMessage failed = find(service, "bad-payload");
        assertThat(failed.getRetryCount()).isEqualTo(4);
        assertThat(failed.getLastError()).isEqualTo("invalid payload");
        assertThat(service.retryMessage(3L)).isTrue();
        assertResetRow(service, "bad-payload");
        assertThat(claim(service).retryCount()).isZero();
    }

    @Test
    void batchRetryRecoversExhaustedRowsAndOnlyResetsExpiredSendingRows() {
        OutboxService service = service(CLOCK);
        seed(1, "exhausted", OutboxStatus.FAILED, 20, 20, NOW, "exhausted");
        seed(2, "sent", OutboxStatus.SENT, 2, 20, NOW, "keep");
        seed(3, "active", OutboxStatus.SENDING, 2, 20, NOW.plusSeconds(1), "keep");
        seed(4, "expired", OutboxStatus.SENDING, 3, 20, NOW, "expired error");

        assertThatThrownBy(() -> service.retryBatch(new OutboxQuery("test", null, 2, null), 20))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> service.retryBatch(new OutboxQuery("test", null, 99, null), 20))
                .isInstanceOf(IllegalArgumentException.class);
        assertThat(service.retryMessage(2L)).isFalse();
        assertThat(service.retryMessage(3L)).isFalse();
        assertThat(service.retryMessage(4L)).isFalse();

        assertThat(service.retryBatch(new OutboxQuery("test", TOPIC, 1, null), 20)).isEqualTo(1);
        assertResetRow(service, "expired");
        assertThat(find(service, "active").getStatus()).isEqualTo(OutboxStatus.SENDING.getCode());
        assertThat(find(service, "active").getLastError()).isEqualTo("keep");

        assertThat(service.retryBatch(new OutboxQuery("test", TOPIC, 3, null), 20)).isEqualTo(1);
        assertResetRow(service, "exhausted");
        assertThat(find(service, "sent").getStatus()).isEqualTo(OutboxStatus.SENT.getCode());
        assertThat(find(service, "sent").getLastError()).isEqualTo("keep");
        assertThat(service.retryBatch(new OutboxQuery("test", TOPIC, 3, null), 20)).isZero();
        assertThat(service.loadPendingBatch(10)).extracting(OutboxMessage::getAggregateId)
                .containsExactly("exhausted", "expired");
    }

    @Test
    void aLargeClockRollbackAndASecondManualResetCanReuseALeaseIdentity() {
        OutboxService original = service(CLOCK);
        original.enqueue("test", "rollback", TOPIC, Map.of());
        OutboxLease first = claim(original);

        OutboxService advanced = service(Clock.fixed(CLOCK.instant().plusSeconds(120), ZoneOffset.UTC));
        assertThat(advanced.retryBatch(new OutboxQuery("test", TOPIC, 1, null), 1)).isEqualTo(1);
        OutboxService rolledBack = service(CLOCK);
        assertThat(rolledBack.retryMessage(first.messageId())).isTrue();

        // After a clock rollback and reset to retryCount=0, every CAS field can match again.
        assertThat(claim(rolledBack)).isEqualTo(first);
    }

    @Test
    void mysqlConstraintFailureIsReportedAsPersistenceFailure() {
        OutboxService service = service(CLOCK);

        assertThatThrownBy(() -> service.enqueue("test", "x".repeat(65), TOPIC, Map.of()))
                .isInstanceOfSatisfying(OutboxPersistenceException.class, failure -> {
                    assertThat(failure.getOperation()).isEqualTo("insertMessage");
                    assertThat(failure.getCause()).isInstanceOf(DataIntegrityViolationException.class)
                            .hasMessageContaining("Data too long for column 'aggregate_id'");
                });
        assertThat(service.loadPendingBatch(1)).isEmpty();
    }

    private static Optional<OutboxLease> claimAfterBothRead(OutboxService instance, CyclicBarrier barrier)
            throws Exception {
        OutboxMessage candidate = instance.loadPendingBatch(1).getFirst();
        barrier.await(5, SECONDS);
        return instance.markSending(candidate);
    }

    private static OutboxService service(Clock clock) {
        return new OutboxServiceImpl(mapper, JsonMapper.builder().build()::writeValueAsString, clock);
    }

    private static OutboxLease claim(OutboxService instance) {
        OutboxMessage candidate = instance.loadPendingBatch(1).getFirst();
        return instance.markSending(candidate).orElseThrow();
    }

    private static OutboxMessage find(OutboxService instance, String aggregateId) {
        return instance.queryMessages(new OutboxQuery("test", TOPIC, null, aggregateId), 1, 10)
                .getRecords().getFirst();
    }

    private static void assertResetRow(OutboxService instance, String aggregateId) {
        OutboxMessage row = find(instance, aggregateId);
        assertThat(row.getStatus()).isEqualTo(OutboxStatus.PENDING.getCode());
        assertThat(row.getLastError()).isNull();
        assertThat(row.getRetryCount()).isZero();
        assertThat(row.getNextRetryAt()).isEqualTo(NOW);
    }

    private static void seed(long id, String aggregateId, OutboxStatus status, int count, int max,
                             LocalDateTime dueAt, String error) {
        jdbc.update("""
                INSERT INTO message_outbox
                    (id, aggregate_type, aggregate_id, topic, payload_json, status,
                     retry_count, max_retry_count, next_retry_at, last_error)
                VALUES (?, 'test', ?, ?, '{}', ?, ?, ?, ?, ?)
                """, id, aggregateId, TOPIC, status.getCode(), count, max, dueAt, error);
    }
}
