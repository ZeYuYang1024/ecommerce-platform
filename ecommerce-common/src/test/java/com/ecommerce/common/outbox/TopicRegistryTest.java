package com.ecommerce.common.outbox;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatIllegalArgumentException;
import static org.assertj.core.api.Assertions.assertThatIllegalStateException;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.NullAndEmptySource;
import org.junit.jupiter.params.provider.ValueSource;

import java.util.ArrayList;
import java.util.List;

class TopicRegistryTest {

    @Test
    void registrationLooksUpExactTopicAndTakesAnImmutableSnapshot() {
        var first = TopicDescriptor.of("event-a", String.class);
        var second = TopicDescriptor.of("event-b", String.class);
        var source = new ArrayList<>(List.of(first, second));
        var registry = TopicRegistry.of(source);

        source.clear();
        assertThat(registry.topics()).containsExactly("event-a", "event-b");
        assertThat(registry.find("event-a")).containsSame(first);
        assertThat(registry.find("event-b")).containsSame(second);
        assertThat(registry.find("Event-a")).isEmpty();
        assertThat(registry.find(" event-a")).isEmpty();
        assertThat(registry.find("unknown")).isEmpty();
        assertThat(registry.find(null)).isEmpty();
        assertThatThrownBy(() -> registry.topics().remove("event-a"))
                .isInstanceOf(UnsupportedOperationException.class);
    }

    @Test
    void rejectsDuplicateTopicEvenForTheSamePayloadType() {
        var descriptor = TopicDescriptor.of("event", String.class);
        assertThatIllegalStateException()
                .isThrownBy(() -> TopicRegistry.of(List.of(descriptor, descriptor)))
                .withMessageContaining("event");
        assertThatIllegalStateException()
                .isThrownBy(
                        () ->
                                TopicRegistry.of(
                                        List.of(
                                                descriptor,
                                                TopicDescriptor.of("event", Long.class))));
    }

    @ParameterizedTest
    @NullAndEmptySource
    @ValueSource(strings = {" ", "\t\n"})
    void rejectsMissingOrBlankTopic(String topic) {
        assertThatIllegalArgumentException()
                .isThrownBy(() -> TopicDescriptor.of(topic, String.class));
    }

    @Test
    void validatesTheDeclaredTypeAndStorageLength() {
        assertThatIllegalArgumentException().isThrownBy(() -> TopicDescriptor.of("event", null));
        assertThat(TopicDescriptor.of("x".repeat(128), String.class).topic()).hasSize(128);
        assertThatIllegalArgumentException()
                .isThrownBy(() -> TopicDescriptor.of("x".repeat(129), String.class));
    }

    @Test
    void countsSupplementaryCharactersAsOneStorageCharacterWithoutChangingTheTopic() {
        String supplementary = Character.toString(0x1F680);
        String boundary = supplementary.repeat(128);
        var registered = TopicDescriptor.of(boundary, String.class);

        assertThat(registered.topic()).isEqualTo(boundary);
        assertThat(TopicRegistry.of(List.of(registered)).find(boundary)).containsSame(registered);
        assertThatIllegalArgumentException()
                .isThrownBy(() -> TopicDescriptor.of(boundary + supplementary, String.class));
    }

    @Test
    void anEmptyRegistryIsValidUntilRelayIsEnabled() {
        var registry = TopicRegistry.of(List.of());
        assertThat(registry.topics()).isEmpty();
        assertThat(registry.find("unknown")).isEmpty();
    }
}
