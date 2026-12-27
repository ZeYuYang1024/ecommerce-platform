package com.ecommerce.product.consumer;

import com.baomidou.mybatisplus.core.MybatisConfiguration;
import com.baomidou.mybatisplus.core.toolkit.GlobalConfigUtils;
import com.baomidou.mybatisplus.spring.MybatisSqlSessionFactoryBean;
import com.ecommerce.common.config.MetaObjectHandlerConfig;
import com.ecommerce.common.config.JacksonConfig;
import com.ecommerce.common.outbox.OutboxMapper;
import com.ecommerce.common.outbox.OutboxService;
import com.ecommerce.common.outbox.OutboxServiceImpl;
import com.ecommerce.product.client.MerchantSalesClient;
import com.ecommerce.product.service.ProductService;
import com.ecommerce.product.service.impl.ProductServiceImpl;
import tools.jackson.databind.json.JsonMapper;
import org.apache.ibatis.executor.Executor;
import org.apache.ibatis.mapping.MappedStatement;
import org.apache.ibatis.plugin.Interceptor;
import org.apache.ibatis.plugin.Intercepts;
import org.apache.ibatis.plugin.Invocation;
import org.apache.ibatis.plugin.Signature;
import org.springframework.dao.DataAccessResourceFailureException;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import java.util.concurrent.atomic.AtomicInteger;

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
import java.util.concurrent.atomic.AtomicReference;

import static org.assertj.core.api.Assertions.assertThat;

class MerchantClosedListenerIT {
    private static final long OLD_SHOP = 9007199254740993L;
    private static final long RELAY_SHOP = 9007199254740994L;
    private static final String TOPIC = "merchant-closed";
    private static final String OK = "CONSUME_SUCCESS";

    @Test
    void realClosureReplaysCommitOneSearchEventPerProductAndRollbackTogether() throws Exception {
        String url = System.getenv("PRODUCT_PILOT_MYSQL_URL");
        String nameserver = System.getenv("MERCHANT_PILOT_NAMESRV");
        String token = System.getenv("MERCHANT_PILOT_TOKEN");
        assertThat(url).matches("jdbc:mysql://127\\.0\\.0\\.1:[0-9]+/ecommerce_product\\?connectionTimeZone=UTC&forceConnectionTimeZoneToSession=true");
        assertThat(nameserver).matches("127\\.0\\.0\\.1:[0-9]+");
        assertThat(token).matches("[a-f0-9]{48}");
        var source = new DriverManagerDataSource(url, "merchant_pilot", System.getenv("MERCHANT_PILOT_MYSQL_PASSWORD"));
        var db = new JdbcTemplate(source);
        db.setQueryTimeout(8);
        assertThat(db.queryForObject("SELECT token FROM merchant_pilot_guard.guard", String.class)).isEqualTo(token);
        assertThat(db.queryForObject("SELECT DATABASE()", String.class)).isEqualTo("ecommerce_product");
        db.update("""
                INSERT INTO spu(id,name,category_id,merchant_id,status) VALUES
                  (1900040011,'old-product',1,?,1), (1900040012,'relay-product',1,?,1),
                  (1900040013,'unrelated-product',1,?,1)
                """, OLD_SHOP, RELAY_SHOP, RELAY_SHOP + 1);
        var config = new MybatisConfiguration();
        config.addInterceptor(new RollbackOnce());
        var factory = new MybatisSqlSessionFactoryBean();
        factory.setDataSource(source);
        factory.setConfiguration(config);
        factory.setGlobalConfig(GlobalConfigUtils.defaults().setMetaObjectHandler(
                new MetaObjectHandlerConfig().metaObjectHandler()));
        var session = new SqlSessionTemplate(factory.getObject());
        config.addMappers("com.ecommerce.product.mapper");
        config.addMapper(OutboxMapper.class);
        var deliveries = new LinkedBlockingQueue<Delivery>();
        var observationFailure = new AtomicReference<Throwable>();
        try (var app = new AnnotationConfigApplicationContext()) {
            app.getEnvironment().getPropertySources().addFirst(new MapPropertySource("pilot", Map.of(
                    "rocketmq.name-server", nameserver, "spring.application.name", "product-b4-" + token.substring(0, 12))));
            app.register(Transactions.class, RocketMQAutoConfiguration.class, MerchantClosedConsumer.class, ProductServiceImpl.class, JacksonConfig.class);
            app.registerBean(JdbcTransactionManager.class, () -> new JdbcTransactionManager(source));
            // This collaborator is outside the consumer path. Any unexpected call should fail.
            var merchantLookup = org.mockito.Mockito.mock(MerchantSalesClient.class);
            app.registerBean(MerchantSalesClient.class, () -> merchantLookup);
            app.registerBean(OutboxService.class, () -> new OutboxServiceImpl(session.getMapper(OutboxMapper.class),
                    app.getBean(JsonMapper.class)::writeValueAsString));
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
                            @Override public String hookName() { return "product-b4-observer"; }
                            @Override public void consumeMessageBefore(ConsumeMessageContext context) {}
                            @Override public void consumeMessageAfter(ConsumeMessageContext context) {
                                try {
                                    if ("RECONSUME_LATER".equals(context.getStatus())) {
                                        assertThat(db.queryForObject("SELECT status FROM spu WHERE id=1900040011",
                                                Integer.class)).isOne();
                                        assertThat(db.queryForObject(
                                                "SELECT COUNT(*) FROM message_outbox WHERE aggregate_id='1900040011'",
                                                Integer.class)).isZero();
                                    }
                                } catch (RuntimeException | AssertionError failure) {
                                    observationFailure.set(failure);
                                } finally {
                                    for (var msg : context.getMsgList()) {
                                        deliveries.add(new Delivery(msg.getMsgId(), msg.getQueueOffset(),
                                                msg.getReconsumeTimes(), context.getStatus()));
                                    }
                                }
                            }
                        });
                    }
                    return bean;
                }
            });
            app.refresh();
            assertThat(org.springframework.aop.support.AopUtils.isAopProxy(app.getBean(ProductService.class))).isTrue();
            var containers = app.getBeansOfType(DefaultRocketMQListenerContainer.class);
            assertThat(containers).hasSize(1);
            var container = containers.values().iterator().next();
            assertThat(container.isRunning()).isTrue();
            assertThat(container.getConsumerGroup()).isEqualTo("product-merchant-closed");
            assertThat(container.getTopic()).isEqualTo(TOPIC);
            var consumer = container.getConsumer();
            var queues = consumer.fetchSubscribeMessageQueues(TOPIC);
            assertThat(queues).hasSize(1);
            var queue = queues.iterator().next();
            await(() -> consumer.getDefaultMQPushConsumerImpl().getRebalanceImpl()
                    .getProcessQueueTable().containsKey(queue), "assigned " + queue);
            assertThat(consumer.maxOffset(queue)).isEqualTo(4);
            var seen = new java.util.ArrayList<Delivery>();
            for (int i = 0; i < 5; i++) {
                var delivery = deliveries.poll(25, TimeUnit.SECONDS);
                assertThat(delivery).as("real callback for %s", container.getConsumerGroup()).isNotNull();
                System.out.printf("PRODUCT_ACK group=%s %s%n", container.getConsumerGroup(), delivery);
                seen.add(delivery);
            }
            assertThat(observationFailure.get()).isNull();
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
            assertThat(seen).filteredOn(delivery -> delivery.result().equals("RECONSUME_LATER"))
                    .hasSize(1).allSatisfy(delivery -> assertThat(delivery.retries()).isZero());
            assertThat(seen).filteredOn(delivery -> delivery.retries() == 1)
                    .hasSize(1).allSatisfy(delivery -> assertThat(delivery.result()).isEqualTo(OK));
            await(() -> consumer.getOffsetStore().readOffset(queue, ReadOffsetType.READ_FROM_STORE) == 4,
                    "persisted broker offset 4 for " + container.getConsumerGroup());
            System.out.printf("PRODUCT_OFFSET group=%s committed=4%n", container.getConsumerGroup());
            assertThat(deliveries).isEmpty();
            assertThat(db.queryForList(
                    "SELECT status FROM spu WHERE id BETWEEN 1900040011 AND 1900040013 ORDER BY id",
                    Integer.class)).containsExactly(0, 0, 1);
            assertThat(db.queryForList("""
                    SELECT aggregate_id FROM message_outbox WHERE topic='product-search-sync'
                    AND JSON_UNQUOTE(JSON_EXTRACT(payload_json,'$.action'))='UPSERT'
                    AND JSON_UNQUOTE(JSON_EXTRACT(payload_json,'$.spuId'))=aggregate_id
                    ORDER BY aggregate_id
                    """, String.class)).containsExactly("1900040011", "1900040012");
            assertThat(db.queryForObject("SELECT COUNT(*) FROM message_outbox", Integer.class)).isEqualTo(2);
            org.mockito.Mockito.verifyNoInteractions(merchantLookup);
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
    @Intercepts(@Signature(type = Executor.class, method = "update", args = {MappedStatement.class, Object.class}))
    static final class RollbackOnce implements Interceptor {
        private final AtomicInteger calls = new AtomicInteger();

        @Override public Object intercept(Invocation invocation) throws Throwable {
            Object result = invocation.proceed();
            String statement = ((MappedStatement) invocation.getArgs()[0]).getId();
            if (statement.endsWith("OutboxMapper.insert") && calls.incrementAndGet() == 1) {
                assertThat(TransactionSynchronizationManager.isActualTransactionActive()).isTrue();
                assertThat(result).isEqualTo(1);
                throw new DataAccessResourceFailureException("controlled downstream write fault");
            }
            return result;
        }
    }

    private record Delivery(String id, long offset, int retries, String result) {}

    @Configuration(proxyBeanMethods = false)
    @EnableTransactionManagement
    static class Transactions {}
}
