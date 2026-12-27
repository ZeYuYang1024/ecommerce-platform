package com.ecommerce.seckill.consumer;

import com.baomidou.mybatisplus.core.MybatisConfiguration;
import com.baomidou.mybatisplus.core.toolkit.GlobalConfigUtils;
import com.baomidou.mybatisplus.spring.MybatisSqlSessionFactoryBean;
import com.ecommerce.common.config.MetaObjectHandlerConfig;

import org.apache.rocketmq.client.consumer.store.ReadOffsetType;
import org.apache.rocketmq.client.hook.ConsumeMessageContext;
import org.apache.rocketmq.client.hook.ConsumeMessageHook;
import org.apache.rocketmq.common.consumer.ConsumeFromWhere;
import org.apache.rocketmq.spring.autoconfigure.RocketMQAutoConfiguration;
import org.apache.rocketmq.spring.support.DefaultRocketMQListenerContainer;
import org.junit.jupiter.api.Test;
import org.mybatis.spring.SqlSessionTemplate;
import org.springframework.beans.factory.config.BeanPostProcessor;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.env.MapPropertySource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.jdbc.support.JdbcTransactionManager;
import org.springframework.transaction.annotation.EnableTransactionManagement;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.Map;
import java.util.Properties;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;

class MerchantClosedListenerIT {
    private static final long OLD_SHOP = 9007199254740993L;
    private static final long RELAY_SHOP = 9007199254740994L;
    private static final String TOPIC = "merchant-closed";
    private static final String OK = "CONSUME_SUCCESS";

    @Test
    void realClosureReplaysEndOnlyMatchingMerchantSessions() throws Exception {
        String url = System.getenv("SECKILL_PILOT_MYSQL_URL");
        String nameserver = System.getenv("MERCHANT_PILOT_NAMESRV");
        String token = System.getenv("MERCHANT_PILOT_TOKEN");
        assertThat(url).matches("jdbc:mysql://127\\.0\\.0\\.1:[0-9]+/ecommerce_seckill\\?connectionTimeZone=UTC&forceConnectionTimeZoneToSession=true");
        assertThat(nameserver).matches("127\\.0\\.0\\.1:[0-9]+");
        assertThat(token).matches("[a-f0-9]{48}");
        var source = new DriverManagerDataSource(url, "merchant_pilot", System.getenv("MERCHANT_PILOT_MYSQL_PASSWORD"));
        var db = new JdbcTemplate(source);
        db.setQueryTimeout(8);
        assertThat(db.queryForObject("SELECT token FROM merchant_pilot_guard.guard", String.class)).isEqualTo(token);
        assertThat(db.queryForObject("SELECT DATABASE()", String.class)).isEqualTo("ecommerce_seckill");
        db.update("""
                INSERT INTO seckill_session(id,merchant_id,name,start_time,end_time,status) VALUES
                  (1900040011,?,'old-session',NOW(),DATE_ADD(NOW(),INTERVAL 1 DAY),1),
                  (1900040012,?,'relay-session',NOW(),DATE_ADD(NOW(),INTERVAL 1 DAY),0),
                  (1900040013,?,'unrelated-session',NOW(),DATE_ADD(NOW(),INTERVAL 1 DAY),1)
                """, OLD_SHOP, RELAY_SHOP, RELAY_SHOP + 1);
        int stockEvents = db.queryForObject("SELECT COUNT(*) FROM seckill_stock_release", Integer.class);
        var config = new MybatisConfiguration();

        var factory = new MybatisSqlSessionFactoryBean();
        factory.setDataSource(source);
        factory.setConfiguration(config);
        factory.setGlobalConfig(GlobalConfigUtils.defaults().setMetaObjectHandler(
                new MetaObjectHandlerConfig().metaObjectHandler()));
        var session = new SqlSessionTemplate(factory.getObject());
        config.addMappers("com.ecommerce.seckill.mapper");
        var deliveries = new LinkedBlockingQueue<Delivery>();
        try (var app = new AnnotationConfigApplicationContext()) {
            app.getEnvironment().getPropertySources().addFirst(new MapPropertySource("pilot", Map.of(
                    "rocketmq.name-server", nameserver, "spring.application.name", "seckill-b4-" + token.substring(0, 12))));
            app.register(Transactions.class, RocketMQAutoConfiguration.class, MerchantClosedConsumer.class);
            app.registerBean(JdbcTransactionManager.class, () -> new JdbcTransactionManager(source));

            for (var mapper : config.getMapperRegistry().getMappers()) registerMapper(app, session, mapper);
            app.getBeanFactory().addBeanPostProcessor(new BeanPostProcessor() {
                @Override public Object postProcessAfterInitialization(Object bean, String name) {
                    if (bean instanceof DefaultRocketMQListenerContainer container) {
                        var consumer = container.getConsumer();
                        consumer.setConsumeFromWhere(ConsumeFromWhere.CONSUME_FROM_FIRST_OFFSET);
                        consumer.setConsumeThreadMin(1);
                        consumer.setConsumeThreadMax(1);
                        consumer.setPersistConsumerOffsetInterval(500);
                        consumer.registerConsumeMessageHook(new ConsumeMessageHook() {
                            @Override public String hookName() { return "seckill-b4-observer"; }
                            @Override public void consumeMessageBefore(ConsumeMessageContext context) {}
                            @Override public void consumeMessageAfter(ConsumeMessageContext context) {
                                for (var msg : context.getMsgList()) {
                                    deliveries.add(new Delivery(msg.getMsgId(), msg.getQueueOffset(),
                                            msg.getReconsumeTimes(), context.getStatus()));
                                }
                            }
                        });
                    }
                    return bean;
                }
            });
            app.refresh();

            var containers = app.getBeansOfType(DefaultRocketMQListenerContainer.class);
            assertThat(containers).hasSize(1);
            var container = containers.values().iterator().next();
            assertThat(container.isRunning()).isTrue();
            assertThat(container.getConsumerGroup()).isEqualTo("seckill-merchant-closed");
            assertThat(container.getTopic()).isEqualTo(TOPIC);
            var consumer = container.getConsumer();
            var queues = consumer.fetchSubscribeMessageQueues(TOPIC);
            assertThat(queues).hasSize(1);
            var queue = queues.iterator().next();
            await(() -> consumer.getDefaultMQPushConsumerImpl().getRebalanceImpl()
                    .getProcessQueueTable().containsKey(queue), "assigned " + queue);
            assertThat(consumer.maxOffset(queue)).isEqualTo(4);
            var seen = new java.util.ArrayList<Delivery>();
            for (int i = 0; i < 4; i++) {
                var delivery = deliveries.poll(25, TimeUnit.SECONDS);
                assertThat(delivery).as("real callback for %s", container.getConsumerGroup()).isNotNull();
                System.out.printf("SECKILL_ACK group=%s %s%n", container.getConsumerGroup(), delivery);
                seen.add(delivery);
            }
            assertThat(seen).filteredOn(delivery -> delivery.result().equals(OK)).hasSize(4);
            assertThat(seen).filteredOn(delivery -> delivery.retries() == 0).extracting(Delivery::offset)
                    .containsExactlyInAnyOrder(0L, 1L, 2L, 3L);
            var sourceWire = new Properties();
            try (var manifest = Files.newInputStream(Path.of(System.getenv("MERCHANT_LISTENER_MANIFEST")))) {
                sourceWire.load(manifest);
            }
            assertThat(seen).filteredOn(delivery -> delivery.retries() == 0).extracting(Delivery::id)
                    .containsExactlyInAnyOrder(sourceWire.getProperty("old.closedId"),
                            sourceWire.getProperty("relay.closedId"),
                            sourceWire.getProperty("oldCopy.closedId"),
                            sourceWire.getProperty("relayCopy.closedId"))
                    .doesNotHaveDuplicates();

            await(() -> consumer.getOffsetStore().readOffset(queue, ReadOffsetType.READ_FROM_STORE) == 4,
                    "persisted broker offset 4 for " + container.getConsumerGroup());
            System.out.printf("SECKILL_OFFSET group=%s committed=4%n", container.getConsumerGroup());
            assertThat(deliveries).isEmpty();
            assertThat(db.queryForList(
                    "SELECT status FROM seckill_session WHERE id BETWEEN 1900040011 AND 1900040013 ORDER BY id",
                    Integer.class)).containsExactly(2, 2, 1);
            assertThat(db.queryForObject("SELECT COUNT(*) FROM seckill_stock_release", Integer.class))
                    .isEqualTo(stockEvents);
        }
    }

    private static <T> void registerMapper(AnnotationConfigApplicationContext app, SqlSessionTemplate session,
                                           Class<T> mapper) {
        app.registerBean(mapper, () -> session.getMapper(mapper));
    }

    private static void await(java.util.function.BooleanSupplier check, String expectation) throws InterruptedException {
        long deadline = System.nanoTime() + Duration.ofSeconds(25).toNanos();
        while (!check.getAsBoolean()) {
            assertThat(System.nanoTime()).as(expectation).isLessThan(deadline);
            TimeUnit.MILLISECONDS.sleep(50);
        }
    }

    private record Delivery(String id, long offset, int retries, String result) {}

    @Configuration(proxyBeanMethods = false)
    @EnableTransactionManagement
    static class Transactions {}
}
