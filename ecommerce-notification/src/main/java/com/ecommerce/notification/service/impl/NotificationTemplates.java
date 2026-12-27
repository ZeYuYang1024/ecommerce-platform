package com.ecommerce.notification.service.impl;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.ecommerce.notification.entity.NotificationTemplate;
import com.ecommerce.notification.mapper.NotificationTemplateMapper;

import java.util.Map;

final class NotificationTemplates {
    private NotificationTemplates() {}

    static NotificationTemplate enabled(NotificationTemplateMapper mapper, String code) {
        return mapper.selectOne(
                new LambdaQueryWrapper<NotificationTemplate>()
                        .eq(NotificationTemplate::getTemplateCode, code)
                        .eq(NotificationTemplate::getStatus, 1)
                        .last("LIMIT 1"));
    }

    static String render(String template, Map<String, String> values) {
        String result = template == null ? "" : template;
        if (values != null) {
            for (var value : values.entrySet()) {
                result = result.replace("{" + value.getKey() + "}", value.getValue());
            }
        }
        return result;
    }
}
