package com.ecommerce.common.outbox;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.same;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.verifyNoMoreInteractions;
import static org.mockito.Mockito.when;

import com.ecommerce.common.config.JacksonConfig;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.NullAndEmptySource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;

import tools.jackson.core.JsonParser;
import tools.jackson.core.exc.StreamConstraintsException;
import tools.jackson.core.exc.StreamReadException;
import tools.jackson.databind.DatabindException;
import tools.jackson.databind.DeserializationContext;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ValueDeserializer;
import tools.jackson.databind.annotation.JsonDeserialize;
import tools.jackson.databind.exc.InvalidDefinitionException;
import tools.jackson.databind.exc.MismatchedInputException;
import tools.jackson.databind.exc.ValueInstantiationException;
import tools.jackson.databind.json.JsonMapper;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;

class OutboxPayloadReaderTest {

    private final ApplicationContextRunner mapperContext =
            new ApplicationContextRunner().withUserConfiguration(JacksonConfig.class);

    @Test
    void readsProjectSerializationFormatsForLongTimeAmountAndEnum() {
        mapperContext.run(
                context -> {
                    var mapper = context.getBean(JsonMapper.class);
                    var reader = new JacksonOutboxPayloadReader(mapper);
                    var expected =
                            new Payload(
                                    9007199254740993L,
                                    LocalDateTime.of(2026, 5, 29, 10, 11, 12),
                                    new BigDecimal("19.20"),
                                    Status.READY);
                    String stored =
                            "{\"id\":\"9007199254740993\",\"time\":\"2026-05-29 10:11:12\","
                                    + "\"amount\":19.20,\"status\":\"READY\"}";
                    assertThat(reader.read(stored, Payload.class)).isEqualTo(expected);
                    assertThat(reader.read(mapper.writeValueAsString(expected), Payload.class))
                            .isEqualTo(expected);
                });
    }

    @ParameterizedTest
    @NullAndEmptySource
    @ValueSource(strings = {" \n\t ", " \nnull\t "})
    void rejectsAbsentAndLiteralNullWithoutCallingJackson(String json) {
        var mapper = mock(JsonMapper.class);
        var reader = new JacksonOutboxPayloadReader(mapper);
        assertThatThrownBy(() -> reader.read(json, Payload.class))
                .isInstanceOfSatisfying(
                        InvalidOutboxPayloadException.class,
                        failure -> {
                            assertThat(failure.getPayloadType()).isEqualTo(Payload.class.getName());
                            assertThat(failure.getCause()).isNull();
                        });
        verifyNoInteractions(mapper);
    }

    @ParameterizedTest
    @ValueSource(
            strings = {
                "{",
                "{\"id\":[]}",
                "{\"status\":\"UNKNOWN\"}",
                "\"\"",
                "{} {}",
                "{\"time\":\"bad-date\"}",
                "{\"id\":9223372036854775808}",
                "{\"id\":\"9223372036854775808\"}"
            })
    void convertsOnlyJacksonInputFailures(String json) {
        mapperContext.run(
                context -> {
                    var reader = new JacksonOutboxPayloadReader(context.getBean(JsonMapper.class));
                    assertThatThrownBy(() -> reader.read(json, Payload.class))
                            .isInstanceOfSatisfying(
                                    InvalidOutboxPayloadException.class,
                                    failure ->
                                            assertThat(failure.getCause())
                                                    .isInstanceOfAny(
                                                            StreamReadException.class,
                                                            MismatchedInputException.class));
                });
    }

    @Test
    void aNullBindingResultIsInvalidEvenForCustomMapperBehavior() {
        var mapper = mock(JsonMapper.class);
        when(mapper.readValue("{}", Payload.class)).thenReturn(null);
        assertThatThrownBy(() -> new JacksonOutboxPayloadReader(mapper).read("{}", Payload.class))
                .isInstanceOf(InvalidOutboxPayloadException.class);
    }

    @Test
    void preservesJacksonDefinitionAndConstructorDefectsAndOtherRuntimeFailures() {
        mapperContext.run(
                context -> {
                    var reader = new JacksonOutboxPayloadReader(context.getBean(JsonMapper.class));
                    assertThatThrownBy(() -> reader.read("{}", Undefined.class))
                            .isInstanceOf(InvalidDefinitionException.class);
                    assertThatThrownBy(() -> reader.read("{\"value\":1}", Broken.class))
                            .isInstanceOf(ValueInstantiationException.class)
                            .hasRootCauseInstanceOf(IllegalStateException.class);
                });
        var mapper = mock(JsonMapper.class);
        var bug = new NullPointerException("configuration bug");
        when(mapper.readValue("{}", Payload.class)).thenThrow(bug);
        assertThatThrownBy(() -> new JacksonOutboxPayloadReader(mapper).read("{}", Payload.class))
                .isSameAs(bug);
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void convertsJacksonInputConstraints(boolean deepTree) {
        mapperContext.run(
                context -> {
                    var reader = new JacksonOutboxPayloadReader(context.getBean(JsonMapper.class));
                    String json =
                            deepTree
                                    ? "{\"tree\":" + "[".repeat(600) + "0" + "]".repeat(600) + "}"
                                    : oversizedNumber();
                    Class<?> type = deepTree ? TreePayload.class : Payload.class;

                    assertThatThrownBy(() -> reader.read(json, type))
                            .isInstanceOf(InvalidOutboxPayloadException.class)
                            .hasCauseInstanceOf(StreamConstraintsException.class);
                });
    }

    @Test
    void anOversizedNumberExhaustsOnlyItsRowAndAllowsTheFollowingSend() {
        mapperContext.run(
                context -> {
                    var service = mock(OutboxService.class);
                    var transport = mock(OutboxTransport.class);
                    var reader = new JacksonOutboxPayloadReader(context.getBean(JsonMapper.class));
                    var bad = message(oversizedNumber());
                    var good = message("{\"id\":17}");
                    var deadline = LocalDateTime.of(2026, 5, 29, 10, 2);
                    var badLease = new OutboxLease(1L, deadline, 0);
                    var goodLease = new OutboxLease(2L, deadline, 0);
                    var payload = new Payload(17L, null, null, null);
                    when(service.loadPendingBatch(2)).thenReturn(List.of(bad, good));
                    when(service.markSending(same(bad))).thenReturn(Optional.of(badLease));
                    when(service.markSending(same(good))).thenReturn(Optional.of(goodLease));
                    when(service.markPermanentlyFailed(
                                    same(badLease), eq("INVALID_PAYLOAD: test-topic")))
                            .thenReturn(true);
                    when(service.markSent(same(goodLease))).thenReturn(true);

                    var relay =
                            new DefaultOutboxRelay(
                                    service, registry(Payload.class), reader, transport, 2);
                    assertThat(relay.runOnce())
                            .isEqualTo(new RelayRunResult(2, 2, 1, 0, 1, 0, 0, 0));

                    var order = inOrder(service, transport);
                    order.verify(service).loadPendingBatch(2);
                    order.verify(service).markSending(same(bad));
                    order.verify(service)
                            .markPermanentlyFailed(
                                    same(badLease), eq("INVALID_PAYLOAD: test-topic"));
                    order.verify(service).markSending(same(good));
                    order.verify(transport).send("test-topic", payload);
                    order.verify(service).markSent(same(goodLease));
                    verifyNoMoreInteractions(service, transport);
                });
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void customDeserializerDefectOrInterruptionAbortsWithoutACompletionUpdate(boolean interrupted) {
        mapperContext.run(
                context -> {
                    var service = mock(OutboxService.class);
                    var transport = mock(OutboxTransport.class);
                    var reader = new JacksonOutboxPayloadReader(context.getBean(JsonMapper.class));
                    var bad =
                            message(
                                    interrupted
                                            ? "{\"value\":\"interrupt\"}"
                                            : "{\"value\":\"bug\"}");
                    var good = message("{\"value\":\"ok\"}");
                    var lease = new OutboxLease(1L, LocalDateTime.of(2026, 5, 29, 10, 2), 0);
                    when(service.loadPendingBatch(2)).thenReturn(List.of(bad, good));
                    when(service.markSending(same(bad))).thenReturn(Optional.of(lease));
                    var relay =
                            new DefaultOutboxRelay(
                                    service, registry(CustomPayload.class), reader, transport, 2);

                    try {
                        assertThatThrownBy(relay::runOnce)
                                .isInstanceOf(DatabindException.class)
                                .hasRootCauseInstanceOf(
                                        interrupted
                                                ? InterruptedException.class
                                                : IllegalStateException.class);
                        assertThat(Thread.currentThread().isInterrupted()).isEqualTo(interrupted);
                        verify(service).loadPendingBatch(2);
                        verify(service).markSending(same(bad));
                        verifyNoMoreInteractions(service);
                        verifyNoInteractions(transport);
                    } finally {
                        Thread.interrupted();
                    }
                });
    }

    private static TopicRegistry registry(Class<?> type) {
        return TopicRegistry.of(List.of(TopicDescriptor.of("test-topic", type)));
    }

    private static OutboxMessage message(String json) {
        var row = new OutboxMessage();
        row.setTopic("test-topic");
        row.setPayloadJson(json);
        return row;
    }

    private static String oversizedNumber() {
        return "{\"id\":" + "9".repeat(1100) + "}";
    }

    private record TreePayload(JsonNode tree) {}

    private record CustomPayload(@JsonDeserialize(using = CustomReader.class) String value) {}

    static class CustomReader extends ValueDeserializer<String> {
        @Override
        public String deserialize(JsonParser parser, DeserializationContext context) {
            return switch (parser.getString()) {
                case "bug" -> throw new IllegalStateException("custom deserializer defect");
                case "interrupt" -> throw new IllegalStateException(new InterruptedException());
                default -> parser.getString();
            };
        }
    }

    private enum Status {
        READY
    }

    private record Payload(Long id, LocalDateTime time, BigDecimal amount, Status status) {}

    private interface Undefined {}

    private record Broken(int value) {
        private Broken {
            throw new IllegalStateException("broken constructor");
        }
    }
}
