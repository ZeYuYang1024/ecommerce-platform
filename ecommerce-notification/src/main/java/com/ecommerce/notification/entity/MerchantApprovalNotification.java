package com.ecommerce.notification.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;

import lombok.Data;

import java.time.LocalDateTime;

@Data
@TableName("merchant_approval_notification")
public class MerchantApprovalNotification {
    public enum Status {
        READY,
        SENDING,
        SENT,
        FAILED,
        UNKNOWN,
        SKIPPED
    }

    @TableId(type = IdType.INPUT)
    private Long id;

    private String source;
    private String approvalEventId;
    private String purpose;
    private Long merchantId;
    private Status status;
    private Long templateId;
    private String channelType;
    private String title;
    private String content;
    private String recipient;
    private Long notificationLogId;
    private Long attemptId;
    private LocalDateTime claimedAt;
    private LocalDateTime completedAt;
    private String errorCode;
    private String claimedBy;
    private String claimReason;
    private LocalDateTime createdAt;
    private LocalDateTime updatedAt;
}
