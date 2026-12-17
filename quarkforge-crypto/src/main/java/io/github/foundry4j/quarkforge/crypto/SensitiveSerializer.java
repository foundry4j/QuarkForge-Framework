package io.github.foundry4j.quarkforge.crypto;

import tools.jackson.core.JsonGenerator;
import tools.jackson.databind.BeanProperty;
import tools.jackson.databind.SerializationContext;
import tools.jackson.databind.ValueSerializer;

/// ## SensitiveSerializer
/// 读取字段上的 [Sensitive] 配置并按 [SensitiveType] 输出脱敏后的字符串。
///
/// Jackson 3 将 `JsonSerializer` 改名为 [ValueSerializer]，`SerializerProvider`
/// 改为 [SerializationContext]，上下文感知能力也并入 `createContextual`。
public class SensitiveSerializer extends ValueSerializer<String> {

    private final SensitiveType type;

    public SensitiveSerializer() {
        this(SensitiveType.DEFAULT);
    }

    public SensitiveSerializer(SensitiveType type) {
        this.type = type == null ? SensitiveType.DEFAULT : type;
    }

    @Override
    public void serialize(String value, JsonGenerator gen, SerializationContext context) {
        gen.writeString(Masking.mask(value, type));
    }

    @Override
    public ValueSerializer<?> createContextual(SerializationContext context, BeanProperty property) {
        Sensitive annotation = property == null ? null : property.getAnnotation(Sensitive.class);
        if (annotation == null && property != null) {
            annotation = property.getContextAnnotation(Sensitive.class);
        }
        return new SensitiveSerializer(annotation == null ? SensitiveType.DEFAULT : annotation.value());
    }
}
