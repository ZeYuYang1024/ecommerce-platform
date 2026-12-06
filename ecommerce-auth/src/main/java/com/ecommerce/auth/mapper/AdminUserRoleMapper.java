package com.ecommerce.auth.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.ecommerce.auth.entity.AdminUserRole;
import org.apache.ibatis.annotations.Delete;
import org.apache.ibatis.annotations.Insert;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;

@Mapper
public interface AdminUserRoleMapper extends BaseMapper<AdminUserRole> {
    @Insert("""
            INSERT INTO admin_user_role (id, admin_user_id, role_id, deleted)
            VALUES (#{id}, #{adminUserId}, #{roleId}, 0)
            ON DUPLICATE KEY UPDATE deleted = 0
            """)
    int ensureActiveBinding(@Param("id") Long id,
                            @Param("adminUserId") Long adminUserId,
                            @Param("roleId") Long roleId);

    @Delete("DELETE FROM admin_user_role WHERE admin_user_id = #{adminUserId} AND role_id = #{roleId}")
    int hardDeleteByUserAndRole(@Param("adminUserId") Long adminUserId,
                                @Param("roleId") Long roleId);
}
