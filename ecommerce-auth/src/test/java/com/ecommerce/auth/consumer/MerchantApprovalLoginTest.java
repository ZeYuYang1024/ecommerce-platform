package com.ecommerce.auth.consumer;

import com.baomidou.mybatisplus.core.MybatisConfiguration;
import com.baomidou.mybatisplus.core.MybatisSqlSessionFactoryBuilder;
import com.baomidou.mybatisplus.core.toolkit.GlobalConfigUtils;
import com.ecommerce.auth.common.AuthErrorCode;
import com.ecommerce.auth.dto.request.LoginRequest;
import com.ecommerce.auth.entity.AdminUser;
import com.ecommerce.auth.mapper.AdminUserMapper;
import com.ecommerce.auth.mapper.AdminUserRoleMapper;
import com.ecommerce.auth.mapper.PermissionMapper;
import com.ecommerce.auth.mapper.RoleMapper;
import com.ecommerce.auth.mapper.RolePermissionMapper;
import com.ecommerce.auth.mapper.UserMapper;
import com.ecommerce.auth.service.impl.AuthServiceImpl;
import com.ecommerce.auth.service.impl.MerchantAccountProvisioningService;
import com.ecommerce.common.config.MetaObjectHandlerConfig;
import com.ecommerce.common.dto.MerchantApprovedMessage;
import com.ecommerce.common.result.BusinessException;
import com.ecommerce.common.util.JwtUtils;
import org.apache.ibatis.mapping.Environment;
import org.apache.ibatis.transaction.jdbc.JdbcTransactionFactory;
import org.h2.jdbcx.JdbcDataSource;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.util.DigestUtils;

import java.nio.charset.StandardCharsets;
import java.sql.Connection;
import java.sql.SQLException;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.InstanceOfAssertFactories.list;

class MerchantApprovalLoginTest {

    @ParameterizedTest(name = "legacy account already exists: {0}")
    @ValueSource(booleans = {false, true})
    void approvalGrantsStorePermissionsAndRedeliveryRespectsRoleRevocation(boolean legacyAccountExists)
            throws SQLException {
        JdbcDataSource dataSource = new JdbcDataSource();
        dataSource.setURL("jdbc:h2:mem:merchant_approval;MODE=MySQL");
        MybatisConfiguration configuration = new MybatisConfiguration();
        configuration.setEnvironment(new Environment("test", new JdbcTransactionFactory(), dataSource));
        configuration.setMapUnderscoreToCamelCase(true);
        GlobalConfigUtils.getGlobalConfig(configuration).setMetaObjectHandler(new MetaObjectHandlerConfig().metaObjectHandler());
        configuration.addMapper(AdminUserMapper.class);
        configuration.addMapper(AdminUserRoleMapper.class);
        configuration.addMapper(RoleMapper.class);
        configuration.addMapper(RolePermissionMapper.class);
        configuration.addMapper(PermissionMapper.class);
        configuration.addMapper(UserMapper.class);

        try (var session = new MybatisSqlSessionFactoryBuilder().build(configuration).openSession()) {
            seedMerchantRole(session.getConnection());
            var admins = session.getMapper(AdminUserMapper.class);
            var bindings = session.getMapper(AdminUserRoleMapper.class);
            if (legacyAccountExists) {
                var legacyAccount = new AdminUser();
                legacyAccount.setId(42L);
                legacyAccount.setUsername("m_2001");
                legacyAccount.setPassword(DigestUtils.md5DigestAsHex("merchant_2001".getBytes(StandardCharsets.UTF_8)));
                legacyAccount.setMerchantId(2001L);
                legacyAccount.setType("merchant");
                legacyAccount.setStatus(1);
                admins.insert(legacyAccount);
                session.commit();
            }
            var provisioning = new MerchantAccountProvisioningService(admins, bindings, session.getMapper(RoleMapper.class));
            var consumer = new MerchantApprovedConsumer(provisioning);
            var event = new MerchantApprovedMessage(2001L, "Test merchant");

            consumer.onMessage(event);
            session.commit();

            var auth = new AuthServiceImpl(session.getMapper(UserMapper.class), admins, bindings,
                    session.getMapper(RolePermissionMapper.class), session.getMapper(PermissionMapper.class));
            var request = new LoginRequest();
            request.setUsername("m_2001");
            request.setPassword("merchant_2001");
            var login = auth.adminLogin(request);

            assertThat(login.getType()).isEqualTo("merchant");
            assertThat(login.getMerchantId()).isEqualTo(2001L);
            if (legacyAccountExists) {
                assertThat(login.getUserId()).isEqualTo(42L);
            }
            assertThat(JwtUtils.parse(login.getToken()).get("permissions"))
                    .asInstanceOf(list(String.class))
                    .containsExactlyInAnyOrder("merchants", "orders", "products");

            consumer.onMessage(event);
            session.commit();
            assertThat(admins.selectList(null)).hasSize(1);
            assertThat(bindings.selectList(null)).singleElement().satisfies(binding -> {
                assertThat(binding.getAdminUserId()).isEqualTo(login.getUserId());
                assertThat(binding.getRoleId()).isEqualTo(3L);
            });

            bindings.deleteById(bindings.selectList(null).getFirst().getId());
            session.commit();
            consumer.onMessage(event);
            session.commit();

            assertThat(bindings.selectList(null)).isEmpty();
            assertThatThrownBy(() -> auth.adminLogin(request))
                    .isInstanceOfSatisfying(BusinessException.class,
                            error -> assertThat(error.getErrorCode()).isEqualTo(AuthErrorCode.MERCHANT_PERMISSIONS_MISSING));

            assertThat(provisioning.provision(2001L).isCreated()).isFalse();
            session.commit();
            assertThat(bindings.selectList(null)).hasSize(1);
            assertThat(auth.adminLogin(request).getUserId()).isEqualTo(login.getUserId());
        }
    }

    private void seedMerchantRole(Connection connection) throws SQLException {
        try (var statement = connection.createStatement()) {
            statement.execute("""
                    CREATE TABLE admin_user (
                        id BIGINT PRIMARY KEY, username VARCHAR(64) UNIQUE, password VARCHAR(128),
                        avatar VARCHAR(255), status INT, type VARCHAR(20), merchant_id BIGINT,
                        created_at TIMESTAMP, updated_at TIMESTAMP, deleted INT DEFAULT 0
                    );
                    CREATE TABLE admin_user_role (
                        id BIGINT PRIMARY KEY, admin_user_id BIGINT, role_id BIGINT,
                        created_at TIMESTAMP, updated_at TIMESTAMP, deleted INT DEFAULT 0,
                        UNIQUE (admin_user_id, role_id)
                    );
                    CREATE TABLE role (
                        id BIGINT PRIMARY KEY, name VARCHAR(64), code VARCHAR(64), description VARCHAR(256),
                        created_at TIMESTAMP, updated_at TIMESTAMP, deleted INT DEFAULT 0
                    );
                    CREATE TABLE role_permission (
                        id BIGINT PRIMARY KEY, role_id BIGINT, permission_id BIGINT,
                        created_at TIMESTAMP, updated_at TIMESTAMP, deleted INT DEFAULT 0
                    );
                    CREATE TABLE permission (
                        id BIGINT PRIMARY KEY, name VARCHAR(64), code VARCHAR(128), type VARCHAR(20),
                        parent_id BIGINT, path VARCHAR(256), icon VARCHAR(64), sort INT,
                        created_at TIMESTAMP, updated_at TIMESTAMP, deleted INT DEFAULT 0
                    );
                    INSERT INTO role (id, code) VALUES (3, 'merchant');
                    INSERT INTO permission (id, code) VALUES (10, 'merchants'), (20, 'products'), (30, 'orders');
                    INSERT INTO role_permission (id, role_id, permission_id) VALUES (1, 3, 10), (2, 3, 20), (3, 3, 30);
                    """);
        }
    }
}
