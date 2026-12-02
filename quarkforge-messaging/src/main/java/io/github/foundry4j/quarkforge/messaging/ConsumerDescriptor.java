package io.github.foundry4j.quarkforge.messaging;

/// ## ConsumerDescriptor
/// 消费者元信息，供 [MessageHandlerDecorator] 判断是否要对某个消费者生效。
///
/// @param topic         订阅地址
/// @param payloadType   负载目标类型
/// @param consumerClass 消费者实现类（非 CDI 代理类，注解可直接读取）
public record ConsumerDescriptor(String topic, Class<?> payloadType, Class<?> consumerClass) {
}
