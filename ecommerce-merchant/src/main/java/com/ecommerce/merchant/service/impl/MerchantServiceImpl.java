package com.ecommerce.merchant.service.impl;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.ecommerce.common.result.BusinessException;
import com.ecommerce.common.util.SnowflakeUtils;
import com.ecommerce.merchant.common.MerchantErrorCode;
import com.ecommerce.merchant.dto.request.MerchantAuditRequest;
import com.ecommerce.merchant.dto.request.MerchantRegisterRequest;
import com.ecommerce.merchant.dto.request.MerchantUpdateRequest;
import com.ecommerce.merchant.dto.response.MerchantVO;
import com.ecommerce.merchant.entity.Merchant;
import com.ecommerce.merchant.entity.MerchantAudit;
import com.ecommerce.merchant.mapper.MerchantAuditMapper;
import com.ecommerce.merchant.mapper.MerchantMapper;
import com.ecommerce.merchant.service.MerchantService;
import com.ecommerce.common.dto.MerchantApprovedMessage;
import com.ecommerce.common.dto.MerchantClosedMessage;
import com.ecommerce.common.outbox.OutboxService;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDateTime;
import java.util.List;
import java.util.stream.Collectors;

@Slf4j
@Service
public class MerchantServiceImpl implements MerchantService {

    private final MerchantMapper merchantMapper;
    private final MerchantAuditMapper auditMapper;
    private final OutboxService outboxService;

    public MerchantServiceImpl(MerchantMapper merchantMapper, MerchantAuditMapper auditMapper,
                                OutboxService outboxService) {
        this.merchantMapper = merchantMapper;
        this.auditMapper = auditMapper;
        this.outboxService = outboxService;
    }

    @Override
    @Transactional
    public MerchantVO register(MerchantRegisterRequest request) {
        // 检查店铺名称是否已存在
        Long count = merchantMapper.selectCount(
                new LambdaQueryWrapper<Merchant>().eq(Merchant::getName, request.getName()));
        if (count > 0) {
            throw new BusinessException(MerchantErrorCode.MERCHANT_NAME_EXISTS);
        }

        Merchant merchant = new Merchant();
        merchant.setId(SnowflakeUtils.nextId());
        merchant.setName(request.getName());
        merchant.setLogo(request.getLogo());
        merchant.setContactName(request.getContactName());
        merchant.setContactPhone(request.getContactPhone());
        merchant.setBusinessLicense(request.getBusinessLicense());
        merchant.setStatus(0); // 待审核
        merchantMapper.insert(merchant);

        return toVO(merchant);
    }

    @Override
    public MerchantVO getById(Long id) {
        Merchant merchant = merchantMapper.selectById(id);
        if (merchant == null) {
            throw new BusinessException(MerchantErrorCode.MERCHANT_NOT_FOUND);
        }
        return toVO(merchant);
    }

    @Override
    public MerchantVO update(Long id, MerchantUpdateRequest request) {
        Merchant merchant = merchantMapper.selectById(id);
        if (merchant == null) {
            throw new BusinessException(MerchantErrorCode.MERCHANT_NOT_FOUND);
        }
        if (request.getName() != null && !request.getName().equals(merchant.getName())) {
            Long count = merchantMapper.selectCount(new LambdaQueryWrapper<Merchant>()
                    .eq(Merchant::getName, request.getName())
                    .ne(Merchant::getId, id));
            if (count > 0) {
                throw new BusinessException(MerchantErrorCode.MERCHANT_NAME_EXISTS);
            }
        }
        merchant.setName(request.getName());
        merchant.setLogo(request.getLogo());
        merchant.setContactName(request.getContactName());
        merchant.setContactPhone(request.getContactPhone());
        merchant.setBusinessLicense(request.getBusinessLicense());
        // Preserve the stored timestamp, including any concurrent audit update. The old fill
        // handler supplied the current time only for a legacy row with no timestamp.
        merchantMapper.update(null, new LambdaUpdateWrapper<Merchant>()
                .eq(Merchant::getId, id)
                .set(merchant.getName() != null, Merchant::getName, merchant.getName())
                .set(merchant.getLogo() != null, Merchant::getLogo, merchant.getLogo())
                .set(merchant.getContactName() != null, Merchant::getContactName, merchant.getContactName())
                .set(merchant.getContactPhone() != null, Merchant::getContactPhone, merchant.getContactPhone())
                .set(merchant.getBusinessLicense() != null, Merchant::getBusinessLicense, merchant.getBusinessLicense())
                .setSql("updated_at = COALESCE(updated_at, {0})", LocalDateTime.now()));
        return toVO(merchant);
    }

    @Override
    public List<MerchantVO> listAll(Integer status) {
        LambdaQueryWrapper<Merchant> wrapper = new LambdaQueryWrapper<>();
        if (status != null) {
            wrapper.eq(Merchant::getStatus, status);
        }
        wrapper.orderByDesc(Merchant::getCreatedAt);
        return merchantMapper.selectList(wrapper).stream()
                .map(this::toVO)
                .collect(Collectors.toList());
    }

    public List<MerchantVO> list(Integer status) {
        return listAll(status);
    }

    @Override
    public Page<MerchantVO> list(Integer status, int page, int size) {
        LambdaQueryWrapper<Merchant> wrapper = new LambdaQueryWrapper<>();
        if (status != null) {
            wrapper.eq(Merchant::getStatus, status);
        }
        wrapper.orderByDesc(Merchant::getCreatedAt);
        Page<Merchant> pageReq = new Page<>(page, size);
        merchantMapper.selectPage(pageReq, wrapper);
        return new Page<MerchantVO>(pageReq.getCurrent(), pageReq.getSize(), pageReq.getTotal())
                .setRecords(pageReq.getRecords().stream()
                        .map(this::toVO)
                        .collect(Collectors.toList()));
    }

    @Override
    @Transactional
    public MerchantVO audit(Long id, MerchantAuditRequest request, Long auditorId) {
        if (request.getAction() < 1 || request.getAction() > 3) {
            throw new BusinessException(MerchantErrorCode.INVALID_AUDIT_ACTION);
        }
        if (request.getAction() == 2 && (request.getComment() == null || request.getComment().isBlank())) {
            throw new BusinessException(MerchantErrorCode.REJECTION_REASON_REQUIRED);
        }

        Merchant merchant = merchantMapper.selectById(id);
        if (merchant == null) {
            throw new BusinessException(MerchantErrorCode.MERCHANT_NOT_FOUND);
        }
        boolean closing = request.getAction() == 3;
        if (closing && Integer.valueOf(3).equals(merchant.getStatus())) return toVO(merchant);
        int expectedStatus = closing && Integer.valueOf(1).equals(merchant.getStatus()) ? 1 : 0;
        MerchantErrorCode wrongStatus = closing ? MerchantErrorCode.MERCHANT_NOT_OPERATING : MerchantErrorCode.MERCHANT_NOT_PENDING;
        if (!Integer.valueOf(expectedStatus).equals(merchant.getStatus())) throw new BusinessException(wrongStatus);

        int updated = merchantMapper.update(null,
                new com.baomidou.mybatisplus.core.conditions.update.UpdateWrapper<Merchant>()
                        .eq("id", id)
                        .eq("status", expectedStatus)
                        .set("status", request.getAction())
                        .set("reason", request.getComment()));
        if (updated == 0) {
            throw new BusinessException(wrongStatus);
        }
        merchant.setStatus(request.getAction());
        merchant.setReason(request.getComment());

        // 记录审核日志
        MerchantAudit audit = new MerchantAudit();
        audit.setId(SnowflakeUtils.nextId());
        audit.setMerchantId(id);
        audit.setAuditorId(auditorId);
        audit.setAction(request.getAction());
        audit.setComment(request.getComment());
        auditMapper.insert(audit);

        // 审核通过事件与商家状态在同一事务中写入，提交后由 Outbox 发布。
        if (request.getAction() == 1) {
            outboxService.enqueue("merchant", String.valueOf(id), "merchant-approved",
                    new MerchantApprovedMessage(id, merchant.getName(), audit.getId().toString()));
        } else if (closing) {
            outboxService.enqueue("merchant", String.valueOf(id), MerchantClosedMessage.TOPIC, new MerchantClosedMessage(id));
        }

        return toVO(merchant);
    }

    private MerchantVO toVO(Merchant m) {
        MerchantVO vo = new MerchantVO();
        vo.setId(m.getId());
        vo.setName(m.getName());
        vo.setLogo(m.getLogo());
        vo.setContactName(m.getContactName());
        vo.setContactPhone(m.getContactPhone());
        vo.setBusinessLicense(m.getBusinessLicense());
        vo.setStatus(m.getStatus());
        vo.setStatusText(statusText(m.getStatus()));
        vo.setReason(m.getReason());
        vo.setCreatedAt(m.getCreatedAt());
        return vo;
    }

    private String statusText(Integer status) {
        if (status == null) return "未知";
        if (status == 0) return "待审核";
        if (status == 1) return "已通过";
        if (status == 2) return "已驳回";
        if (status == 3) return "已关停";
        return "未知";
    }
}
