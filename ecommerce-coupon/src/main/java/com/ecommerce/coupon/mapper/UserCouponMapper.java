package com.ecommerce.coupon.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.ecommerce.coupon.entity.UserCoupon;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Update;

@Mapper
public interface UserCouponMapper extends BaseMapper<UserCoupon> {
    @Update("UPDATE user_coupon SET status = 1, order_no = #{orderNo}, used_at = NOW() "
            + "WHERE id = #{id} AND status = 0")
    int markUsedIfAvailable(@Param("id") Long id, @Param("orderNo") String orderNo);

    @Update("UPDATE user_coupon SET status = 0, order_no = NULL, used_at = NULL "
            + "WHERE id = #{id} AND status = 1 AND order_no = #{orderNo}")
    int releaseForOrder(@Param("id") Long id, @Param("orderNo") String orderNo);
}
