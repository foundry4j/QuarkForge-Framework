package io.github.foundry4j.quarkforge.data;

import io.github.foundry4j.quarkforge.core.api.CommonErrorCode;
import io.github.foundry4j.quarkforge.core.exception.BizException;
import io.quarkus.panache.common.Sort;

import java.util.ArrayList;
import java.util.List;
import java.util.function.Consumer;

/// ## SafeSort
/// 安全的排序抽象：把排序字段收集起来，在执行查询前经 JPA 元模型校验，
/// 再转换为 Panache 的 [Sort]。相比直接拼 `order by` 字符串，可避免客户端传入的
/// 排序参数被当作 JPQL 片段执行（非法字段抛出 `40000`）。
///
/// ```java
/// SafeSort sort = SafeSort.by("createdAt", Sort.Direction.Descending)
///         .and("id", Sort.Direction.Descending);
///
/// PageResult<Order> page = orderRepository.page(Conditions.empty(), 1, 20, sort);
/// List<Order> orders = orderRepository.list(cond, SafeSort.descending("createdAt", "id"));
/// ```
///
/// - 默认方向为升序；`ascending()` / `descending()` 可整体翻转已有列
/// - 关联属性（如 `customer.name`）会被拒绝，排序字段必须是实体上的标量属性
/// - 空排序等价于不排序（返回 `null`，由仓储按默认顺序查询）
public final class SafeSort {

    private final List<Column> columns = new ArrayList<>();

    private SafeSort() {
    }

    /// 空排序。
    public static SafeSort empty() {
        return new SafeSort();
    }

    /// 按单个字段升序排序。
    public static SafeSort by(String field) {
        return new SafeSort().and(field);
    }

    /// 按单个字段与指定方向排序。
    public static SafeSort by(String field, Sort.Direction direction) {
        return new SafeSort().and(field, direction);
    }

    /// 按多个字段升序排序。
    public static SafeSort by(String... fields) {
        SafeSort sort = new SafeSort();
        for (String field : fields) {
            sort.and(field);
        }
        return sort;
    }

    /// 按多个字段降序排序。
    public static SafeSort descending(String... fields) {
        SafeSort sort = new SafeSort();
        for (String field : fields) {
            sort.and(field, Sort.Direction.Descending);
        }
        return sort;
    }

    /// 追加一个升序字段。
    public SafeSort and(String field) {
        return and(field, Sort.Direction.Ascending);
    }

    /// 追加一个字段与方向。
    public SafeSort and(String field, Sort.Direction direction) {
        if (field == null || field.isBlank()) {
            throw new BizException(CommonErrorCode.PARAM_ERROR, "排序字段不能为空");
        }
        columns.add(new Column(field, direction == null ? Sort.Direction.Ascending : direction));
        return this;
    }

    /// 把所有列改为升序。
    public SafeSort ascending() {
        return flip(Sort.Direction.Ascending);
    }

    /// 把所有列改为降序。
    public SafeSort descending() {
        return flip(Sort.Direction.Descending);
    }

    /// 是否没有任何排序字段。
    public boolean isEmpty() {
        return columns.isEmpty();
    }

    /// 当前排序列（只读副本）。
    List<Column> columns() {
        return List.copyOf(columns);
    }

    /// 逐列校验字段并转换为 Panache [Sort]；空排序返回 `null`。
    Sort resolve(Consumer<String> fieldValidator) {
        Sort sort = null;
        for (Column column : columns) {
            fieldValidator.accept(column.field());
            sort = sort == null
                    ? Sort.by(column.field(), column.direction())
                    : sort.and(column.field(), column.direction());
        }
        return sort;
    }

    private SafeSort flip(Sort.Direction direction) {
        columns.replaceAll(column -> new Column(column.field(), direction));
        return this;
    }

    /// 单个排序列。
    record Column(String field, Sort.Direction direction) {
    }
}
