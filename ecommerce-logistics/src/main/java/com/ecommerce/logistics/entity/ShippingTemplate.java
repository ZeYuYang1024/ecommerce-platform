package com.ecommerce.logistics.entity;

import com.baomidou.mybatisplus.annotation.TableName;
import com.baomidou.mybatisplus.annotation.TableField;
import com.baomidou.mybatisplus.annotation.FieldStrategy;
import com.ecommerce.common.entity.BaseEntity;
import lombok.Data;
import lombok.EqualsAndHashCode;

import java.math.BigDecimal;

@Data
@EqualsAndHashCode(callSuper = true)
@TableName("shipping_template")
public class ShippingTemplate extends BaseEntity {
    private String templateName;
    private Long merchantId;
    private Integer calcType;
    private Integer firstUnit;
    private BigDecimal firstFee;
    private Integer continueUnit;
    private BigDecimal continueFee;
    @TableField(updateStrategy = FieldStrategy.ALWAYS)
    private String freeCondition;
    @TableField(updateStrategy = FieldStrategy.ALWAYS)
    private String regionRules;
}
