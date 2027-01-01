# MyBatis-Less

Java 17 · MyBatis 3.5.19 · 单表操作 · 0.1.0-SNAPSHOT

只给常用单表操作提供 Lambda 写法。项目原有的 XML、注解 SQL、连接池和事务继续由 MyBatis 与应用管理。运行时只直接依赖 MyBatis。没有通用 Service、字符串 SQL 入口、联表构造器、全局拦截器或额外的连接管理。

[核心模块](mybatis-less-core) · [库存示例与断言](mybatis-less-core/src/test/java/io/github/tianmaoyu/less/StockCases.java) · [MyBatis 集成测试](mybatis-less-core/src/test/java/io/github/tianmaoyu/less/MapperTest.java) · [早期设计评审与插件计划](docs/core-dialects.md)

## 安装

在仓库根目录执行 `mvn -f mybatis-less-core/pom.xml clean install`。这是开发版，使用本地 Maven 安装的坐标。

```xml
<dependency>
    <groupId>io.github.tianmaoyu</groupId>
    <artifactId>mybatis-less-core</artifactId>
    <version>0.1.0-SNAPSHOT</version>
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
    public String gridName;
    public LocalDateTime gridTime;

    public Long getId() { return id; }
    public Long getWarehouseId() { return warehouseId; }
    public String getCode() { return code; }
    public Integer getAvailableQty() { return availableQty; }
}
```

默认使用小写下划线列名。主键默认为 `id`，其他字段可用 `@Id` 指定。只支持一个主键。支持父类字段，跳过 static、transient、合成字段及 `@Ignore`。表、列和属性别名请避开数据库保留字。建议采用有无参构造器的 JavaBean，getter 可以由 Lombok 生成。

```java
public interface StockMapper extends LessMapper<Stock, Long> {
    // 已有 XML 方法保持不变
    long countForReport();
}
```

```java
Optional<Stock> stock = mapper.findById(101L);
Page<Stock> page = mapper.query()
    .where(Stock::getWarehouseId).eq(warehouseId)
    .and(Stock::getCode).eqIfPresent(materialCode)
    .and(Stock::getAvailableQty).gt(0)
    .orderByDesc(Stock::getAvailableQty)
    .page(1, 20);

List<Stock> rows = mapper.query()
    .select(Stock::getId, Stock::getCode)
    .where(Stock::getWarehouseId).eq(warehouseId)
    .andGroup(g -> g.where(Stock::getCode).like("M-%")
                    .or(Stock::getCode).eq("A-01"))
    .list();
```

`one()` 至多读两行，返回 Optional，多行报错。`list()` 查全部匹配行，`exists()` 判断存在，`count()` 返回 long。`page` 先查总数，再按需取记录，`slice` 多取一行判断 hasNext，无需总数。页号从 1 开始，分页自动补主键排序。并发写入时如需总数和数据共用一个快照，应选择合适的事务隔离级别。投影只填充已选字段，避免整行写回部分查询的对象。

## 公共字段只配置一次

把公共规则放在应用自己的基础 Mapper，业务 Mapper 改为继承 `AppMapper<Stock>`。以下 `CurrentUser` 和 `CurrentGrid` 是项目提供的上下文示例。`grid_name` 和 `grid_time` 只是示例策略，库没有内置任何业务列名。

```java
public interface AppMapper<T> extends LessMapper<T, Long> {
    FillRules RULES = FillRules.builder()
        .onInsert("create_id", CurrentUser::id)
        .onWrite("grid_name", CurrentGrid::name)
        .onWrite("grid_time", LocalDateTime::now)
        .build();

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
- 如果 `grid_time` 应当仅记录创建时间，改成 `onInsert`。如果应由数据库生成，可移除这条规则并使用只读列或默认值。`create_id` 如果是字符串，供应方法也应返回字符串。

## 更新、批处理和删除

```java
if (qty <= 0) throw new IllegalArgumentException("扣减量必须大于零");
int changed = mapper.update()
    .decrement(Stock::getAvailableQty, qty)
    .byId(stockId)
    .where(Stock::getWarehouseId).eq(warehouseId)
    .and(Stock::getAvailableQty).ge(qty)
    .execute();

mapper.insert(row);
mapper.insertBatch(rowsToCreate);
mapper.updateBatchById(rowsToChange)
    .columns(Stock::getAvailableQty)
    .execute();

mapper.delete()
    .where(Stock::getWarehouseId).eq(warehouseId)
    .and(Stock::getId).in(ids)
    .execute();
```

`byId` 与整个条件组取 AND。`eqIfPresent` 只跳过 null。`eq(null)` 被拒绝，请用 `isNull()`。空 IN 恒假。更新和删除必须有条件，空 SET 被拒绝。使用 `setNull` 显式清空一列，或用 `set`、`increment`、`decrement` 修改指定列。

主键快捷方法 `findByIds`、`deleteById`、`deleteByIds` 和 `updateBatchById` 只按主键定位，不自动追加仓库或租户条件。权限隔离请由应用保证。每个构建器限本次调用使用，不跨线程共享。

批量新增使用多行 VALUES，批量更新使用 CASE，批量删除使用 IN。每次默认最多 500 行，可覆盖 `batchSize()`，并按单条语句 30000 个绑定参数的库内预算缩小分块。`findByIds` 和普通 IN 查询不分块。批量更新只写明示列及自动更新列，所选列的 null 也会写入。批量写返回驱动报告的影响行数之和。使用 SIMPLE 或 REUSE 执行器。**跨分块原子性需要调用方开启事务**，例如 Spring 的 `@Transactional`。

## 按出库明细批量预占库存

适用模型在前面 Stock 示例基础上增加非空整数字段 `frozenQty` 和 `revision` 及其 getter。每条明细都带目标库存主键、预占数量和读取时的版本号。

```java
record Detail(Long stockId, Integer qty, Integer revision) {}

// 在应用服务的事务内调用，异常交由事务管理器回滚。
@Transactional
public long reserve(Long warehouseId, List<Detail> details) {
    return mapper.updateBatchById(details, Detail::stockId)
        .decrementIfEnough(Stock::getAvailableQty, Detail::qty)
        .increment(Stock::getFrozenQty, Detail::qty)
        .version(Stock::getRevision, Detail::revision)
        .where(Stock::getWarehouseId).eq(warehouseId)
        .executeOrThrow();
}
```

库存 10 件、已冻结 0 件、版本 3，预占 4 件后变为 6、4、4。再次提交版本 3 的明细会被过滤。库存不足、版本不匹配、仓库不符或主键不存在时，整行都不修改，包括审计字段。每块生成一条单表 UPDATE，以 CASE 按主键取各行参数，条件和更新一起执行，不需要先查库存。

- `execute()` 允许部分命中，返回各块驱动报告的行数之和。
- `executeOrThrow()` 逐块核对驱动报告的行数与输入数，第一块不符即抛出 `BatchCountMismatchException`。异常中的 `expected()` 和 `actual()` 仅针对出错块。它不负责开启或回滚事务。**不要在事务内吞掉异常**，否则先前的写入可能提交。普通赋值在不同驱动下可能有未变化行的计数差异，严格场景建议配合版本递增使用。
- 版本字段支持 Integer、Long，匹配成功后加 1。增减量须为正整数或正 BigDecimal，且与实体字段类型一致。普通 `decrement` 不校验余额，`decrementIfEnough` 额外要求余额充足。算术目标列为 NULL 时跳过该行。小数应与数据库列的精度和小数位匹配。
- 先校验整批 ID、来源值和列权限，再分块写入。ID 不能为空或重复，按 Java 相等性判断，请使用与库内唯一规则一致的规范化主键。提取方法应当无副作用。每次执行按输入规模暂存键和值，超大批次建议由应用按事务边界分段。
- `set(Stock::getNote, DetailWithNote::note)` 可以从包含备注的明细中直接赋值，包括 null。目标列不可重复，不能修改主键、受保护的填充列或只读列。公共字段继续按整个调用取一次值。
- 旧实体写法继续支持，还可以追加范围条件和版本校验。所有附加条件整体加括号并与主键列表、余额和版本限制取 AND。仓库等必要条件用 `eq`，不要用会跳过空值的 `eqIfPresent`。混合 OR 条件请用 `andGroup` 明确范围。

```java
mapper.updateBatchById(stocks)
    .columns(Stock::getAvailableQty)
    .version(Stock::getRevision)
    .where(Stock::getWarehouseId).eq(warehouseId)
    .executeOrThrow();
```

[批量预占测试](mybatis-less-core/src/test/java/io/github/tianmaoyu/less/ReservationCases.java) 包括跨仓过滤、版本过期、数量不足、多块回滚、审计字段和空输入。

## 从 MyBatis-Plus 迁移时的命名对照

| 常见写法 | 本库对应入口 |
|---|---|
| BaseMapper | LessMapper |
| selectById / selectByIds | findById / findByIds |
| LambdaQueryWrapper + selectList | query().where(...).eq(...).list() |
| selectOne / selectCount | query().one() / query().count() |
| selectPage | query().page()，无需总数时用 slice() |
| LambdaUpdateWrapper | update().set(...).byId(...).execute() |
| updateBatchById | updateBatchById(rows).columns(...).execute() |
| MetaObjectHandler | FillRules |

保留 `insert`、`deleteById`、`eq`、`ge`、`in` 等熟悉的名称。没有同义别名或通用 saveOrUpdate。MyBatis-Plus 注解和 Wrapper 不直接兼容。预留内部映射方法名 `lessRows`、`lessCount`、`lessInsert`、`lessUpdate`、`lessDelete`，请勿在已有 XML 中重用。

## 验证

```bash
mvn -B -f mybatis-less-core/pom.xml test
```

未配置数据库时，运行 MyBatis 代理绑定和规则检查，跳过数据库用例。设置 `LESS_JDBC_URL`、`LESS_USER`、`LESS_PASSWORD` 后再次运行，可在测试库创建会话临时表，验证 XML、分页、公共字段、分块和回滚。使用独立测试库，数据库账号须具备创建临时表权限。

[自动测试](.github/workflows/less-core.yml) 使用 PostgreSQL 17 与 MySQL 8.4。旧的 `lambda`、`lambda2` 是保留的原型。PostgreSQL RETURNING、原生冲突处理和数据库专用批量优化留给后续插件。
