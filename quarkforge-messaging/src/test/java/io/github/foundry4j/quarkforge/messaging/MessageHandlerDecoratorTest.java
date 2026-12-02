package io.github.foundry4j.quarkforge.messaging;

import io.quarkus.test.junit.QuarkusTest;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.Consumer;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/// [MessageHandlerDecorator]：装饰器按 order 由外到内套嵌，
/// 单个装饰器初始化失败不影响订阅建立。
@QuarkusTest
class MessageHandlerDecoratorTest {

    @Inject
    JsonMessagePublisher publisher;

    static final List<String> calls = new CopyOnWriteArrayList<>();

    public record Payload(String value) {
    }

    @MessageConsumer(topic = "deco.order", payloadType = Payload.class)
    @ApplicationScoped
    public static class DecoratedConsumer implements MessageHandler<Payload> {

        @Override
        public void onMessage(Payload payload, MessageEnvelope envelope) {
            calls.add("body");
        }
    }

    /// order 小的在外层，先执行；order = 5 的装饰器始终初始化失败，应被跳过
    @ApplicationScoped
    public static class FailingDecorator implements MessageHandlerDecorator {

        @Override
        public int order() {
            return 5;
        }

        @Override
        public Consumer<MessageEnvelope> decorate(ConsumerDescriptor consumer, Consumer<MessageEnvelope> next) {
            throw new IllegalStateException("cannot decorate");
        }
    }

    @ApplicationScoped
    public static class OuterDecorator implements MessageHandlerDecorator {

        @Override
        public int order() {
            return 10;
        }

        @Override
        public Consumer<MessageEnvelope> decorate(ConsumerDescriptor consumer, Consumer<MessageEnvelope> next) {
            return envelope -> {
                calls.add("outer-before");
                next.accept(envelope);
                calls.add("outer-after");
            };
        }
    }

    @ApplicationScoped
    public static class InnerDecorator implements MessageHandlerDecorator {

        @Override
        public int order() {
            return 20;
        }

        @Override
        public Consumer<MessageEnvelope> decorate(ConsumerDescriptor consumer, Consumer<MessageEnvelope> next) {
            return envelope -> {
                calls.add("inner-before");
                next.accept(envelope);
                calls.add("inner-after");
            };
        }
    }

    @BeforeEach
    void reset() {
        calls.clear();
    }

    @Test
    void decoratorsWrapHandlerInAscendingOrder() {
        publisher.publish("deco.order", new Payload("x")).toCompletableFuture().join();

        assertEquals(List.of("outer-before", "inner-before", "body", "inner-after", "outer-after"), calls);
    }

    @Test
    void failingDecoratorDoesNotBreakSubscription() {
        publisher.publish("deco.order", new Payload("y")).toCompletableFuture().join();

        assertTrue(calls.contains("body"), "业务处理器应仍然执行: " + calls);
    }

    @Test
    void descriptorCarriesConsumerMetadata() {
        ConsumerDescriptor descriptor = new ConsumerDescriptor(
                "deco.order", Payload.class, DecoratedConsumer.class);

        assertEquals("deco.order", descriptor.topic());
        assertEquals(Payload.class, descriptor.payloadType());
        assertEquals(DecoratedConsumer.class, descriptor.consumerClass());
    }
}
