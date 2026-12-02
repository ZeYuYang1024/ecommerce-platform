package com.ecommerce.seckill.service;

import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.ecommerce.seckill.entity.SeckillItem;
import com.ecommerce.seckill.entity.SeckillSession;

import java.util.List;

public interface SeckillService {
    SeckillSession createSession(SeckillSession session);

    SeckillSession createSession(SeckillSession session, Long merchantId);

    List<SeckillSession> listSessions();

    Page<SeckillSession> listSessions(int page, int size);

    Page<SeckillSession> listSessionsByMerchant(Long merchantId, int page, int size);

    List<SeckillSession> activeSessions();

    Page<SeckillSession> activeSessions(int page, int size);

    SeckillSession getSession(Long id);

    SeckillItem createItem(SeckillItem item);

    SeckillItem createItem(SeckillItem item, Long merchantId);

    List<SeckillItem> listItems(Long sessionId);

    Page<SeckillItem> listItems(Long sessionId, int page, int size);

    SeckillItem getItem(Long sessionId, Long itemId);

    Page<SeckillItem> listItemsByMerchant(Long merchantId, Long sessionId, int page, int size);

    String placeOrder(Long itemId, Long userId, String clientRequestId,
                      String receiverName, String receiverPhone, String receiverAddress);

    OrderRequestStatus findOrderRequest(Long userId, String clientRequestId, Long itemId);

    record OrderRequestStatus(String orderNo, boolean reserved, boolean canRetry) {}

    void preloadStock(Long itemId);

    void releaseOrderStock(Long itemId, String orderNo);
}
