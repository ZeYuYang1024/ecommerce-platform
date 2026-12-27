package com.ecommerce.notification.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.ecommerce.notification.entity.MerchantApprovalNotification;
import com.ecommerce.notification.entity.MerchantApprovalNotification.Status;

import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Update;

public interface MerchantApprovalNotificationMapper
        extends BaseMapper<MerchantApprovalNotification> {
    @Update(
            """
            UPDATE merchant_approval_notification
            SET status='SENDING', attempt_id=#{attempt}, notification_log_id=#{logId},
                claimed_at=CURRENT_TIMESTAMP, claimed_by=#{actor}, claim_reason=#{reason}
            WHERE id=#{id} AND status='READY'
            """)
    int claim(
            @Param("id") long id,
            @Param("attempt") long attempt,
            @Param("logId") long logId,
            @Param("actor") String actor,
            @Param("reason") String reason);

    @Update(
            """
            UPDATE merchant_approval_notification
            SET status=#{status}, error_code=#{errorCode}, completed_at=CURRENT_TIMESTAMP
            WHERE id=#{id} AND status='SENDING' AND attempt_id=#{attempt}
            """)
    int finish(
            @Param("id") long id,
            @Param("attempt") long attempt,
            @Param("status") Status status,
            @Param("errorCode") String errorCode);
}
