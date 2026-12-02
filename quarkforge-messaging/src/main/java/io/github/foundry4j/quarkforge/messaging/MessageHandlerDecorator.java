package io.github.foundry4j.quarkforge.messaging;

import java.util.function.Consumer;

/// ## MessageHandlerDecorator
/// 消费端处理器的装饰器 SPI，用于在 `@MessageConsumer` 的业务方法外层插入
/// 横切逻辑（幂等、指标、链路追踪等），无需修改业务处理器。
///
/// 框架在启动注册订阅时把处理器包一层；多个装饰器按 [order] 从小到大套在**外层到内层**：
/// `order` 越小越靠外，最先执行。装饰器实现为普通 CDI Bean 即可被发现。
///
/// ```java
/// @ApplicationScoped
/// public class TracingDecorator implements MessageHandlerDecorator {
///
///     @Override
///     public int order() {
///         return 100;
///     }
///
///     @Override
///     public Consumer<MessageEnvelope> decorate(ConsumerDescriptor consumer,
///                                               Consumer<MessageEnvelope> next) {
///         return envelope -> {
///             // 前置逻辑
///             next.accept(envelope);
///             // 后置逻辑
///         };
///     }
/// }
/// ```
///
/// 装饰器抛出的异常与业务异常一样交由订阅实现处理（本地总线记录日志，
/// RabbitMQ 返回 nack）；`decorate` 阶段抛出的异常只会被记录，订阅仍按未装饰的处理器建立。
public interface MessageHandlerDecorator {

    /// 包裹一个消费者处理器。
    ///
    /// @param consumer 消费者元信息
    /// @param next     内层处理器（调用即执行后续装饰器与业务方法）
    /// @return 装饰后的处理器；返回 `null` 表示不改变原处理器
    Consumer<MessageEnvelope> decorate(ConsumerDescriptor consumer, Consumer<MessageEnvelope> next);

    /// 套嵌顺序，越小越靠外。默认 `0`。
    default int order() {
        return 0;
    }
}
