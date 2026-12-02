package io.github.foundry4j.quarkforge.idempotency;

import io.github.foundry4j.quarkforge.messaging.ConsumerDescriptor;
import io.github.foundry4j.quarkforge.messaging.MessageEnvelope;
import io.github.foundry4j.quarkforge.messaging.MessageHandlerDecorator;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import org.jboss.logging.Logger;

import java.util.function.Consumer;

/// ## IdempotentMessageDecorator
/// 把 [IdempotentConsumer] 接入消息消费链路的装饰器。
///
/// 只对标注了 [IdempotentConsumer] 的消费者生效，其余消费者原样放行。
/// 幂等键为 `mq:{topic}:{messageId}`，通过 [IdempotentStore] 占用：
///
/// - `tryAcquire` 返回非空（`PROCESSING` 或 `DONE`）表示重复投递，直接跳过；
/// - 处理成功写入 `DONE`，在 `ttlSeconds` 内保持去重；
/// - 处理抛异常时释放键，让重投可以再次执行。
///
/// 与 HTTP 侧的 [Idempotent] 共用同一套存储，因此引入 `quarkforge-redis`
/// 后会自动切换到分布式实现，多实例之间共享去重状态。
@ApplicationScoped
public class IdempotentMessageDecorator implements MessageHandlerDecorator {

    private static final Logger LOG = Logger.getLogger(IdempotentMessageDecorator.class);
    private static final String KEY_PREFIX = "mq:";
    private static final byte[] NO_PAYLOAD = new byte[0];

    private final IdempotentStore store;

    @Inject
    public IdempotentMessageDecorator(IdempotentStore store) {
        this.store = store;
    }

    @Override
    public Consumer<MessageEnvelope> decorate(ConsumerDescriptor consumer, Consumer<MessageEnvelope> next) {
        IdempotentConsumer config = consumer.consumerClass().getAnnotation(IdempotentConsumer.class);
        if (config == null) {
            return next;
        }
        long ttlSeconds = config.ttlSeconds();
        return envelope -> consumeOnce(consumer.topic(), envelope, next, ttlSeconds);
    }

    private void consumeOnce(String topic, MessageEnvelope envelope,
                             Consumer<MessageEnvelope> next, long ttlSeconds) {
        String key = KEY_PREFIX + topic + ":" + envelope.messageId();
        IdempotentEntry entry = store.tryAcquire(key, ttlSeconds);
        if (entry != null) {
            LOG.debugf("跳过重复消息 topic=%s messageId=%s state=%s",
                    topic, envelope.messageId(), entry.state());
            return;
        }
        try {
            next.accept(envelope);
        } catch (RuntimeException e) {
            store.markFailed(key);
            throw e;
        }
        store.markDone(key, NO_PAYLOAD, ttlSeconds);
    }
}
