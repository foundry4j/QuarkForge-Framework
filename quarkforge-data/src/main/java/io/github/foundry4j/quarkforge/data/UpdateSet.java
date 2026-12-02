package io.github.foundry4j.quarkforge.data;

import io.github.foundry4j.quarkforge.core.api.CommonErrorCode;
import io.github.foundry4j.quarkforge.core.exception.BizException;

import java.util.ArrayList;
import java.util.List;

/// ## UpdateSet
/// 批量更新的赋值集合，配合 [BaseRepository#update(Conditions, java.util.function.Consumer)] 使用：
///
/// ```java
/// int affected = orderRepository.update(
///         Conditions.empty().eq("status", "NEW").lt("createdAt", deadline),
///         changes -> changes.set("status", "EXPIRED").setIfPresent("remark", remark));
/// ```
///
/// - 字段名在执行时经 JPA 元模型校验（非法字段抛出 `40000`）
/// - 值始终以参数绑定，`null` 渲染为 JPQL 字面量 `null`
/// - `setIfPresent` 在值为 `null` 或空白字符串时跳过
/// - 主键不允许通过本接口更新
public final class UpdateSet {

    private final List<Assignment> assignments = new ArrayList<>();

    private UpdateSet() {
    }

    /// 创建空的赋值集合。
    public static UpdateSet create() {
        return new UpdateSet();
    }

    /// `field = value`
    public UpdateSet set(String field, Object value) {
        if (field == null || field.isBlank()) {
            throw new BizException(CommonErrorCode.PARAM_ERROR, "更新字段不能为空");
        }
        assignments.add(new Assignment(field, value));
        return this;
    }

    /// `field = value`，`value` 为 `null` 或空白时跳过。
    public UpdateSet setIfPresent(String field, Object value) {
        return present(value) ? set(field, value) : this;
    }

    /// 是否没有任何赋值。
    public boolean isEmpty() {
        return assignments.isEmpty();
    }

    /// 赋值数量。
    public int size() {
        return assignments.size();
    }

    /// 是否已包含某个字段的赋值。
    boolean contains(String field) {
        return assignments.stream().anyMatch(assignment -> assignment.field().equals(field));
    }

    /// 赋值列表（只读副本）。
    List<Assignment> assignments() {
        return List.copyOf(assignments);
    }

    private static boolean present(Object value) {
        if (value == null) {
            return false;
        }
        return !(value instanceof CharSequence text) || !text.toString().isBlank();
    }

    /// 单个赋值。
    record Assignment(String field, Object value) {
    }
}
