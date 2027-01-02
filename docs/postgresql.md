# PostgreSQL 扩展说明

模块 `mybatis-less-postgresql` 提供 `io.github.tianmaoyu.less.pg.PgMapper`，传递引入 `mybatis-less-core`。通用 CRUD、分页、批处理、自动填充与事务规则见根目录 [README](../README.md)，本文集中说明 PostgreSQL 特有语义与边界。

验证基线：Java 17、MyBatis 3.5.19、PostgreSQL JDBC `42.7.8`、PostgreSQL 17 真库集成测试。

## 1. 引入与 Mapper 接入

```xml
<dependency>
    <groupId>io.github.tianmaoyu</groupId>
    <artifactId>mybatis-less-postgresql</artifactId>
    <version>1.0.0</version>
</dependency>
```

```java
import io.github.tianmaoyu.less.pg.PgMapper;

public interface StockMapper extends PgMapper<Stock, Long> {}
```

- 沿用 MyBatis 的 `SqlSession` / Spring 事务管理，库本身不开启、不提交事务。
- Spring Boot 中继续用 `@MapperScan` 扫描具体业务 Mapper 接口；含 `@Jsonb` 文档列时，在创建会话前调用一次 `PgJson.DEFAULT.register(configuration, Stock.class)` 注册结果映射（Spring Boot 可在 `ConfigurationCustomizer` 中执行）。
- 仅使用普通 `LessMapper` 时不会生成任何 PG 专有语法；非 PG 方言调 PG 专有接口会在发送 SQL 前抛 `UnsupportedOperationException`。

## 2. 标识符引用规则（保留字与大小写）

`Model.identifier` 校验表名、列名与 schema 段必须是简单 SQL 标识符 `[A-Za-z_][A-Za-z0-9_]*`（拒绝引号、分号、空白、点号内嵌注释等任何可拼接 SQL 片段的字符）。

在 `PgMapper` 下，**按需双引号**规则对所有表名、列名、结果别名、`WHERE`/`ORDER BY`/锁子句、批量 `VALUES` 派生表类型转换、`@Jsonb` 文档根列与局部修改、原生数组表达式统一生效：

- 小写普通非保留字保持原样（如 `id`、`name`、`stock`），生成的 SQL 保持简洁。
- PostgreSQL 关键字（`user`、`order`、`values`、`row`、`time` 等 R/C/T 类保留字）自动加双引号。例如列 `@Column("user")` 渲染为 `"user"`，**不会**把未加引号的 `user` 误解析成数据库角色名 `current_user`。
- 含大写字母的列名（如 `@Column("displayName")`）自动渲染为 `"displayName"`；结果别名同样引用为精确大小写（如 `"user" AS owner`、`display_name` 驼峰字段别名 `"displayName"`），MyBatis 属性映射准确。
- `@Table(schema = "shop", value = "order")` 分段渲染为 `shop."order"`（schema 保留字也会分段引用，不会拼成 `"shop.order"`）。

> 只有直接使用无引号方言的普通 `LessMapper` 才需要自己避开保留字并坚持小写下划线命名。

## 3. 主键回填 `insertWithGeneratedKey(row)`

PG 普通 `insert` / `insertBatch` 不会修改入参实体的主键。单行自增主键回填有两种等价方式：

```java
// 方式一：直接回填到入参 row 的 @Id 字段
int count = stockMapper.insertWithGeneratedKey(row); // 返回 1，row.id 已写入数据库生成值

// 方式二：返回完整写入实体（含数据库默认值、审计列和 RETURNING 计算结果）
Stock saved = stockMapper.insertInto().values(row).returning().get(0);
```

`insertWithGeneratedKey(row)` 语义与 `MySqlMapper` 对齐：

- 要求主键标注 `@Id(generated = true)`（`@Id` 默认 `generated = false`，必须显式开启），主键属性当前值为 `null`。
- 底层执行 `INSERT ... RETURNING <全列投影>`，只把主键值写回入参 `row`，不改动 `row` 的其他字段；返回数据库插入行数。
- 支持 `Long/Integer/Short/Byte`（及其基本类型）主键与自定义主键属性名/列名；不支持返回非整数类型自增值。
- 事务由调用方管理；在事务内调用失败可整体回滚序列推进之外的业务变更。

## 4. `IN` 条件与自动 `= ANY` 大集合优化

- 空集合 `in(...)` 生成常量假条件 `1 = 0`；`notIn` 空集合直接抛 `IllegalArgumentException`（避免误匹配全表）。
- 普通 `IN (?, ?, ...)` 与数组 `= ANY(?)` 都拒绝 `null` 元素，统一在构建 SQL 阶段抛出 `NullPointerException`（消息 `"Null IN value"`），`findByIds` 同理。需要匹配 NULL 请显式用 `isNull()`。
- **大集合自动优化**：字段类型属于 `PgArrayTypeHandler` 支持的基础类型（String、Boolean、整数、浮点、BigDecimal/BigInteger、UUID、日期时间类型）、未标注 `@Jsonb` 且集合大小 **≥ 64** 时，`in` 自动切换为 `"col" = ANY(?)`，整个集合只绑定一个 JDBC 数组参数，避免长占位符列表和超过 32767 参数的驱动上限。小于 64 保持普通 `IN`。

### SQL 预览的可读输出

`preview()` 不执行 SQL、不触发 `SqlObserver`：

- `preview().sql()`：JDBC `?` 占位符 SQL。
- `preview().parameters()`：按 `?` 顺序排列的原始参数（数组参数保留原数组对象类型）。
- `preview().displayParameters()`：把 Java 数组展开成 `List` 后的参数列表，方便查看大 IN / `unnest` 内容。
- `preview().debugSql()`：**仅用于日志与排查**的内联参数 SQL（字符串加单引号并转义，数组展开为 `{...}`），保留 PG 的 `??` JSONB 键存在操作符；请勿把该字符串交给 JDBC 执行。

## 5. UPSERT、RETURNING 与大批量写入

```java
List<Stock> rows = stockMapper.insertInto()
    .values(batch)
    .onConflict(Stock::getWarehouseId, Stock::getCode)
    .doUpdate(Stock::getName)
    .increment(Stock::getQty)
    .ifNewer(Stock::getRevision)
    .ifChanged()
    .where(Stock::getStatus).eq("ACTIVE")
    .returning();
```

- `onConflict(keys...)` 接唯一约束列；`doNothing()` 跳过冲突行；`doUpdate(fields...)` 只覆盖指定业务列（主键、只读列和受保护填充列不可改）。
- `where(field).eq(value)` / `eqExcluded()` 等条件作用于冲突分支的 `WHERE`，引用库内行用带引号/表前缀的列名，引用输入行用 `EXCLUDED.col`。
- 大批量更新默认 `UPDATE ... FROM (VALUES ...)`（PG 方言会对全 NULL 单元格生成类型化 `NULL::<table>.<col>`，保留字列名已加引号）；可链式加 `.unnest()` 把每列绑定为一个 JDBC 数组。
- `unnest()` 限制：不能依赖逐行 `DEFAULT`（输入为 null 的 `defaultIfNull` 列会在写前抛错，请改用默认 VALUES）；元素类型限基础标量类型（String、Boolean、整数、浮点、BigDecimal/BigInteger、UUID、日期时间）以及 `@Jsonb` 标注的整列对象（编码为 `jsonb[]`）；其他自定义标量类型请使用默认 VALUES。`PgInsert` 上的 `.unnest()` 插入同样遵循该 DEFAULT 限制。
- `update(...).returning()` / `returning(field)` / `returningOne()` 与 `delete().returning()` 走 PG `RETURNING`，主键唯一性由调用方约束或顶层主键等值条件保证。

## 6. 行锁：`FOR UPDATE` 与 `FOR NO KEY UPDATE`

```java
// 只读占位/外键关联保护，不阻塞其他事务的外键引用检查（FOR KEY SHARE）
List<Task> rows = taskMapper.select()
    .where(Task::getStatus).eq("WAIT")
    .orderBy(Task::getId).asc().limit(10)
    .forNoKeyUpdate().skipLocked().list();
```

- `forUpdate()` 生成 `FOR UPDATE`；`forNoKeyUpdate()` 生成 `FOR NO KEY UPDATE`（PG 专有，普通 `LessMapper` 或 `MySqlMapper` 调用 `forNoKeyUpdate()` 会抛 `UnsupportedOperationException`）。二者互斥，混用抛 `IllegalStateException`。
- `skipLocked()` 跳过已被其他事务锁定的行；`nowait()` 冲突立即报错（SQLSTATE `55P03`），必须在加锁后二选一调用。
- 锁定读不能与 `distinct`/`distinctOn`、非零 `offset` 混用；锁定读的 `.one()` 要求主键等值条件。
- 所有锁定读都走内部 `lessLockedRows`（`useCache = false, flushCache = TRUE`），绕过 MyBatis 一级/二级缓存；业务写入需自行在事务中及时提交或回滚释放锁。

## 7. JSONB 查询、GIN 索引与局部修改

### 7.1 编解码器：Jackson 2 与 Jackson 3（Spring Boot 4）

- `PgJson.DEFAULT` 使用 Jackson 2（`com.fasterxml.jackson.databind.ObjectMapper`，忽略未知属性）。`jackson-databind` 在模块 POM 中为 `<optional>true</optional>`，应用需自行引入。
- **Spring Boot 4 / Jackson 3（`tools.jackson`）**：使用 `Jackson3Codec` 适配器，传入 Jackson 3 `ObjectMapper`：

```java
import tools.jackson.databind.DeserializationFeature;
import tools.jackson.databind.json.JsonMapper;

JsonCodec codec = new Jackson3Codec(JsonMapper.builder()
        .disable(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES)
        .build());
PgJson pgJson = new PgJson(codec);
```

在公共配置中共享同一个 `PgJson` 实例，Mapper 固定返回它，并在启动时用同一实例注册 TypeHandler：

```java
public final class StockConfig {
    public static final PgJson PG_JSON = new PgJson(new Jackson3Codec(
            JsonMapper.builder().disable(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES).build()));
}

public interface StockMapper extends PgMapper<Stock, Long> {
    @Override default PgJson columnDialect() { return StockConfig.PG_JSON; }
}
// MyBatis 启动配置阶段：StockConfig.PG_JSON.register(configuration, Stock.class);
```

`pgJson.register(...)` 要求文档类型为独立具体类（非 `Object`/`Map`/接口/数组/`java.*`），内部字段可使用 `List<E>` 或 record/JavaBean。

### 7.2 GIN 友好的键存在与文档包含

传统 `exists()` 生成 `(doc #> ARRAY[...]) IS NOT NULL`，PostgreSQL 规划器很难把它用于 GIN 索引扫描。新增两个原生操作符谓词：

```java
import static io.github.tianmaoyu.less.pg.PgJson.json;

var doc = json(Stock::getAttrs);

// 1) 原生 ? 键存在（驱动 SQL 里自动写为 ?? 供 pgjdbc 转义）：根文档可命中 GIN 索引
mapper.select().where(doc.hasKey("vip")).list();              // 显式 JSON 属性名
mapper.select().where(doc.hasKey(Attrs::getQuality)).list();   // 用 getter 解析 Jackson 属性名

// Filter 形式同样支持：
mapper.select().jsonb(Stock::getAttrs, f -> f.hasKey("vip")).list();

// 2) 原生 @> 文档包含：根文档可命中默认 GIN 或 jsonb_path_ops GIN 索引
// Attrs 为带 getter/setter 的文档类，这里构造只含 color 的部分片段（建议类上标 @JsonInclude(NON_NULL)）
Attrs partial = new Attrs();
partial.setColor("blue");
List<Stock> blue = mapper.select().where(doc.containsDocument(partial)).list();
// 或：mapper.select().jsonb(Stock::getAttrs, f -> f.containsDocument(partial)).list();
```

- 嵌套子路径也支持 `hasKey` / `containsDocument`（对子路径表达式求值），但**只有根文档表达式**（`doc` 本身，不带 `#>` 前缀）才能直接走整列 GIN 索引。
- `containsDocument` 的 fragment 会被编解码器序列化：建议对文档类开启 `@JsonInclude(JsonInclude.Include.NON_NULL)`（或填入所有期望匹配的字段），避免未赋值字段以 `null` 进入片段导致 `@>` 严格比较不相等。

**索引 DDL 模板：**

```sql
-- 默认 GIN（支持 ? 键存在与 @> 包含）
CREATE INDEX stock_attrs_gin ON stock USING GIN (attrs);

-- 或更小更快的 jsonb_path_ops（支持 @>，不支持 ? 键存在；与 hasKey 同表请用上面的默认 GIN）
CREATE INDEX stock_attrs_pathops_gin ON stock USING GIN (attrs jsonb_path_ops);

-- 标量路径比较索引：where(doc.get(Attrs::weight).gt(1.5)) 生成 CAST((attrs #>> ARRAY[...]::text[]) AS numeric)
-- 对应表达式索引（PostgreSQL 会对等价 #>> 路径表达式做匹配，建议按实际 preview SQL 核对）：
CREATE INDEX stock_attrs_weight_num_idx
    ON stock ((CAST((attrs #>> '{weight}') AS numeric)));

-- 文本路径精确匹配索引（read 对 text 直接生成 (attrs #>> ARRAY[...]::text[])）：
CREATE INDEX stock_attrs_color_idx ON stock ((attrs #>> '{color}'));
```

> pgjdbc 会将 SQL 中的 `??` 还原为字面量 JSONB `?` 操作符，因此 Mapper 发出的 SQL 和 `preview().sql()` 里看到 `??` 是预期行为（JDBC 执行时就是单个 `?`）。

### 7.3 局部修改与数值增量边界

`update().patch(doc.xxx(...))` 与 `update().jsonb(field, editor -> ...)` 共享同一套路径守卫：

- 同一文档内路径不能重叠或父子交叉；父对象类型、数组下标越界、数组非空、值类型不符等守卫在 UPDATE 的 `WHERE` 中检查，不满足时**整行跳过返回 0**，连审计填充列也不变。
- **整数增量不四舍五入**：对 `Integer`、`Long`、`BigInteger` 路径做 `increment`/`decrement` 时，额外要求库内数值文本匹配整数格式（`^-?[0-9]+$`）。如果库内值是 `3.5` 这类小数，该行会被守卫跳过（返回 0，库内值保持 `3.5`），**不会**发生旧版 `CAST(3.5 AS integer)` 四舍五入成 `4` 再相加的静默偏差。需要处理小数请使用 `BigDecimal`/`Float`/`Double` 类型路径。
- `merge` 要求目标为 JSON object；`ifChanged()` 会把修改表达式同时用于差异比较，内部 `CASE WHEN` 与文本正则守卫保证不会对非数字文本执行数值转换。

## 8. 原生数组

`PgArrays.register(configuration, String[].class, Long[].class)` 按具体数组类注册。支持一维引用类型数组：`String`、`Long`、`Integer`、`Short`、`Boolean`、`UUID`、`BigDecimal`、`Float`、`Double`（不支持基本类型 `int[]` 与多维数组）。仅支持默认下界为 1 的数组做局部修改；越界、NULL 数组或找不到元素时局部修改跳过整行。数组列名是保留字（如 `"array"`）时同样会自动加双引号。

## 9. JPMS 说明

`Model` 通过 `Field.setAccessible`（`trySetAccessible`）读写实体字段。类路径（classpath）应用无需额外配置；如果应用使用 JPMS 模块路径（module path），实体包需要向核心模块开放反射访问。当前 jar 未声明 `module-info`，自动模块名为：

- `mybatis-less-core` → `mybatis.less.core`
- `mybatis-less-postgresql` → `mybatis.less.postgresql`
- `mybatis-less-mysql` → `mybatis.less.mysql`

在业务模块的 `module-info.java` 中：

```java
module com.example.app {
    requires mybatis.less.core;
    requires mybatis.less.postgresql;
    requires mybatis; // org.apache.ibatis 自动模块名以 jar --describe-module 实际输出为准

    opens com.example.entity to mybatis.less.core, mybatis.less.postgresql;
}
```

同时 MyBatis 自身的反射也需访问实体，可将 `mybatis`（或实际 MyBatis 模块名）一并加入 `opens ... to` 列表。不用 JPMS 的 Spring Boot / 普通 Maven 应用不受影响。

## 10. SQL 观测插件 `SqlObserver`

`mybatis-less-core` 提供可选 JDBC 计时拦截器 `io.github.tianmaoyu.less.plugin.SqlObserver`：

```java
configuration.addInterceptor(new SqlObserver(m -> {
    metrics.record(m.method(), m.statementId(), m.nanos(), m.rows(), m.success(), m.parameters());
}));
```

- 只统计方法类型（`query`/`update`）、参数个数、耗时纳秒、影响/返回行数与成功标志，**不记录 SQL 文本、参数值或返回内容**。
- `statementId()` 返回 MyBatis MappedStatement 完整 ID（例如 `com.example.StockMapper.lessRows`），慢 SQL 可直接定位到 Mapper 接口与方法；若运行环境不允许读取内部字段则为 `null`（可用 5 参数兼容构造器自行构造 `Measurement`）。
- 拦截器自身抛出的运行时异常会被隔离吞掉，绝不会把一次成功写入变成失败；`preview()` 不触发观测回调。

## 11. 真库验证

仓库内置基于真实数据库的集成测试（容器或本地实例均可）：

```bash
# PostgreSQL 17
LESS_JDBC_URL='jdbc:postgresql://127.0.0.1:5432/less_test' \
LESS_USER=less LESS_PASSWORD=local_test \
mvn -B -ntp -pl mybatis-less-core,mybatis-less-postgresql -am verify

# 无数据库时仅跑预览/校验测试（真库用例自动跳过）
mvn -B -ntp verify
```
