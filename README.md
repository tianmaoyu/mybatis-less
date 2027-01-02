# MyBatis-Less

Java 17 · MyBatis 3.5.19 · 单表操作 · 1.0.0

[1.0 升级说明与新增 API](docs/upgrade-1.0.md) · [PostgreSQL 详细说明](docs/postgresql.md) · [MySQL 详细说明](docs/mysql.md) · [公开声明基线](docs/api-1.0.txt) · [Apache-2.0 License](LICENSE)

只给常用单表操作提供 Lambda 写法。项目原有的 XML、注解 SQL、连接池和事务继续由 MyBatis 与应用管理。运行时只直接依赖 MyBatis。没有通用 Service、字符串 SQL 入口、联表构造器、强制加载的拦截器或额外的连接管理。

[核心模块](mybatis-less-core) · [PostgreSQL 扩展](mybatis-less-postgresql) · [MySQL 扩展](mybatis-less-mysql) · [SQL 风格用例](mybatis-less-core/src/test/java/io/github/tianmaoyu/less/SqlStyleCases.java) · [库存示例与断言](mybatis-less-core/src/test/java/io/github/tianmaoyu/less/StockCases.java) · [MyBatis 集成测试](mybatis-less-core/src/test/java/io/github/tianmaoyu/less/MapperTest.java)

## 安装

在仓库根目录运行 `mvn clean install` 安装全部模块。只需要通用单表功能时，可单独运行 `mvn -f mybatis-less-core/pom.xml clean install`。

| 模块 | 用途 |
|---|---|
| `mybatis-less-core` | PostgreSQL 和 MySQL 通用的单表操作、分页、批处理和自动填充 |
| `mybatis-less-postgresql` | PostgreSQL 专用的 JSONB、写入回传、冲突处理、行锁策略和批量更新，依赖核心模块 |
| `mybatis-less-mysql` | MySQL 专用的反引号标识符、`ON DUPLICATE KEY UPDATE` 和自增主键回填，依赖核心模块 |

引入核心模块的 Maven 坐标如下（`1.0.0` 尚未上传 Maven Central，Central 发布需维护者 GPG 与 Portal 凭据；当前请先克隆仓库执行 `mvn clean install` 安装到本地或私服）。

```xml
<dependency>
    <groupId>io.github.tianmaoyu</groupId>
    <artifactId>mybatis-less-core</artifactId>
    <version>1.0.0</version>
</dependency>
```

保留已有 JDBC 驱动和 MyBatis 配置。Spring Boot 项目继续扫描具体的业务 Mapper。将公共泛型接口放在扫描范围外，或仅扫描标记了 `@Mapper` 的具体接口。

## 先看一张库存表

```java
import io.github.tianmaoyu.less.*;
import java.time.LocalDateTime;

@Table("stock")
public class Stock {
    public Long id;
    public Long warehouseId;
    @Column("material_code") public String code;
    public Integer availableQty;
    public Long createId;
    public String createName;
    public Long updateId;
    public LocalDateTime updateTime;

    public Long getId() { return id; }
    public Long getWarehouseId() { return warehouseId; }
    public String getCode() { return code; }
    public Integer getAvailableQty() { return availableQty; }
}
```

默认使用小写下划线列名。主键默认为 `id`，其他字段可用 `@Id` 指定。只支持一个主键。支持父类字段，跳过 static、transient、合成字段及 `@Ignore`。表、schema 和列名支持简单标识符 `[A-Za-z_][A-Za-z0-9_]*`（拒绝引号、分号等拼接字符）：`PgMapper` 对保留字（如 `user`、`order`）和含大写的标识符自动按需加双引号（`schema.table` 分段引用），`MySqlMapper` 全部加反引号；只有不带引号的普通 `LessMapper` 才需要自己避开数据库保留字。建议采用有无参构造器的 JavaBean，getter 可以由 Lombok 生成。若使用 JPMS `module-info.java`（非 classpath），需 `opens 实体包 to mybatis.less.core, mybatis;`，详见 [docs/postgresql.md](docs/postgresql.md) 的 JPMS 说明章节。

```java
public interface StockMapper extends LessMapper<Stock, Long> {
    // 已有 XML 方法保持不变
    long countForReport();
}
```

```java
Optional<Stock> stock = mapper.findById(101L);
Page<Stock> page = mapper.select()
    .where(Stock::getWarehouseId).eq(warehouseId)
    .and(Stock::getCode).eqIfPresent(materialCode)
    .and(Stock::getAvailableQty).gt(0)
    .orderBy(Stock::getAvailableQty).desc()
    .page(1, 20);

List<Stock> rows = mapper.select(Stock::getId, Stock::getCode)
    .where(Stock::getWarehouseId).eq(warehouseId)
    .and(g -> g.where(Stock::getCode).like("M-%")
                    .or(Stock::getCode).eq("A-01"))
    .list();
```

`one()` 至多读两行，返回 Optional，多行报错。`list()` 查全部匹配行，`exists()` 判断存在，`count()` 返回 long。`page` 先查总数，再按需取记录，`slice` 多取一行判断 hasNext，无需总数。页号从 1 开始，分页自动补主键排序。并发写入时如需总数和数据共用一个快照，应选择合适的事务隔离级别。投影只填充已选字段，避免整行写回部分查询的对象。

## 用 SQL 关键字组织查询

```java
List<String> codes = mapper.select(Stock::getCode).distinct()
    .where(Stock::getWarehouseId).eq(warehouseId)
    .optional(q -> q.and(Stock::getAvailableQty).ge(minQty)
                    .and(Stock::getCode).like(pattern))
    .orderBy(Stock::getCode).asc()
    .limit(50).offset(0).values();

BigDecimal total = mapper.select()
    .where(Stock::getWarehouseId).eq(warehouseId)
    .sum(Stock::getAvailableQty);

CursorPage<Stock, Long> first = mapper.select().cursor(null, 100);
if (first.hasNext()) {
    var next = mapper.select().cursor(first.nextCursor(), 100);
}
```

- `optional` 只开放给查询，在组内跳过 null 和空白字符串，保留 0 和 false。仓库、货主等必填条件放在组外。`in` 传入空集合匹配零行，`notIn` 拒绝空集合。
- `first()` 取第一条，`one()` 会检查是否存在多条，不接受 `limit(1)`。单列 `value()` 返回 Optional，无行和 SQL NULL 均为空。`values()` 返回字段列表并保留 NULL 位置。投影建议使用包装类型。
- `sum`、`avg` 返回 BigDecimal，`min`、`max` 返回对应字段类型。空集聚合结果可为 null。`count`、`exists` 和聚合针对整个筛选结果，不受排序或手动 limit/offset 影响。
- `cursor` 仅支持按主键升序，首屏传 null，下一页传上一页的主键。游标查询必须选中主键，不能混用 distinct、limit、offset。需要手动 offset 时同时指定 limit。
- 在同一事务内使用 `mapper.select().where(Stock::getId).eq(id).forUpdate().one()` 锁定记录。锁定读禁止与 DISTINCT、分页、游标、非零 OFFSET、统计或聚合组合。锁一行可用主键等值条件加 `one()`，非唯一条件请用 `first()`。
- `SqlPreview preview = mapper.select().where(Stock::getId).eq(id).preview()` 只构建 SQL。用 `preview.sql()` 查看问号占位符，`preview.parameters()` 按实际绑定顺序返回原值，避免把敏感参数写到日志。单条更新和删除同样可预览，插入和批量更新返回每个分块的预览列表。写入预览会调用填充函数，执行时会重新取值。

## 公共字段只配置一次

在项目的公共 Mapper 启用一次 `FillRules.audit`，业务 Mapper 继承它即可。`CurrentUser` 代表项目自己的登录上下文，两个方法分别返回当前用户 ID 和姓名。基础库不绑定特定登录框架。未配置的 `LessMapper` 保持原有行为。

| 数据库列 | Java 属性 | 新增 | 修改 |
|---|---|---|---|
| `create_id` | `createId` | 当前用户 ID | 保留原值 |
| `create_name` | `createName` | 当前用户姓名 | 保留原值 |
| `update_id` | `updateId` | 省略，使用数据库默认值 | 当前用户 ID |
| `update_time` | `updateTime` | 省略，使用数据库默认值 | 当前应用时间 |

新增时即使实体携带了其他人的创建信息，也以登录上下文为准。更新时显式修改这四列会被拒绝。若更新列没有数据库默认值，建议允许为 NULL。批量写入和 PostgreSQL 冲突更新同样遵循对应规则。一次操作中的所有分块共用同一个更新时间。

```java
public interface AppMapper<T> extends LessMapper<T, Long> {
    FillRules RULES = FillRules.audit(CurrentUser::id, CurrentUser::name);

    @Override
    default FillRules fillRules() { return RULES; }
}

public interface StockMapper extends AppMapper<Stock> {
    long countForReport();
}
```

| 策略 | 新增 | 修改 |
|---|---|---|
| `onInsert` | 强制使用上下文值 | 受保护，显式赋值会报错 |
| `defaultOnInsert` | 仅在实体值为 null 时补值 | 允许业务修改 |
| `onWrite` | 强制填充 | 自动填充，禁止手工覆盖 |
| `onUpdate` | 省略此列 | 自动填充，禁止手工覆盖 |
| `@Column(defaultIfNull = true)` | 经过填充后仍为 null 时使用 SQL DEFAULT | 按指定值修改 |
| `@Column(readOnly = true)` | 不写入 | 不写入，适合数据库生成列 |
| `@Id(generated = true)` | 主键留空，由数据库生成 | 按主键定位，禁止修改主键 |

- 规则按**实际数据库列名**匹配实体映射，不查询数据字典。没有对应映射的规则会跳过。数据库没有的字段勿在实体或父类声明为持久化字段。规则配置错误也可能因列名拼错而被跳过，请覆盖关键表的测试。
- 每个写操作、每个命中且需要的字段只取一次值，整批分块共用。使用方法引用延迟获取请求身份，不要在静态初始化时缓存用户。值缺失、类型不符、重复配置、给主键或只读列设置规则都会报错。
- 填充只影响写入 SQL，不修改传入的对象，不回填数据库生成主键。原生 XML 与注解 SQL 不经过自动填充。多个表有同名列且语义不同时，分开配置规则。
- 默认更新时间取 `LocalDateTime.now()`。若项目统一使用 UTC 或其他时间类型，可以配置 `FillRules.builder().audit(CurrentUser::id, CurrentUser::name, Instant::now).build()`，对应属性也应使用 Instant。用户 ID 类型应与两个 ID 字段一致。

## 更新、批处理和删除

```java
if (qty <= 0) throw new IllegalArgumentException("扣减量必须大于零");
int changed = mapper.update()
    .set(Stock::getAvailableQty).minus(qty)
    .where(Stock::getId).eq(stockId)
    .and(Stock::getWarehouseId).eq(warehouseId)
    .and(Stock::getAvailableQty).ge(qty)
    .execute();

mapper.insert(row);
mapper.insert(rowsToCreate);
mapper.insertInto(Stock::getId, Stock::getWarehouseId, Stock::getCode, Stock::getAvailableQty)
    .values(moreRows)
    .execute();
mapper.update(rowsToChange)
    .set(Stock::getAvailableQty)
    .execute();

mapper.delete()
    .where(Stock::getWarehouseId).eq(warehouseId)
    .and(Stock::getId).in(ids)
    .execute();
```

主键和版本都用普通条件。需要保留主键约束时，把 OR 放进分组，例如 `where(Stock::getId).eq(id).and(g -> g.where(Stock::getCode).eq("A").or(Stock::getCode).eq("B"))`。顶层 OR 会按 SQL 优先级扩大匹配范围。未完成比较的条件会在执行前报错。

`eqIfPresent` 只跳过 null。`eq(null)` 被拒绝，请用 `isNull()`。空 IN 恒假。更新和删除必须有条件，空 SET 被拒绝。使用 `setNull` 显式清空一列，或用 `set`、`increment`、`decrement` 修改指定列。

主键快捷方法 `findByIds`、`deleteById`、`deleteByIds` 和 `updateBatchById` 只按主键定位，不自动追加仓库或租户条件。权限隔离请由应用保证。每个构建器限本次调用使用，不跨线程共享。

批量新增使用多行 VALUES，批量更新使用 CASE（PgMapper 使用 FROM VALUES），批量删除使用 IN。每次默认最多 500 行，可覆盖 `batchSize()`，并按单条语句 30000 个绑定参数的库内预算缩小分块。`findByIds` 和普通 IN 查询不分块。批量更新只写明示列及自动更新列，所选列的 null 也会写入。批量写返回驱动报告的影响行数之和。使用 SIMPLE 或 REUSE 执行器。**跨分块原子性需要调用方开启事务**，例如 Spring 的 `@Transactional`。

选择插入列时，手工主键须选中，数据库自增主键须标注 `@Id(generated = true)` 并留空。公共填充列会自动加入。单行更新支持 `set(Stock::getAvailableQty).plus(2)` 和相同类型列之间的 `set(Stock::getFrozenQty).to(Stock::getAvailableQty)`。

默认批量更新按 ID 匹配。对**数据库已有非空唯一约束**的业务组合键，可显式改用下列写法。框架会检查输入的重复值和空键，不会读取数据库索引。非唯一键可能一次更新多行，不能依赖事后行数检查替代唯一约束。

```java
mapper.update(stocks)
    .set(Stock::getAvailableQty)
    .matchBy(Stock::getWarehouseId, Stock::getCode)
    .executeOrThrow();
```

## 按出库明细批量预占库存

适用模型在前面 Stock 示例基础上增加非空整数字段 `frozenQty` 和 `revision` 及其 getter。版本比较只负责筛选。需要乐观锁时，显式递增版本，两步在同一条 SQL 中完成。Integer 用 `1`，Long 用 `1L`。

```java
int affected = mapper.update()
    .set(Stock::getAvailableQty, newQty)
    .increment(Stock::getRevision, 1)
    .where(Stock::getId).eq(id)
    .and(Stock::getRevision).eq(expectedRevision)
    .execute();
```

影响 0 行时，记录可能不存在或版本已变化。批量预占时，每条明细都带目标库存主键、预占数量和读取时的版本号。

```java
record Detail(Long stockId, Integer qty, Integer revision) {}

// 在应用服务的事务内调用，异常交由事务管理器回滚。
@Transactional
public long reserve(Long warehouseId, List<Detail> details) {
    return mapper.updateFrom(details)
        .set(Stock::getAvailableQty).minus(Detail::qty)
        .set(Stock::getFrozenQty).plus(Detail::qty)
        .on(Stock::getId, Detail::stockId)
        .increment(Stock::getRevision, 1)
        .where(Stock::getRevision).eq(Detail::revision)
        .and(Stock::getWarehouseId).eq(warehouseId)
        .and(Stock::getAvailableQty).ge(Detail::qty)
        .executeOrThrow();
}
```

`updateFrom` 只使用内存明细。多次 `on` 表示复合唯一键。单独的 `minus` 不检查余额，示例中的逐行 `ge(Detail::qty)` 是必须满足的下限条件，与其他筛选条件取 AND。也可用 `decrementIfEnough` 同时表达扣减和余额检查。

库存 10 件、已冻结 0 件、版本 3，预占 4 件后变为 6、4、4。再次提交版本 3 的明细会被过滤。库存不足、版本不匹配、仓库不符或主键不存在时，整行都不修改，包括审计字段。每块生成一条单表 UPDATE，按匹配键取各行参数，条件和更新一起执行，不需要先查库存。

- `execute()` 允许部分命中，返回各块驱动报告的行数之和。
- `executeOrThrow()` 逐块核对驱动报告的行数与输入数，第一块不符即抛出 `BatchCountMismatchException`。异常中的 `expected()` 和 `actual()` 仅针对出错块。它不负责开启或回滚事务。**不要在事务内吞掉异常**，否则先前的写入可能提交。普通赋值在不同驱动下可能有未变化行的计数差异，严格场景建议配合版本递增使用。
- 固定增量在每块 SQL 中只绑定一次。增减量须为正整数或正 BigDecimal，且与实体字段类型一致。普通 `decrement` 不校验余额，`decrementIfEnough` 额外要求余额充足。算术目标列为 NULL 时跳过该行。小数应与数据库列的精度和小数位匹配。
- 先校验整批 ID、来源值和列权限，再分块写入。ID 不能为空或重复，按 Java 相等性判断，请使用与库内唯一规则一致的规范化主键。提取方法应当无副作用。每次执行按输入规模暂存键和值，超大批次建议由应用按事务边界分段。
- `set(Stock::getNote, DetailWithNote::note)` 可以从包含备注的明细中直接赋值，包括 null。目标列不可重复，不能修改主键、受保护的填充列或只读列。公共字段继续按整个调用取一次值。
- 旧实体写法继续支持，还可以追加范围条件和版本校验。所有附加条件整体加括号并与主键列表、余额和逐行条件取 AND。仓库等必要条件用 `eq`，不要用会跳过空值的 `eqIfPresent`。混合 OR 条件请用 `and(g -> ...)`（或兼容别名 `andGroup`）明确分组范围。

```java
mapper.updateBatchById(stocks)
    .columns(Stock::getAvailableQty)
    .increment(Stock::getRevision, 1)
    .where(Stock::getRevision).eq(Stock::getRevision)
    .and(Stock::getWarehouseId).eq(warehouseId)
    .executeOrThrow();
```

[批量预占测试](mybatis-less-core/src/test/java/io/github/tianmaoyu/less/ReservationCases.java) 包括跨仓过滤、版本过期、数量不足、多块回滚、审计字段和空输入。

### 同一批次，每条明细的筛选条件不同

`where` 和 `and` 既能接收固定值，也能用 DTO 方法引用读取对应行的比较值。两种方式都支持 `eq`、`ne`、`gt`、`ge`、`lt`、`le`、`between`，适用于通用 CASE 和 PostgreSQL 的 VALUES、UNNEST。

```java
record Line(Long stockId, String code, Integer minQty, Integer maxQty, Integer qty) {}

long changed = mapper.updateFrom(lines)
    .on(Stock::getId, Line::stockId)
    .decrementIfEnough(Stock::getAvailableQty, Line::qty)
    .where(Stock::getWarehouseId).eq(warehouseId)
    .and(Stock::getCode).eq(Line::code)
    .and(Stock::getAvailableQty).between(Line::minQty, Line::maxQty)
    .execute();
```

同一仓库内，只有物料编码相符、扣减前的可用量落在该明细的闭区间内且足够扣减时才会更新。例如两条库存都是 10，第一条要求 5 到 10，第二条要求 12 到 20，只有第一条符合范围。使用 PgMapper 时可在 `execute()` 前加 `unnest()`。

- 逐行条件始终与匹配键、公共条件组取 AND。公共条件之间可以使用 `or`。例如 `where(...).eq(1).or(...).eq(2).and(Stock::getCode).eq(Line::code)` 中，两条公共分支都要符合该行的编码。逐行方法引用仅用于顶层 `where`、`and`。
- `between` 包含上下界。混合固定下界和动态上界时可拆成 `ge(0)` 和 `le(Line::maxQty)`。任一逐行比较值为 null 时，第一块 SQL 发出前就会报错。数据库中的 NULL 不匹配普通比较，需要判断空值时使用 `isNull()` 或 `isNotNull()`。
- 允许筛选本次要写入的列，比较使用修改前的值。传入逐行条件不会增加 SET 列。需要整批成功时在事务内用 `executeOrThrow()`。

## PostgreSQL 专用扩展

在根目录运行 `mvn -pl mybatis-less-postgresql -am clean install`。项目引入同版本的 `io.github.tianmaoyu:mybatis-less-postgresql`，它会传递引入 core。仅在 PostgreSQL 数据源中使用 `io.github.tianmaoyu.less.pg.PgMapper`。以下示例假定物料编码有唯一约束，主键为数据库自增。

```java
public interface MaterialMapper extends PgMapper<Material, Long> {}

List<Material> saved = materialMapper.insertInto()
    .values(materials)
    .onConflict(Material::getCode)
    .doUpdate(Material::getQty)
    .returning();
```

也支持直接 `insertInto().values(row).returning()` 或 `onConflict(...).doNothing()`。需要行数时以 `execute()` 结束。更新冲突行时保留创建字段，应用更新填充策略。`returning()` 返回数据库实际写入的行，跳过的记录不在结果中，请按业务键关联。提交前先确保输入的冲突键不重复。

单行自增主键直接回填到入参实体用 `int count = mapper.insertWithGeneratedKey(row)`：要求 `@Id(generated = true)` 且 `row.id` 为 null，底层走 `INSERT ... RETURNING` 只回写主键值，支持自定义 `@Id` 属性名/列名（与 MySQL 同名接口语义对齐）。普通 `insert` / `insertBatch` 不回填实体主键。

`in` 条件自动优化：元素类型受支持（非 `@Jsonb` 基础标量类型）且集合大小 **≥ 64** 时自动渲染为 `col = ANY(?)`，整个集合只绑定一个数组参数；小集合仍是 `IN (?, ...)`。所有 `in`/`findByIds` 均拒绝 null 元素并统一抛出消息为 `Null IN value` 的 NPE，空 `in` 为 `1 = 0`，空 `notIn` 报错。数组参数的 SQL 预览可用 `preview().displayParameters()`（把 Java 数组展开成 List）或 `preview().debugSql()`（生成仅供日志阅读的内联参数 SQL，勿交回 JDBC 执行）。完整说明见 [docs/postgresql.md](docs/postgresql.md)。

### 批量 UPSERT 的覆盖、累加和条件

例如库存表上有唯一约束 `UNIQUE (warehouse_id, code)`。传入的 `qty` 是本次入库数量。新行直接插入，已有行只允许在库且未冻结的记录累加，同时用本次的名称覆盖旧名称。

```java
var saved = stockMapper.insertInto().values(rows)
    .onConflict(Stock::getWarehouseId, Stock::getCode)
    .doUpdate(Stock::getName)
    .increment(Stock::getQty)
    .where(Stock::getStatus).eq("ACTIVE")
    .and(Stock::getFrozen).eq(false)
    .ifChanged()
    .returning();
```

只累加时写 `doUpdate().increment(Stock::getQty)`。对应的冲突分支如下，省略审计列，目标表在 INSERT 时取别名 `_less_target`。

```sql
ON CONFLICT (warehouse_id, code) DO UPDATE
SET name = EXCLUDED.name,
    qty = _less_target.qty + EXCLUDED.qty
WHERE _less_target.qty IS NOT NULL
  AND _less_target.status = ?
  AND _less_target.frozen = ?
  AND (_less_target.name IS DISTINCT FROM EXCLUDED.name
       OR _less_target.qty IS DISTINCT FROM _less_target.qty + EXCLUDED.qty)
```

- `where` 和 `and` 对库中原值做判断，支持 `eq/ne/gt/ge/lt/le/isNull/isNotNull`，只约束冲突更新。新增行不经过这些条件。
- `increment` 接收非空数值，允许零和负值。库中该列为 NULL 时跳过整行更新。重放同一批增量可能重复计数，按业务需要做去重或版本检查。
- `ifChanged()` 比较实际赋值结果，包含 NULL 的变化。名称相同且增量为零时，跳过更新、审计填充及乐观锁加一。
- 单次 `doUpdate` 操作会在首块执行前检查非空冲突键组合是否重复。NULL、数据库默认值及特殊排序规则下的唯一性以数据库为准。分块操作需要整体回滚时请使用事务。

#### 选择一种版本规则

```java
// 乐观锁。每行携带读取时的版本，匹配才更新且版本加一。
long count = stockMapper.insertInto().values(rows)
    .onConflict(Stock::getWarehouseId, Stock::getCode)
    .doUpdate(Stock::getQty)
    .increment(Stock::getRevision, 1)
    .where(Stock::getRevision).eqExcluded()
    .ifChanged().execute();

// 接收外部系统的库存快照。只有更新的版本可以覆盖数量并写入来源版本。
var applied = stockMapper.insertInto().values(snapshots)
    .onConflict(Stock::getWarehouseId, Stock::getCode)
    .doUpdate(Stock::getQty).ifNewer(Stock::getRevision)
    .returning();
```

版本列必须参加 INSERT，传入非空 Integer 或 Long，不要重复放入 `doUpdate`。新行保留传入版本。冲突时，`eqExcluded()` 比较库中值与当前输入行同名列的值，只有显式调用 `increment(Stock::getRevision, 1)` 才会加一。与 `ifChanged()` 一起使用时，该固定增量不参与业务变化判断。`ifNewer` 要求传入版本严格大于库中版本，库中版本为 NULL 时两种比较都会跳过。对 `ifNewer` 来说，来源版本前进本身就算变化，即使加了 `ifChanged()` 也会写入新版本，防止稍后到达的旧快照覆盖数据。

### 修改和删除后直接取结果

以下用法需要具体的 Mapper 继承 `PgMapper<T, ID>`。普通 `LessMapper` 仍使用通用 SQL，遇到这些专有操作会在发送 SQL 之前抛出 `UnsupportedOperationException`。

```java
// qty 必须大于 0。扣减失败时返回 Optional.empty()。
var saved = stockMapper.update()
        .set(Stock::getAvailableQty).minus(qty)
        .where(Stock::getId).eq(id)
        .and(Stock::getAvailableQty).ge(qty)
        .returningOne();

var changed = stockMapper.update().set(Stock::getCode, newCode)
        .where(Stock::getId).eq(id).ifChanged().returning(Stock::getId);

var removed = stockMapper.delete()
        .where(Stock::getId).in(ids).returning();
```

- `returning()` 返回实际更新后的实体或删除前的实体。`returning(Stock::getId)` 只取一列，返回列表。多行结果无顺序保证。
- `returningOne()` 在发送 SQL 前要求顶层主键等值条件，拒绝可能扩大范围的顶层 OR。数据库应保证该键唯一。
- `ifChanged()` 使用 `IS DISTINCT FROM` 比较业务列与赋值表达式，支持 NULL、算术和 JSONB 局部修改。所有业务值相同时更新 0 行，数据库中的审计字段保持原样。返回 0 也可能是查询条件未命中。
- `updateFrom(details)` 和 `update(rows)` 在 PgMapper 上默认使用 `UPDATE … FROM (VALUES …)`，按内存明细生成参数。匹配键应有唯一约束，重复输入键会被拒绝。原有版本、余额、审计和事务规则继续适用。

### PostgreSQL 大批量更新

默认继续使用 `VALUES`。输入行多、每行参数多时，可在同一条链上加 `unnest()`，将每个匹配列和输入列各绑定为一个 JDBC 数组。以下示例中，500 条明细的主键、扣减量和预期版本合计用 3 个数组参数，`VALUES` 需要 1500 个参数。固定增量、范围条件和自动填充参数另外计算。

```java
record Line(Long id, Integer qty, Integer revision) {}

long affected = stockMapper.updateFrom(lines)
        .on(Stock::getId, Line::id)
        .decrementIfEnough(Stock::getAvailableQty, Line::qty)
        .increment(Stock::getRevision, 1)
        .unnest()
        .where(Stock::getRevision).eq(Line::revision)
        .and(Stock::getWarehouseId).eq(warehouseId)
        .executeOrThrow();
```

上例假定库存实体还有 `Integer revision` 和对应 getter。批量覆盖实体列可写成 `stockMapper.update(rows).set(Stock::getCode).unnest().execute()`。调用 `preview()` 可查看分块 SQL 和按 JDBC 顺序排列的参数，数组中的 null 保留原行位置。

- 仍按 `batchSize()` 分块，默认每块 500 行。复合键、重复键检查、库存下限、版本校验和自动填充与默认策略相同。多块写入需要外部事务，`executeOrThrow()` 异常要触发回滚。
- 支持 String、Boolean、常用数值类型、UUID、LocalDate、LocalTime、LocalDateTime、OffsetDateTime，以及 `@Jsonb` 标注的整列对象。数组绑定按实体字段类型选择，专有枚举或依赖自定义标量 TypeHandler 的字段请保留默认写法。JSONB 对象沿用当前 Mapper 的编解码器。
- `unnest()` 只用于 PostgreSQL 批量更新。普通 `LessMapper` 会在发送 SQL 前拒绝它。较少参数不保证所有批次都更快，请按实际数据量和列类型选择。

### 并发领取任务

一次执行即可领取并修改状态，返回本次成功领取的任务。

```java
var claimed = taskMapper.update().set(Task::getStatus, "RUNNING")
    .where(Task::getStatus).eq("WAIT")
    .orderBy(Task::getPriority).desc().orderBy(Task::getId).asc()
    .limit(10).skipLocked().returning();
```

如果还需要在应用中判断，以下写法可先锁定再处理。

```java
var tasks = taskMapper.select().where(Task::getStatus).eq("WAIT")
        .orderBy(Task::getPriority).desc().orderBy(Task::getId).asc()
        .limit(10).forUpdate().skipLocked().list();
```

在同一个事务里领取并更新任务状态，再提交释放行锁。`skipLocked()` 跳过其他事务已锁定的行，`nowait()` 在行锁冲突时立即报错（SQLSTATE 55P03），发生错误后按事务边界回滚。`skipLocked()`/`nowait()` 只能在 `forUpdate()` 或 `forNoKeyUpdate()` 后选择一个，不能与 DISTINCT、分页、游标或非零 OFFSET 混用。PG 专有 `forNoKeyUpdate()` 生成 `FOR NO KEY UPDATE`：阻塞并发 UPDATE/DELETE，但允许其他事务持 `FOR KEY SHARE`（适合外键引用未被修改的行），在 MySQL 上调用会立即抛 `UnsupportedOperationException`。锁定读均绕过 MyBatis 缓存。

### 忽略大小写和分组取首行

```java
var page = receiptMapper.select()
        .distinctOn(Receipt::getMaterialCode)
        .where(Receipt::getMaterialCode).ilike("m%")
        .orderBy(Receipt::getCreateTime).desc()
        .orderBy(Receipt::getId).desc()
        .page(1, 20);
```

`ilike` 绑定完整模式，保留 `%` 和 `_` 的通配含义。`distinctOn` 自动将分组键放在排序最前面，默认升序，可显式指定方向。其余排序决定每组取哪一行，缺少主键排序时追加主键升序。分页总数按组计算。不要混用普通 distinct、游标或数值聚合。

可运行示例见 [PgStatementsTest](mybatis-less-postgresql/src/test/java/io/github/tianmaoyu/less/pg/PgStatementsTest.java)。

### 用 Java 对象操作 JSONB

使用 `PgMapper`，在实体字段上标注 `@Jsonb`。根对象使用独立的具体类型，例如 `MaterialAttrs`。默认编解码器使用 Jackson 2（`PgJson.DEFAULT` 配 `JacksonCodec`），应用需提供 `com.fasterxml.jackson.core:jackson-databind`（POM 中为 optional）。仅使用原有 PostgreSQL 操作时无需引入 Jackson。

```java
import io.github.tianmaoyu.less.pg.*;
import static io.github.tianmaoyu.less.pg.PgJson.json;
import java.math.BigDecimal;
import java.util.List;

public class Material {
    public Long id;
    @Jsonb public MaterialAttrs attrs;
    public Long getId() { return id; }
    public MaterialAttrs getAttrs() { return attrs; }
}
public record MaterialAttrs(String color, BigDecimal weight, Quality quality,
                            List<String> tags, List<Supplier> suppliers) {}
public record Quality(String status, int level) {}
public record Supplier(String code, String name) {}

public interface MaterialMapper extends PgMapper<Material, Long> {}
```

在创建会话前为每个 MyBatis Configuration 注册一次结果映射。它按实体上标注的文档类型注册 `JsonbTypeHandler`，请勿将根对象声明成 Object、Map 或 List。数组可以放在对象内部。不同实体可以共用同一种文档类型。

```java
PgJson.DEFAULT.register(configuration, Material.class);
```

使用 JavaBean 时将以下 record 访问器换成常规 getter，例如 `MaterialAttrs::getColor`。路径不可变，可缓存到静态常量。属性名遵循 Jackson 的 `@JsonProperty` 和命名策略。路径和数据都通过参数传入。

#### 两种局部修改写法

`patch(...)` 接收带路径的操作，适合保存和复用。下面两个例子任选其一，执行效果相同。

```java
var doc = PgJson.jsonb(Material::getAttrs);
var markPassed = doc.get(MaterialAttrs::quality).set(Quality::status, "PASS");

mapper.update().patch(
    doc.set(MaterialAttrs::color, "蓝色"),
    markPassed,
    doc.append(MaterialAttrs::tags, "新能源")
).where(Material::getId).eq(100L).execute();
```

`jsonb(字段, 回调)` 适合连续修改同一列。用 `get(字段, 回调)` 进入子对象，结束后可继续操作上层对象。

```java
mapper.update()
    .jsonb(Material::getAttrs, j -> j
        .set(MaterialAttrs::color, "蓝色")
        .get(MaterialAttrs::quality, q -> q.set(Quality::status, "PASS"))
        .append(MaterialAttrs::tags, "新能源"))
    .where(Material::getId).eq(100L).execute();
```

两种写法可以和原有的 `set(路径, 值)` 混用。每个 JSONB 列只生成一次赋值，全部修改和审计字段由一条 UPDATE 完成。空修改、重复路径、祖先与子路径同时修改、整列覆盖与局部修改混用都会报错。

```java
mapper.update()
    .patch(markPassed)
    .jsonb(Material::getAttrs, j -> j.increment(MaterialAttrs::weight, BigDecimal.ONE))
    .where(Material::getId).eq(100L).ifChanged().execute();

var materials = mapper.select()
    .jsonb(Material::getAttrs, j -> j
        .get(MaterialAttrs::weight).gt(BigDecimal.TEN)
        .contains(MaterialAttrs::tags, "新能源")
        .exists(MaterialAttrs::quality)
        .get(MaterialAttrs::quality, q -> q.get(Quality::status).eq("PASS")))
    .list();
```

- 修改支持 `set`、`setNull`、`delete`、`merge`、`append`、`remove`、`increment` 和 `decrement`。局部 `setNull` 写入 JSON null，`delete` 删除属性。整列 SQL NULL 仍使用 `update().setNull(Material::getAttrs)`。
- 数值增减直接使用库中原值。支持 Integer、Long、BigDecimal、BigInteger、Float、Double 及对应基本类型。传入与属性类型一致的数值。路径不存在或原值不是 JSON 数字时整行跳过。
- 查询回调内的条件以 AND 组合，支持比较、`between`、数组 `contains`、`exists`、`missing` 和 `isJsonNull`。需要 OR 时使用下方的路径写法与 `or` 或条件组。
- `PgJson.jsonb(...)` 和原有的 `PgJson.json(...)` 返回相同类型的路径。使用 PostgreSQL 的 PgMapper，通用核心不依赖 Jackson。

#### 原有路径写法

```java
var attrs = json(Material::getAttrs);
var color = attrs.get(MaterialAttrs::color);
var weight = attrs.get(MaterialAttrs::weight);
var status = attrs.get(MaterialAttrs::quality, Quality::status);
var tags = attrs.get(MaterialAttrs::tags);
var supplier = attrs.get(MaterialAttrs::suppliers).at(0).get(Supplier::name);

var page = mapper.select().where(weight).gt(new BigDecimal("20"))
        .and(status).eq("PASS").and(tags.contains("汽车")).page(1, 20);

int changed = mapper.update().set(color, "blue").set(status, "PASS")
        .set(tags, tags.append("新能源")).where(Material::getId).eq(100L).execute();

mapper.update().set(tags, tags.remove("汽车")).where(Material::getId).eq(100L).execute();
mapper.select().where(supplier).eq("供应商A").list();
```

| 调用 | 含义 |
|---|---|
| `set(Material::getAttrs, object)` | 整列覆盖，包括对象未声明的旧字段。批量更新使用 `update(rows).set(Material::getAttrs)` |
| `set(color, "red")` | 局部修改，保留文档中其余字段 |
| `set(color, color.jsonNull())` | 保留属性名并写入 JSON null |
| `set(color, color.delete())` | 删除属性 |
| `setNull(Material::getAttrs)` | 整列置为 SQL NULL |
| `where(color.exists())` | 存在该路径，含 JSON null |
| `where(color.isJsonNull())` | 仅匹配 JSON null |
| `where(color.missing())` | 缺少该路径或整列是 SQL NULL |

- 只自动创建最后一级对象属性。缺失父对象、数组越界或删除不存在的属性时，该行跳过，审计列也不更新。多个局部修改共用一次 UPDATE，任一前置条件不满足就跳过整行。不可同时修改祖先和子路径、重复修改同一路径或混用整列替换与路径修改。
- `at(0)` 指向首个元素。追加和移除要求已有数组，移除会删除所有相等元素并保留其余元素的顺序。数组声明使用 `List<具体元素类型>`。对象合并 `set(attrs, attrs.merge(object))` 是顶层合并，参与序列化的 null 也会覆盖旧值。
- 数字和布尔查询按 Java 类型转换，库中已有数据应符合声明的结构和类型。建议先用 `var weight = ...` 保存路径，避免内联泛型推断放宽赋值类型。路径更新在生成 SQL 时还会校验值类型。
- 默认编解码器读取时忽略未知属性。使用 Spring Boot 项目已有的 Jackson 2 ObjectMapper 时，创建 `PgJson pg = new PgJson(new JacksonCodec(objectMapper))`，用 `pg.register(configuration, Material.class)` 注册，并在公共 PgMapper 的 `columnDialect()` 返回同一个 pg 实例。**Spring Boot 4 / Jackson 3（`tools.jackson`）**请改用 `new Jackson3Codec(toolsObjectMapper)` 构造 `PgJson`（`Jackson3Codec` 同为可选类，仅在使用时加载）。也可实现 `JsonCodec`。配置按数据源隔离。
- **GIN 友好的键存在与包含**：`exists()` 走 `(col #> ...) IS NOT NULL` 难用 GIN 索引；根路径可用 `doc.hasKey("key")` / `doc.hasKey(Doc::getField)`（原生 `?` 键存在，SQL 中按 pgjdbc 规则写 `??`）与 `doc.containsDocument(fragment)`（原生 `@>`，支持 `USING GIN (col)` 或 `jsonb_path_ops`），`jsonb(...)` Filter 内同样提供 `hasKey` / `containsDocument`。索引 DDL 模板与嵌套表达式索引说明见 [docs/postgresql.md](docs/postgresql.md) 的 GIN 章节。
- **整数增量不四舍五入**：对 `Integer`/`Long`/`BigInteger` JSONB 路径做 `increment`/`decrement` 时，库内若是 `3.5` 这类非整数值，守卫会让整行跳过（返回 0，值保持 `3.5`），不会强转整数四舍五入；小数计算请用 `BigDecimal`/`Double` 路径。

完整的 JavaBean、record、审计和事务示例见 [PgJsonTest](mybatis-less-postgresql/src/test/java/io/github/tianmaoyu/less/pg/PgJsonTest.java)。

### JSONB 数组

对象内的数组声明为 `List<E>`。查询和修改都可以使用 getter 或 record 访问器。例子中的 `MaterialAttrs.tags` 为字符串列表，`suppliers` 为供应商列表。

```java
var docs = PgJson.jsonb(Material::getAttrs);
var list = mapper.select()
    .jsonb(Material::getAttrs, j -> j
        .containsAny(MaterialAttrs::tags, List.of("汽车", "新能源"))
        .size(MaterialAttrs::tags).ge(2)
        .anyMatch(MaterialAttrs::suppliers, s -> s
            .get(Supplier::code).eq("S001").and(Supplier::name).eq("供应商A")))
    .list();

// 两个条件必须由同一个供应商满足。可复用的路径也支持这些查询。
var tagsPath = docs.get(MaterialAttrs::tags);
var both = mapper.select().where(tagsPath.containsAll(List.of("汽车", "新能源"))).list();
var empty = mapper.select().where(tagsPath.isEmpty()).list();
```

```java
// 同一条 UPDATE 可以编辑多个互不重叠的路径。
mapper.update()
    .patch(docs.appendIfAbsent(MaterialAttrs::tags, "新能源"))
    .jsonb(Material::getAttrs, j -> j.update(MaterialAttrs::suppliers, s -> s
        .set(Supplier::name, "新供应商").where(Supplier::code).eq("S001")))
    .where(Material::getId).eq(100L).ifChanged().execute();

mapper.update().patch(docs.removeIf(MaterialAttrs::suppliers,
    s -> s.get(Supplier::code).eq("S002"))).where(Material::getId).eq(100L).execute();
```

- 对象数组的 `anyMatch`、`update`、`removeIf` 对单个元素的直接属性做比较，条件之间为 AND，支持 `eq/ne/gt/ge/lt/le`。缺少属性或 JSON 类型不同的元素不会命中。禁止空条件和未完成的比较，`update` 至少需要一次 `set`。
- 修改和删除作用于所有匹配的元素。保留顺序及未指定的属性，在数据库中完成。返回的影响行数按表记录计算。
- **同一条 UPDATE 的所有保护条件都要成立**。例如上面的第一条语句，标签已经存在或供应商没有匹配项时，整行都会跳过，审计字段也保持不变。两项互相独立时，请分开执行。
- 数组查询还可以写成 `where(tagsPath.size()).gt(0)`。数组修改既可以用 `patch(docs.removeAt(MaterialAttrs::tags, 0))`，也可以用 `jsonb(Material::getAttrs, j -> j.removeAt(MaterialAttrs::tags, 0))`。

### PostgreSQL 原生数组

使用 `PgMapper`，在 MyBatis 配置中按实际类型注册一次映射。原生数组操作不需要 Jackson。示例假定实体 `Item` 有 `String[] tags` 和 `Long[] zones`，对应 `text[]` 和 `bigint[]`。

```java
PgArrays.register(configuration, String[].class, Long[].class);

var selected = itemMapper.select()
    .array(Item::getTags).contains("汽车")
    .array(Item::getZones).containsAny(List.of(7L, 8L))
    .array(Item::getTags).size().ge(2)
    .list();

var result = itemMapper.update()
    .array(Item::getTags).appendIfAbsent("新能源")
    .array(Item::getZones).appendAll(List.of(9L, 10L))
    .where(Item::getId).eq(100L).returningOne();
```

仅支持默认下界为 1 的一维 PostgreSQL 数组，Java 端使用引用类型数组。可注册的元素类型为 String、Long、Integer、Short、Boolean、UUID、BigDecimal、Float 和 Double。每列一次局部修改，整列赋值使用 `set(Item::getTags, new String[]{"汽车"})`。多维、基本类型数组及批量 UNNEST 内嵌数组不在此接口的支持范围内。

#### 两类数组的共同操作

| 方法 | 行为 |
|---|---|
| `contains`、`containsAny`、`containsAll` | 包含指定元素、任意候选或全部候选。后两者接收非空集合 |
| `size`、`isEmpty` | 比较数组长度、判断空数组。NULL 和缺失路径不算空数组 |
| `append`、`prepend`、`appendAll` | 尾部追加、头部插入、按顺序追加非空集合 |
| `appendIfAbsent` | 已有相等元素时跳过整行，不改审计字段 |
| `remove`、`removeAt` | 删除所有相等元素、按从 0 开始的下标删除一个元素。负数报错，越界或未命中时跳过整行 |

局部修改要求已有数组，SQL NULL、缺失路径、JSON null 或非数组值会跳过整行。单元素参数和批量输入元素均不接受 null。已有数组内的 null 会随其他元素保留。

## MySQL 专用扩展

在 MySQL 数据源中使用 `io.github.tianmaoyu.less.mysql.MySqlMapper`，它会传递引入 `mybatis-less-core`。目标基线为 MySQL 8.4（行别名语法要求 MySQL 8.0.19+）。完整语义、行数对照与批量更新评估见 [docs/mysql.md](docs/mysql.md)。

```java
import io.github.tianmaoyu.less.mysql.MySqlMapper;

public interface ProductMapper extends MySqlMapper<Product, Long> {}

// 1) 冲突更新（产品 code 有唯一索引，id 为自增主键）
long reported = productMapper.insertInto(Product::getCode, Product::getWarehouseId, Product::getQty)
    .values(products)
    .onDuplicateKeyUpdate(Product::getQty)
    .execute();

// 2) 单行插入并回填自增主键（要求 @Id(generated = true)）
Product row = new Product("M-01", 1L, 10);
int inserted = productMapper.insertWithGeneratedKey(row);
Long id = row.id;
```

- **反引号标识符**：`MySqlMapper` 下所有继承的单表查询、更新、删除、批量和聚合都会给表名、列名加反引号，能直接使用 `order`、`rank` 等 MySQL 保留字，也支持含大写字母的列名。`@Table(schema = "shop", value = "order")` 渲染为 `` `shop`.`order` ``（分段引用）。表名和列名需符合核心的简单标识符规则 `[A-Za-z_][A-Za-z0-9_]*`（不接受特殊字符）。未使用 `MySqlMapper` 的核心 SQL 保持无引号原样。
- **冲突语义**：使用 MySQL 8.4 推荐的行别名 `AS less_new` 生成 `ON DUPLICATE KEY UPDATE`，不触发 `VALUES()` 函数的弃用告警。MySQL 在主键或**任意** UNIQUE 约束冲突时触发更新，不接受冲突目标键参数；传入主键或组合键请务必保证指向一致。待更新列必须已选入插入列，禁止修改主键、只读列和受保护的填充列，审计列按 `FillRules` 自动处理。
- **影响行数与返回值**：`execute()` 返回驱动报告行数之和——默认 Connector/J 下新插入为 1、值变化更新为 2、完全未变化也是 1；`useAffectedRows=true` 时未变化为 0。`update_time` 等自动更新列会让冲突行总发生变化。不支持 `returning()`，也不提供基于 `INSERT IGNORE` 的 `doNothing`（避免掩盖数据截断等其他错误）。
- **主键回填**：`insertWithGeneratedKey` 只支持单行，要求 `@Id(generated = true)` 且主键当前为 null；支持 Long/Integer/Short/Byte 主键与自定义主键属性名/列名。底层走 MyBatis `useGeneratedKeys`，只回写主键字段、不改其他字段。使用 SIMPLE 或 REUSE 执行器，事务与回滚由调用方管理。
- **数据源防护**：MySQL 专用的内部插入语句在 `databaseId` 明确指向 PostgreSQL、Oracle、H2 等非 MySQL 厂商时会拒绝执行。通用 CRUD 方法仍按核心 SQL 在 MySQL 上正常运行。
- **批量更新默认仍为 CASE**：派生表 `UPDATE JOIN` 方案的参数规模与本地实测对比见 [docs/mysql.md](docs/mysql.md#4-批量更新case-与派生表的取舍)。

## 旧 API 兼容

`query()`、`orderByAsc/Desc`、`andGroup/orGroup`、`insertBatch`、`updateBatchById(...).columns(...)` 和 `increment/decrement` 等仍可使用。升级后请重新编译业务项目。旧接口示例见 [StockCases](mybatis-less-core/src/test/java/io/github/tianmaoyu/less/StockCases.java)。

## 从 MyBatis-Plus 迁移时的命名对照

| 常见写法 | 本库对应入口 |
|---|---|
| BaseMapper | LessMapper |
| selectById / selectByIds | findById / findByIds |
| LambdaQueryWrapper + selectList | select().where(...).eq(...).list() |
| selectOne / selectCount | select().one() / select().count() |
| selectPage | select().page()，无需总数时用 slice() |
| LambdaUpdateWrapper | update().set(...).where(Stock::getId).eq(id).execute() |
| updateBatchById | update(rows).set(...).execute() |
| MetaObjectHandler | FillRules |

保留 `insert`、`deleteById`、`eq`、`ge`、`in` 等熟悉的名称。冲突处理按数据库语义显式选择。MyBatis-Plus 注解和 Wrapper 不直接兼容。预留内部映射方法名 `lessRows`、`lessGroups`、`lessText`、`lessLockedRows`、`lessCount`、`lessNumber`、`lessReturning`、`lessInsert`、`lessUpdate`、`lessDelete`，请勿在已有 XML 中重用。

## 观测插件与发布

`mybatis-less-core` 的可选拦截器 `io.github.tianmaoyu.less.plugin.SqlObserver` 只做 JDBC 耗时与行数统计，不捕获 SQL 文本或参数值。`Measurement` 除 `method/parameters/nanos/rows/success` 外还提供 `statementId()`（MyBatis MappedStatement ID，如 `com.example.StockMapper.lessRows`），便于慢 SQL 定位来源；旧 5 参构造器仍可用。sink 抛出的运行时异常会被隔离，不会打断业务语句。

项目使用 Apache-2.0 许可证（根目录 `LICENSE`）。父 POM 已集中管理依赖版本、发布元数据以及 `release` profile（sources、javadoc、GPG 签名与 Maven Central Portal `central-publishing-maven-plugin`）。发布前需在 `~/.m2/settings.xml` 配置 `central` server 凭据与 GPG key，再执行 `mvn -Prelease clean deploy`。

## 验证

```bash
# 无 LESS_JDBC_URL 时仅执行不依赖数据库的测试
mvn -B verify

# 真库集成测试（PostgreSQL / MySQL 分别设置对应 JDBC URL）
mvn -B -ntp -pl mybatis-less-core,mybatis-less-postgresql -am verify

# 打包与发布产物校验（不触发 GPG/上传）
mvn -B -ntp -Prelease -DskipTests package
mvn -B -ntp javadoc:aggregate
```

历史背景资料：[早期设计评审与插件计划](docs/core-dialects.md)（仅作设计演进参考，现行用法以本文与 `docs/` 使用说明为准）。

未配置数据库时，运行 MyBatis 代理绑定和规则检查，跳过数据库用例。设置 `LESS_JDBC_URL`、`LESS_USER`、`LESS_PASSWORD` 后再次运行，可在测试库创建会话临时表，验证 XML、分页、公共字段、分块和回滚。使用独立测试库，数据库账号须具备创建临时表权限。PostgreSQL 双会话行锁测试还需要建 schema 权限，测试会创建随机命名的 schema 和一张表，结束时清理。

[自动测试](.github/workflows/less-core.yml) 使用 PostgreSQL 17 与 MySQL 8.4。PostgreSQL 任务另外验证 JSONB、RETURNING、ON CONFLICT、并发锁、批量更新、分组查询和事务回滚。MySQL 任务运行核心通用测试以及 `mybatis-less-mysql` 的反引号标识符、冲突更新与主键回填测试。
