# MySQL 扩展说明与评估（里程碑 0.3）

模块 `mybatis-less-mysql` 只依赖 `mybatis-less-core`，提供 `io.github.tianmaoyu.less.mysql.MySqlMapper`。业务按需选择：只用单表通用功能继续继承 `LessMapper`；需要反引号标识符、`ON DUPLICATE KEY UPDATE` 或自增主键回填时再继承 `MySqlMapper`。

验证基线：Java 17、MyBatis 3.5.19、**MySQL 8.4.13（InnoDB）**、Connector/J `9.3.0`。行别名语法需要 **MySQL 8.0.19+**。

## 1. 引入与标识符

```xml
<dependency>
    <groupId>io.github.tianmaoyu</groupId>
    <artifactId>mybatis-less-mysql</artifactId>
    <version>0.1.0-SNAPSHOT</version>
</dependency>
```

```java
import io.github.tianmaoyu.less.mysql.MySqlMapper;

public interface ProductMapper extends MySqlMapper<Product, Long> {}
```

- `MySqlMapper` 默认的 `columnDialect()` 返回 `MySqlDialect.DEFAULT`，所有继承自 `LessMapper` 的查询、插入、更新、删除、聚合、分页和批量操作都会用反引号包裹表名和列名，结果别名同样加反引号，保留精确大小写属性映射。
- `@Table(schema = "shop", value = "order")` 渲染为 `` `shop`.`order` ``，schema/database 和表名分段引用，绝不会拼成 `` `shop.order` ``。
- 表名和列名仍遵循 core 的校验规则（`Model.identifier`：`[a-z_][a-z0-9_]*`，即小写普通段）。因此小写的 MySQL 保留字（如 `order`、`key`、`rank`）可以用，大小写混合或含特殊字符的表名列名仍不支持。未继承 `MySqlMapper` 的 core SQL 保持无引号形式，行为完全不变。

## 2. 冲突更新 `onDuplicateKeyUpdate`

```java
long reported = mapper.insertInto(Product::getCode, Product::getWarehouseId, Product::getQty)
        .values(rows)
        .onDuplicateKeyUpdate(Product::getQty)
        .execute();
```

生成 SQL 形态（占位符由 MyBatis 绑定）：

```sql
INSERT INTO `product` (`code`, `warehouse_id`, `qty`, `create_id`, `create_name`)
VALUES (?, ?, ?, ?, ?)
AS `less_new` ON DUPLICATE KEY UPDATE `qty` = `less_new`.`qty`, `update_id` = ?, `update_time` = ?
```

使用行别名而不是 `VALUES(col)` 函数：后者在 MySQL 8.0.20+ 已弃用，在 8.4 会产生弃用告警。`AS less_new` 对 `DEFAULT` 值同样有效（`less_new.col` 解析为该列默认值）。

**MySQL 语义与边界：**

- **任意唯一索引触发**：MySQL 没有 `ON CONFLICT (target)` 的冲突目标参数，主键或任意 UNIQUE 约束冲突都会触发更新。因此 `onDuplicateKeyUpdate` 只接收**待更新列**，不接收冲突目标键。
- **显式主键风险**：若传入的实体主键属于另一行，同时业务键又撞上已有行，MySQL 按索引检查顺序决定命中行。官方文档也建议在对多唯一索引表的语义没有完全把握时避免 `ON DUPLICATE KEY UPDATE`。导入前请规范化唯一键，确保输入行的主键与唯一键指向一致。
- **同语句重复命中同一行**：同一批 VALUES 中两行通过不同唯一索引先后命中同一已有行时，MySQL 会在一条语句里连续更新它两次，最后的赋值生效，驱动报告行数累加（实测 2 + 2 = 4）。业务应尽量避免同批键重复。
- **可更新列限制**：与 `PgMapper` 一致，待更新列必须出现在选定的插入列中；主键、`readOnly` 列和受保护的填充列（`onInsert`/`onWrite`/`onUpdate`）禁止出现在待更新列中；重复列报错。未列入待更新列的列保持原值。
- **审计规则**：冲突更新保留 `create_id`/`create_name` 等 `onInsert` 值，自动追加 `FillRules` 的 `onUpdate`/`onWrite` 赋值（每个分块只绑定一次参数，不拼字面量）。
- **不提供 `INSERT IGNORE` / `doNothing`**：`INSERT IGNORE` 同时会把数据截断、类型转换失败、CHECK/外键部分错误降级为警告跳过，与显式冲突处理的定位不符。需要跳过冲突请用普通 `insert` 由应用处理重复键异常，或显式指定更新列。
- **没有 `returning()`**：MySQL 不支持 DML `RETURNING`。需要写入后的实体时按主键或业务键查询。`insert` 也不回填主键，请使用下一节的 `insertWithGeneratedKey` 或带主键查询。
- **数据源防护**：`MySqlMapper` 专用的两个内部语句（`lessMysqlInsert` 和 `lessInsertGeneratedKey`）会在配置了 `databaseId` 且属于已知非 MySQL 厂商（`postgresql`、`postgres`、`pg`、`h2`、`oracle`、`sqlserver`、`db2`、`sqlite` 等，忽略大小写）时拒绝执行并抛出 `IllegalStateException`（经 MyBatis 包装为 `PersistenceException` 原因链）。未配置 `databaseId` 或自定义映射值（如 `m`）不受影响。

### 影响行数实测（Connector/J 9.3.0）

`execute()` 返回各分块驱动报告行数之和。单行、单一冲突索引下的实测结果：

| 场景 | 默认 URL（`useAffectedRows=false`，带 `CLIENT_FOUND_ROWS`） | `useAffectedRows=true` |
|---|---|---|
| 新插入 1 行 | 1 | 1 |
| 冲突且更新值有变化 | 2 | 2 |
| 冲突但所有值完全未变 | 1 | 0 |

注意：

- 只要配置了 `onUpdate` 的 `update_time`（或任何每次变化的填充值），冲突行就总会被修改，驱动通常报告 2（`useAffectedRows=true` 时）而非 0。因此**不要把返回行数当成业务幂等成功标识**。
- 同语句多行命中同一已有行或不同行时行数按内部更新次数累加；`onDuplicateKeyUpdate` 不提供 `executeOrThrow` 严格行数断言。
- `preview()` 可预览分块 SQL 与绑定参数，不会执行填充以外的数据库动作（预览与正式执行都会各取一次填充值）。

## 3. 自增主键回填 `insertWithGeneratedKey(row)`

```java
Product row = new Product("A-01", 5);
int changed = mapper.insertWithGeneratedKey(row); // 返回影响行数（单行正常为 1）
Long generatedId = row.id;                        // 已回写到 @Id 字段
```

- 要求主键标注 `@Id(generated = true)`，且调用时主键值为 `null`。不满足条件在发送 SQL 前抛出 `IllegalArgumentException`。支持 `Long`/`long`、`Integer`/`int`、`Short`/`short`、`Byte`/`byte` 类型的主键字段；不假设主键 Java 属性名必须叫 `id`（通过 `@Column` 自定义列名也可）。
- 底层走 MyBatis `useGeneratedKeys`（`Jdbc3KeyGenerator`）与固定 `keyProperty="holder.value"` 的内部 `GeneratedKeyHolder`，执行完成后将驱动返回值转换为字段类型写入实体 `@Id` 字段。**不会修改实体的其他字段**（审计填充依然只作用于 SQL 参数）。
- 插入列、审计填充、`defaultIfNull` 与 `Insert` 普通插入完全相同：自增主键列省略，创建信息按当前上下文取值。
- 首版只承诺**单行回填**，不提供批量回填接口，也不假设批量驱动返回顺序。使用 MyBatis **SIMPLE 或 REUSE** 执行器；BATCH 执行器会因负返回值被核心拒绝（`IllegalStateException`）。
- 事务由调用方管理：插入后 `rollback()` 会回滚已插入的行（MySQL 的自增计数器本身不回滚，属于正常行为）。若因唯一约束等数据库错误失败，异常向外抛出，实体主键不被伪造赋值。

## 4. 批量更新：CASE 与派生表的取舍（0.3 评估）

设计评审要求「第一版先交付 CASE，只有同一数据集结果一致并经压测后才考虑专用策略」。`mybatis-less-mysql` 继承 core 的 CASE 批量更新（`update(rows)`、`updateFrom(dto)`），保持行为与默认行数语义一致。

在本地 Docker **MySQL 8.4.13（InnoDB）** 上做了对比测试：同一表更新 3 个列（`qty` INT、`price` DECIMAL、`note` VARCHAR 含部分 NULL），均带主键范围过滤，逐次执行并回滚，结果数据集完全一致（抽样 200 行内容比对相同）：

| 批大小 N | CASE 绑定参数数 `N×(2K+1)` | 派生表参数数 `N×(K+1)` | CASE 平均耗时（含 SQL 预编译） | 派生表平均耗时（含 SQL 预编译） |
|---|---|---|---|---|
| 50 | 350 | 200 | ~7.7 ms | ~7.4 ms |
| 200 | 1,400 | 800 | ~11.1 ms | ~12.6 ms |
| 500 | 3,500 | 2,000 | ~17.1 ms | ~15.8 ms |
| 1000 | 7,000 | 4,000 | ~38.5 ms | ~25.1 ms |
| 2000 | 14,000 | 8,000 | ~72.6 ms | ~47.3 ms |

结论：

1. **小批量差异不明显**：N≤500（当前默认 `batchSize()` 范围）时两者耗时相近，CASE 没有性能瓶颈。
2. **大批量参数规模优势明显**：派生表参数数为 `N×(K+1)` 且天然只匹配派生表内的行（不需要末尾 `IN` 再绑一遍主键），列多时单块可容纳更多行。MySQL 单条预处理语句占位符上限为 65,535，core 的 `Sql.Bind.MAX = 30000` 预算对两种策略都安全。
3. **空值类型推断**：`UPDATE t JOIN (SELECT ? AS id, ? AS price, ... UNION ALL ...) d` 在首行参数为 `NULL`、后续行为 `BigDecimal`/字符串时，实测类型推断与写入结果正确（与 PG `VALUES` 全 NULL 需要显式 cast 的问题不同）。
4. **行数语义一致**：两者底层都是普通 UPDATE，`useAffectedRows` 对未变化行的计数规则相同；若将来提供派生表策略，仍需遵守「同一数据集结果一致且经业务库压测」的前提，不宜未经验证直接替换默认值。

因此 0.3 **默认继续使用 CASE**，上述数据作为后续可选派生表策略的基线。

## 5. 验证方式

```bash
# 无数据库：只运行预览、参数绑定、校验和 databaseId 防护测试
mvn -B test

# 连接 MySQL 8.4 测试库（在临时表上执行，会话内回滚）
export LESS_JDBC_URL='jdbc:mysql://127.0.0.1:3306/less_test?sslMode=DISABLED&allowPublicKeyRetrieval=true'
export LESS_USER=less LESS_PASSWORD=local_test
mvn -B -pl mybatis-less-core,mybatis-less-mysql -am test
```

`mybatis-less-mysql` 的数据库测试优先读取可选环境变量 `LESS_MYSQL_JDBC_URL`，未设置时读取 `LESS_JDBC_URL`；仅当最终 URL 以 `jdbc:mysql:` 开头时才执行集成用例，因此 CI 在 PG 数据源下运行全仓 `mvn test` 时会安全跳过 MySQL 数据库用例。CI 的 MySQL 8.4 任务也已更新为同时运行 `mybatis-less-core` 和 `mybatis-less-mysql`。
