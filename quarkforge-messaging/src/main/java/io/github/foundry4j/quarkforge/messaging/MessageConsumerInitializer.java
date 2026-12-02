package io.github.foundry4j.quarkforge.messaging;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.quarkus.runtime.StartupEvent;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.enterprise.context.spi.CreationalContext;
import jakarta.enterprise.event.Observes;
import jakarta.enterprise.inject.Any;
import jakarta.enterprise.inject.Instance;
import jakarta.enterprise.inject.spi.Bean;
import jakarta.enterprise.inject.spi.BeanManager;
import jakarta.inject.Inject;
import org.jboss.logging.Logger;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.function.Consumer;

/// ## MessageConsumerInitializer
/// 启动时扫描所有实现 [MessageHandler] 且标注 [MessageConsumer] 的 Bean，
/// 统一向 [MessageSubscriber] 注册订阅，并把信封负载反序列化为
/// 注解声明的 `payloadType` 后再回调业务处理器。
///
/// 订阅失败（如 MQ 尚未就绪）只记录错误，不阻断应用启动；
/// 单个消费者的反序列化/业务异常也不会影响其他消费者。
///
/// 注册前会依次套用所有 [MessageHandlerDecorator]，消费端幂等等横切逻辑
/// 由装饰器提供，业务处理器无需改动。
@ApplicationScoped
public class MessageConsumerInitializer {

    private static final Logger LOG = Logger.getLogger(MessageConsumerInitializer.class);

    @Inject
    MessageSubscriber subscriber;

    @Inject
    ObjectMapper objectMapper;

    @Inject
    BeanManager beanManager;

    /// 仅用于阻止 Arc 构建期移除未被注入的消费者 Bean
    /// （消费者靠本类反射式扫描注册，Arc 静态分析看不到引用）。
    @Inject
    Instance<MessageHandler<?>> consumerBeans;

    @Inject
    Instance<MessageHandlerDecorator> decorators;

    void onStart(@Observes StartupEvent event) {
        // 扫描全部 Bean 再过滤：Arc 对“原始类型接口 + 泛型实现类”的按类型解析不可靠
        for (Bean<?> bean : beanManager.getBeans(Object.class, Any.Literal.INSTANCE)) {
            Class<?> beanClass = bean.getBeanClass();
            if (!MessageHandler.class.isAssignableFrom(beanClass)) {
                continue;
            }
            MessageConsumer config = beanClass.getAnnotation(MessageConsumer.class);
            if (config == null) {
                continue;
            }
            CreationalContext<?> creationalContext = beanManager.createCreationalContext(bean);
            MessageHandler<Object> handler = (MessageHandler<Object>) beanManager.getReference(bean, beanClass, creationalContext);
            subscribe(config, beanClass, handler);
        }
    }

    private void subscribe(MessageConsumer config, Class<?> consumerClass, MessageHandler<Object> handler) {
        ConsumerDescriptor descriptor = new ConsumerDescriptor(config.topic(), config.payloadType(), consumerClass);
        Consumer<MessageEnvelope> processor = envelope -> {
            Object payload = readPayload(envelope.payload(), config.payloadType());
            handler.onMessage(payload, envelope);
        };
        Consumer<MessageEnvelope> decorated = applyDecorators(descriptor, processor);
        subscriber.subscribe(config.topic(), decorated).whenComplete((_, error) -> {
            if (error != null) {
                LOG.errorf(error, "消息订阅建立失败 topic=%s consumer=%s",
                        config.topic(), handler.getClass().getName());
            } else {
                LOG.infof("消息订阅已建立 topic=%s consumer=%s", config.topic(), handler.getClass().getName());
            }
        });
    }

    /// 按 [MessageHandlerDecorator#order] 套嵌：`order` 越小越靠外层、越先执行。
    /// 单个装饰器失败只记录日志，保留已套好的处理器，避免阻塞订阅。
    private Consumer<MessageEnvelope> applyDecorators(ConsumerDescriptor descriptor,
                                                      Consumer<MessageEnvelope> processor) {
        List<MessageHandlerDecorator> ordered = new ArrayList<>();
        for (MessageHandlerDecorator decorator : decorators) {
            ordered.add(decorator);
        }
        // 先倒序套嵌，最后套上的是 order 最小的装饰器，因此位于最外层
        ordered.sort(Comparator.comparingInt(MessageHandlerDecorator::order).reversed());
        Consumer<MessageEnvelope> current = processor;
        // 倒序套嵌：最后套上的是 order 最小的装饰器，即位于最外层、最先执行
        for (MessageHandlerDecorator decorator : ordered) {
            try {
                Consumer<MessageEnvelope> next = decorator.decorate(descriptor, current);
                if (next != null) {
                    current = next;
                }
            } catch (RuntimeException e) {
                LOG.errorf(e, "消费端装饰器初始化失败 decorator=%s consumer=%s",
                        decorator.getClass().getName(), descriptor.consumerClass().getName());
            }
        }
        return current;
    }

    /// `String` 类型原样返回 JSON 文本，其余按 Jackson 反序列化。
    private Object readPayload(String json, Class<?> payloadType) {
        if (payloadType == String.class) {
            return json;
        }
        try {
            return objectMapper.readValue(json, payloadType);
        } catch (JsonProcessingException e) {
            throw new IllegalArgumentException("消息负载反序列化失败: " + payloadType.getName(), e);
        }
    }
}
