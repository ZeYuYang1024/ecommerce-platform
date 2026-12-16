package com.ecommerce.auth.entity;

import lombok.Data;
import lombok.EqualsAndHashCode;
import com.baomidou.mybatisplus.annotation.TableName;
import com.ecommerce.common.entity.BaseEntity;

@Data
@EqualsAndHashCode(callSuper = true)
@TableName("user")
public class User extends BaseEntity {
    private String username;
    private String password;
    private String phone;
    private String avatar;
    private Integer status;

    public void setPhone(String phone) {
        // 注册和 MyBatis 读取历史空字符串时使用相同的未绑定值。
        this.phone = normalizePhone(phone);
    }

    public static String normalizePhone(String phone) {
        // uk_phone 允许多个 NULL。网页 trim() 也会清除 Java isBlank() 忽略的不换行空格。
        if (phone == null || phone.codePoints().allMatch(c -> Character.isWhitespace(c) || Character.isSpaceChar(c))) {
            return null;
        }
        return phone;
    }
}
