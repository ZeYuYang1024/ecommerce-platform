package com.ecommerce.order.outboxoperations;

import static com.ecommerce.common.outbox.OutboxStatus.FAILED;
import static com.ecommerce.common.outbox.OutboxStatus.PENDING;
import static com.ecommerce.common.outbox.OutboxStatus.SENDING;
import static com.ecommerce.common.outbox.OutboxStatus.SENT;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

import com.ecommerce.common.outbox.OutboxPersistenceException;
import com.ecommerce.common.outbox.OutboxService;
import com.ecommerce.common.outbox.OutboxStatus;
import com.ecommerce.order.baseline.OrderMySqlFixture;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.junit.jupiter.api.parallel.Execution;
import org.junit.jupiter.api.parallel.ExecutionMode;
import org.junit.jupiter.api.parallel.ResourceLock;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.dao.DataAccessResourceFailureException;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.test.web.servlet.result.MockMvcResultMatchers;

import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import java.time.LocalDateTime;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;

@Execution(ExecutionMode.SAME_THREAD)
@ResourceLock("order-phase1-sandbox")
@EnabledIfEnvironmentVariable(named = "ORDER_PHASE1_MYSQL_PORT", matches = ".+")
class OrderOutboxOperationsMySqlTest extends OrderMySqlFixture {
    private static final String PATH = "/api/v1/admin/orders/outbox";
    private static final String TOPIC = "order-created";
    private static final LocalDateTime CREATED = LocalDateTime.of(2025, 1, 2, 3, 4, 5);
    private static final LocalDateTime PAST = CREATED.plusMinutes(1);
    private static final LocalDateTime FUTURE = LocalDateTime.of(2099, 1, 1, 0, 0);
    private static final JsonMapper JSON = JsonMapper.builder().build();

    @Test
    void listsOnlyOrderRowsByCreationAndIdWithOriginalPageAndProjection() throws Exception {
        insert(LONG_ID, "order", "A", TOPIC, FAILED, 20, PAST, CREATED);
        insert(LONG_ID + 1, "order", "A", TOPIC, PENDING, 0, PAST, CREATED.plusSeconds(1));
        insert(LONG_ID + 2, "order", "B", "order-cancelled", SENT, 0, PAST, CREATED);
        insert(LONG_ID + 3, "manual-refund", "A", TOPIC, FAILED, 20, PAST, CREATED.plusSeconds(2));

        var page = data(get(PATH));
        assertThat(ids(page)).containsExactly(idText(1), idText(2), idText(0));
        assertThat(page.get("current").asText()).isEqualTo("1");
        assertThat(page.get("size").asText()).isEqualTo("10");
        assertThat(page.get("total").asText()).isEqualTo("3");
        assertThat(page.get("pages").asText()).isEqualTo("1");
        assertThat(page.get("total").isString()).isTrue();
        var last = page.get("records").get(2);
        assertThat(last.get("id").isString()).isTrue();
        assertThat(last.get("status").isIntegralNumber()).isTrue();
        assertThat(last.get("retryCount").asInt()).isEqualTo(20);
        assertThat(last.get("lastError").asText()).isEqualTo("old error");
        assertThat(last.get("nextRetryAt").asText()).isEqualTo("2025-01-02 03:05:05");
        assertThat(last.get("createdAt").asText()).isEqualTo("2025-01-02 03:04:05");
        assertThat(last.has("payloadJson")).isFalse();
        assertThat(last.has("aggregateType")).isFalse();
        var filtered =
                data(
                        get(PATH)
                                .param("status", "3")
                                .param("topic", TOPIC)
                                .param("aggregateId", "A")
                                .param("page", "0")
                                .param("size", "0"));
        assertThat(ids(filtered)).containsExactly(idText(0));
        assertThat(filtered.get("current").asText()).isEqualTo("1");
        assertThat(filtered.get("size").asText()).isEqualTo("1");
        assertThat(ids(data(get(PATH).param("page", "2").param("size", "1"))))
                .containsExactly(idText(2));
        assertThat(ids(data(get(PATH).param("topic", "")))).isEmpty();
        assertThat(ids(data(get(PATH).param("status", "99")))).isEmpty();
        assertThat(
                        ids(
                                data(
                                        get(PATH)
                                                .param("aggregateType", "manual-refund")
                                                .param("eventType", "ignored"))))
                .containsExactly(idText(1), idText(2), idText(0));
        assertThat(links)
                .anyMatch(
                        sql ->
                                sql.contains("|false|")
                                        && sql.contains("ORDER BY created_at DESC,id DESC"));
    }

    @Test
    void summaryIgnoresStatusAndRetainsCountsExhaustionAndAggregateScope() throws Exception {
        insert(LONG_ID, "order", "A", TOPIC, FAILED, 20, PAST, CREATED);
        insert(LONG_ID + 1, "order", "A", TOPIC, PENDING, 0, PAST, CREATED.plusSeconds(1));
        insert(LONG_ID + 2, "order", "A", TOPIC, SENDING, 0, FUTURE, CREATED.minusSeconds(1));
        insert(LONG_ID + 3, "order", "A", TOPIC, SENT, 0, PAST, CREATED.minusSeconds(2));
        insert(LONG_ID + 4, "payment", "A", TOPIC, FAILED, 20, PAST, CREATED);
        insert(LONG_ID + 5, "order", "B", TOPIC, PENDING, 0, PAST, CREATED);
        insert(LONG_ID + 6, "order", "A", "order-cancelled", PENDING, 0, PAST, CREATED);

        var summary =
                data(
                        get(PATH + "/summary")
                                .param("status", "2")
                                .param("topic", TOPIC)
                                .param("aggregateId", "A"));
        assertThat(summary.get("failedCount").asText()).isEqualTo("1");
        assertThat(summary.get("sentCount").asText()).isEqualTo("1");
        assertThat(summary.get("pendingCount").asText()).isEqualTo("1");
        assertThat(summary.get("sendingCount").asText()).isEqualTo("1");
        assertThat(summary.get("exhaustedCount").asText()).isEqualTo("1");
        assertThat(summary.get("oldestRetryableCreatedAt").asText())
                .isEqualTo("2025-01-02 03:04:05");
        var empty = data(get(PATH + "/summary").param("aggregateId", "missing"));
        assertThat(empty.get("pendingCount").asText()).isEqualTo("0");
        assertThat(empty.get("oldestRetryableCreatedAt").isNull()).isTrue();
    }

    @Test
    void singleRetryResetsPendingAndExhaustedRowsEvenOutsideOrderScopeButProtectsSentAndSending()
            throws Exception {
        insert(LONG_ID, "order", "A", TOPIC, FAILED, 20, FUTURE, CREATED);
        insert(LONG_ID + 1, "payment", "A", TOPIC, PENDING, 3, FUTURE, CREATED);
        insert(LONG_ID + 2, "order", "A", TOPIC, SENDING, 4, PAST, CREATED);
        insert(LONG_ID + 3, "order", "A", TOPIC, SENDING, 4, FUTURE, CREATED);
        insert(LONG_ID + 4, "manual-refund", "A", "manual-refund-rejected", SENT, 0, PAST, CREATED);
        LocalDateTime before = LocalDateTime.now().truncatedTo(ChronoUnit.SECONDS);

        assertThat(retryOne(LONG_ID)).isEqualTo(1);
        assertThat(retryOne(LONG_ID + 1)).isEqualTo(1);
        assertThat(retryOne(LONG_ID + 2)).isZero();
        assertThat(retryOne(LONG_ID + 3)).isZero();
        assertThat(retryOne(LONG_ID + 4)).isZero();
        assertThat(retryOne(LONG_ID + 5)).isZero();

        assertReset(LONG_ID, before);
        assertReset(LONG_ID + 1, before);
        assertThat(value(LONG_ID + 2, "next_retry_at", LocalDateTime.class)).isEqualTo(PAST);
        assertThat(value(LONG_ID + 3, "next_retry_at", LocalDateTime.class)).isEqualTo(FUTURE);
        assertThat(value(LONG_ID + 4, "status", Integer.class)).isEqualTo(SENT.getCode());
        assertThat(updateCounts("OutboxMapper.update")).containsExactly(1, 1, 0, 0, 0, 0);
        assertThat(links)
                .filteredOn(sql -> sql.contains("OutboxMapper.update "))
                .allMatch(
                        sql ->
                                sql.contains("|false|")
                                        && sql.contains("id = ? AND status IN")
                                        && !sql.contains("aggregate_type"));
    }

    @Test
    void batchDefaultAndExplicitStatusesUpdateOnlyFilteredOrderRows() throws Exception {
        insert(LONG_ID, "order", "A", TOPIC, FAILED, 20, FUTURE, CREATED);
        insert(LONG_ID + 1, "order", "A", TOPIC, PENDING, 4, FUTURE, CREATED);
        insert(LONG_ID + 2, "order", "A", TOPIC, SENDING, 4, PAST, CREATED);
        insert(LONG_ID + 3, "order", "A", TOPIC, SENDING, 4, FUTURE, CREATED);
        insert(LONG_ID + 4, "order", "A", TOPIC, SENT, 4, PAST, CREATED);
        insert(LONG_ID + 5, "payment", "A", TOPIC, FAILED, 20, FUTURE, CREATED);
        insert(LONG_ID + 6, "order", "B", TOPIC, FAILED, 20, FUTURE, CREATED);
        insert(LONG_ID + 7, "order", "A", "order-cancelled", FAILED, 20, FUTURE, CREATED);
        LocalDateTime before = LocalDateTime.now().truncatedTo(ChronoUnit.SECONDS);

        assertThat(
                        batch(
                                "{\"limit\":1,\"status\":3,\"topic\":\"order-created\",\"aggregateId\":\"A\"}"))
                .isEqualTo(1);
        assertThat(batch("{\"limit\":2,\"topic\":\"order-created\",\"aggregateId\":\"A\"}"))
                .isEqualTo(2);
        assertThat(
                        batch(
                                "{\"limit\":2,\"status\":0,\"topic\":\"order-created\",\"aggregateId\":\"A\"}"))
                .isEqualTo(2);
        assertThat(
                        batch(
                                "{\"limit\":5,\"status\":1,\"topic\":\"order-created\",\"aggregateId\":\"A\"}"))
                .isEqualTo(1);
        assertThat(
                        batch(
                                "{\"limit\":5,\"status\":1,\"topic\":\"order-created\",\"aggregateId\":\"A\"}"))
                .isZero();

        for (long id : new long[] {LONG_ID, LONG_ID + 1, LONG_ID + 2}) {
            assertReset(id, before);
        }
        assertThat(value(LONG_ID + 3, "next_retry_at", LocalDateTime.class)).isEqualTo(FUTURE);
        assertThat(value(LONG_ID + 4, "status", Integer.class)).isEqualTo(SENT.getCode());
        for (long id : new long[] {LONG_ID + 5, LONG_ID + 6, LONG_ID + 7}) {
            assertThat(value(id, "retry_count", Integer.class)).isEqualTo(20);
        }
        assertThat(updateCounts("OutboxMapper.update")).containsExactly(1, 2, 2, 1, 0);
        assertThat(links)
                .anyMatch(
                        sql ->
                                sql.contains("|false|")
                                        && sql.contains("aggregate_type = ?")
                                        && sql.contains("aggregate_id = ?")
                                        && sql.contains("topic = ?")
                                        && sql.contains("next_retry_at <= ?")
                                        && sql.endsWith("limit 5"));
    }

    @ParameterizedTest
    @ValueSource(
            strings = {
                "{\"limit\":1,\"status\":2}",
                "{\"limit\":101,\"status\":0}",
                "{\"limit\":0,\"status\":0}",
                "{\"limit\":1,\"topic\":\" \"}",
                "{\"topic\":\"order-created\"}"
            })
    void batchValidationKeepsHttp400WithoutDatabaseWrites(String body) throws Exception {
        assertThat(response(jsonPost("/retry-batch", body), 400).get("code").asInt())
                .isEqualTo(400);
        assertThat(updateCounts("OutboxMapper.update")).isEmpty();
    }

    @Test
    void invalidListAndMissingSingleRetryIdKeepTheirDifferentHttpErrors() throws Exception {
        assertThat(response(get(PATH).param("status", "invalid"), 500).get("code").asInt())
                .isEqualTo(500);
        var missing = response(jsonPost("/retry", "{}"), 400);
        assertThat(missing.get("code").asInt()).isEqualTo(400);
        assertThat(missing.get("message").asText()).isEqualTo("messageId is required");
    }

    @Test
    void persistenceFailureIsTranslatedBySharedServiceAndKeepsTheHttp500Envelope()
            throws Exception {
        insert(LONG_ID, "order", "A", TOPIC, FAILED, 20, FUTURE, CREATED);
        hook.set(
                (sql, after) -> {
                    if (!after && sql.startsWith("OutboxMapper.update ")) {
                        throw new DataAccessResourceFailureException("fixture write unavailable");
                    }
                });
        try {
            var result =
                    mvc.perform(jsonPost("/retry", "{\"messageId\":\"" + LONG_ID + "\"}"))
                            .andExpect(MockMvcResultMatchers.status().isInternalServerError())
                            .andReturn();
            assertThat(result.getResolvedException())
                    .isInstanceOfSatisfying(
                            OutboxPersistenceException.class,
                            failure ->
                                    assertThat(failure.getOperation()).isEqualTo("retryMessage"));
            var body = JSON.readTree(result.getResponse().getContentAsString());
            assertThat(body.get("code").asInt()).isEqualTo(500);
            assertThat(body.get("message").asText()).isEqualTo("Internal server error");
        } finally {
            hook.remove();
        }
        assertThat(value(LONG_ID, "retry_count", Integer.class)).isEqualTo(20);
        assertThat(value(LONG_ID, "last_error", String.class)).isEqualTo("old error");
    }

    @Test
    void batchRetryHonorsPublisherLeaseAndItsResetRejectsStaleCompletion() throws Exception {
        insert(LONG_ID, "order", "A", TOPIC, PENDING, 0, PAST, CREATED);
        insert(LONG_ID + 1, "manual-refund", "A", "manual-refund-rejected", SENT, 0, PAST, CREATED);
        var outbox = context.getBean(OutboxService.class);
        var candidates = outbox.loadPendingBatch(10);
        assertThat(candidates).extracting(message -> message.getId()).containsExactly(LONG_ID);
        var original = candidates.getFirst();
        var lease = outbox.markSending(original).orElseThrow();
        assertThat(outbox.markSending(original)).isEmpty();
        assertThat(batch("{\"limit\":1,\"status\":1,\"topic\":\"order-created\"}")).isZero();

        independentJdbc.update(
                "UPDATE message_outbox SET next_retry_at=? WHERE id=?", PAST, LONG_ID);
        assertThat(batch("{\"limit\":1,\"status\":1,\"topic\":\"order-created\"}")).isEqualTo(1);
        assertThat(outbox.markSent(lease)).isFalse();
        assertThat(outbox.markFailed(lease, "stale")).isFalse();
        assertThat(value(LONG_ID, "status", Integer.class)).isEqualTo(PENDING.getCode());
        var next = outbox.markSending(outbox.loadPendingBatch(10).getFirst()).orElseThrow();
        assertThat(outbox.markSent(next)).isTrue();
        assertThat(retryOne(LONG_ID)).isZero();
        assertThat(outbox.loadPendingBatch(10)).isEmpty();
        assertThat(value(LONG_ID + 1, "status", Integer.class)).isEqualTo(SENT.getCode());
    }

    private static void insert(
            long id,
            String type,
            String aggregate,
            String topic,
            OutboxStatus status,
            int retries,
            LocalDateTime next,
            LocalDateTime created) {
        jdbc.update(
                """
                INSERT INTO message_outbox (id,aggregate_type,aggregate_id,topic,payload_json,status,
                  retry_count,max_retry_count,next_retry_at,last_error,created_at,updated_at)
                VALUES (?,?,?,?,'{}',?,?,20,?,?,?,?)
                """,
                id,
                type,
                aggregate,
                topic,
                status.getCode(),
                retries,
                next,
                retries == 0 ? null : "old error",
                created,
                created);
    }

    private static <T> T value(long id, String column, Class<T> type) {
        return independentJdbc.queryForObject(
                "SELECT " + column + " FROM message_outbox WHERE id=?", type, id);
    }

    private static void assertReset(long id, LocalDateTime before) {
        assertThat(value(id, "status", Integer.class)).isEqualTo(PENDING.getCode());
        assertThat(value(id, "retry_count", Integer.class)).isZero();
        assertThat(value(id, "last_error", String.class)).isNull();
        assertThat(value(id, "next_retry_at", LocalDateTime.class))
                .isBetween(before, LocalDateTime.now().truncatedTo(ChronoUnit.SECONDS));
    }

    private static int retryOne(long id) throws Exception {
        return data(jsonPost("/retry", "{\"messageId\":\"" + id + "\"}")).asInt();
    }

    private static int batch(String body) throws Exception {
        return data(jsonPost("/retry-batch", body)).asInt();
    }

    private static MockHttpServletRequestBuilder jsonPost(String suffix, String body) {
        return post(PATH + suffix).contentType(MediaType.APPLICATION_JSON).content(body);
    }

    private static JsonNode data(MockHttpServletRequestBuilder request) throws Exception {
        var body = response(request, 200);
        assertThat(body.get("code").asInt()).isEqualTo(200);
        return body.get("data");
    }

    private static JsonNode response(MockHttpServletRequestBuilder request, int statusCode)
            throws Exception {
        var result =
                mvc.perform(request)
                        .andExpect(MockMvcResultMatchers.status().is(statusCode))
                        .andReturn();
        return JSON.readTree(result.getResponse().getContentAsString());
    }

    private static ArrayList<String> ids(JsonNode page) {
        var ids = new ArrayList<String>();
        page.get("records").forEach(entry -> ids.add(entry.get("id").asText()));
        return ids;
    }

    private static String idText(int offset) {
        return Long.toString(LONG_ID + offset);
    }
}
