package com.ecommerce.notification.channel;

import com.ecommerce.notification.entity.NotificationLog;

public interface NotificationChannel {
    void send(NotificationLog log);
    String getType();

    /** A channel may use this only when it can prove the send had no side effect. */
    final class DefinitelyNotSentException extends RuntimeException {
        public DefinitelyNotSentException(String message) {
            super(message);
        }
    }
}
