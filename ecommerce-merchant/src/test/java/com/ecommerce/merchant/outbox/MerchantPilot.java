package com.ecommerce.merchant.outbox;

import static org.assertj.core.api.Assertions.assertThat;

import com.baomidou.mybatisplus.core.MybatisConfiguration;
import com.baomidou.mybatisplus.core.toolkit.GlobalConfigUtils;
import com.baomidou.mybatisplus.spring.MybatisSqlSessionFactoryBean;
import com.ecommerce.common.config.JacksonConfig;
import com.ecommerce.common.config.MetaObjectHandlerConfig;
import com.ecommerce.common.config.MybatisPlusConfig;
import com.ecommerce.common.outbox.OutboxAutoConfiguration;
import com.ecommerce.common.outbox.OutboxMapper;
import com.ecommerce.common.outbox.OutboxPayloadSerializer;
import com.ecommerce.common.outbox.OutboxService;
import com.ecommerce.common.outbox.OutboxServiceImpl;
import com.ecommerce.merchant.dto.request.MerchantAuditRequest;
import com.ecommerce.merchant.mapper.MerchantAuditMapper;
import com.ecommerce.merchant.mapper.MerchantMapper;
import com.ecommerce.merchant.service.MerchantService;
import com.ecommerce.merchant.service.impl.MerchantServiceImpl;

import org.apache.ibatis.plugin.Interceptor;
import org.apache.rocketmq.client.consumer.DefaultLitePullConsumer;
import org.apache.rocketmq.client.consumer.store.ReadOffsetType;
import org.apache.rocketmq.client.consumer.store.LocalFileOffsetStore;
import org.apache.rocketmq.client.producer.DefaultMQProducer;
import org.apache.rocketmq.client.producer.SendResult;
import org.apache.rocketmq.client.producer.SendStatus;
import org.apache.rocketmq.common.message.MessageExt;
import org.apache.rocketmq.common.message.MessageQueue;
import org.apache.rocketmq.spring.core.RocketMQTemplate;
import org.apache.rocketmq.spring.support.RocketMQMessageConverter;
import org.mybatis.spring.SqlSessionTemplate;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.springframework.context.annotation.Configuration;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.jdbc.support.JdbcTransactionManager;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.EnableTransactionManagement;
import org.springframework.transaction.support.TransactionTemplate;

import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import java.time.Clock;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

final class MerchantPilot implements AutoCloseable {
    static final String APPROVED = "merchant-approved";
    static final String CLOSED = "merchant-closed";
    static final long SHOP_ID = 9007199254740993L;
    static final String SYNTHETIC_NAME = "phase4-synthetic-shop";
    static final LocalDateTime START = LocalDateTime.of(2026, 5, 28, 10, 0);

    final JdbcTemplate jdbc;
    final MerchantService merchants;
    final JsonMapper json;
    final OutboxService outbox;
    private final OutboxMapper outboxMapper;
    final TransactionTemplate transaction;
    final RecordingTemplate template = new RecordingTemplate();
    private final AnnotationConfigApplicationContext context =
            new AnnotationConfigApplicationContext();
    private final DefaultMQProducer producer =
            new DefaultMQProducer("p4-producer-" + UUID.randomUUID());
    private final DefaultLitePullConsumer consumer =
            new DefaultLitePullConsumer("p4-receiver-" + UUID.randomUUID());
    private final ArrayDeque<MessageExt> received = new ArrayDeque<>();

    MerchantPilot(Interceptor... interceptors) throws Exception {
        String url = required("MERCHANT_PILOT_MYSQL_URL");
        String namesrv = required("MERCHANT_PILOT_NAMESRV");
        if (!url.matches(
                        "jdbc:mysql://127\\.0\\.0\\.1:[0-9]+/ecommerce_merchant\\?connectionTimeZone=UTC&forceConnectionTimeZoneToSession=true")
                || !namesrv.matches("127\\.0\\.0\\.1:[0-9]+")) {
            throw new IllegalStateException(
                    "Use scripts/test-merchant-outbox-pilot.sh with isolated loopback endpoints");
        }

        var ds =
                new DriverManagerDataSource(
                        url, "merchant_pilot", required("MERCHANT_PILOT_MYSQL_PASSWORD"));
        jdbc = new JdbcTemplate(ds);
        assertThat(jdbc.queryForObject("SELECT DATABASE()", String.class))
                .isEqualTo("ecommerce_merchant");
        assertThat(
                        jdbc.queryForObject(
                                "SELECT token FROM merchant_pilot_guard.guard", String.class))
                .isEqualTo(required("MERCHANT_PILOT_TOKEN"));
        var configuration = new MybatisConfiguration();
        for (var interceptor : interceptors) {
            configuration.addInterceptor(interceptor);
        }
        var factory = new MybatisSqlSessionFactoryBean();
        factory.setDataSource(ds);
        factory.setConfiguration(configuration);
        factory.setPlugins(new MybatisPlusConfig().mybatisPlusInterceptor());
        factory.setGlobalConfig(
                GlobalConfigUtils.defaults()
                        .setMetaObjectHandler(new MetaObjectHandlerConfig().metaObjectHandler()));
        var sessionFactory = factory.getObject();
        configuration.addMappers("com.ecommerce.merchant.mapper");
        configuration.addMapper(OutboxMapper.class);
        var session = new SqlSessionTemplate(sessionFactory);
        outboxMapper = session.getMapper(OutboxMapper.class);
        context.register(JacksonConfig.class, Transactions.class);
        context.registerBean(
                PlatformTransactionManager.class, () -> new JdbcTransactionManager(ds));
        context.registerBean(
                OutboxService.class,
                () ->
                        clockedService(
                                outboxMapper,
                                context.getBean(JsonMapper.class)::writeValueAsString,
                                clock));
        context.registerBean(
                MerchantServiceImpl.class,
                () ->
                        new MerchantServiceImpl(
                                session.getMapper(MerchantMapper.class),
                                session.getMapper(MerchantAuditMapper.class),
                                context.getBean(OutboxService.class)));
        context.refresh();
        json = context.getBean(JsonMapper.class);
        outbox = context.getBean(OutboxService.class);
        merchants = context.getBean(MerchantService.class);
        transaction = new TransactionTemplate(context.getBean(PlatformTransactionManager.class));
        assertThat(org.springframework.aop.support.AopUtils.isAopProxy(merchants)).isTrue();
        cleanRows();

        try {
            producer.setNamesrvAddr(namesrv);
            producer.start();
            template.setProducer(producer);
            template.setMessageConverter(new RocketMQMessageConverter().getMessageConverter());
            consumer.setNamesrvAddr(namesrv);
            consumer.setAutoCommit(false);
            var queues = new ArrayList<MessageQueue>();
            for (String topic : List.of(APPROVED, CLOSED)) {
                queues.addAll(producer.fetchPublishMessageQueues(topic));
            }
            assertThat(queues).hasSize(2);
            var client = producer.getDefaultMQProducerImpl().getmQClientFactory();
            // The wire observer is disposable; it does not own a durable Broker offset.
            var offsets = new LocalFileOffsetStore(client, consumer.getConsumerGroup()) {
                @Override public void load() {}
                @Override public void persistAll(java.util.Set<MessageQueue> queues) {}
                @Override public void persist(MessageQueue queue) {}
                @Override public long readOffset(MessageQueue queue, ReadOffsetType type) {
                    return super.readOffset(queue, ReadOffsetType.READ_FROM_MEMORY);
                }
            };
            for (var queue : queues) offsets.updateOffset(queue, producer.maxOffset(queue), false);
            consumer.setOffsetStore(offsets);
            consumer.start();
            consumer.assign(queues);
        } catch (Exception e) {
            close();
            throw e;
        }
    }

    // The test clock uses the existing package-private implementation constructor.
    private final AtomicReference<Instant> time =
            new AtomicReference<>(START.toInstant(ZoneOffset.UTC));
    private final Clock clock =
            new Clock() {
                @Override
                public ZoneOffset getZone() {
                    return ZoneOffset.UTC;
                }

                @Override
                public Clock withZone(java.time.ZoneId zone) {
                    throw new UnsupportedOperationException();
                }

                @Override
                public Instant instant() {
                    return time.get();
                }
            };

    private static OutboxService clockedService(
            OutboxMapper mapper, OutboxPayloadSerializer serializer, Clock clock) {
        try {
            var ctor =
                    OutboxServiceImpl.class.getDeclaredConstructor(
                            OutboxMapper.class, OutboxPayloadSerializer.class, Clock.class);
            ctor.setAccessible(true);
            return ctor.newInstance(mapper, serializer, clock);
        } catch (ReflectiveOperationException e) {
            throw new IllegalStateException("Cannot use the existing OutboxService clock seam", e);
        }
    }

    OutboxMapper mapper() {
        return outboxMapper;
    }

    OutboxService newOutboxService() {
        return clockedService(outboxMapper, json::writeValueAsString, clock);
    }

    OutboxService merchantRelayOutbox() {
        var relayOutbox = new AtomicReference<OutboxService>();
        new ApplicationContextRunner()
                .withConfiguration(AutoConfigurations.of(OutboxAutoConfiguration.class))
                .withUserConfiguration(MerchantOutboxTopicsConfiguration.class)
                .withPropertyValues("outbox.enabled=true", "outbox.relay.enabled=true")
                .withBean("outboxMapper", OutboxMapper.class, () -> outboxMapper)
                .withBean(JsonMapper.class, () -> json)
                .run(wiring -> {
                    assertThat(wiring).hasSingleBean(OutboxService.class);
                    assertThat(wiring).hasBean("merchantRelayOutboxService");
                    relayOutbox.set(wiring.getBean(OutboxService.class));
                });
        return relayOutbox.get();
    }

    void advance(long seconds) {
        time.updateAndGet(value -> value.plusSeconds(seconds));
    }

    LocalDateTime now() {
        return LocalDateTime.ofInstant(clock.instant(), clock.getZone());
    }

    void seedShop(long id) {
        jdbc.update("INSERT INTO merchant(id,name,status) VALUES(?,?,0)", id, SYNTHETIC_NAME);
    }

    void audit(long id, int action) {
        var request = new MerchantAuditRequest();
        request.setAction(action);
        merchants.audit(id, request, 91L);
    }

    Row row(String aggregate, String topic) {
        return jdbc.queryForObject(
                """
                SELECT id, topic, payload_json, status, retry_count, last_error, next_retry_at
                FROM message_outbox WHERE aggregate_id=? AND topic=?
                """,
                (rs, i) ->
                        new Row(
                                rs.getLong(1),
                                rs.getString(2),
                                rs.getString(3),
                                rs.getInt(4),
                                rs.getInt(5),
                                rs.getString(6),
                                rs.getObject(7, LocalDateTime.class)),
                aggregate,
                topic);
    }

    JsonNode frozen(String topic) throws java.io.IOException {
        try (var sample =
                getClass().getResourceAsStream("/merchant-outbox-golden/" + topic + ".json")) {
            assertThat(sample).as("legacy golden sample %s", topic).isNotNull();
            return json.readTree(sample);
        }
    }

    JsonNode auditContract(String topic, String representation) throws java.io.IOException {
        if (!APPROVED.equals(topic)) return frozen(topic).get(representation);
        Long auditId =
                jdbc.queryForObject(
                        "SELECT id FROM merchant_audit WHERE merchant_id=? AND action=1",
                        Long.class,
                        SHOP_ID);
        assertThat(auditId).isGreaterThan(9_007_199_254_740_991L);
        var expected =
                (tools.jackson.databind.node.ObjectNode)
                        frozen("merchant-approved-with-event-id").get(representation);
        return expected.put("approvalEventId", auditId.toString());
    }

    MessageExt receive() {
        return receiveMatching(message -> true);
    }

    MessageExt receiveTopic(String topic) {
        return receiveMatching(message -> topic.equals(message.getTopic()));
    }

    private MessageExt receiveMatching(java.util.function.Predicate<MessageExt> matches) {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(12);
        MessageExt message;
        for (;;) {
            message = received.stream().filter(matches).findFirst().orElse(null);
            if (message != null) break;
            assertThat(System.nanoTime()).as("actual message from isolated Broker").isLessThan(deadline);
            received.addAll(consumer.poll(1000));
        }
        received.remove(message);
        System.out.printf(
                "MERCHANT_PILOT_RECEIVE topic=%s tag=%s msgId=%s queueOffset=%d wire=%s%n",
                message.getTopic(),
                message.getTags(),
                message.getMsgId(),
                message.getQueueOffset(),
                json.readTree(message.getBody()));
        return message;
    }

    void assertNoMoreMessages() {
        assertThat(received).isEmpty();
        assertThat(consumer.poll(1200)).isEmpty();
    }

    void assertWire(MessageExt actual, String topic, JsonNode expected) {
        assertThat(actual.getTopic()).isEqualTo(topic);
        assertThat(actual.getTags()).isNullOrEmpty();
        assertThat(json.readTree(actual.getBody())).isEqualTo(expected);
    }

    private void cleanRows() {
        jdbc.update("DELETE FROM message_outbox");
        jdbc.update("DELETE FROM merchant_audit");
        jdbc.update("DELETE FROM merchant");
    }

    static String required(String name) {
        var value = System.getenv(name);
        if (value == null || value.isBlank()) {
            throw new IllegalStateException(
                    "Missing sandbox setting " + name + "; use the pilot script");
        }
        return value;
    }

    @Override
    public void close() {
        try {
            consumer.shutdown();
            producer.shutdown();
            cleanRows();
        } finally {
            context.close();
        }
    }

    @Configuration(proxyBeanMethods = false)
    @EnableTransactionManagement
    static class Transactions {}

    record Row(
            long id,
            String topic,
            String payload,
            int status,
            int retry,
            String error,
            LocalDateTime due) {}

    static final class RecordingTemplate extends RocketMQTemplate {
        final List<SendStatus> acks = new CopyOnWriteArrayList<>();

        @Override
        public SendResult syncSend(String topic, Object payload) {
            SendResult ack = super.syncSend(topic, payload);
            acks.add(ack.getSendStatus());
            System.out.printf(
                    "MERCHANT_PILOT_ACK topic=%s status=%s msgId=%s%n",
                    topic, ack.getSendStatus(), ack.getMsgId());
            return ack;
        }
    }
}
