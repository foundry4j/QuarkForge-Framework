package io.github.foundry4j.quarkforge.auth;

import io.github.foundry4j.quarkforge.auth.service.AuthService;
import io.github.foundry4j.quarkforge.core.api.CommonErrorCode;
import io.github.foundry4j.quarkforge.core.exception.BizException;
import io.quarkus.test.junit.QuarkusTest;
import io.quarkus.test.junit.QuarkusTestProfile;
import io.quarkus.test.junit.TestProfile;
import jakarta.inject.Inject;
import org.junit.jupiter.api.Test;

import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;

/// ## LoginLockoutDisabledTest
/// 关闭失败锁定后，连续失败也只返回凭证错误，不会触发锁定。
@QuarkusTest
@TestProfile(LoginLockoutDisabledTest.DisabledProfile.class)
class LoginLockoutDisabledTest {

    @Inject
    AuthService service;

    @Test
    void doesNotLockWhenDisabled() {
        for (int i = 0; i < 5; i++) {
            BizException error = assertThrows(BizException.class, () -> service.login("alice", "wrong"));
            assertEquals(CommonErrorCode.UNAUTHORIZED.code(), error.code());
            assertEquals("用户名或密码错误", error.getMessage());
        }

        assertNotNull(service.login("alice", "secret"));
    }

    public static class DisabledProfile implements QuarkusTestProfile {
        @Override
        public Map<String, String> getConfigOverrides() {
            return Map.of(
                    "quarkforge.auth.lockout.enabled", "false",
                    "quarkforge.auth.lockout.max-failures", "2");
        }
    }
}
