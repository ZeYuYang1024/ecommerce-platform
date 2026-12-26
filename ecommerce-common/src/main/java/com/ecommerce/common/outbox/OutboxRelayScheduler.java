package com.ecommerce.common.outbox;

import lombok.extern.slf4j.Slf4j;

import org.springframework.scheduling.annotation.Scheduled;

import java.util.Arrays;

@Slf4j
public class OutboxRelayScheduler {

    private final OutboxRelay relay;

    public OutboxRelayScheduler(OutboxRelay relay) {
        this.relay = relay;
    }

    @Scheduled(fixedDelayString = "${outbox.publisher.fixed-delay-ms:5000}")
    public void poll() {
        try {
            OutboxInterruption.check();
            RelayRunResult result = relay.runOnce();
            OutboxInterruption.check();
            if (result.hasActivity()) {
                log.info("Outbox relay batch finished: {}", result);
            }
        } catch (RuntimeException failure) {
            if (OutboxInterruption.restore(failure)) {
                log.info("Outbox relay interrupted; batch aborted");
            } else if (failure instanceof OutboxPersistenceException persistence) {
                log.error(
                        "Outbox relay persistence failure; batch aborted: operation={}",
                        persistence.getOperation());
            } else {
                // Exception messages and causes may contain JSON or transport-generated payload
                // text.
                log.error(
                        "Unexpected outbox relay failure; batch aborted: type={}, frames={}",
                        failure.getClass().getName(),
                        Arrays.toString(failure.getStackTrace()));
            }
        }
    }
}
