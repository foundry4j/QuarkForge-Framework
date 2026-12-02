package io.github.foundry4j.quarkforge.idempotency;

import io.github.foundry4j.quarkforge.messaging.ConsumerDescriptor;
import io.github.foundry4j.quarkforge.messaging.MessageEnvelope;
import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Consumer;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;

/// [IdempotentMessageDecorator]：消费端按 messageId 去重。
class IdempotentMessageDecoratorTest {

    @IdempotentConsumer(ttlSeconds = 30)
    static class AnnotatedConsumer {
    }

    static class PlainConsumer {
    }

    private final InMemoryIdempotentStore store = new InMemoryIdempotentStore();
    private final IdempotentMessageDecorator decorator = new IdempotentMessageDecorator(store);

    @Test
    void sameMessageIdIsProcessedOnce() {
        AtomicInteger processed = new AtomicInteger();
        Consumer<MessageEnvelope> handler = decorate(AnnotatedConsumer.class, "order.created",
                _ -> processed.incrementAndGet());

        MessageEnvelope envelope = envelope("order.created", "msg-1");
        handler.accept(envelope);
        handler.accept(envelope);

        assertEquals(1, processed.get());
    }

    @Test
    void differentMessageIdsAreProcessedSeparately() {
        AtomicInteger processed = new AtomicInteger();
        Consumer<MessageEnvelope> handler = decorate(AnnotatedConsumer.class, "order.created",
                _ -> processed.incrementAndGet());

        handler.accept(envelope("order.created", "msg-1"));
        handler.accept(envelope("order.created", "msg-2"));

        assertEquals(2, processed.get());
    }

    @Test
    void sameMessageIdOnDifferentTopicsIsProcessedSeparately() {
        AtomicInteger processed = new AtomicInteger();
        Consumer<MessageEnvelope> orders = decorate(AnnotatedConsumer.class, "order.created", _ -> processed.incrementAndGet());
        Consumer<MessageEnvelope> stocks = decorate(AnnotatedConsumer.class, "stock.changed", _ -> processed.incrementAndGet());

        MessageEnvelope envelope = envelope("order.created", "shared-id");
        orders.accept(envelope);
        stocks.accept(envelope("stock.changed", "shared-id"));

        assertEquals(2, processed.get());
    }

    @Test
    void unannotatedConsumerIsNotDeduplicated() {
        AtomicInteger processed = new AtomicInteger();
        Consumer<MessageEnvelope> handler = decorate(PlainConsumer.class, "order.created",
                _ -> processed.incrementAndGet());

        MessageEnvelope envelope = envelope("order.created", "msg-1");
        handler.accept(envelope);
        handler.accept(envelope);

        assertEquals(2, processed.get());
    }

    @Test
    void unannotatedConsumerKeepsOriginalHandler() {
        Consumer<MessageEnvelope> next = _ -> {
        };

        assertSame(next, decorator.decorate(
                new ConsumerDescriptor("order.created", String.class, PlainConsumer.class), next));
    }

    @Test
    void failureReleasesKeySoRedeliveryRunsAgain() {
        AtomicInteger attempts = new AtomicInteger();
        Consumer<MessageEnvelope> handler = decorate(AnnotatedConsumer.class, "order.created", _ -> {
            if (attempts.incrementAndGet() == 1) {
                throw new IllegalStateException("boom");
            }
        });

        MessageEnvelope envelope = envelope("order.created", "msg-1");
        assertThrows(IllegalStateException.class, () -> handler.accept(envelope));
        handler.accept(envelope);

        assertEquals(2, attempts.get());
    }

    @Test
    void marksKeyDoneAfterSuccess() {
        Consumer<MessageEnvelope> handler = decorate(AnnotatedConsumer.class, "order.created", _ -> {
        });

        handler.accept(envelope("order.created", "msg-1"));

        IdempotentEntry entry = store.tryAcquire("mq:order.created:msg-1", 30);
        assertEquals(IdempotentEntry.State.DONE, entry.state());
    }

    private Consumer<MessageEnvelope> decorate(Class<?> consumerClass, String topic,
                                               Consumer<MessageEnvelope> next) {
        return decorator.decorate(new ConsumerDescriptor(topic, String.class, consumerClass), next);
    }

    private static MessageEnvelope envelope(String destination, String messageId) {
        return new MessageEnvelope(messageId, destination, "{}", Map.of(), Instant.now());
    }
}
