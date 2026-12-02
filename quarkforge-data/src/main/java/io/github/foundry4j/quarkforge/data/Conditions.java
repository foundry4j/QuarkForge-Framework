package io.github.foundry4j.quarkforge.data;

import io.github.foundry4j.quarkforge.core.api.CommonErrorCode;
import io.github.foundry4j.quarkforge.core.exception.BizException;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.Collections;
import java.util.List;
import java.util.function.Consumer;

/// ## Conditions
/// 可组合的查询条件构造器，用于替代手拼 JPQL 字符串。
///
/// - 产出「位置参数」形式的片段（`field = ?1 and ...`），交由仓储执行，值始终参数化，无注入风险
/// - `*IfPresent` 变体在值为 `null` 或空白字符串时自动跳过，适合可选的搜索筛选
/// - `inIfNotEmpty` / `notInIfNotEmpty` 在集合为空时自动跳过
/// - 支持 `and(...)` / `or(...)` 嵌套分组
/// - `raw(jpql, params...)` 提供逃生口，片段中用 `?` 作为占位符
/// - 字段名在执行时经 JPA 元模型校验（[BaseRepository]），非法字段抛出 `40000`
///
/// ```java
/// Conditions cond = Conditions.empty()
///         .eqIfPresent("status", status)
///         .containsIfPresent("orderNo", keyword)
///         .gt("createdAt", from)
///         .inIfNotEmpty("userId", userIds)
///         .and(nested -> nested.eq("paid", true).or(o -> o.isNull("refundedAt")));
///
/// PageResult<Order> page = orderRepository.page(cond, 1, 20,
///         Sort.by("createdAt").descending());
/// ```
///
/// 注意：`contains` / `startsWith` / `endsWith` 直接拼接 `%`、`_` 通配符，
/// 若关键词本身含通配符需要业务侧自行转义。
public final class Conditions {

    private final List<State> states = new ArrayList<>();

    private Conditions() {
    }

    /// 空条件（不产生任何 `where` 片段）。
    public static Conditions empty() {
        return new Conditions();
    }

    /// 是否没有任何条件。
    public boolean isEmpty() {
        return states.isEmpty();
    }

    // ------------------------------------------------------------------ 精确 / 比较

    /// `field = value`
    public Conditions eq(String field, Object value) {
        return add(Connector.AND, Predicate.of(Operator.EQ, field, value));
    }

    /// `field = value`，`value` 为 `null` 或空白时跳过。
    public Conditions eqIfPresent(String field, Object value) {
        return present(value) ? eq(field, value) : this;
    }

    /// `field <> value`
    public Conditions ne(String field, Object value) {
        return add(Connector.AND, Predicate.of(Operator.NE, field, value));
    }

    /// `field <> value`，`value` 为 `null` 或空白时跳过。
    public Conditions neIfPresent(String field, Object value) {
        return present(value) ? ne(field, value) : this;
    }

    /// `field > value`
    public Conditions gt(String field, Object value) {
        return add(Connector.AND, Predicate.of(Operator.GT, field, value));
    }

    /// `field > value`，`value` 为 `null` 时跳过。
    public Conditions gtIfPresent(String field, Object value) {
        return present(value) ? gt(field, value) : this;
    }

    /// `field >= value`
    public Conditions ge(String field, Object value) {
        return add(Connector.AND, Predicate.of(Operator.GE, field, value));
    }

    /// `field >= value`，`value` 为 `null` 时跳过。
    public Conditions geIfPresent(String field, Object value) {
        return present(value) ? ge(field, value) : this;
    }

    /// `field < value`
    public Conditions lt(String field, Object value) {
        return add(Connector.AND, Predicate.of(Operator.LT, field, value));
    }

    /// `field < value`，`value` 为 `null` 时跳过。
    public Conditions ltIfPresent(String field, Object value) {
        return present(value) ? lt(field, value) : this;
    }

    /// `field <= value`
    public Conditions le(String field, Object value) {
        return add(Connector.AND, Predicate.of(Operator.LE, field, value));
    }

    /// `field <= value`，`value` 为 `null` 时跳过。
    public Conditions leIfPresent(String field, Object value) {
        return present(value) ? le(field, value) : this;
    }

    /// `field between from and to`
    public Conditions between(String field, Object from, Object to) {
        if (from == null || to == null) {
            throw new BizException(CommonErrorCode.PARAM_ERROR, "between 的上下界均不能为空");
        }
        return add(Connector.AND, new Predicate(Operator.BETWEEN, field, Arrays.asList(from, to)));
    }

    /// `field between from and to`，任一端为 `null` 时跳过。
    public Conditions betweenIfPresent(String field, Object from, Object to) {
        return from == null || to == null ? this : between(field, from, to);
    }

    // ------------------------------------------------------------------ 模糊匹配

    /// `field like value`，值原样传入（需自行带通配符）。
    public Conditions like(String field, String value) {
        return add(Connector.AND, Predicate.of(Operator.LIKE, field, value));
    }

    /// `field like value`，`value` 为 `null` 或空白时跳过。
    public Conditions likeIfPresent(String field, String value) {
        return present(value) ? like(field, value) : this;
    }

    /// `field like '%value%'`
    public Conditions contains(String field, String value) {
        return like(field, "%" + value + "%");
    }

    /// `field like '%value%'`，`value` 为 `null` 或空白时跳过。
    public Conditions containsIfPresent(String field, String value) {
        return present(value) ? contains(field, value) : this;
    }

    /// `field like 'value%'`
    public Conditions startsWith(String field, String value) {
        return like(field, value + "%");
    }

    /// `field like 'value%'`，`value` 为 `null` 或空白时跳过。
    public Conditions startsWithIfPresent(String field, String value) {
        return present(value) ? startsWith(field, value) : this;
    }

    /// `field like '%value'`
    public Conditions endsWith(String field, String value) {
        return like(field, "%" + value);
    }

    /// `field like '%value'`，`value` 为 `null` 或空白时跳过。
    public Conditions endsWithIfPresent(String field, String value) {
        return present(value) ? endsWith(field, value) : this;
    }

    // ------------------------------------------------------------------ 集合

    /// `field in (values...)`，集合不能为空。
    public Conditions in(String field, Collection<?> values) {
        return add(Connector.AND, Predicate.in(Operator.IN, field, values, true));
    }

    /// `field in (values...)`，集合为 `null` 或空时跳过。
    public Conditions inIfNotEmpty(String field, Collection<?> values) {
        return values == null || values.isEmpty() ? this : in(field, values);
    }

    /// `field not in (values...)`，集合不能为空。
    public Conditions notIn(String field, Collection<?> values) {
        return add(Connector.AND, Predicate.in(Operator.NOT_IN, field, values, true));
    }

    /// `field not in (values...)`，集合为 `null` 或空时跳过。
    public Conditions notInIfNotEmpty(String field, Collection<?> values) {
        return values == null || values.isEmpty() ? this : notIn(field, values);
    }

    // ------------------------------------------------------------------ 空值

    /// `field is null`
    public Conditions isNull(String field) {
        return add(Connector.AND, new Predicate(Operator.IS_NULL, field, List.of()));
    }

    /// `field is not null`
    public Conditions isNotNull(String field) {
        return add(Connector.AND, new Predicate(Operator.IS_NOT_NULL, field, List.of()));
    }

    // ------------------------------------------------------------------ 组合与逃生口

    /// 追加一个 `and ( ... )` 分组。
    public Conditions and(Consumer<Conditions> nested) {
        return group(Connector.AND, nested);
    }

    /// 追加一个 `or ( ... )` 分组。
    public Conditions or(Consumer<Conditions> nested) {
        return group(Connector.OR, nested);
    }

    /// 原生 JPQL 片段，使用 `?` 作为占位符，按顺序绑定 `params`。
    ///
    /// ```java
    /// Conditions.empty().raw("jsonb_exists(tags, ?)", "vip");
    /// ```
    public Conditions raw(String jpql, Object... params) {
        if (jpql == null || jpql.isBlank()) {
            throw new BizException(CommonErrorCode.PARAM_ERROR, "原生条件不能为空");
        }
        List<Object> values = params == null ? List.of() : Arrays.asList(params);
        return add(Connector.AND, new Raw(jpql, values));
    }

    // ------------------------------------------------------------------ 渲染

    /// 渲染为逗号无关的 `where` 片段与按顺序排列的位置参数。
    RenderedQuery render(Consumer<String> fieldValidator) {
        return render(fieldValidator, 0);
    }

    /// 渲染 `where` 片段，位置参数从 `paramOffset + 1` 开始编号。
    ///
    /// 批量更新场景中 `set` 赋值先占用 `?1..?n`，`where` 需要接着编号。
    RenderedQuery render(Consumer<String> fieldValidator, int paramOffset) {
        StringBuilder jpql = new StringBuilder();
        List<Object> params = new ArrayList<>();
        appendEntries(states, jpql, params, fieldValidator, paramOffset);
        return new RenderedQuery(jpql.toString(), params.toArray());
    }

    /// 将另一组条件以 AND 拼接进来（用于叠加仓储的默认过滤条件）。
    Conditions andAll(Conditions other) {
        if (other == null || other.isEmpty()) {
            return this;
        }
        boolean hasExisting = !states.isEmpty();
        for (int i = 0; i < other.states.size(); i++) {
            State state = other.states.get(i);
            Connector connector = hasExisting && i == 0 ? Connector.AND : state.connector();
            states.add(new State(connector, state.node()));
        }
        return this;
    }

    private Conditions group(Connector connector, Consumer<Conditions> nested) {
        Conditions child = new Conditions();
        nested.accept(child);
        if (!child.states.isEmpty()) {
            states.add(new State(connector, new Group(List.copyOf(child.states))));
        }
        return this;
    }

    private Conditions add(Connector connector, Node node) {
        states.add(new State(connector, node));
        return this;
    }

    private static boolean present(Object value) {
        if (value == null) {
            return false;
        }
        return !(value instanceof CharSequence text) || !text.toString().isBlank();
    }

    private static void appendEntries(List<State> entries, StringBuilder jpql,
                                      List<Object> params, Consumer<String> validator, int offset) {
        for (int i = 0; i < entries.size(); i++) {
            State state = entries.get(i);
            if (i > 0) {
                jpql.append(state.connector() == Connector.OR ? " or " : " and ");
            }
            appendNode(state.node(), jpql, params, validator, offset);
        }
    }

    private static void appendNode(Node node, StringBuilder jpql,
                                   List<Object> params, Consumer<String> validator, int offset) {
        switch (node) {
            case Group group -> {
                jpql.append('(');
                appendEntries(group.entries(), jpql, params, validator, offset);
                jpql.append(')');
            }
            case Raw raw -> appendRaw(raw, jpql, params, offset);
            case Predicate predicate -> appendPredicate(predicate, jpql, params, validator, offset);
        }
    }

    private static void appendPredicate(Predicate predicate, StringBuilder jpql,
                                        List<Object> params, Consumer<String> validator, int offset) {
        validator.accept(predicate.field());
        jpql.append(predicate.field()).append(' ');
        List<Object> values = predicate.values();
        switch (predicate.operator()) {
            case EQ -> jpql.append("= ").append(bind(params, offset, values.getFirst()));
            case NE -> jpql.append("<> ").append(bind(params, offset, values.getFirst()));
            case GT -> jpql.append("> ").append(bind(params, offset, values.getFirst()));
            case GE -> jpql.append(">= ").append(bind(params, offset, values.getFirst()));
            case LT -> jpql.append("< ").append(bind(params, offset, values.getFirst()));
            case LE -> jpql.append("<= ").append(bind(params, offset, values.getFirst()));
            case LIKE -> jpql.append("like ").append(bind(params, offset, values.getFirst()));
            case BETWEEN -> jpql.append("between ").append(bind(params, offset, values.get(0)))
                    .append(" and ").append(bind(params, offset, values.get(1)));
            case IN, NOT_IN -> {
                jpql.append(predicate.operator() == Operator.IN ? "in (" : "not in (");
                for (int i = 0; i < values.size(); i++) {
                    if (i > 0) {
                        jpql.append(", ");
                    }
                    jpql.append(bind(params, offset, values.get(i)));
                }
                jpql.append(')');
            }
            case IS_NULL -> jpql.append("is null");
            case IS_NOT_NULL -> jpql.append("is not null");
        }
    }

    private static void appendRaw(Raw raw, StringBuilder jpql, List<Object> params, int offset) {
        int cursor = 0;
        for (int i = 0; i < raw.fragment().length(); i++) {
            char ch = raw.fragment().charAt(i);
            if (ch == '?') {
                if (cursor >= raw.values().size()) {
                    throw new BizException(CommonErrorCode.PARAM_ERROR, "原生条件的占位符多于参数");
                }
                jpql.append(bind(params, offset, raw.values().get(cursor++)));
            } else {
                jpql.append(ch);
            }
        }
        if (cursor != raw.values().size()) {
            throw new BizException(CommonErrorCode.PARAM_ERROR, "原生条件的参数多于占位符");
        }
    }

    private static String bind(List<Object> params, int offset, Object value) {
        params.add(value);
        return "?" + (offset + params.size());
    }

    // ------------------------------------------------------------------ 内部结构

    /// 渲染结果：`where` 片段与位置参数。
    record RenderedQuery(String jpql, Object[] params) {
    }

    private enum Connector {
        AND, OR
    }

    private enum Operator {
        EQ, NE, GT, GE, LT, LE, LIKE, BETWEEN, IN, NOT_IN, IS_NULL, IS_NOT_NULL
    }

    private sealed interface Node permits Group, Predicate, Raw {
    }

    private record State(Connector connector, Node node) {
    }

    private record Group(List<State> entries) implements Node {
    }

    private record Raw(String fragment, List<Object> values) implements Node {
    }

    private record Predicate(Operator operator, String field, List<Object> values) implements Node {

        static Predicate of(Operator operator, String field, Object value) {
            return new Predicate(operator, field, Collections.singletonList(value));
        }

        static Predicate in(Operator operator, String field, Collection<?> values, boolean requireValues) {
            if (field == null || field.isBlank()) {
                throw new BizException(CommonErrorCode.PARAM_ERROR, "查询字段不能为空");
            }
            if (values == null || values.isEmpty()) {
                if (requireValues) {
                    throw new BizException(CommonErrorCode.PARAM_ERROR, operator + " 的集合不能为空");
                }
                return new Predicate(operator, field, List.of());
            }
            return new Predicate(operator, field, List.copyOf(values));
        }

        Predicate {
            if (field == null || field.isBlank()) {
                throw new BizException(CommonErrorCode.PARAM_ERROR, "查询字段不能为空");
            }
            if (values == null) {
                throw new BizException(CommonErrorCode.PARAM_ERROR, "查询值不能为空列表");
            }
        }
    }
}
