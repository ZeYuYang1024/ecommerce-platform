package com.ecommerce.common.outbox;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;

@ExtendWith(OutputCaptureExtension.class)
class OutboxRelaySchedulerTest {

    @Test
    void reportsPersistenceAndProgrammingFailuresAndContinuesOnTheNextPoll(CapturedOutput output) {
        var relay = mock(OutboxRelay.class);
        var scheduler = new OutboxRelayScheduler(relay);
        when(relay.runOnce())
                .thenThrow(
                        new OutboxPersistenceException(
                                "loadPendingBatch", new IllegalStateException("private SQL")))
                .thenThrow(new IllegalStateException("private payload"))
                .thenReturn(new RelayRunResult(2, 1, 1, 0, 0, 1, 0, 0));

        scheduler.poll();
        scheduler.poll();
        scheduler.poll();

        verify(relay, times(3)).runOnce();
        assertThat(output)
                .contains(
                        "persistence failure",
                        "operation=loadPendingBatch",
                        "Unexpected outbox relay failure",
                        "loaded=2",
                        "skipped=1",
                        "sent=1")
                .doesNotContain("private SQL", "private payload");
    }

    @Test
    void preservesNestedInterruptionAndDoesNotPollWhileThreadRemainsInterrupted(
            CapturedOutput output) {
        var relay = mock(OutboxRelay.class);
        var scheduler = new OutboxRelayScheduler(relay);
        when(relay.runOnce()).thenThrow(new IllegalStateException(new InterruptedException()));

        try {
            scheduler.poll();
            assertThat(Thread.currentThread().isInterrupted()).isTrue();
            scheduler.poll();
            assertThat(Thread.currentThread().isInterrupted()).isTrue();
        } finally {
            Thread.interrupted();
        }

        verify(relay).runOnce();
        assertThat(output).contains("Outbox relay interrupted").doesNotContain("batch finished");
    }

    @Test
    void alreadyInterruptedThreadDoesNotCallTheRelay() {
        var relay = mock(OutboxRelay.class);
        Thread.currentThread().interrupt();
        try {
            new OutboxRelayScheduler(relay).poll();
            assertThat(Thread.currentThread().isInterrupted()).isTrue();
        } finally {
            Thread.interrupted();
        }
        verifyNoInteractions(relay);
    }
}
