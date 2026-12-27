package com.ecommerce.notification.service.impl;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.ecommerce.common.util.SnowflakeUtils;
import com.ecommerce.notification.entity.MerchantApprovalNotification;
import com.ecommerce.notification.entity.MerchantApprovalNotification.Status;
import com.ecommerce.notification.entity.NotificationLog;
import com.ecommerce.notification.mapper.MerchantApprovalNotificationMapper;
import com.ecommerce.notification.mapper.NotificationLogMapper;
import com.ecommerce.notification.mapper.NotificationTemplateMapper;

import lombok.RequiredArgsConstructor;

import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDateTime;
import java.util.Map;

@Service
@RequiredArgsConstructor
public class MerchantApprovalTransactions {
    static final String SOURCE = "merchant.approved";
    static final String PURPOSE = "MERCHANT_APPROVED";

    private final MerchantApprovalNotificationMapper ledger;
    private final NotificationTemplateMapper templates;
    private final NotificationLogMapper logs;

    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public MerchantApprovalNotification prepare(
            String event, long merchant, Map<String, String> parameters) {
        var existing = findEvent(event);
        if (existing != null) return existing;

        var row = new MerchantApprovalNotification();
        row.setId(SnowflakeUtils.nextId());
        row.setSource(SOURCE);
        row.setPurpose(PURPOSE);
        row.setApprovalEventId(event);
        row.setMerchantId(merchant);
        var template = NotificationTemplates.enabled(templates, PURPOSE);
        if (template == null) {
            row.setStatus(Status.SKIPPED);
            row.setCompletedAt(LocalDateTime.now());
        } else {
            row.setStatus(Status.READY);
            row.setTemplateId(template.getId());
            row.setChannelType(template.getType());
            row.setTitle(NotificationTemplates.render(template.getTitle(), parameters));
            row.setContent(NotificationTemplates.render(template.getContent(), parameters));
        }
        requireOne(ledger.insert(row), "insert ledger");
        return row;
    }

    @Transactional(propagation = Propagation.REQUIRES_NEW, readOnly = true)
    public MerchantApprovalNotification find(String event) {
        return findEvent(event);
    }

    private MerchantApprovalNotification findEvent(String event) {
        return ledger.selectOne(
                new LambdaQueryWrapper<MerchantApprovalNotification>()
                        .eq(MerchantApprovalNotification::getSource, SOURCE)
                        .eq(MerchantApprovalNotification::getApprovalEventId, event)
                        .eq(MerchantApprovalNotification::getPurpose, PURPOSE));
    }

    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public Claim claim(MerchantApprovalNotification row, String actor, String reason) {
        long attempt = SnowflakeUtils.nextId();
        Long previousLogId = row.getNotificationLogId();
        long logId = previousLogId == null ? SnowflakeUtils.nextId() : previousLogId;
        int changed = ledger.claim(row.getId(), attempt, logId, actor, reason);
        if (changed == 0) return null;
        requireOne(changed, "claim approval");

        NotificationLog log;
        if (previousLogId == null) {
            log = new NotificationLog();
            log.setId(logId);
            log.setTemplateId(row.getTemplateId());
            log.setType(row.getChannelType());
            log.setTitle(row.getTitle());
            log.setContent(row.getContent());
            log.setRecipient(row.getRecipient());
            log.setStatus(0);
            requireOne(logs.insert(log), "insert pending log");
        } else {
            log = logs.selectById(logId);
            if (log == null || !Integer.valueOf(0).equals(log.getStatus())) {
                throw new IllegalStateException("Missing pending notification log");
            }
        }
        return new Claim(row.getId(), attempt, logId, log);
    }

    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public boolean finish(Claim claim, Outcome outcome) {
        int changed =
                ledger.finish(
                        claim.ledgerId(), claim.attemptId(), outcome.status(), outcome.code());
        if (changed == 0) return false;
        requireOne(changed, "finish approval");
        var update =
                new LambdaUpdateWrapper<NotificationLog>()
                        .eq(NotificationLog::getId, claim.logId())
                        .eq(NotificationLog::getStatus, 0)
                        .set(NotificationLog::getStatus, outcome.logStatus())
                        .set(NotificationLog::getErrorMsg, outcome.logError())
                        .set(NotificationLog::getSentAt, outcome.sentAt());
        requireOne(logs.update(null, update), "finish notification log");
        return true;
    }

    private static void requireOne(int changed, String operation) {
        if (changed != 1) throw new IllegalStateException("Unexpected affected rows: " + operation);
    }

    record Claim(long ledgerId, long attemptId, long logId, NotificationLog log) {}

    record Outcome(
            Status status, int logStatus, String code, String logError, LocalDateTime sentAt) {}
}
