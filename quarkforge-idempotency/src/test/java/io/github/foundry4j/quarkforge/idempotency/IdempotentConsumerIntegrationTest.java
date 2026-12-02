package io.github.foundry4j.quarkforge.idempotency;

import io.github.foundry4j.quarkforge.messaging.MessageConsumer;
import io.github.foundry4j.quarkforge.messaging.MessageEnvelope;
import io.github.foundry4j.quarkforge.messaging.MessageHandler;
import io.github.foundry4j.quarkforge.messaging.MessagePublisher;
import io.quarkus.test.junit.QuarkusTest;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;

/// 消费端幂等闭环：`@MessageConsumer` + `@IdempotentConsumer` 经启动扫描
/// 注册到本地总线，重复投递同一条消息只执行一次处理器。
@QuarkusTest
class IdempotentConsumerIntegrationTest {

    @Inject
    MessagePublisher publisher;

    public record OrderPayload(String orderNo) {
    }

    @MessageConsumer(topic = "idem.order", payloadType = OrderPayload.class)
    @IdempotentConsumer
    @ApplicationScoped
    public static class RecordingConsumer implements MessageHandler<OrderPayload> {

        static final AtomicInteger processed = new AtomicInteger();
        static final List<String> messageIds = new CopyOnWriteArrayList<>();

        @Override
        public void onMessage(OrderPayload payload, MessageEnvelope envelope) {
            processed.incrementAndGet();
            messageIds.add(envelope.messageId());
        }
    }

    @BeforeEach
    void reset() {
        RecordingConsumer.processed.set(0);
        RecordingConsumer.messageIds.clear();
    }

    @Test
    void duplicateDeliveryRunsHandlerOnce() {
        MessageEnvelope envelope = envelope("idem-dup-1");

        publisher.publish(envelope).toCompletableFuture().join();
        publisher.publish(envelope).toCompletableFuture().join();
        publisher.publish(envelope).toCompletableFuture().join();

        assertEquals(1, RecordingConsumer.processed.get());
        assertEquals(List.of("idem-dup-1"), RecordingConsumer.messageIds);
    }

    @Test
    void distinctMessageIdsAreAllProcessed() {
        publisher.publish(envelope("idem-new-1")).toCompletableFuture().join();
        publisher.publish(envelope("idem-new-2")).toCompletableFuture().join();

        assertEquals(2, RecordingConsumer.processed.get());
    }

    private static MessageEnvelope envelope(String messageId) {
        return new MessageEnvelope(messageId, "idem.order", "{\"orderNo\":\"A1\"}", Map.of(), Instant.now());
    }
}
