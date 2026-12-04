package io.github.foundry4j.quarkforge.data;

import io.github.foundry4j.quarkforge.core.api.CommonErrorCode;
import io.github.foundry4j.quarkforge.core.api.CursorPage;
import io.github.foundry4j.quarkforge.core.api.PageResult;
import io.github.foundry4j.quarkforge.core.exception.BizException;
import io.quarkus.hibernate.orm.panache.PanacheQuery;
import io.quarkus.hibernate.orm.panache.PanacheRepositoryBase;
import io.quarkus.panache.common.Page;
import io.quarkus.panache.common.Sort;
import jakarta.persistence.metamodel.Attribute;
import jakarta.persistence.metamodel.EntityType;
import jakarta.persistence.metamodel.SingularAttribute;
import jakarta.transaction.Transactional;

import java.lang.reflect.ParameterizedType;
import java.lang.reflect.Type;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Optional;
import java.util.function.Consumer;

/// ## BaseRepository
/// 仓储基类，在 Panache 标准能力之上补充：
///
/// - 分页查询并直接产出统一分页结构 [PageResult]
/// - 游标分页 [findPageAfter]，用于深分页（避免 `offset` 越翻越慢）
/// - `requireById`：查不到即抛 `NOT_FOUND` 业务异常，省去判空样板代码
/// - 单字段便捷查询（`findFirstBy` / `findBy` / `listBy` / `countBy` / `existsBy` /
///   `pageBy` / `requireBy` / `deleteBy` / `save`），字段名经 JPA 元模型校验
/// - 组合条件查询（`list` / `findFirst` / `findOne` / `count` / `exists` / `page`），
///   接受 [Conditions] 动态条件；子类可覆写 [baseConditions] 追加默认过滤
/// - 排序字段经 [SafeSort] 校验，避免把请求参数当作 JPQL 片段执行
///
/// 用法：
///
/// ```java
/// @ApplicationScoped
/// public class UserRepository extends BaseRepository<User> {
///     public PageResult<User> search(String keyword, int page, int size) {
///         return page(find("name like ?1", "%" + keyword + "%"), page, size);
///     }
/// }
/// ```
///
/// @param <T> 实体类型
public abstract class BaseRepository<T> implements PanacheRepositoryBase<T, Long> {

    /// 游标分页单页上限。
    private static final int MAX_PAGE_SIZE = 500;

    /// 对任意 Panache 查询执行分页（`page` 从 1 开始）。
    public PageResult<T> page(PanacheQuery<T> query, int page, int size) {
        int pageIndex = Math.max(page, 1);
        return PageResult.of(query.page(Page.of(pageIndex - 1, size)).list(), query.count(), pageIndex, size);
    }

    /// 全表分页查询。
    public PageResult<T> pageAll(int page, int size) {
        return page(findAll(), page, size);
    }

    /// ## 查询条件
    /// 子类可追加默认过滤条件，它会被 AND 叠加到本类的每次条件查询上，
    /// 例如软删除仓储的 `deleted = false`（见 [SoftDeleteRepository]）。
    protected Conditions baseConditions() {
        return Conditions.empty();
    }

    /// 按条件列出全部记录。
    public List<T> list(Conditions conditions) {
        return list(conditions, (Sort) null);
    }

    /// 按条件列出全部记录并按 [sort] 排序。
    public List<T> list(Conditions conditions, Sort sort) {
        Conditions merged = merged(conditions);
        if (merged.isEmpty()) {
            return (sort == null ? findAll() : findAll(sort)).list();
        }
        Conditions.RenderedQuery query = merged.render(this::validateField);
        PanacheQuery<T> panacheQuery = sort == null
                ? find(query.jpql(), query.params())
                : find(query.jpql(), sort, query.params());
        return panacheQuery.list();
    }

    /// 按条件取第一条，无匹配返回空。
    public Optional<T> findFirst(Conditions conditions) {
        Conditions merged = merged(conditions);
        if (merged.isEmpty()) {
            return findAll().firstResultOptional();
        }
        Conditions.RenderedQuery query = merged.render(this::validateField);
        return find(query.jpql(), query.params()).firstResultOptional();
    }

    /// 按条件取唯一记录，无匹配返回空；多于一条时抛 `NonUniqueResultException`。
    public Optional<T> findOne(Conditions conditions) {
        Conditions merged = merged(conditions);
        if (merged.isEmpty()) {
            return findAll().singleResultOptional();
        }
        Conditions.RenderedQuery query = merged.render(this::validateField);
        return find(query.jpql(), query.params()).singleResultOptional();
    }

    /// 按条件统计记录数。
    public long count(Conditions conditions) {
        Conditions merged = merged(conditions);
        if (merged.isEmpty()) {
            return count();
        }
        Conditions.RenderedQuery query = merged.render(this::validateField);
        return count(query.jpql(), query.params());
    }

    /// 按条件判断是否存在记录。
    public boolean exists(Conditions conditions) {
        return count(conditions) > 0;
    }

    /// 按条件偏移分页（page 从 1 开始）。
    public PageResult<T> page(Conditions conditions, int page, int size) {
        return page(conditions, page, size, (Sort) null);
    }

    /// 按条件偏移分页并按 [sort] 排序。
    public PageResult<T> page(Conditions conditions, int page, int size, Sort sort) {
        Conditions merged = merged(conditions);
        if (merged.isEmpty()) {
            return page(sort == null ? findAll() : findAll(sort), page, size);
        }
        Conditions.RenderedQuery query = merged.render(this::validateField);
        PanacheQuery<T> panacheQuery = sort == null
                ? find(query.jpql(), query.params())
                : find(query.jpql(), sort, query.params());
        return page(panacheQuery, page, size);
    }

    /// 按条件列出全部记录，排序字段经 [SafeSort] 校验。
    public List<T> list(Conditions conditions, SafeSort sort) {
        return list(conditions, sort == null ? null : sort.resolve(this::validateField));
    }

    /// 按条件偏移分页，排序字段经 [SafeSort] 校验。
    public PageResult<T> page(Conditions conditions, int page, int size, SafeSort sort) {
        return page(conditions, page, size, sort == null ? null : sort.resolve(this::validateField));
    }

    /// ## 单字段便捷查询
    ///
    /// 用「实体字段名 + 值」做精确匹配，省去每个仓库手写 `find("field = ?1", value)` 的样板。
    /// 字段名经 JPA 元模型校验（[validateField]），非法字段抛出 `40000`；
    /// 需要判空、区间、多选等动态条件时改用 [Conditions]。

    /// 取第一条匹配记录，无匹配返回空。
    public Optional<T> findFirstBy(String field, Object value) {
        return findFirst(Conditions.empty().eq(field, value));
    }

    /// 取唯一匹配记录，无匹配返回空；多于一条时抛 `NonUniqueResultException`。
    public Optional<T> findBy(String field, Object value) {
        return findOne(Conditions.empty().eq(field, value));
    }

    /// 列出全部匹配记录。
    public List<T> listBy(String field, Object value) {
        return list(Conditions.empty().eq(field, value));
    }

    /// 列出全部匹配记录并按 [sort] 排序。
    public List<T> listBy(String field, Object value, Sort sort) {
        return list(Conditions.empty().eq(field, value), sort);
    }

    /// 列出全部匹配记录，排序字段经 [SafeSort] 校验。
    public List<T> listBy(String field, Object value, SafeSort sort) {
        return list(Conditions.empty().eq(field, value), sort);
    }

    /// 统计匹配记录数。
    public long countBy(String field, Object value) {
        return count(Conditions.empty().eq(field, value));
    }

    /// 是否存在匹配记录。
    public boolean existsBy(String field, Object value) {
        return exists(Conditions.empty().eq(field, value));
    }

    /// 单条件偏移分页（page 从 1 开始）。
    public PageResult<T> pageBy(String field, Object value, int page, int size) {
        return page(Conditions.empty().eq(field, value), page, size);
    }

    /// 单条件偏移分页并按 [sort] 排序。
    public PageResult<T> pageBy(String field, Object value, int page, int size, Sort sort) {
        return page(Conditions.empty().eq(field, value), page, size, sort);
    }

    /// 单条件偏移分页，排序字段经 [SafeSort] 校验。
    public PageResult<T> pageBy(String field, Object value, int page, int size, SafeSort sort) {
        return page(Conditions.empty().eq(field, value), page, size, sort);
    }

    /// 取唯一匹配记录，不存在时抛 `NOT_FOUND` 业务异常。
    public T requireBy(String field, Object value) {
        return findFirstBy(field, value)
                .orElseThrow(() -> new BizException(CommonErrorCode.NOT_FOUND));
    }

    /// 按条件批量删除，返回是否命中记录。
    ///
    /// 软删除仓储（[SoftDeleteRepository]）会覆写为批量软删除，仅作用于未删除数据。
    @Transactional
    public boolean deleteBy(String field, Object value) {
        Conditions.RenderedQuery query = merged(Conditions.empty().eq(field, value))
                .render(this::validateField);
        return delete(query.jpql(), query.params()) > 0;
    }

    /// 持久化实体并返回：新实体（id 为空）执行 persist，已有 id 执行 merge。
    @Transactional
    public T save(T entity) {
        if (entity == null) {
            throw new BizException(CommonErrorCode.PARAM_ERROR, "实体不能为空");
        }
        if (identifierOf(entity) == null) {
            persist(entity);
            return entity;
        }
        return getEntityManager().merge(entity);
    }

    /// ## 批量保存
    ///
    /// 按入参顺序逐条保存：id 为空执行 persist，已有 id 执行 merge（即按主键 upsert），
    /// 返回值与入参顺序一一对应，新实体可直接拿到生成的主键：
    ///
    /// ```java
    /// List<Order> saved = orderRepository.saveAll(orders);
    /// ```
    ///
    /// - 集合为 `null` 或包含 `null` 元素时抛 `40000`
    /// - 与 [save] 一样在一个事务内执行；需要跨多次调用原子提交时，在外层用
    ///   `QuarkusTransaction.requiringNew()` 包裹
    /// - 批量插入依赖 Hibernate 的 JDBC batching 配置才会合并为多条 insert；
    ///   本方法不主动 `flush`，以免提前暴露约束错误或清空调用方的持久化上下文
    /// - 按自然键（非主键）去重/更新不在本方法范围内，需自行查询后合并
    ///
    /// @param entities 待保存实体
    /// @return 与入参顺序一致的已保存实体
    @Transactional
    public List<T> saveAll(Iterable<T> entities) {
        if (entities == null) {
            throw new BizException(CommonErrorCode.PARAM_ERROR, "实体集合不能为空");
        }
        List<T> saved = new ArrayList<>();
        for (T entity : entities) {
            saved.add(save(entity));
        }
        return saved;
    }

    /// ## 条件批量更新
    ///
    /// 生成一条 `update 实体 set ... where ...` 的 JPQL，一次命中所有匹配行：
    ///
    /// ```java
    /// int affected = orderRepository.update(
    ///         Conditions.empty().eq("status", "NEW").lt("createdAt", deadline),
    ///         changes -> changes.set("status", "EXPIRED"));
    /// ```
    ///
    /// - 条件与 [baseConditions] 合并，软删除仓储只会更新未删除数据
    /// - 赋值字段与条件字段都经元模型校验，值始终参数化
    /// - 必须提供过滤条件，空条件会抛 `40000`，避免误更新全表
    /// - 带 `@Version` 的实体自动追加 `version = version + 1`（调用方未显式赋值时），
    ///   因此批量更新后请重新加载实体；传入游离实体会在 flush 时因版本不一致抛冲突
    /// - 批量更新绕过实体生命周期回调，不产生审计记录，也不会刷新已加载的持久化上下文；
    ///   需要审计或事件时请逐条加载更新
    ///
    /// @param conditions 过滤条件
    /// @param changes    赋值回调
    /// @return 受影响行数
    @Transactional
    public int update(Conditions conditions, Consumer<UpdateSet> changes) {
        UpdateSet updateSet = UpdateSet.create();
        if (changes != null) {
            changes.accept(updateSet);
        }
        return update(conditions, updateSet);
    }

    /// 执行批量更新的主体，供子类在补充校验后复用（避免重复执行 `changes` 回调）。
    ///
    /// @param conditions 过滤条件
    /// @param updateSet  已收集的赋值
    /// @return 受影响行数
    protected int update(Conditions conditions, UpdateSet updateSet) {
        if (updateSet.isEmpty()) {
            throw new BizException(CommonErrorCode.PARAM_ERROR, "至少需要一个更新字段");
        }
        Conditions merged = merged(conditions);
        if (merged.isEmpty()) {
            throw new BizException(CommonErrorCode.PARAM_ERROR, "批量更新必须提供过滤条件");
        }

        EntityType<?> entityType = entityType();
        String idAttribute = entityType.getId(entityType.getIdType().getJavaType()).getName();

        List<Object> params = new ArrayList<>();
        StringBuilder jpql = new StringBuilder("update ").append(entityType.getName()).append(" set ");
        boolean first = true;
        for (UpdateSet.Assignment assignment : updateSet.assignments()) {
            validateField(assignment.field());
            if (assignment.field().equals(idAttribute)) {
                throw new BizException(CommonErrorCode.PARAM_ERROR, "不允许批量更新主键");
            }
            if (!first) {
                jpql.append(", ");
            }
            first = false;
            jpql.append(assignment.field()).append(" = ");
            Object value = assignment.value();
            if (value == null) {
                jpql.append("null");
            } else {
                params.add(value);
                jpql.append('?').append(params.size());
            }
        }

        SingularAttribute<?, ?> versionAttribute = versionAttribute(entityType);
        if (versionAttribute != null && !updateSet.contains(versionAttribute.getName())) {
            jpql.append(", ")
                    .append(versionAttribute.getName()).append(" = ")
                    .append(versionAttribute.getName()).append(" + 1");
        }

        Conditions.RenderedQuery where = merged.render(this::validateField, params.size());
        jpql.append(" where ").append(where.jpql());
        params.addAll(Arrays.asList(where.params()));
        return update(jpql.toString(), params.toArray());
    }

    /// 按 ID 查询，不存在时抛出 `NOT_FOUND` 业务异常。
    public T requireById(Long id) {
        T entity = findById(id);
        if (entity == null) {
            throw new BizException(CommonErrorCode.NOT_FOUND);
        }
        return entity;
    }

    /// 游标（keyset）分页：按 `排序字段 + id` 定位上一页末尾之后的数据。
    ///
    /// 与 `LIMIT/OFFSET` 相比，深页码时不会扫描并丢弃前面所有行；
    /// 排序字段需是非空、可比较的公共字段（如 `id`、`createdAt`），`id` 作为唯一性兜底。
    ///
    /// ```java
    /// CursorPage<User> first = userRepository.findPageAfter("createdAt", false, null, 20);
    /// CursorPage<User> next = userRepository.findPageAfter("createdAt", false, first.nextCursor(), 20);
    /// ```
    ///
    /// @param field     排序字段（实体公共字段名）
    /// @param ascending 是否升序
    /// @param cursor    上一页返回的游标，首次传 null
    /// @param size      每页条数，1~500
    /// @return 当前页与下一页游标
    public CursorPage<T> findPageAfter(String field, boolean ascending, String cursor, int size) {
        return findPageAfter(null, field, ascending, cursor, size);
    }

    /// ## 带动态条件的游标分页
    ///
    /// 在 [Conditions] 过滤后的结果集上按 `排序字段 + id` 定位，条件与
    /// [baseConditions] 合并（软删除仓储自动排除已删除行）：
    ///
    /// ```java
    /// CursorPage<Order> page = orderRepository.findPageAfter(
    ///         Conditions.empty().eq("status", "NEW").ge("createdAt", from),
    ///         "createdAt", false, cursor, 20);
    /// ```
    ///
    /// 条件字段经元模型校验，值全部参数化为 `?n`；游标只能沿同一组条件向前翻页，
    /// 中途改变条件需要从 `cursor = null` 重新开始。
    ///
    /// @param conditions 过滤条件，可为 null
    /// @param field      排序字段
    /// @param ascending  是否升序
    /// @param cursor     上一页游标，首次传 null
    /// @param size       每页条数，1~500
    public CursorPage<T> findPageAfter(Conditions conditions, String field, boolean ascending,
                                       String cursor, int size) {
        SingularAttribute<?, ?> sortAttribute = resolveAttribute(field);
        Class<?> valueType = sortAttribute.getJavaType();
        int limit = Math.clamp(size, 1, MAX_PAGE_SIZE);
        String direction = ascending ? "asc" : "desc";
        String comparator = ascending ? ">" : "<";

        Conditions.RenderedQuery where = merged(conditions).render(this::validateField);
        List<Object> params = new ArrayList<>(Arrays.asList(where.params()));
        StringBuilder query = new StringBuilder();
        if (!where.jpql().isBlank()) {
            query.append('(').append(where.jpql()).append(')');
        }
        if (cursor != null && !cursor.isBlank()) {
            CursorCodec.Cursor decoded = CursorCodec.decode(cursor, valueType);
            if (!query.isEmpty()) {
                query.append(" and ");
            }
            int valueParam = params.size() + 1;
            int idParam = params.size() + 2;
            query.append('(').append(field).append(' ').append(comparator).append(" ?").append(valueParam)
                    .append(" or (").append(field).append(" = ?").append(valueParam)
                    .append(" and id ").append(comparator).append(" ?").append(idParam).append("))");
            params.add(decoded.value());
            params.add(decoded.id());
        }
        query.append(" order by ").append(field).append(' ').append(direction)
                .append(", id ").append(direction);

        List<T> rows = find(query.toString(), params.toArray()).page(Page.of(0, limit + 1)).list();
        boolean hasMore = rows.size() > limit;
        List<T> records = hasMore ? new ArrayList<>(rows.subList(0, limit)) : rows;
        if (!hasMore) {
            return CursorPage.of(records, null, false);
        }
        Object lastId = identifierOf(records.getLast());
        Object lastValue = readSortValue(field, valueType, lastId);
        return CursorPage.of(records, CursorCodec.encode(lastValue, lastId), true);
    }

    /// 游标分页的 [SafeSort] 重载，排序字段经元模型校验。
    ///
    /// 当前游标只编码单个排序列，因此要求 `sort` 至多一列；为空时默认按 `id` 升序。
    /// 多字段游标分页后续版本提供。
    public CursorPage<T> findPageAfter(SafeSort sort, String cursor, int size) {
        return findPageAfter(null, sort, cursor, size);
    }

    /// 条件 + [SafeSort] 的游标分页，仍只支持单列排序。
    public CursorPage<T> findPageAfter(Conditions conditions, SafeSort sort, String cursor, int size) {
        if (sort == null || sort.isEmpty()) {
            return findPageAfter(conditions, "id", true, cursor, size);
        }
        List<SafeSort.Column> columns = sort.columns();
        if (columns.size() > 1) {
            throw new BizException(CommonErrorCode.PARAM_ERROR, "游标分页暂只支持单字段排序");
        }
        SafeSort.Column column = columns.getFirst();
        return findPageAfter(conditions, column.field(),
                column.direction() == Sort.Direction.Ascending, cursor, size);
    }

    /// 把用户条件与 [baseConditions] 以 AND 合并。
    private Conditions merged(Conditions conditions) {
        Conditions merged = Conditions.empty().andAll(baseConditions());
        merged.andAll(conditions);
        return merged;
    }

    /// 解析仓储的实体类型，用于校验排序字段。
    @SuppressWarnings("unchecked")
    protected Class<T> entityClass() {
        Class<?> current = getClass();
        while (current != null && current != Object.class) {
            Type superType = current.getGenericSuperclass();
            if (superType instanceof ParameterizedType parameterized
                    && parameterized.getActualTypeArguments()[0] instanceof Class<?> clazz
                    && clazz != Object.class) {
                return (Class<T>) clazz;
            }
            current = current.getSuperclass();
        }
        throw new BizException(CommonErrorCode.PARAM_ERROR, "无法解析仓储的实体类型");
    }

    /// 校验字段为实体上的标量属性（关联属性会被拒绝），非法抛出 `40000`。
    protected final void validateField(String field) {
        resolveAttribute(field);
    }

    /// 通过 JPA 元模型校验排序/查询字段：必须是实体上的标量属性
    /// （Quarkus 会增强实体字节码，字段反射不可靠，因此以元模型为准）。
    protected SingularAttribute<?, ?> resolveAttribute(String field) {
        if (field == null || !field.matches("[A-Za-z][A-Za-z0-9_]*")) {
            throw new BizException(CommonErrorCode.PARAM_ERROR, "无效的字段: " + field);
        }
        EntityType<?> entityType = entityType();
        Attribute<?, ?> attribute;
        try {
            attribute = entityType.getAttribute(field);
        } catch (IllegalArgumentException e) {
            attribute = null;
        }
        if (!(attribute instanceof SingularAttribute<?, ?> singular) || singular.isAssociation()) {
            throw new BizException(CommonErrorCode.PARAM_ERROR, "不支持的字段: " + field);
        }
        return singular;
    }

    /// 仓储对应的 JPA 实体元模型。
    private EntityType<?> entityType() {
        return getEntityManager().getMetamodel().entity(entityClass());
    }

    /// 实体的 `@Version` 属性，没有返回 `null`。
    private SingularAttribute<?, ?> versionAttribute(EntityType<?> entityType) {
        for (Attribute<?, ?> attribute : entityType.getAttributes()) {
            if (attribute instanceof SingularAttribute<?, ?> singular && singular.isVersion()) {
                return singular;
            }
        }
        return null;
    }

    /// 读取最后一条记录的排序值，用于生成下一页游标。
    private Object readSortValue(String field, Class<?> valueType, Object id) {
        EntityType<?> entityType = getEntityManager().getMetamodel().entity(entityClass());
        return getEntityManager()
                .createQuery("select e." + field + " from " + entityType.getName() + " e where e.id = ?1", valueType)
                .setParameter(1, id)
                .getSingleResult();
    }

    private Object identifierOf(T entity) {
        return getEntityManager().getEntityManagerFactory().getPersistenceUnitUtil().getIdentifier(entity);
    }
}
