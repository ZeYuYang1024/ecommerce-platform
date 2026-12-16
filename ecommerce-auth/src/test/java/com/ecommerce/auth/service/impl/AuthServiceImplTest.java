package com.ecommerce.auth.service.impl;

import com.baomidou.mybatisplus.core.MybatisConfiguration;
import com.baomidou.mybatisplus.core.MybatisSqlSessionFactoryBuilder;
import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.ecommerce.auth.common.AuthErrorCode;
import com.ecommerce.auth.controller.AuthController;
import com.ecommerce.auth.dto.request.LoginRequest;
import com.ecommerce.auth.dto.request.RegisterRequest;
import com.ecommerce.auth.dto.response.LoginResponse;
import com.ecommerce.auth.entity.AdminUser;
import com.ecommerce.auth.entity.AdminUserRole;
import com.ecommerce.auth.entity.Permission;
import com.ecommerce.auth.entity.RolePermission;
import com.ecommerce.auth.mapper.AdminUserRoleMapper;
import com.ecommerce.auth.mapper.PermissionMapper;
import com.ecommerce.auth.mapper.RolePermissionMapper;
import com.ecommerce.auth.entity.User;
import com.ecommerce.auth.mapper.AdminUserMapper;
import com.ecommerce.auth.mapper.UserMapper;
import com.ecommerce.common.result.BusinessException;
import org.apache.ibatis.mapping.Environment;
import org.apache.ibatis.session.SqlSession;
import org.apache.ibatis.transaction.jdbc.JdbcTransactionFactory;
import org.h2.jdbcx.JdbcDataSource;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.ArgumentCaptor;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

import java.util.List;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@ExtendWith(MockitoExtension.class)
class AuthServiceImplTest {

    @Mock private UserMapper userMapper;
    @Mock private AdminUserMapper adminUserMapper;
    @Mock private AdminUserRoleMapper adminUserRoleMapper;
    @Mock private RolePermissionMapper rolePermissionMapper;
    @Mock private PermissionMapper permissionMapper;
    @InjectMocks private AuthServiceImpl authService;

    private static final String TEST_USERNAME = "testuser";
    private static final String TEST_PASSWORD = "123456";
    // MD5 of "123456"
    private static final String MD5_PASSWORD = "e10adc3949ba59abbe56e057f20f883e";

    private User user;
    private AdminUser admin;

    @BeforeEach
    void setUp() {
        user = new User();
        user.setId(1L);
        user.setUsername(TEST_USERNAME);
        user.setPassword(MD5_PASSWORD);
        user.setStatus(1);

        admin = new AdminUser();
        admin.setId(100L);
        admin.setUsername("admin");
        admin.setPassword(MD5_PASSWORD);
        admin.setStatus(1);
    }

    private void stubMerchantRole() {
        var assignment = new AdminUserRole();
        assignment.setRoleId(3L);
        when(adminUserRoleMapper.selectList(any(LambdaQueryWrapper.class))).thenReturn(List.of(assignment));
        var grant = new RolePermission();
        grant.setPermissionId(20L);
        when(rolePermissionMapper.selectList(any(LambdaQueryWrapper.class))).thenReturn(List.of(grant));
        var permission = new Permission();
        permission.setCode("products");
        when(permissionMapper.selectList(any(LambdaQueryWrapper.class))).thenReturn(List.of(permission));
    }

    @Nested
    class RegisterTests {

        @ParameterizedTest
        @ValueSource(strings = {"", "   ", "\u00a0", "\u202f", "\ufeff", "\u0085"})
        void register_shouldNotReserveBlankPhone(String phone) {
            var request = new RegisterRequest();
            request.setUsername(TEST_USERNAME);
            request.setPassword(TEST_PASSWORD);
            request.setPhone(phone);

            authService.register(request);

            verify(userMapper).insert(argThat((User inserted) -> inserted.getPhone() == null));
        }

        @Test
        void register_shouldCreateUserAndReturnToken() {
            RegisterRequest req = new RegisterRequest();
            req.setUsername(TEST_USERNAME);
            req.setPassword(TEST_PASSWORD);
            when(userMapper.exists(any(LambdaQueryWrapper.class))).thenReturn(false);
            when(userMapper.insert(any(User.class))).thenReturn(1);

            LoginResponse resp = authService.register(req);

            assertThat(resp.getUsername()).isEqualTo(TEST_USERNAME);
            assertThat(resp.getUserId()).isNotNull();
            assertThat(resp.getToken()).isNotBlank();
        }

        @Test
        void register_shouldThrow_whenUsernameExists() {
            RegisterRequest req = new RegisterRequest();
            req.setUsername(TEST_USERNAME);
            req.setPassword(TEST_PASSWORD);
            when(userMapper.exists(any(LambdaQueryWrapper.class))).thenReturn(true);

            assertThatThrownBy(() -> authService.register(req))
                    .isInstanceOf(BusinessException.class)
                    .extracting(e -> ((BusinessException) e).getErrorCode().getCode())
                    .isEqualTo(AuthErrorCode.USERNAME_DUPLICATE.getCode());
            verify(userMapper, never()).insert(any(User.class));
        }
    }

    @Nested
    class LoginTests {

        @Test
        void login_shouldReturnToken_whenCredentialsCorrect() {
            LoginRequest req = new LoginRequest();
            req.setUsername(TEST_USERNAME);
            req.setPassword(TEST_PASSWORD);
            when(userMapper.selectOne(any(LambdaQueryWrapper.class))).thenReturn(user);

            LoginResponse resp = authService.login(req);

            assertThat(resp.getUsername()).isEqualTo(TEST_USERNAME);
            assertThat(resp.getToken()).isNotBlank();
        }

        @Test
        void login_shouldThrow_whenUserNotFound() {
            LoginRequest req = new LoginRequest();
            req.setUsername("nobody");
            req.setPassword(TEST_PASSWORD);
            when(userMapper.selectOne(any(LambdaQueryWrapper.class))).thenReturn(null);

            assertThatThrownBy(() -> authService.login(req))
                    .isInstanceOf(BusinessException.class)
                    .extracting(e -> ((BusinessException) e).getErrorCode().getCode())
                    .isEqualTo(AuthErrorCode.USER_NOT_FOUND.getCode());
        }

        @Test
        void login_shouldThrow_whenPasswordWrong() {
            LoginRequest req = new LoginRequest();
            req.setUsername(TEST_USERNAME);
            req.setPassword("wrongpass");
            when(userMapper.selectOne(any(LambdaQueryWrapper.class))).thenReturn(user);

            assertThatThrownBy(() -> authService.login(req))
                    .isInstanceOf(BusinessException.class)
                    .extracting(e -> ((BusinessException) e).getErrorCode().getCode())
                    .isEqualTo(AuthErrorCode.PASSWORD_ERROR.getCode());
        }

        @Test
        void login_shouldThrow_whenUserForbidden() {
            user.setStatus(0);
            LoginRequest req = new LoginRequest();
            req.setUsername(TEST_USERNAME);
            req.setPassword(TEST_PASSWORD);
            when(userMapper.selectOne(any(LambdaQueryWrapper.class))).thenReturn(user);

            assertThatThrownBy(() -> authService.login(req))
                    .isInstanceOf(BusinessException.class)
                    .extracting(e -> ((BusinessException) e).getErrorCode().getCode())
                    .isEqualTo(AuthErrorCode.USER_FORBIDDEN.getCode());
        }
    }

    @Nested
    class AdminLoginTests {

        @Test
        void adminLogin_shouldReturnToken_whenCredentialsCorrect() {
            LoginRequest req = new LoginRequest();
            req.setUsername("admin");
            req.setPassword(TEST_PASSWORD);
            when(adminUserMapper.selectOne(any(LambdaQueryWrapper.class))).thenReturn(admin);

            LoginResponse resp = authService.adminLogin(req);

            assertThat(resp.getUsername()).isEqualTo("admin");
            assertThat(resp.getToken()).isNotBlank();
        }

        @Test
        void merchantLoginRejectsAnAccountWithoutPermissions() {
            admin.setType("merchant");
            admin.setMerchantId(2001L);
            LoginRequest request = new LoginRequest();
            request.setUsername(admin.getUsername());
            request.setPassword(TEST_PASSWORD);
            when(adminUserMapper.selectOne(any(LambdaQueryWrapper.class))).thenReturn(admin);
            when(adminUserRoleMapper.selectList(any(LambdaQueryWrapper.class))).thenReturn(List.of());

            assertThatThrownBy(() -> authService.adminLogin(request))
                    .isInstanceOfSatisfying(BusinessException.class, failure ->
                            assertThat(failure.getErrorCode()).isEqualTo(AuthErrorCode.MERCHANT_PERMISSIONS_MISSING));
        }

        @Test
        void adminLogin_shouldThrow_whenAdminNotFound() {
            LoginRequest req = new LoginRequest();
            req.setUsername("nobody");
            req.setPassword(TEST_PASSWORD);
            when(adminUserMapper.selectOne(any(LambdaQueryWrapper.class))).thenReturn(null);

            assertThatThrownBy(() -> authService.adminLogin(req))
                    .isInstanceOf(BusinessException.class)
                    .extracting(e -> ((BusinessException) e).getErrorCode().getCode())
                    .isEqualTo(AuthErrorCode.ADMIN_NOT_FOUND.getCode());
        }

        @Test
        void adminLogin_shouldThrow_whenPasswordWrong() {
            LoginRequest req = new LoginRequest();
            req.setUsername("admin");
            req.setPassword("wrongpass");
            when(adminUserMapper.selectOne(any(LambdaQueryWrapper.class))).thenReturn(admin);

            assertThatThrownBy(() -> authService.adminLogin(req))
                    .isInstanceOf(BusinessException.class)
                    .extracting(e -> ((BusinessException) e).getErrorCode().getCode())
                    .isEqualTo(AuthErrorCode.ADMIN_PASSWORD_ERROR.getCode());
        }

        @Test
        void adminLogin_shouldThrow_whenAdminForbidden() {
            admin.setStatus(0);
            LoginRequest req = new LoginRequest();
            req.setUsername("admin");
            req.setPassword(TEST_PASSWORD);
            when(adminUserMapper.selectOne(any(LambdaQueryWrapper.class))).thenReturn(admin);

            assertThatThrownBy(() -> authService.adminLogin(req))
                    .isInstanceOf(BusinessException.class)
                    .extracting(e -> ((BusinessException) e).getErrorCode().getCode())
                    .isEqualTo(AuthErrorCode.ADMIN_FORBIDDEN.getCode());
        }
    }

    @Nested
    class ValidateTokenTests {

        @Test
        void validateToken_shouldStripBearerAndReturnUserId() {
            String token = com.ecommerce.common.util.JwtUtils.generate(1L, TEST_USERNAME, "user");

            Long userId = authService.validateToken("Bearer " + token);

            assertThat(userId).isEqualTo(1L);
        }

        @Test
        void validateToken_shouldThrow_whenTokenInvalid() {
            assertThatThrownBy(() -> authService.validateToken("invalid-token"))
                    .isInstanceOf(BusinessException.class)
                    .extracting(e -> ((BusinessException) e).getErrorCode().getCode())
                    .isEqualTo(AuthErrorCode.TOKEN_INVALID.getCode());
        }
    }

    @Nested
    class BoundaryTests {

        @Test
        void register_shouldWorkWithMinLengthUsername() {
            RegisterRequest req = new RegisterRequest();
            req.setUsername("abc"); // exactly 3 chars (min)
            req.setPassword("123456");
            when(userMapper.exists(any(LambdaQueryWrapper.class))).thenReturn(false);
            when(userMapper.insert(any(User.class))).thenReturn(1);

            LoginResponse resp = authService.register(req);

            assertThat(resp.getUsername()).isEqualTo("abc");
            assertThat(resp.getToken()).isNotBlank();
        }

        @Test
        void register_shouldWorkWithMaxLengthUsername() {
            String maxUsername = "abcdefghijklmnopqrstuvwxyz012345"; // exactly 32 chars
            RegisterRequest req = new RegisterRequest();
            req.setUsername(maxUsername);
            req.setPassword("123456");
            when(userMapper.exists(any(LambdaQueryWrapper.class))).thenReturn(false);
            when(userMapper.insert(any(User.class))).thenReturn(1);

            LoginResponse resp = authService.register(req);

            assertThat(resp.getUsername()).isEqualTo(maxUsername);
        }

        @Test
        void register_shouldWorkWithMinLengthPassword() {
            RegisterRequest req = new RegisterRequest();
            req.setUsername("newuser");
            req.setPassword("123456"); // exactly 6 chars (min)
            when(userMapper.exists(any(LambdaQueryWrapper.class))).thenReturn(false);
            when(userMapper.insert(any(User.class))).thenReturn(1);

            LoginResponse resp = authService.register(req);

            assertThat(resp.getUsername()).isEqualTo("newuser");
        }

        @Test
        void register_shouldWorkWithNullPhone() {
            RegisterRequest req = new RegisterRequest();
            req.setUsername("nophone");
            req.setPassword("123456");
            req.setPhone(null);
            when(userMapper.exists(any(LambdaQueryWrapper.class))).thenReturn(false);
            when(userMapper.insert(any(User.class))).thenReturn(1);

            assertThatCode(() -> authService.register(req)).doesNotThrowAnyException();
        }

        @Test
        void login_shouldPass_whenStatusIsNull() {
            user.setStatus(null);
            LoginRequest req = new LoginRequest();
            req.setUsername(TEST_USERNAME);
            req.setPassword(TEST_PASSWORD);
            when(userMapper.selectOne(any(LambdaQueryWrapper.class))).thenReturn(user);

            // status=null should NOT trigger forbidden (null != 0 is false)
            LoginResponse resp = authService.login(req);

            assertThat(resp.getUsername()).isEqualTo(TEST_USERNAME);
        }

        @Test
        void login_shouldHandleUsernameWithSpecialChars() {
            user.setUsername("test.user@domain");
            LoginRequest req = new LoginRequest();
            req.setUsername("test.user@domain");
            req.setPassword(TEST_PASSWORD);
            when(userMapper.selectOne(any(LambdaQueryWrapper.class))).thenReturn(user);

            LoginResponse resp = authService.login(req);

            assertThat(resp.getUsername()).isEqualTo("test.user@domain");
        }

        @Test
        void validateToken_shouldWorkWithoutBearerPrefix() {
            String token = com.ecommerce.common.util.JwtUtils.generate(1L, TEST_USERNAME, "user");

            Long userId = authService.validateToken(token); // no "Bearer " prefix

            assertThat(userId).isEqualTo(1L);
        }

        @Test
        void validateToken_shouldThrow_whenTokenEmpty() {
            assertThatThrownBy(() -> authService.validateToken(""))
                    .isInstanceOf(BusinessException.class);
        }

        @Test
        void validateToken_shouldThrow_whenOnlyBearerPrefix() {
            // "Bearer " with nothing after
            assertThatThrownBy(() -> authService.validateToken("Bearer "))
                    .isInstanceOf(BusinessException.class);
        }

        @Test
        void adminLogin_shouldPass_whenStatusIsNull() {
            admin.setStatus(null);
            LoginRequest req = new LoginRequest();
            req.setUsername("admin");
            req.setPassword(TEST_PASSWORD);
            when(adminUserMapper.selectOne(any(LambdaQueryWrapper.class))).thenReturn(admin);

            LoginResponse resp = authService.adminLogin(req);

            assertThat(resp.getUsername()).isEqualTo("admin");
        }

        @Test
        void register_shouldMd5EncodePassword() {
            RegisterRequest req = new RegisterRequest();
            req.setUsername("hashuser");
            req.setPassword("123456");
            when(userMapper.exists(any(LambdaQueryWrapper.class))).thenReturn(false);
            when(userMapper.insert(any(User.class))).thenReturn(1);

            authService.register(req);

            ArgumentCaptor<User> captor = ArgumentCaptor.forClass(User.class);
            verify(userMapper).insert(captor.capture());
            assertThat(captor.getValue().getPassword()).hasSize(32);
            assertThat(captor.getValue().getPassword()).isNotEqualTo("123456");
        }
    }

    @Nested
    class ProfileTests {
        @Test
        void shouldGetProfile() {
            when(userMapper.selectById(1L)).thenReturn(user);

            var vo = authService.getProfile(1L);
            assertThat(vo.getUsername()).isEqualTo(TEST_USERNAME);
            assertThat(vo.getId()).isEqualTo(1L);
        }

        @Test
        void shouldGetProfileWithNullPhone() {
            user.setPhone(null);
            when(userMapper.selectById(1L)).thenReturn(user);
            var vo = authService.getProfile(1L);
            assertThat(vo.getPhone()).isNull();
        }

        @Test
        void shouldGetProfileWithNullAvatar() {
            user.setAvatar(null);
            when(userMapper.selectById(1L)).thenReturn(user);
            var vo = authService.getProfile(1L);
            assertThat(vo.getAvatar()).isNull();
        }

        @Test
        void shouldThrowWhenProfileNotFound() {
            when(userMapper.selectById(999L)).thenReturn(null);
            assertThatThrownBy(() -> authService.getProfile(999L))
                    .isInstanceOf(BusinessException.class)
                    .extracting(e -> ((BusinessException) e).getErrorCode().getCode())
                    .isEqualTo(AuthErrorCode.USER_NOT_FOUND.getCode());
        }

        @Test
        void shouldSkipUpdateWhenBothFieldsAreNull() {
            user.setPhone("13800000001");
            when(userMapper.selectById(1L)).thenReturn(user);

            assertThat(authService.updateProfile(1L, null, null).getPhone()).isEqualTo("13800000001");
            verify(userMapper).selectById(1L);
            verifyNoMoreInteractions(userMapper);
        }
    }

    @Nested
    class ProfileUpdateTests {
        private SqlSession session;
        private AuthServiceImpl service;

        @BeforeEach
        void setUpProfiles() throws Exception {
            var dataSource = new JdbcDataSource();
            dataSource.setURL("jdbc:h2:mem:;MODE=MySQL;NON_KEYWORDS=USER");
            var configuration = new MybatisConfiguration();
            configuration.setEnvironment(new Environment("test", new JdbcTransactionFactory(), dataSource));
            configuration.addMapper(UserMapper.class);
            session = new MybatisSqlSessionFactoryBuilder().build(configuration).openSession();
            try (var statement = session.getConnection().createStatement()) {
                statement.execute("""
                        CREATE TABLE user (
                            id BIGINT PRIMARY KEY, username VARCHAR(64), password VARCHAR(256),
                            phone VARCHAR(20) UNIQUE, avatar VARCHAR(512), status INT,
                            created_at TIMESTAMP, updated_at TIMESTAMP, deleted INT DEFAULT 0
                        )
                        """);
                statement.execute("""
                        INSERT INTO user (id, phone, avatar) VALUES
                            (1, '13800000001', 'old.png'), (2, '13800000002', 'other.png'),
                            (3, '', 'legacy.png')
                        """);
            }
            service = new AuthServiceImpl(session.getMapper(UserMapper.class), adminUserMapper,
                    adminUserRoleMapper, rolePermissionMapper, permissionMapper);
        }

        @AfterEach
        void closeSession() {
            session.close();
        }

        @Test
        void shouldReportLegacyBlankPhoneAsUnbound() {
            // The admin user list also reads User directly through the mapper.
            assertThat(session.getMapper(UserMapper.class).selectById(3L).getPhone()).isNull();
            assertThat(service.getProfile(3L).getPhone()).isNull();
            assertThat(service.updateProfile(3L, null, "new.png").getPhone()).isNull();
        }

        @Test
        void shouldConfirmUnbindingBothBuyersEvenWithLegacyEmptyPhone() throws Exception {
            var mvc = MockMvcBuilders.standaloneSetup(new AuthController(service)).build();
            var unbound = content().json("""
                    {"code":200,"data":{"phone":null,"avatar":""}}
                    """);
            for (long id : List.of(1L, 2L)) {
                // The next buyer must be able to bind the number released by the previous one.
                mvc.perform(put("/api/v1/auth/me").header("X-User-Id", id)
                                .contentType(MediaType.APPLICATION_JSON)
                                .content("""
                                        {"phone":"13900001111"}
                                        """))
                        .andExpect(status().isOk())
                        .andExpect(content().json("""
                                {"code":200,"data":{"phone":"13900001111"}}
                                """));
                mvc.perform(put("/api/v1/auth/me").header("X-User-Id", id)
                                .contentType(MediaType.APPLICATION_JSON)
                                .content("""
                                        {"phone":"","avatar":""}
                                        """))
                        .andExpect(status().isOk())
                        .andExpect(unbound);
                mvc.perform(get("/api/v1/auth/me").header("X-User-Id", id))
                        .andExpect(status().isOk())
                        .andExpect(unbound);
            }
            try (var statement = session.getConnection().createStatement();
                 var rows = statement.executeQuery("SELECT COUNT(*) FROM user WHERE id IN (1, 2) AND phone IS NULL")) {
                assertThat(rows.next()).isTrue();
                assertThat(rows.getInt(1)).isEqualTo(2);
            }
        }

        @ParameterizedTest
        @ValueSource(strings = {"", "   ", "\u00a0", "\u2007", "\u202f", " \ufeff\t", "\u001c\u0085"})
        void shouldClearMultiplePhonesToSqlNullWithoutUniqueKeyConflicts(String blankPhone) {
            service.updateProfile(1L, "", null);
            service.updateProfile(2L, blankPhone, "new.png");

            assertThat(service.getProfile(1L).getPhone()).isNull();
            assertThat(service.getProfile(1L).getAvatar()).isEqualTo("old.png");
            assertThat(service.getProfile(2L).getPhone()).isNull();
            assertThat(service.getProfile(2L).getAvatar()).isEqualTo("new.png");
        }

        @Test
        void shouldUpdateOnlyPhone() {
            var profile = service.updateProfile(1L, "13900001111", null);

            assertThat(profile.getPhone()).isEqualTo("13900001111");
            assertThat(profile.getAvatar()).isEqualTo("old.png");
        }

        @Test
        void shouldUpdateOnlyAvatar() {
            var profile = service.updateProfile(1L, null, "new.png");

            assertThat(profile.getPhone()).isEqualTo("13800000001");
            assertThat(profile.getAvatar()).isEqualTo("new.png");
        }

        @Test
        void shouldUpdateBothPhoneAndAvatar() {
            var profile = service.updateProfile(1L, "13900001111", "new.png");

            assertThat(profile.getPhone()).isEqualTo("13900001111");
            assertThat(profile.getAvatar()).isEqualTo("new.png");
        }

        @Test
        void shouldThrowWhenUpdateProfileNotFound() {
            assertThatThrownBy(() -> service.updateProfile(999L, "138", null))
                    .isInstanceOfSatisfying(BusinessException.class, failure ->
                            assertThat(failure.getErrorCode()).isEqualTo(AuthErrorCode.USER_NOT_FOUND));
        }
    }

    @Nested
    class AdminTypeAndMerchantIdTests {
        @Test
        void adminLogin_shouldReturnSuperAdminTypeByDefault() {
            LoginRequest req = new LoginRequest();
            req.setUsername("admin"); req.setPassword(TEST_PASSWORD);
            admin.setType(null); // default
            when(adminUserMapper.selectOne(any(LambdaQueryWrapper.class))).thenReturn(admin);

            LoginResponse resp = authService.adminLogin(req);
            assertThat(resp.getType()).isEqualTo("super_admin");
        }

        @Test
        void adminLogin_shouldReturnMerchantType() {
            LoginRequest req = new LoginRequest();
            req.setUsername("m_100"); req.setPassword(TEST_PASSWORD);
            admin.setType("merchant"); admin.setMerchantId(100L);
            when(adminUserMapper.selectOne(any(LambdaQueryWrapper.class))).thenReturn(admin);
            stubMerchantRole();

            LoginResponse resp = authService.adminLogin(req);
            assertThat(resp.getType()).isEqualTo("merchant");
        }

        @Test
        void adminLogin_shouldExposeMerchantIdInResponse() throws Exception {
            LoginRequest req = new LoginRequest();
            req.setUsername("m_2001");
            req.setPassword(TEST_PASSWORD);
            admin.setType("merchant");
            admin.setMerchantId(2001L);
            when(adminUserMapper.selectOne(any(LambdaQueryWrapper.class))).thenReturn(admin);
            stubMerchantRole();

            LoginResponse resp = authService.adminLogin(req);

            Object merchantId = LoginResponse.class.getMethod("getMerchantId").invoke(resp);
            assertThat(merchantId).isEqualTo(2001L);
        }

        @Test
        void adminLogin_shouldReturnOpsType() {
            LoginRequest req = new LoginRequest();
            req.setUsername("ops_user"); req.setPassword(TEST_PASSWORD);
            admin.setType("ops"); admin.setMerchantId(null);
            when(adminUserMapper.selectOne(any(LambdaQueryWrapper.class))).thenReturn(admin);

            LoginResponse resp = authService.adminLogin(req);
            assertThat(resp.getType()).isEqualTo("ops");
        }

        @Test
        void adminLogin_shouldGenerateTokenWithType() {
            LoginRequest req = new LoginRequest();
            req.setUsername("admin"); req.setPassword(TEST_PASSWORD);
            admin.setType("super_admin");
            when(adminUserMapper.selectOne(any(LambdaQueryWrapper.class))).thenReturn(admin);

            LoginResponse resp = authService.adminLogin(req);
            String tokenType = com.ecommerce.common.util.JwtUtils.getType(resp.getToken());
            assertThat(tokenType).isEqualTo("super_admin");
        }

        @Test
        void adminLogin_shouldIncludeAssignedRolePermissionsInToken() {
            LoginRequest req = new LoginRequest();
            req.setUsername("admin");
            req.setPassword(TEST_PASSWORD);
            when(adminUserMapper.selectOne(any(LambdaQueryWrapper.class))).thenReturn(admin);
            var adminRole = new com.ecommerce.auth.entity.AdminUserRole();
            adminRole.setRoleId(7L);
            when(adminUserRoleMapper.selectList(any(LambdaQueryWrapper.class))).thenReturn(java.util.List.of(adminRole));
            var rolePermission = new com.ecommerce.auth.entity.RolePermission();
            rolePermission.setPermissionId(9L);
            when(rolePermissionMapper.selectList(any(LambdaQueryWrapper.class))).thenReturn(java.util.List.of(rolePermission));
            var permission = new com.ecommerce.auth.entity.Permission();
            permission.setCode("orders");
            when(permissionMapper.selectList(any(LambdaQueryWrapper.class))).thenReturn(java.util.List.of(permission));

            LoginResponse resp = authService.adminLogin(req);

            assertThat(com.ecommerce.common.util.JwtUtils.parse(resp.getToken()).get("permissions", java.util.List.class))
                    .containsExactly("orders");
        }

        @Test
        void adminLogin_shouldGenerateTokenWithMerchantId() {
            LoginRequest req = new LoginRequest();
            req.setUsername("m_100"); req.setPassword(TEST_PASSWORD);
            admin.setType("merchant"); admin.setMerchantId(100L);
            when(adminUserMapper.selectOne(any(LambdaQueryWrapper.class))).thenReturn(admin);
            stubMerchantRole();

            LoginResponse resp = authService.adminLogin(req);
            Long mid = com.ecommerce.common.util.JwtUtils.getMerchantId(resp.getToken());
            assertThat(mid).isEqualTo(100L);
        }

        @Test
        void adminLogin_shouldNotHaveMerchantIdWhenNull() {
            LoginRequest req = new LoginRequest();
            req.setUsername("ops_user"); req.setPassword(TEST_PASSWORD);
            admin.setType("ops"); admin.setMerchantId(null);
            when(adminUserMapper.selectOne(any(LambdaQueryWrapper.class))).thenReturn(admin);

            LoginResponse resp = authService.adminLogin(req);
            Long mid = com.ecommerce.common.util.JwtUtils.getMerchantId(resp.getToken());
            assertThat(mid).isNull();
        }

        @Test
        void adminLogin_tokenShouldContainUsernameAndRole() {
            LoginRequest req = new LoginRequest();
            req.setUsername("admin"); req.setPassword(TEST_PASSWORD);
            admin.setType("super_admin");
            when(adminUserMapper.selectOne(any(LambdaQueryWrapper.class))).thenReturn(admin);

            LoginResponse resp = authService.adminLogin(req);
            var claims = com.ecommerce.common.util.JwtUtils.parse(resp.getToken());
            assertThat(claims.get("username", String.class)).isEqualTo("admin");
            assertThat(claims.get("role", String.class)).isEqualTo("admin");
        }

        @Test
        void adminLogin_shouldHandleAllRoleTypes() {
            String[] types = {"super_admin", "ops", "merchant"};
            for (String type : types) {
                admin.setType(type);
                admin.setMerchantId(type.equals("merchant") ? 1L : null);
                LoginRequest req = new LoginRequest();
                req.setUsername(type); req.setPassword(TEST_PASSWORD);
                when(adminUserMapper.selectOne(any(LambdaQueryWrapper.class))).thenReturn(admin);
                if ("merchant".equals(type)) stubMerchantRole();

                LoginResponse resp = authService.adminLogin(req);
                assertThat(resp.getType()).isEqualTo(type);
            }
        }
    }
}
