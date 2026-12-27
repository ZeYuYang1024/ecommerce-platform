package com.ecommerce.notification.service.impl;

import static org.assertj.core.api.Assertions.assertThat;

import com.baomidou.mybatisplus.core.MybatisConfiguration;
import com.baomidou.mybatisplus.core.toolkit.GlobalConfigUtils;
import com.baomidou.mybatisplus.spring.MybatisSqlSessionFactoryBean;
import com.ecommerce.common.config.MetaObjectHandlerConfig;
import com.ecommerce.notification.channel.NotificationChannel;
import com.ecommerce.notification.consumer.MerchantApprovedConsumer;
import com.ecommerce.notification.entity.NotificationLog;
import com.ecommerce.notification.service.NotificationService;

import org.apache.ibatis.plugin.Interceptor;
import org.mybatis.spring.SqlSessionTemplate;
import org.springframework.aop.support.AopUtils;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.env.MapPropertySource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.jdbc.support.JdbcTransactionManager;
import org.springframework.transaction.annotation.EnableTransactionManagement;

import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.Consumer;

final class NotificationPilot implements AutoCloseable {
    static final String TEMPLATE = "MERCHANT_APPROVED";
    static final String EVENT = "9007199254740995";
    static final long MERCHANT = 9007199254740993L;

    volatile Runnable afterCommit = () -> {};
    final JdbcTemplate jdbc;
    final RecordingChannel channel = new RecordingChannel();
    final DriverManagerDataSource dataSource;
    AnnotationConfigApplicationContext spring;

    NotificationPilot() {
        String url = required("NOTIFICATION_PILOT_MYSQL_URL");
        if (!url.matches(
                "jdbc:mysql://127\\.0\\.0\\.1:[0-9]+/ecommerce_notification\\?connectionTimeZone=UTC&forceConnectionTimeZoneToSession=true")) {
            throw new IllegalStateException("Use the isolated Merchant pilot script");
        }
        dataSource =
                new DriverManagerDataSource(
                        url, "merchant_pilot", required("MERCHANT_PILOT_MYSQL_PASSWORD"));
        jdbc = new JdbcTemplate(dataSource);
        jdbc.setQueryTimeout(8);
        assertThat(jdbc.queryForObject("SELECT DATABASE()", String.class))
                .isEqualTo("ecommerce_notification");
        assertThat(
                        jdbc.queryForObject(
                                "SELECT token FROM merchant_pilot_guard.guard", String.class))
                .isEqualTo(required("MERCHANT_PILOT_TOKEN"));
        clean();
    }

    void start(boolean strict, Interceptor interceptor, Class<?>... additional) throws Exception {
        start(strict, interceptor, null, additional);
    }

    void startWithListener(boolean strict, Interceptor interceptor, ApprovalListenerProbe probe,
                           Class<?>... additional) throws Exception {
        start(strict, interceptor, probe, additional);
    }

    private void start(boolean strict, Interceptor interceptor, ApprovalListenerProbe probe,
                       Class<?>... additional) throws Exception {
        if (spring != null) spring.close();
        var configuration = new MybatisConfiguration();
        if (interceptor != null) configuration.addInterceptor(interceptor);
        var factory = new MybatisSqlSessionFactoryBean();
        factory.setDataSource(dataSource);
        factory.setConfiguration(configuration);
        factory.setGlobalConfig(
                GlobalConfigUtils.defaults()
                        .setMetaObjectHandler(new MetaObjectHandlerConfig().metaObjectHandler()));
        var session = new SqlSessionTemplate(factory.getObject());
        configuration.addMappers("com.ecommerce.notification.mapper");
        spring = new AnnotationConfigApplicationContext();
        spring.getEnvironment()
                .getPropertySources()
                .addFirst(
                        new MapPropertySource(
                                "pilot",
                                Map.of(
                                        "notification.merchant-approval.strict",
                                        Boolean.toString(strict))));
        spring.register(
                Transactions.class, NotificationServiceImpl.class, MerchantApprovedConsumer.class);
        if (additional.length > 0) spring.register(additional);
        spring.registerBean(
                JdbcTransactionManager.class,
                () ->
                        new JdbcTransactionManager(dataSource) {
                            @Override
                            protected void doCommit(
                                    org.springframework.transaction.support.DefaultTransactionStatus
                                            status) {
                                super.doCommit(status);
                                afterCommit.run();
                            }
                        });
        for (Class<?> mapper : configuration.getMapperRegistry().getMappers()) {
            registerMapper(session, mapper);
        }
        spring.registerBean(NotificationChannel.class, () -> channel);
        if (probe != null) probe.configure(spring);
        spring.refresh();
        assertThat(AopUtils.isAopProxy(spring.getBean(NotificationService.class))).isTrue();
    }

    private <T> void registerMapper(SqlSessionTemplate session, Class<T> type) {
        spring.registerBean(type, () -> session.getMapper(type));
    }

    String status(String event) {
        return jdbc.query(
                "SELECT status FROM merchant_approval_notification WHERE approval_event_id=?",
                rs -> rs.next() ? rs.getString(1) : null,
                event);
    }

    MerchantApprovalNotifications operations() {
        return spring.getBean(MerchantApprovalNotifications.class);
    }

    MerchantApprovedConsumer consumer() {
        return spring.getBean(MerchantApprovedConsumer.class);
    }

    void template(long id, int active, String type, String title) {
        jdbc.update(
                """
                INSERT INTO notification_template(id,template_code,name,type,title,content,status)
                VALUES (?,?,?,?,?, 'Welcome {merchantId} {merchantName}',?)
                """,
                id,
                TEMPLATE,
                "synthetic",
                type,
                title,
                active);
    }

    int number(String sql) {
        return jdbc.queryForObject(sql, Integer.class);
    }

    private void clean() {
        if (number(
                        """
SELECT COUNT(*) FROM information_schema.tables
WHERE table_schema=DATABASE() AND table_name='merchant_approval_notification'
""")
                == 1) {
            jdbc.update("DELETE FROM merchant_approval_notification");
        }
        jdbc.update("DELETE FROM notification_log");
        jdbc.update("DELETE FROM notification_template");
    }

    private static String required(String name) {
        String value = System.getenv(name);
        if (value == null || value.isBlank())
            throw new IllegalStateException("Missing sandbox variable " + name);
        return value;
    }

    @Override
    public void close() {
        try {
            if (spring != null) spring.close();
        } finally {
            clean();
        }
    }

    @Configuration(proxyBeanMethods = false)
    @EnableTransactionManagement
    static class Transactions {}

    static final class RecordingChannel implements NotificationChannel {
        final List<NotificationLog> calls = new CopyOnWriteArrayList<>();
        volatile Consumer<NotificationLog> behavior = log -> {};

        @Override
        public void send(NotificationLog log) {
            calls.add(log);
            behavior.accept(log);
        }

        @Override
        public String getType() {
            return "APP_PUSH";
        }
    }
}
