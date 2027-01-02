# MyBatis-Less 单表设计评审

**建议先交付一套能独立使用的单表 API，再用两个可选插件优化 SQL。** 业务代码只依赖 `LessMapper` 时，换数据库无需改调用。显式使用冲突处理、整行回传等专有能力时，由业务选择对应的扩展接口。

本文依据 [main 的 eba4276](https://github.com/tianmaoyu/mybatis-less/tree/eba4276aa41f3cf7731b8bcf8a8db9b0c62e474d) 评审。以下 Java 代码是拟定接口，SQL 样例可独立运行。原型已归档到 Git 历史。当前模块、已支持的接口和测试方法见 [README](../README.md)。

## 1. 先看调用端

在原有 MyBatis Mapper 上加一个父接口即可。已有的 XML、注解方法、自定义 ResultMap、事务边界继续归项目管理。首版支持单表、单主键和 JavaBean 实体，不引入通用 Service 层。

```java
public interface StockMapper extends LessMapper<Stock, Long> {
    // 继续使用原有 XML 中的 join、报表和特殊查询
    List<StockReport> reportByWarehouse(@Param("warehouseId") long warehouseId);
}
```

假定 `Stock` 映射到 `stock`，`id` 为全局唯一主键，`warehouseId` 映射到 `warehouse_id`。同仓库的物料编码唯一。以下示例中，数量字段为 `Integer`，仓库和主键为 `Long`。

```java
Page<Stock> page = stockMapper.query()
    .where(Stock::getWarehouseId).eq(warehouseId)
    .and(Stock::getMaterialCode).eqIfPresent(materialCode)
    .and(Stock::getAvailableQty).gt(0)
    .orderByDesc(Stock::getAvailableQty)
    .page(1, 20);
```

`eqIfPresent` 只跳过 `null`，空串是否当作未填由业务处理。强制条件如仓库、货主一律使用 `eq`，入参为空即报错。页码从 1 开始。主排序字段有重复时自动追加主键，保证数据不变时翻页顺序稳定。

```java
if (qty <= 0) throw new IllegalArgumentException("扣减量必须大于零");

int changed = stockMapper.update()
    .decrement(Stock::getAvailableQty, qty)
    .where(Stock::getWarehouseId).eq(warehouseId)
    .and(Stock::getId).eq(stockId)
    .and(Stock::getAvailableQty).ge(qty)
    .execute();
```

把检查和扣减放在一个 UPDATE 内。返回 0 只说明没有成功扣减，不能据此区分库存不足、记录缺失或仓库不匹配。以下为 MyBatis 绑定参数前的 SQL 形状。

```sql
UPDATE stock SET available_qty = available_qty - #{p0}
WHERE warehouse_id = #{p1} AND id = #{p2} AND available_qty >= #{p3}
```

```java
stockMapper.insert(row);
stockMapper.insertBatch(rows);
Stock rowById = stockMapper.selectById(101L);
List<Stock> items = stockMapper.selectByIds(ids);

stockMapper.updateBatchById(rows)
    .set(Stock::getAvailableQty)
    .execute();                          // 每行取自己的值，仅更新这一列

stockMapper.delete()
    .where(Stock::getWarehouseId).eq(warehouseId)
    .and(Stock::getId).in(ids)
    .execute();
```

按 ID 的快捷方法只包含主键条件。需要仓库隔离时用带仓库谓词的写法，或使用已有的 MyBatis 权限方案。基础版不自动添加权限条件。

## 2. 从仓库里保留什么

根项目是 `packaging=pom`，只聚合了 `lambda` 和 `lambda2`。根目录 `src/main/java` 下还有三组实验代码。常规 Maven 聚合构建不会把这些根目录类打进子模块。因此即使两个子模块能构建，也不能说明根目录示例可以运行。

| 位置 | 观察与重设计 |
|---|---|
| [lambda/SQL.java](https://github.com/tianmaoyu/mybatis-less/blob/5e6702639fdf9615404afc9999218a13b754e2ab/lambda/src/main/java/org/example/lambda/SQL.java#L180-L203) | 保留 `where(getter).eq(value)`。当前比较符各自写入 WHERE 并拼入值，和 AND 组合后 SQL 无效。让比较符只登记条件，统一渲染一次 WHERE。 |
| [lambda/SQL.java 的插入](https://github.com/tianmaoyu/mybatis-less/blob/5e6702639fdf9615404afc9999218a13b754e2ab/lambda/src/main/java/org/example/lambda/SQL.java#L142-L159) | `build()` 会改写原先的缓冲区，重复构建出现两段 VALUES。每次渲染使用新的缓冲区和参数序列。 |
| [lambda/ext.md](https://github.com/tianmaoyu/mybatis-less/blob/5e6702639fdf9615404afc9999218a13b754e2ab/lambda/src/main/java/org/example/lambda/ext.md) | 保留分组构想。用子条件组保存括号，明确区分组之间与组内的逻辑运算。 |
| [lambda2/SQL.java](https://github.com/tianmaoyu/mybatis-less/blob/5e6702639fdf9615404afc9999218a13b754e2ab/lambda2/src/main/java/org/example/SQL.java#L42-L74) | 表名、列名仍是占位文字，`#{M-01}` 把值当成参数名。合并到一套元数据和参数绑定逻辑。 |
| [FieldGetter](https://github.com/tianmaoyu/mybatis-less/blob/5e6702639fdf9615404afc9999218a13b754e2ab/src/main/java/org/example/FieldGetter.java) 与 [FieldResolver](https://github.com/tianmaoyu/mybatis-less/blob/5e6702639fdf9615404afc9999218a13b754e2ab/src/main/java/org/example/FieldResolver.java#L11-L45) | 前者已有 JavaBeans 首字母处理。后者按函数接口查实体字段，异常时退回字段名，容易漏掉自定义列名。应从 Mapper 实体类型出发解析 getter。 |
| [QueryBuilder](https://github.com/tianmaoyu/mybatis-less/blob/5e6702639fdf9615404afc9999218a13b754e2ab/src/main/java/org/example/QueryBuilder.java#L49-L130) | 直接创建 MySQL 连接、手写结果映射，且生成 SQL 时各项以 AND 连接、没有输出分页。删除这条执行路径，交给 MyBatis。 |
| [org/deml/WhereBuilder](https://github.com/tianmaoyu/mybatis-less/blob/5e6702639fdf9615404afc9999218a13b754e2ab/src/main/java/org/deml/WhereBuilder.java#L27-L54) | `and` 和 `or` 保存条件时没有保留区别。合并到统一条件模型。 |
| [根目录 Main](https://github.com/tianmaoyu/mybatis-less/blob/5e6702639fdf9615404afc9999218a13b754e2ab/src/main/java/org/example/Main.java) 和 [SQL](https://github.com/tianmaoyu/mybatis-less/blob/5e6702639fdf9615404afc9999218a13b754e2ab/src/main/java/org/example/SQL.java#L15-L23) | Main 中的插入回传、按列批量更新、数据库内加减值得保留为验收场景。SQL 有重复声明。多表 JOIN、DTO 联查、任意函数表达式仍由原生 MyBatis 处理。 |
| [pom.xml](https://github.com/tianmaoyu/mybatis-less/blob/5e6702639fdf9615404afc9999218a13b754e2ab/pom.xml) | 根 POM 继承链会把 MySQL 驱动、JPA、编译期 JUnit 等带入新模块。保留旧模块的依赖，新增模块使用独立父 POM 或先把原型依赖下移。 |

### 本地复现

用原型中的 SQL、SFunction、LambdaUtils 搭配最小 Stock 实体运行。为隔离依赖，测试使用仅作编译用的 Jakarta 注解声明，没有连接数据库，也没有运行全仓 Maven 构建。以下是三处原始输出。

```text
SELECT * FROM stock WHERE WarehouseId = 1 AND  WHERE MaterialCode = 'O'Reilly'
INSERT INTO stock (MaterialCode) VALUES (#{MaterialCode}) (MaterialCode) VALUES (#{MaterialCode})
SELECT column_name FROM table_name WHERE column_name = #{M-01}
```

第一个案例还返回空参数表。新实现的验收要求是 SQL 文本不含 `O'Reilly`，参数表独立保存原值，重复渲染结果相同。

## 3. 三个发布包，一套业务接口

| Maven 模块 | 必须提供 | 不负责 |
|---|---|---|
| `mybatis-less-core` | `LessMapper<T, ID>`、Getter、实体映射、条件、参数、单表 CRUD、批量操作、分页、MyBatis Provider、默认 SQL | 创建连接、管理事务、扫描 Spring Bean、安装全局拦截器 |
| `mybatis-less-postgresql` | PostgreSQL 标识符、批量更新策略、显式 `PgMapper` 扩展 | 复制核心的条件构建、分页、实体解析 |
| `mybatis-less-mysql` | MySQL 标识符、批量更新策略、显式 `MySqlMapper` 扩展 | 引入 PG 代码、改变核心 API 的返回语义 |

两个插件都只向下依赖 core。建议以 Java 17、MyBatis 3.5.19 作为第一组验证基线。core 只直接依赖 MyBatis，应用自行选择 JDBC 驱动、连接池和事务管理。第一版不单独拆出 Starter、注解包或公共工具包。

**仅引入 core 就要能工作。** 默认实现面向 PG 与 MySQL 都能接受的 SQL 子集，使用小写、非保留字、下划线标识符和 `LIMIT ... OFFSET ...`。不宣称支持任意数据库。存在大小写敏感名称或保留字时，要求显式选用对应插件，禁止默默改名。

### 如何选择数据库

1. 复用 MyBatis `databaseIdProvider`，以每个 `SqlSessionFactory` 的配置为准。原项目已定义 `databaseId` 时优先沿用，避免影响已有 XML 语句。
2. 插件通过 Java `ServiceLoader` 暴露无状态方言。注册表按类加载器保存可用实现，Provider 每次根据 `ProviderContext.getDatabaseId()` 选择。缓存实体元数据时不缓存某个数据库的引号或 SQL。
3. 无插件走通用模式。已安装插件但缺少数据库标识、标识不匹配或重复注册时给出明确配置错误，避免默认取第一个。专有方法在错误的数据源上必须拒绝执行。
4. 同时使用 PG 和 MySQL 时，首版约定两个 `SqlSessionFactory`，分别扫描所属 Mapper。单个工厂动态切换不同数据库产品的情况另行设计。

```xml
<databaseIdProvider type="DB_VENDOR">
    <property name="PostgreSQL" value="postgresql"/>
    <property name="MySQL" value="mysql"/>
</databaseIdProvider>
```

插件接口先收敛到三件事。`quote` 只接收已经验证的单段标识符，批量上限由参数数量与配置共同决定。分页在两库中可共用，暂不抽象。具体类型名可在编码时调整。

```java
public interface Dialect {
    String databaseId();
    String quote(Identifier name);
    default BatchUpdateStrategy batchUpdate() { return BatchUpdateStrategy.CASE; }
}
```

专有的写入回传和冲突处理通过扩展 Mapper 的独立 Provider 提供。不要让每个方言都实现一长串实际上并不支持的方法。

## 4. 基础版的行为约定

| 操作 | 入口及返回值 | 边界 |
|---|---|---|
| 查询 | `selectById`、`selectByIds`、`query().list()`、`one()`、`count()`、`exists()` | `selectById` 无记录返回 null。`one` 最多查两行，0 行返回 Optional.empty，超过 1 行抛错。`exists` 只查是否存在。 |
| 条件 | `eq/ne/gt/ge/lt/le/in/between/like/isNull/isNotNull`、`eqIfPresent` | `eq(null)`、`ne(null)` 拒绝，显式使用空值操作。空 IN 生成恒假条件，含 null 的集合拒绝。LIKE 的模式仍是绑定值。 |
| 新增 | `insert(row)`、`insertBatch(rows)` | 默认写入可插入列，普通 null 绑定为 SQL NULL。标注数据库生成的主键列省略，不能混用手填和自动生成。需要默认值的其他列用显式列清单或原生 SQL。 |
| 更新 | `update().set(...).setNull(...).execute()`、`increment/decrement` | 只改明确列出的字段，禁止更新主键。拒绝重复赋值、空 SET 和无有效条件的 UPDATE。增减量只接受数值。 |
| 批量更新 | `updateBatchById(rows).set(getter).execute()` | 只改指定列，列值来自每行实体，包含显式选中的 null。主键缺失、同批重复主键、未选列全部提前拒绝。 |
| 删除 | `deleteById`、`deleteByIds`、`delete().where(...).execute()` | 无有效条件时拒绝。空 ID 集合直接返回 0。普通删改返回驱动报告的行数，不把它当作跨数据库一致的业务成功数。 |
| 分页 | `page(number, size)`、`slice(number, size)` | Page 查总数和记录，Slice 多取一条判断 hasNext。页参数必须为正，偏移量使用 long 并检查溢出。总数与数据为两条语句，强一致快照交给事务。 |

### 从 Getter 到 MyBatis

- 保留一个 `Getter<T,V> extends Function<T,V>, Serializable`。`where` 返回携带 V 的比较步骤，因此 `where(Stock::getAvailableQty).ge("3")` 应无法编译。只支持实体的普通 getter 方法引用，拒绝捕获变量、计算型 lambda 和非映射字段。
- 约定类名及属性名转小写下划线，`id` 为默认主键。允许 `@Table`、`@Id`、`@Column`、`@Ignore` 覆盖。支持继承字段，过滤 static、transient 和合成字段。每种实体只解析一次，重名映射和复合主键在初始化时报错。查询列根据映射生成别名，保证自定义列能映射回属性。
- 构建器只保存投影、赋值、条件组、排序、分页。每次调用 `query/update/delete` 获得独立对象。终结方法冻结请求快照。count 和 list 使用同一批过滤条件，各自创建渲染缓冲区，count 不带排序和分页。
- 用 MyBatis 默认接口方法组织调用，实际映射方法使用 `@SelectProvider`、`@UpdateProvider`、`@InsertProvider`、`@DeleteProvider`。将请求作为 `@Param("spec")` 传入，Provider 从 `ProviderContext.getMapperType()` 解析实体类型。对实际参数 Map 分配 `p0`、`p1` 等独立名字。每次渲染顺序固定，同一列出现多次也不覆盖。
- 标识符只能来自已验证的实体元数据，方向和运算符使用枚举。值始终通过 `#{...}` 交给 MyBatis 和 TypeHandler。禁止暴露 `rawSql`、`last(String)`、字符串列名和任意表达式入口。
- 只处理本库的映射方法。已有 XML 和注解 SQL 原样执行。接入前检查同名 Mapper 方法冲突，避免按方法名定位语句时被覆盖。首版按普通执行器定义即时行数语义，不在业务事务中偷偷切换到 `ExecutorType.BATCH`。

### 条件分组的例子

```java
stockMapper.query()
    .where(Stock::getWarehouseId).eq(1L)
    .andGroup(g -> g.where(Stock::getMaterialCode).eq("M-01")
                    .or(Stock::getMaterialCode).eq("M-02"))
    .list();
```

期望得到 `warehouse_id = #{p0} AND (material_code = #{p1} OR material_code = #{p2})`。分组必须保留括号，避免第二个物料条件把其他仓库的记录也查出来。条件组内支持继续嵌套。可选条件全部跳过时删除空组及其连接词，最终判空后再决定是否允许写入。

## 5. 哪些差异应该进插件

| 能力 | 基础版 | PostgreSQL 插件 | MySQL 插件 |
|---|---|---|---|
| 列名和表名 | 受限的普通标识符 | 双引号，schema 和表名分别处理 | 反引号，database 和表名分别处理 |
| 分页、批量新增、批量删除 | LIMIT/OFFSET、多行 VALUES、主键 IN | 复用 | 复用 |
| 每行不同值的批量更新 | CASE + 主键范围 | UPDATE FROM VALUES | UPDATE JOIN 派生表，或保留 CASE |
| 插入后的返回值 | 影响行数 | `insertReturning(row)` 返回数据库实际写入的实体 | `insertWithGeneratedKey(row)` 返回行数，主键回写实体 |
| 冲突处理 | 暂不提供统一 saveOrUpdate | `onConflict(...)` 显式指定冲突目标 | `onDuplicateKeyUpdate(...)` 遵循主键或唯一键冲突规则 |

**为什么冲突处理不能强行统一？** 假设库存表除了主键，还有 `(warehouse_id, material_code)` 唯一约束。导入时误传了别的记录的主键，但仓库和物料编码是新的。PG 指定业务键作为冲突目标时，主键冲突仍会报错。MySQL 的重复键更新可能改掉主键对应的旧行。两个插件必须各自表达调用者意图，禁止先查后写模拟原子操作。

PG 的 DML RETURNING 建议用 `@SelectProvider(affectData = true)`，配合刷新缓存、禁用该方法查询缓存，测试事务回滚。MySQL 回填自增主键走 MyBatis `useGeneratedKeys` 和 `keyProperty`。首版只承诺单行回填，不假设批量返回顺序等于输入顺序。

### 批量更新的取舍

以按主键更新 N 行、每行 K 列为例。通用 CASE 每列重复绑定一组主键和值，最后再绑定 IN，约需 `N × (2K + 1)` 个参数。PG 的 VALUES 和 MySQL 的派生表表达同样的行集约需 `N × (K + 1)` 个参数。这只是参数量比较，不能推断哪个更快。

- 第一版先交付 CASE。只有同一数据集的结果一致、并经过压测后，专用策略才可成为默认值。PG 需要覆盖某列全为 NULL 时的类型推断，MySQL 要检查语句大小和派生表开销。
- 调用层先检查完整输入的主键、列集合和空值，再按配置上限与参数预算分块。按稳定主键顺序处理，降低相反加锁顺序的机会。空批次不发 SQL，普通批量写返回各块驱动行数的 long 合计。
- 不主动提交、不另建连接。需要整体原子性时由调用方用同一事务覆盖全部分块，任一块失败向外抛错。验收时必须模拟第二块失败并确认第一块回滚。

## 6. 开发顺序和验收

| 里程碑 | 开发内容 | 通过条件 |
|---|---|---|
| 0.1 基础版 | 独立 core，先实现查询、更新和 MyBatis 调用，再补齐单表 CRUD、分组、分页与批量 | 不装任何插件，在 PG 和 MySQL 各跑一次相同的 Mapper 测试。旧 XML 与新方法同事务回滚。验证更新保护、同列多次绑定、特殊字符、空集合、并列分页与批次失败。 |
| 0.2 PostgreSQL | 插件发现、名称引用、批量更新、RETURNING、指定冲突目标 | 原有业务 Mapper 无修改通过 0.1 测试。专有测试验证错选数据源报错、类型推断、约束冲突、回传和回滚。 |
| 0.3 MySQL | 插件、主键回写、重复键更新、评估派生表方案 | MySQL 8.4 + InnoDB 通过通用测试。验证多唯一键、未改变值时的行数、空值和事务边界。（已交付于 `mybatis-less-mysql`，调用方式与实测见 [README MySQL 章节](../README.md#mysql-专用扩展) 与 [docs/mysql.md](mysql.md)；标识符引用通过 `ColumnDialect.table/column` 钩子实现。） |
| 双数据源与迁移 | 一个应用中同时配置两套工厂，逐个迁移库存、收货单等简单 Mapper | 并发执行两套 Mapper 不串方言。移除插件后公共接口仍可在约定的表结构上运行。最后再归档旧原型。 |

首个试点建议从库存查询和条件扣减入手。分页返回、原生 XML 统计、扣减和回滚都通过，再迁移其他表。不要一次替换整个项目的 Mapper。

### 本次验证范围

两份脚本使用同一组库存数据，采用临时表和事务回滚，只演示 SQL 语义，未接入 Java Mapper。请在独立测试库中以新连接运行，遇错立即停止。脚本数据为常量，正式 Provider 必须绑定参数。

| 脚本 | 验证状态 |
|---|---|
| [PostgreSQL](sql/postgresql.sql) | 在本地 PostgreSQL 19.0 的 PGEE 0.3.0-rc1 构建上执行通过。通用 CASE 与专用更新都得到 6、7、8，第二页返回 102，重复扣减仅成功一次，业务键冲突回传 101，批删后保留 103，回滚后 0 行。社区版仍需跑集成测试。 |
| [MySQL](sql/mysql.sql) | 目标为 MySQL 8.4 InnoDB。已在 Docker MySQL 8.4.13（InnoDB）实测通过：5 项检查均为 1，回滚后 `less_stock` 为 0 行。 |

```bash
psql -X -v ON_ERROR_STOP=1 -d less_test -f docs/sql/postgresql.sql
mysql --database=less_test < docs/sql/mysql.sql
```

通用 CASE 的检查在回退保存点前完成。最终预期显示 5 条检查记录，全部为 1，事务回滚后库存行数为 0。脚本不覆盖 MyBatis 代理、真实 JDBC 参数类型、并发和性能。

### 参考资料

- [MyBatis Java API](https://mybatis.org/mybatis-3/zh_CN/java-api.html) · [数据库厂商标识](https://mybatis.org/mybatis-3/zh_CN/configuration.html#databaseIdProvider) · [ProviderContext](https://mybatis.org/mybatis-3/apidocs/org/apache/ibatis/builder/annotation/ProviderContext.html)
- [PostgreSQL INSERT](https://www.postgresql.org/docs/current/sql-insert.html) · [UPDATE](https://www.postgresql.org/docs/current/sql-update.html)
- [MySQL 8.4 重复键更新](https://dev.mysql.com/doc/refman/8.4/en/insert-on-duplicate.html) · [UPDATE](https://dev.mysql.com/doc/refman/8.4/en/update.html)
