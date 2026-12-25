package com.ecommerce.common.outbox;

/** Failure reported by the Spring or MyBatis persistence boundary. */
public class OutboxPersistenceException extends RuntimeException {

    private final String operation;

    public OutboxPersistenceException(String operation, Throwable cause) {
        super("Outbox persistence failed during " + operation, cause);
        this.operation = operation;
    }

    public String getOperation() {
        return operation;
    }
}
