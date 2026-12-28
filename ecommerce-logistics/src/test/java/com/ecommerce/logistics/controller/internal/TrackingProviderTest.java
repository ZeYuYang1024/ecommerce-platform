package com.ecommerce.logistics.controller.internal;

import com.ecommerce.common.config.JacksonConfig;
import com.ecommerce.logistics.dto.response.TrackingVO;
import com.ecommerce.logistics.service.ShippingService;
import com.ecommerce.logistics.service.ShippingTemplateService;
import org.junit.jupiter.api.Test;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.springframework.core.io.ClassPathResource;
import org.springframework.http.converter.json.JacksonJsonHttpMessageConverter;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.bind.annotation.GetMapping;
import tools.jackson.databind.json.JsonMapper;

import java.time.LocalDateTime;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

class TrackingProviderTest {

    @Test
    void returnsOrderedTracksForExactShippingId() throws Exception {
        var method = InternalLogisticsController.class.getMethod("getTracking", Long.class);
        assertThat(method.getAnnotation(GetMapping.class).value()).containsExactly("/tracking/shipping/{shippingId}");

        long shippingId = 9007199254740995L;
        var tracking = new TrackingVO();
        tracking.setShippingNo("SHIP-08");
        tracking.setProviderName("顺丰速运");
        tracking.setProviderCode("SF");
        tracking.setTrackingNo("SF080001");
        tracking.setShippingStatus(2);
        tracking.setShippingStatusText("运输中");
        tracking.setTracks(List.of(
                node(LocalDateTime.of(2026, 6, 8, 14, 23, 45), "已到达上海分拨中心", "上海", "ARRIVED"),
                node(LocalDateTime.of(2026, 6, 8, 8, 12, 34), "已揽收", null, "PICKED_UP")));

        var service = mock(ShippingService.class);
        when(service.getTracking(shippingId, null)).thenReturn(tracking);
        var controller = new InternalLogisticsController(service, mock(ShippingTemplateService.class));
        try (var context = new AnnotationConfigApplicationContext(JacksonConfig.class)) {
            var mapper = context.getBean(JsonMapper.class);
            var mvc = MockMvcBuilders.standaloneSetup(controller)
                    .setMessageConverters(new JacksonJsonHttpMessageConverter(mapper)).build();
            var response = mvc.perform(get("/api/v1/internal/logistics/tracking/shipping/{shippingId}", shippingId))
                    .andExpect(status().isOk()).andReturn().getResponse();
            verify(service).getTracking(shippingId, null);

            var sample = new ClassPathResource("contracts/tracking-v1.json");
            var expected = mapper.readTree(sample.getContentAsByteArray());
            assertThat(expected.at("/data/tracks/1/location").isNull()).isTrue();
            assertThat(mapper.readTree(response.getContentAsByteArray())).isEqualTo(expected);
        }
    }

    private static TrackingVO.TraceNode node(LocalDateTime time, String desc, String location, String eventType) {
        var node = new TrackingVO.TraceNode();
        node.setTime(time);
        node.setDesc(desc);
        node.setLocation(location);
        node.setEventType(eventType);
        return node;
    }
}
