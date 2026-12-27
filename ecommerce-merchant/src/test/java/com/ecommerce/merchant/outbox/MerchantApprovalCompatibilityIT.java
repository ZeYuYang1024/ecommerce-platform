package com.ecommerce.merchant.outbox;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.mock;

import com.ecommerce.common.config.JacksonConfig;
import com.ecommerce.common.dto.MerchantApprovedMessage;

import org.apache.rocketmq.spring.support.RocketMQMessageConverter;
import org.junit.jupiter.api.Test;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.springframework.messaging.support.MessageBuilder;

import tools.jackson.databind.json.JsonMapper;

import java.lang.reflect.ParameterizedType;
import java.net.URL;
import java.net.URLClassLoader;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.atomic.AtomicReference;

class MerchantApprovalCompatibilityIT {
    private static final long MERCHANT = 9_007_199_254_740_993L;
    private static final String EVENT = "9007199254740995";
    private static final String OLD =
            """
            {"merchantId":9007199254740993,"merchantName":"phase4-synthetic-shop"}\
            """;
    private static final String NEW =
            """
{"merchantId":9007199254740993,"merchantName":"phase4-synthetic-shop","approvalEventId":"9007199254740995"}\
""";
    private final org.springframework.messaging.converter.MessageConverter converter =
            new RocketMQMessageConverter().getMessageConverter();

    @Test
    void usesArchivedAuthAndNotificationBytecodeWithActualSdkConverter() throws Exception {
        Path legacy = Path.of(MerchantPilot.required("MERCHANT_APPROVAL_LEGACY_ROOT"));
        for (String module : List.of("auth", "notification")) {
            var app = legacy.resolve("old-" + module);
            var common = legacy.resolve("old-common");
            assertThat(app).isDirectory();
            assertThat(common).isDirectory();
            try (var loader =
                    new LegacyLoader(new URL[] {app.toUri().toURL(), common.toUri().toURL()})) {
                var consumerType =
                        loader.loadClass(
                                "com.ecommerce." + module + ".consumer.MerchantApprovedConsumer");
                var dto =
                        (Class<?>)
                                ((ParameterizedType) consumerType.getGenericInterfaces()[0])
                                        .getActualTypeArguments()[0];
                assertThat(dto.getClassLoader()).isSameAs(loader);
                assertThatThrownBy(() -> dto.getMethod("getApprovalEventId"))
                        .isInstanceOf(NoSuchMethodException.class);

                var constructor = consumerType.getConstructors()[0];
                var invocations = new AtomicReference<Object[]>();
                var dependencyType = constructor.getParameterTypes()[0];
                Object dependency =
                        mock(
                                dependencyType,
                                invocation -> {
                                    if (List.of("provisionFromApproval", "send")
                                            .contains(invocation.getMethod().getName())) {
                                        invocations.set(invocation.getArguments());
                                    }
                                    return null;
                                });
                Object consumer = constructor.newInstance(dependency);
                for (String wire : List.of(OLD, NEW)) {
                    Object decoded =
                            converter.fromMessage(MessageBuilder.withPayload(wire).build(), dto);
                    assertThat(decoded).isNotNull();
                    assertThat(dto.getMethod("getMerchantId").invoke(decoded)).isEqualTo(MERCHANT);
                    invocations.set(null);
                    consumerType.getMethod("onMessage", dto).invoke(consumer, decoded);
                    assertThat(invocations.get()).isNotNull();
                    if (module.equals("auth"))
                        assertThat(invocations.get()).containsExactly(MERCHANT);
                    else assertThat(invocations.get()[0]).isEqualTo("MERCHANT_APPROVED");
                }
                System.out.printf(
                        "APPROVAL_COMPAT archived=%s legacy-and-versioned=accepted%n", module);
            }
        }
    }

    @Test
    void projectMapperAndSdkPreserveStringIdentityAndRejectNoncanonicalValues() throws Exception {
        try (var context = new AnnotationConfigApplicationContext(JacksonConfig.class)) {
            var json = context.getBean(JsonMapper.class);
            var legacy = new MerchantApprovedMessage(MERCHANT, "phase4-synthetic-shop");
            var modern = new MerchantApprovedMessage(MERCHANT, "phase4-synthetic-shop", EVENT);
            assertThat(json.readTree(json.writeValueAsString(legacy)).has("approvalEventId"))
                    .isFalse();
            assertThat(
                            json.readTree(json.writeValueAsString(modern))
                                    .get("approvalEventId")
                                    .isString())
                    .isTrue();
            assertThat(json.readValue(OLD, MerchantApprovedMessage.class).getApprovalEventId())
                    .isNull();
            assertThat(json.readValue(NEW, MerchantApprovedMessage.class).getApprovalEventId())
                    .isEqualTo(EVENT);
            assertThat(decode(OLD).getApprovalEventId()).isNull();
            assertThat(decode(NEW).getApprovalEventId()).isEqualTo(EVENT);
            assertThat(decode(NEW.replace("\"" + EVENT + "\"", "null")).getApprovalEventId())
                    .isNull();
            for (String illegal :
                    List.of(
                            "\"\"",
                            "\"001\"",
                            "\"+1\"",
                            "\"-1\"",
                            "\"0\"",
                            "\"1 \"",
                            "\"9223372036854775808\"",
                            "9007199254740995",
                            "true",
                            "{}")) {
                String wire = NEW.replace("\"" + EVENT + "\"", illegal);
                assertThatThrownBy(() -> decode(wire))
                        .hasStackTraceContaining("INVALID_APPROVAL_EVENT_ID");
                assertThatThrownBy(() -> json.readValue(wire, MerchantApprovedMessage.class))
                        .hasStackTraceContaining("INVALID_APPROVAL_EVENT_ID");
            }
            assertThat(
                            decode(NEW.replace(EVENT, Long.toString(Long.MAX_VALUE)))
                                    .getApprovalEventId())
                    .isEqualTo(Long.toString(Long.MAX_VALUE));
        }
    }

    private MerchantApprovedMessage decode(String wire) {
        return (MerchantApprovedMessage)
                converter.fromMessage(
                        MessageBuilder.withPayload(wire).build(), MerchantApprovedMessage.class);
    }

    static final class LegacyLoader extends URLClassLoader {
        LegacyLoader(URL[] classes) {
            super(classes, MerchantApprovalCompatibilityIT.class.getClassLoader());
        }

        @Override
        protected Class<?> loadClass(String name, boolean resolve) throws ClassNotFoundException {
            if (!name.equals(MerchantApprovedMessage.class.getName()))
                return super.loadClass(name, resolve);
            synchronized (getClassLoadingLock(name)) {
                Class<?> loaded = findLoadedClass(name);
                if (loaded == null) loaded = findClass(name);
                if (resolve) resolveClass(loaded);
                return loaded;
            }
        }
    }
}
