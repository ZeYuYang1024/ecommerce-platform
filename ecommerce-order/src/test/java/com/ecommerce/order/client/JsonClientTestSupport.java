package com.ecommerce.order.client;

import com.ecommerce.common.config.JacksonConfig;
import org.springframework.cloud.openfeign.support.FeignHttpMessageConverters;
import org.springframework.cloud.openfeign.support.HttpMessageConverterCustomizer;
import org.springframework.cloud.openfeign.support.SpringEncoder;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.converter.json.JacksonJsonHttpMessageConverter;
import tools.jackson.databind.json.JsonMapper;

import java.util.Collection;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

final class JsonClientTestSupport {
    private JsonClientTestSupport() {}

    static AnnotationConfigApplicationContext clientContext() {
        var context = new AnnotationConfigApplicationContext();
        context.register(JacksonConfig.class, FeignHttpMessageConverters.class);
        context.registerBean(HttpMessageConverterCustomizer.class, () -> converters ->
                converters.addFirst(new JacksonJsonHttpMessageConverter(context.getBean(JsonMapper.class))));
        context.refresh();
        return context;
    }

    static SpringEncoder encoder(AnnotationConfigApplicationContext context) {
        return new SpringEncoder(context.getBeanProvider(FeignHttpMessageConverters.class));
    }

    static void assertJsonContentType(Map<String, ? extends Collection<String>> headers) {
        var contentTypes = headers.entrySet().stream()
                .filter(entry -> HttpHeaders.CONTENT_TYPE.equalsIgnoreCase(entry.getKey()))
                .flatMap(entry -> entry.getValue().stream())
                .toList();
        assertThat(contentTypes).as("Content-Type").singleElement().satisfies(value ->
                assertThat(MediaType.APPLICATION_JSON.equalsTypeAndSubtype(MediaType.parseMediaType(value)))
                        .as("Expected application/json Content-Type, got %s", value).isTrue());
    }
}
