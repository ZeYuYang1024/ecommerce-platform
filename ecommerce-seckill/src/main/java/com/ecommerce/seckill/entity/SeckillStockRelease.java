package com.ecommerce.seckill.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

@Data
@TableName("seckill_stock_release")
public class SeckillStockRelease {
    @TableId(type = IdType.INPUT)
    private String orderNo;
    private Long itemId;
}
