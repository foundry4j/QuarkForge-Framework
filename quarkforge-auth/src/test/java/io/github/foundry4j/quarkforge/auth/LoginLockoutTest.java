package io.github.foundry4j.quarkforge.auth;

import io.github.foundry4j.quarkforge.auth.service.AuthService;
import io.github.foundry4j.quarkforge.core.api.CommonErrorCode;
import io.github.foundry4j.quarkforge.core.exception.BizException;
import io.github.foundry4j.quarkforge.security.LoginAttemptStore;
import io.quarkus.test.junit.QuarkusTest;
import io.quarkus.test.junit.QuarkusTestProfile;
import io.quarkus.test.junit.TestProfile;
import jakarta.inject.Inject;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.Map;

import static io.restassured.RestAssured.given;
import static org.hamcrest.Matchers.equalTo;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/// ## LoginLockoutTest
/// 验证登录失败累计、临时锁定、锁定到期恢复与成功后清零（3 次失败锁定 0.5 秒）。
@QuarkusTest
@TestProfile(LoginLockoutTest.LockoutProfile.class)
class LoginLockoutTest {

    @Inject
    AuthService service;

    @Inject
    LoginAttemptStore loginAttempts;

    @BeforeEach
    void cleanBefore() {
        resetAttempts();
    }

    @AfterEach
    void cleanAfter() {
        resetAttempts();
    }

    @Test
    void failsWithBadCredentialsBelowThreshold() {
        for (int i = 0; i < 2; i++) {
            BizException error = assertThrows(BizException.class, () -> service.login("alice", "wrong"));
            assertEquals(CommonErrorCode.UNAUTHORIZED.code(), error.code());
            assertEquals("用户名或密码错误", error.getMessage());
        }
        assertEquals(2, loginAttempts.failureCount("alice"));
    }

    @Test
    void successResetsFailureCount() {
        for (int i = 0; i < 2; i++) {
            assertThrows(BizException.class, () -> service.login("alice", "wrong"));
        }
        service.login("alice", "secret");
        assertEquals(0, loginAttempts.failureCount("alice"));

        // 清零后重新累计，仍不会触发锁定
        for (int i = 0; i < 2; i++) {
            BizException error = assertThrows(BizException.class, () -> service.login("alice", "wrong"));
            assertEquals(CommonErrorCode.UNAUTHORIZED.code(), error.code());
        }
        assertEquals(2, loginAttempts.failureCount("alice"));
    }

    @Test
    void locksAfterThresholdFailures() {
        for (int i = 0; i < 2; i++) {
            assertThrows(BizException.class, () -> service.login("alice", "wrong"));
        }
        BizException threshold = assertThrows(BizException.class, () -> service.login("alice", "wrong"));
        assertEquals(CommonErrorCode.TOO_MANY_REQUESTS.code(), threshold.code());
        assertTrue(threshold.getMessage().contains("账号已锁定"));
        assertTrue(loginAttempts.lockedSecondsRemaining("alice") > 0);

        // 锁定期间即使密码正确也会被拒绝
        BizException locked = assertThrows(BizException.class, () -> service.login("alice", "secret"));
        assertEquals(CommonErrorCode.TOO_MANY_REQUESTS.code(), locked.code());
        assertTrue(locked.getMessage().contains("账号已锁定"));
    }

    @Test
    void locksUnknownUserLikewise() {
        for (int i = 0; i < 3; i++) {
            assertThrows(BizException.class, () -> service.login("ghost", "whatever"));
        }
        BizException locked = assertThrows(BizException.class, () -> service.login("ghost", "whatever"));
        assertEquals(CommonErrorCode.TOO_MANY_REQUESTS.code(), locked.code());
    }

    @Test
    void recoversAfterLockExpires() throws InterruptedException {
        for (int i = 0; i < 3; i++) {
            assertThrows(BizException.class, () -> service.login("alice", "wrong"));
        }
        assertThrows(BizException.class, () -> service.login("alice", "secret"));

        Thread.sleep(700);

        assertEquals(0, loginAttempts.lockedSecondsRemaining("alice"));
        assertNotNull(service.login("alice", "secret"));
    }

    @Test
    void lockedLoginReturns429() {
        for (int i = 0; i < 2; i++) {
            given().contentType("application/json")
                    .body(Map.of("username", "alice", "password", "wrong"))
                    .when().post("/auth/login")
                    .then().statusCode(401);
        }
        given().contentType("application/json")
                .body(Map.of("username", "alice", "password", "wrong"))
                .when().post("/auth/login")
                .then().statusCode(429)
                .body("code", equalTo(42900));

        // 锁定期间即使密码正确也返回 429
        given().contentType("application/json")
                .body(Map.of("username", "alice", "password", "secret"))
                .when().post("/auth/login")
                .then().statusCode(429)
                .body("code", equalTo(42900));
    }

    private void resetAttempts() {
        loginAttempts.reset("alice");
        loginAttempts.reset("ghost");
    }

    public static class LockoutProfile implements QuarkusTestProfile {
        @Override
        public Map<String, String> getConfigOverrides() {
            return Map.of(
                    "quarkforge.auth.lockout.max-failures", "3",
                    "quarkforge.auth.lockout.duration", "PT0.5S");
        }
    }
}
