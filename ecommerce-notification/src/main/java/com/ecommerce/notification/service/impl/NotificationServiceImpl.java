package com.ecommerce.notification.service.impl;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.ecommerce.notification.channel.NotificationChannel;
import com.ecommerce.notification.dto.request.SendNotificationRequest;
import com.ecommerce.notification.entity.NotificationLog;
import com.ecommerce.notification.entity.NotificationTemplate;
import com.ecommerce.notification.mapper.NotificationLogMapper;
import com.ecommerce.notification.mapper.NotificationTemplateMapper;
import com.ecommerce.notification.service.NotificationService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDateTime;
import java.util.List;

@Slf4j
@Service
@RequiredArgsConstructor
public class NotificationServiceImpl implements NotificationService {

    private final NotificationTemplateMapper templateMapper;
    private final NotificationLogMapper logMapper;
    private final List<NotificationChannel> channels;

    @Override
    public NotificationTemplate createTemplate(NotificationTemplate template) {
        templateMapper.insert(template);
        return template;
    }

    @Override
    public List<NotificationTemplate> listTemplates() {
        return templateMapper.selectList(new LambdaQueryWrapper<NotificationTemplate>()
                .orderByDesc(NotificationTemplate::getCreatedAt));
    }

    @Override
    @Transactional
    public NotificationLog send(String templateCode, Long userId, SendNotificationRequest request) {
        NotificationTemplate template = NotificationTemplates.enabled(templateMapper, templateCode);
        if (template == null) {
            log.warn("Template not found or disabled: {}", templateCode);
            return null;
        }

        NotificationLog logEntry = new NotificationLog();
        logEntry.setUserId(userId);
        logEntry.setTemplateId(template.getId());
        logEntry.setType(template.getType());
        logEntry.setTitle(NotificationTemplates.render(template.getTitle(), request.getParams()));
        logEntry.setContent(NotificationTemplates.render(template.getContent(), request.getParams()));
        logEntry.setStatus(0);
        logEntry.setRecipient(request.getRecipient());
        logMapper.insert(logEntry);

        // 发送
        for (NotificationChannel channel : channels) {
            if (channel.getType().equals(template.getType())) {
                try {
                    channel.send(logEntry);
                    logEntry.setStatus(1);
                    logEntry.setSentAt(LocalDateTime.now());
                } catch (Exception e) {
                    log.error("Notification send failed: id={}", logEntry.getId(), e);
                    logEntry.setStatus(2);
                    logEntry.setErrorMsg(e.getMessage());
                }
                logMapper.updateById(logEntry);
                return logEntry;
            }
        }
        logEntry.setStatus(2);
        logEntry.setErrorMsg("No matching channel: " + template.getType());
        logMapper.updateById(logEntry);
        return logEntry;
    }

    @Override
    public List<NotificationLog> listLogs(Long userId) {
        return logMapper.selectList(new LambdaQueryWrapper<NotificationLog>()
                .eq(NotificationLog::getUserId, userId)
                .orderByDesc(NotificationLog::getCreatedAt));
    }
}
