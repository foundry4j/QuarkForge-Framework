package io.github.foundry4j.quarkforge.security;

import java.time.Duration;

/// ## LoginAttemptStore
/// 登录失败计数与临时锁定 SPI。默认实现 [InMemoryLoginAttemptStore]（单机内存）；
/// 引入 `quarkforge-redis` 后由 `RedisLoginAttemptStore` 覆盖，多实例共享失败计数与锁定状态。
///
/// 计数键为登录名，未知用户同样计数，避免通过锁定行为枚举账号。
/// 失败计数在 `quarkforge.auth.lockout.failure-window` 时间窗口内累计，
/// 登录成功、锁定到期或主动调用 [reset] 时清零。
public interface LoginAttemptStore {

    /// 记录一次登录失败并返回当前窗口内的累计失败次数。
    int recordFailure(String username);

    /// 当前窗口内的失败次数，无记录或窗口已过期返回 0。
    int failureCount(String username);

    /// 锁定账号一段时间。
    void lock(String username, Duration duration);

    /// 锁定剩余秒数，未锁定或锁定已过期返回 0。
    long lockedSecondsRemaining(String username);

    /// 清除失败计数与锁定状态（登录成功或管理员解锁时调用）。
    void reset(String username);
}
