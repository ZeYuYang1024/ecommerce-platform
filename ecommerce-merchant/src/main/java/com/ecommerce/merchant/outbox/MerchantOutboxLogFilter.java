package com.ecommerce.merchant.outbox;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.turbo.TurboFilter;
import ch.qos.logback.core.spi.FilterReply;
import com.ecommerce.common.dto.MerchantClosedMessage;
import com.ecommerce.common.outbox.DefaultOutboxRelay;
import com.ecommerce.common.outbox.OutboxFailureKind;
import com.ecommerce.common.outbox.OutboxPersistenceException;
import org.slf4j.LoggerFactory;
import org.slf4j.Marker;

import java.time.LocalDateTime;
import java.util.Set;

public final class MerchantOutboxLogFilter extends TurboFilter {
    private static final org.slf4j.Logger SAFE =
            LoggerFactory.getLogger("com.ecommerce.merchant.outbox.SafeOutboxDiagnostics");

    private static final String SCHEDULED_ERROR =
            "org.springframework.scheduling.support.TaskUtils$LoggingErrorHandler";
    private static final Set<String> OUTBOX_OPERATIONS = Set.of(
            "loadPendingBatch", "markSending", "markSent", "markFailed", "markPermanentlyFailed");

    @Override
    public FilterReply decide(Marker marker, Logger logger, Level level, String format,
                              Object[] args, Throwable failure) {
        if (DefaultOutboxRelay.class.getName().equals(logger.getName())) {
            // Replace the relay's per-row events before any appender formats them.
            if (format != null && args != null && args.length >= 4) {
                if (format.startsWith("Outbox permanent failure:") && args[0] instanceof OutboxFailureKind kind) {
                    SAFE.warn("Outbox permanent failure: kind={}, id={}, topic={}",
                            kind, rowId(args[1]), topic(args[2]));
                    return FilterReply.DENY;
                }
                if (format.startsWith("Outbox completion ") && args[0] instanceof Enum<?> outcome
                        && args[3] instanceof LocalDateTime leaseUntil) {
                    if (args.length == 5) {
                        SAFE.error("Outbox completion persistence failure: outcome={}, id={}, topic={},"
                                        + " leaseUntil={}, operation={}",
                                outcome.name(), rowId(args[1]), topic(args[2]), leaseUntil, operation(args[4]));
                    } else {
                        SAFE.warn("Outbox completion lost lease: outcome={}, id={}, topic={}, leaseUntil={}",
                                outcome.name(), rowId(args[1]), topic(args[2]), leaseUntil);
                    }
                    return FilterReply.DENY;
                }
            }
            // An unexpected change in the shared logger must never expose untyped fields.
            SAFE.warn("Unrecognized Outbox relay diagnostic suppressed");
            return FilterReply.DENY;
        }
        if (SCHEDULED_ERROR.equals(logger.getName()) && failure instanceof OutboxPersistenceException persistence) {
            SAFE.error("Merchant scheduled outbox persistence failure: operation={}, exceptionType={}",
                    operation(persistence.getOperation()), failure.getClass().getName());
            return FilterReply.DENY;
        }
        return FilterReply.NEUTRAL;
    }

    private static Object rowId(Object value) {
        return value instanceof Long id ? id : "-";
    }

    private static String topic(Object value) {
        if ("merchant-approved".equals(value)) return "merchant-approved";
        if (MerchantClosedMessage.TOPIC.equals(value)) return MerchantClosedMessage.TOPIC;
        return "unregistered";
    }

    private static String operation(Object value) {
        return value instanceof String operation && OUTBOX_OPERATIONS.contains(operation) ? operation : "unknown";
    }
}
