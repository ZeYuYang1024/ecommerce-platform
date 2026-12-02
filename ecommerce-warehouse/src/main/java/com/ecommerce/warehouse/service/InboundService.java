package com.ecommerce.warehouse.service;

import com.baomidou.mybatisplus.core.metadata.IPage;
import com.ecommerce.warehouse.dto.request.CreateInboundRequest;
import com.ecommerce.warehouse.dto.request.ShelveInboundRequest;
import com.ecommerce.warehouse.dto.response.InboundOrderVO;

public interface InboundService {

    IPage<InboundOrderVO> listInbounds(int page, int size, Long warehouseId, Integer status, Long merchantId);

    InboundOrderVO getInbound(Long id);

    InboundOrderVO createInbound(CreateInboundRequest req);

    void confirmReceived(Long id);

    void confirmShelved(Long id, ShelveInboundRequest request);

    void completeInbound(Long id);
}
