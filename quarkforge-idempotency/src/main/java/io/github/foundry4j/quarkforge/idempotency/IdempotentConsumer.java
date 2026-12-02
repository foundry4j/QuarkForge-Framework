package io.github.foundry4j.quarkforge.idempotency;

import java.lang.annotation.Documented;
import java.lang.annotation.ElementType;
import java.lang.annotation.Inherited;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/// ## IdempotentConsumer
/// 声明消费端幂等，标注在 `@MessageConsumer` 的消费者类上：
///
/// ```java
/// @MessageConsumer(topic = "order.created", payloadType = OrderCreated.class)
/// @IdempotentConsumer(ttlSeconds = 3600)
/// @ApplicationScoped
/// public class OrderCreatedConsumer implements MessageHandler<OrderCreated> { ... }
/// ```
///
/// 去重依据是 `MessageEnvelope#messageId`，幂等键为 `mq:{topic}:{messageId}`：
/// - 首次投递执行处理器，成功后把键标记为 `DONE`，保留 `ttlSeconds` 秒；
/// - 重复投递（同 topic、同 messageId）直接跳过，不执行处理器；
/// - 处理失败会释放幂等键，允许后续重投再次执行。
///
/// 生产者必须保证重投时 `messageId` 不变；`quarkforge-outbox` 与
/// `MessageEnvelope` 的默认行为都满足这一点，不要为每次重试生成新的 UUID。
///
/// 需要 `quarkforge-messaging` 与 `quarkforge-idempotency` 同时在 classpath 上；
/// 多实例部署请再引入 `quarkforge-redis`，幂等状态会切换到分布式存储。
@Inherited
@Documented
@Target(ElementType.TYPE)
@Retention(RetentionPolicy.RUNTIME)
public @interface IdempotentConsumer {

    /// 幂等键保留时长（秒），默认 1 天。
    long ttlSeconds() default 86_400L;
}
