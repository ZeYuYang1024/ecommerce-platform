package com.ecommerce.seckill.consumer;

import com.ecommerce.common.dto.SeckillStockReleaseMessage;
import com.ecommerce.seckill.service.SeckillService;
import org.apache.rocketmq.spring.annotation.RocketMQMessageListener;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.NullSource;
import org.junit.jupiter.params.provider.ValueSource;
import tools.jackson.databind.json.JsonMapper;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatIllegalArgumentException;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.only;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;

class SeckillStockReleaseListenerTest {
    private static final String VALID_JSON = """
            {"itemId":4294967311,"orderNo":"SK-91"}""";

    private final JsonMapper mapper = JsonMapper.builder().build();
    private final SeckillService service = mock(SeckillService.class);
    private final SeckillStockReleaseListener listener = new SeckillStockReleaseListener(service);

    @Test
    void subscribesToStockReleaseTopic() {
        RocketMQMessageListener subscription = SeckillStockReleaseListener.class
                .getAnnotation(RocketMQMessageListener.class);

        assertThat(subscription).isNotNull();
        assertThat(subscription.topic()).isEqualTo("seckill-stock-release");
    }

    @Test
    void releasesStockOnceWithOriginalItemIdAndOrderNo() {
        listener.onMessage(mapper.readValue(VALID_JSON, SeckillStockReleaseMessage.class));

        verify(service, only()).releaseOrderStock(4294967311L, "SK-91");
    }

    @ParameterizedTest
    @NullSource
    @ValueSource(strings = {
            "{\"orderNo\":\"SK-91\"}",
            "{\"itemId\":4294967311}",
            "{\"itemId\":4294967311,\"orderNo\":\"\"}",
            "{\"itemId\":4294967311,\"orderNo\":\"   \"}"
    })
    void rejectsInvalidMessagesWithoutCallingService(String json) {
        SeckillStockReleaseMessage message = json == null ? null
                : mapper.readValue(json, SeckillStockReleaseMessage.class);

        assertThatIllegalArgumentException().isThrownBy(() -> listener.onMessage(message));
        verifyNoInteractions(service);
    }

    @Test
    void propagatesOriginalServiceFailure() {
        SeckillStockReleaseMessage message = mapper.readValue(VALID_JSON, SeckillStockReleaseMessage.class);
        IllegalStateException failure = new IllegalStateException("Stock release failed");
        doThrow(failure).when(service).releaseOrderStock(4294967311L, "SK-91");

        assertThatThrownBy(() -> listener.onMessage(message)).isSameAs(failure);
        verify(service, only()).releaseOrderStock(4294967311L, "SK-91");
    }
}
