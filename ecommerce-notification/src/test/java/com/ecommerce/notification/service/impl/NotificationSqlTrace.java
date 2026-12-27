package com.ecommerce.notification.service.impl;

import org.apache.ibatis.executor.statement.StatementHandler;
import org.apache.ibatis.plugin.Interceptor;
import org.apache.ibatis.plugin.Intercepts;
import org.apache.ibatis.plugin.Invocation;
import org.apache.ibatis.plugin.Signature;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import java.sql.Connection;
import java.sql.Statement;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;

@Intercepts(
        @Signature(
                type = StatementHandler.class,
                method = "update",
                args = {Statement.class}))
final class NotificationSqlTrace implements Interceptor {
    final List<Write> writes = new CopyOnWriteArrayList<>();
    final ThreadLocal<String> lastWrite = new ThreadLocal<>();
    volatile Hook before = write -> {};
    volatile Hook after = write -> {};

    @Override
    public Object intercept(Invocation invocation) throws Throwable {
        var handler = (StatementHandler) invocation.getTarget();
        var sql = handler.getBoundSql().getSql().replaceAll("\\s+", " ").strip();
        var connection = ((Statement) invocation.getArgs()[0]).getConnection();
        var write =
                new Write(
                        sql,
                        connectionId(connection),
                        TransactionSynchronizationManager.isActualTransactionActive(),
                        -1);
        lastWrite.set(sql);
        before.accept(write);
        int rows = (int) invocation.proceed();
        var completed = new Write(sql, write.connection(), write.transaction(), rows);
        writes.add(completed);
        System.out.printf(
                "APPROVAL_SQL thread=%s connection=%d tx=%s rows=%d %s%n",
                Thread.currentThread().getName(),
                completed.connection(),
                completed.transaction(),
                rows,
                sql);
        after.accept(completed);
        return rows;
    }

    private static long connectionId(Connection connection) throws Exception {
        try (var statement = connection.createStatement();
                var result = statement.executeQuery("SELECT CONNECTION_ID()")) {
            if (!result.next()) throw new IllegalStateException("No JDBC connection ID");
            return result.getLong(1);
        }
    }

    record Write(String sql, long connection, boolean transaction, int rows) {
        boolean insertLedger() {
            return sql.startsWith("INSERT INTO merchant_approval_notification");
        }

        boolean claim() {
            return sql.startsWith("UPDATE merchant_approval_notification SET status='SENDING'");
        }

        boolean finishLog() {
            return sql.startsWith("UPDATE notification_log");
        }
    }

    @FunctionalInterface
    interface Hook {
        void accept(Write write) throws Exception;
    }
}
