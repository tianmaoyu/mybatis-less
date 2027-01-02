# MyBatis-Less 1.0.0 升级说明

本次将 0.4 至 0.12 的计划合入同一个 1.0.0 源码版本。三个 Maven 模块请同时升级并重新编译业务代码。安装方式见 [README](../README.md)。单表 Lambda 接口与已有 MyBatis XML 可以并用，事务仍由应用负责。

## 0.4 条件、锁定读和参数预算

- 未完成的比较、空写入条件、未完成的单条和批量 SET 在发送语句前失败。主键或版本必须生效时，用 `eq`，其他 OR 条件放进 `and(g -> ...)`。
- `first()` 返回首行，`one()` 检查唯一性，禁止用 `limit(1)` 隐藏重复行。只投影 SQL NULL 时，实体查询保留行，标量 `value()` 返回空 Optional。
- `forUpdate()` 禁止与页码分页、切片、游标、聚合、count、exists、DISTINCT 和非零 OFFSET 组合。选择一条待办用 `first()`，锁定唯一记录用主键等值和 `one()`。MySQL 8 与 PostgreSQL 的锁定读均跳过 MyBatis 缓存。调用者负责在事务内完成后续处理。
- 每条语句最多 30,000 个 JDBC 占位符。SET、条件、审计字段和重复引用都计数。分块以参数上限和 `batchSize()` 为准。超过上限的单条语句会被拒绝。

## 0.5 单条乐观锁和安全扣减

```java
mapper.update()
    .decrementIfEnough(Stock::getAvailableQty, qty)
    .increment(Stock::getRevision, 1)
    .where(Stock::getId).eq(id)
    .and(Stock::getRevision).eq(expected)
    .executeOrThrow();
```

主键和版本均为普通条件。版本比较不会自动递增。扣减量须为同类型正整数或正 BigDecimal，余额判断与扣减在一条 UPDATE 中执行。单条 `executeOrThrow()` 要求顶层主键等值且无顶层 OR。影响行数不等于 1 时抛出 IllegalStateException，零行可能表示记录不存在、版本过期或余额不足。若业务需要自行判断，使用 `execute()`。

## 0.6 批量回传和跳过无变化记录

```java
var ids = pg.updateFrom(lines)
    .on(Stock::getId, Line::id)
    .set(Stock::getAvailableQty, Line::qty)
    .increment(Stock::getRevision, 1)
    .where(Stock::getRevision).eq(Line::revision)
    .ifChanged()
    .returning(Stock::getId);
```

PostgreSQL 可回传实体或单列，结果按实际命中的行汇总，顺序不保证。按键核对结果，勿与输入逐位置配对。MySQL 可使用 `ifChanged().execute()`。批量更新用 NULL 安全比较判断业务列变化，自动填充列、与逐行等值条件同列的固定增量不参与判断。普通单条更新中的算术操作本身计入变化。严格行数检查与跳过无变化行同时使用时，跳过的行会造成行数不符。跨块原子性需要外层事务。

## 0.7 PostgreSQL 数组绑定

```java
var rows = pg.select().where(Stock::getId).in(ids).list();
pg.insertInto().values(stocks).unnest().execute();
pg.insertInto().values(stocks).unnest()
    .onConflict(Stock::getId)
    .doUpdate(Stock::getAvailableQty).ifChanged().execute();
```

PgMapper 对至少 64 个元素的受支持标量集合自动使用 `= ANY(?)`。小集合及不支持的类型保留原绑定方式。空 IN 匹配零行，空 NOT IN 被拒绝。数组 INSERT 每块每列一个参数，支持 JSONB 对象，冲突条件和审计参数另计。逐行 DEFAULT、原生数组列或自定义标量处理器请用默认 VALUES。UNNEST 检测到逐行 DEFAULT 会在第一块写入前拒绝。

## 0.8 字段表达式与复合游标

```java
mapper.update()
    .set(Stock::getAvailableQty).to(Stock::getTotalQty).minus(Stock::getFrozenQty).greatest(0)
    .where(Stock::getFrozenQty).le(Stock::getTotalQty)
    .and(Stock::getWarehouseId).eq(warehouseId)
    .execute();

var q = mapper.select().where(Stock::getWarehouseId).eq(warehouseId)
    .orderBy(Stock::getCreateTime).desc().orderBy(Stock::getId).desc();
var first = q.seek(null, 50);
if (first.hasNext()) {
    var second = q.seek(first.nextCursor(), 50);
}
```

示例假定实体另有 `totalQty` 和 `createTime`。计算按调用顺序加括号，支持 `plus/minus/multiply/divide/coalesce/greatest/least`。操作数类型须与目标字段相同，除法和 NULL 行为遵循数据库。批量更新的比较右侧方法引用优先表示输入行字段。

`seek` 仅遍历所有排序键均非 NULL 的记录。投影必须包含全部排序列，最后一列为主键。方向一致使用元组比较，混排使用逐列比较。保持筛选与排序不变，直接传回上一页游标。排序字段在读取期间变化时，跨页一致性取决于事务快照。单主键升序仍可用 `cursor`。

## 0.9 Map、聚合与 JSONB 投影

```java
var byId = mapper.select().mapBy(Stock::getId);
var codes = mapper.select(Stock::getId, Stock::getCode).mapBy(Stock::getId, Stock::getCode);
var groups = mapper.select().groupByKey(Stock::getWarehouseId);
var counts = mapper.select().groupBy(Stock::getWarehouseId).count();
var totals = mapper.select().groupBy(Stock::getWarehouseId).sum(Stock::getAvailableQty);
var color = PgJson.jsonb(Material::getAttrs).get(MaterialAttrs::color);
var colors = materialMapper.select(color).orderBy(Material::getId).asc().values();
```

`mapBy` 按查询顺序建表，遇重复键报错。键和值必须包含在投影中。`groupByKey` 在内存中分组，`groupBy` 由数据库聚合，支持 count、sum、avg，分组键需与 JDBC 返回的 Java 类型一致。JSONB 单路径投影只读取指定值，可返回标量、对象、对象列表，保留结果中 NULL 的位置。原有 `patch` 和 `jsonb` 两种写法继续可用。

## 0.10 PostgreSQL 原子领取与限量删除

```java
var jobs = tasks.update().set(Task::getStatus, "RUNNING")
    .where(Task::getStatus).eq("WAIT")
    .orderBy(Task::getPriority).desc().orderBy(Task::getId).asc()
    .limit(10).skipLocked().returning();

int removed = tasks.delete().where(Task::getStatus).eq("DONE")
    .orderBy(Task::getId).asc().limit(5000).execute();
```

在同一条语句中按顺序选取并锁定主键，再修改同表数据。必须有 WHERE，自动补主键作为稳定排序列。锁在事务结束时释放。空返回可能表示其他工作线程暂时持锁。任务后续执行仍需应用自行处理幂等、超时和重试。

## 0.11 核心与插件

- Mapper 元数据与无引号实体投影按模型复用。实体和 JSONB 共享按 Lambda 类缓存的 getter 方法，Jackson 属性映射按 codec 隔离。缓存不保存请求对象或用户值。
- PostgreSQL 的数组、JSONB、限量写入和 MySQL 的标识符、NULL 安全比较由方言实现。核心运行依赖仍只有 MyBatis。
- 可选 `io.github.tianmaoyu.less.plugin.SqlObserver` 通过 MyBatis `Configuration.addInterceptor(new SqlObserver(sink))` 注册，也可作为 Spring Bean。仅上报 StatementHandler 的 query/update 方法、占位符数、耗时、行数和成功标记。不会采集 SQL 正文或参数值。若注册到共享配置，也会覆盖同一配置下的其他 MyBatis 语句。

## 0.12 Spring Boot 与性能验证

[BootIntegrationTest](../mybatis-less-core/src/test/java/io/github/tianmaoyu/less/boot/BootIntegrationTest.java) 使用真实 Spring Boot 上下文、Mapper 扫描、连接池、事务模板和临时表。Boot 与日志版本只在测试范围生效。

在独立测试库配置 README 中的三个环境变量。按数据库分别执行以下命令，在输出中搜索 `LESS_BENCH`。

```bash
mvn -B -ntp -pl mybatis-less-core,mybatis-less-postgresql -am test
mvn -B -ntp -pl mybatis-less-core,mybatis-less-mysql -am test
```

每轮 5,000 行，每块 500 行，预热 2 轮、统计 10 轮。计时涵盖 SQL 生成、参数绑定和数据库执行，行数核对和回滚在计时区间外。PostgreSQL 另用同一张表和同一批输入交替运行 VALUES 与 UNNEST。以 [CI 样本](https://github.com/tianmaoyu/mybatis-less/actions/runs/53244574983) 为例，五列每块绑定数从 2,500 降到 5，中位耗时分别为 27.46 ms、20.45 ms。共享运行器、临时表和回滚测试的结果仅适合回归对照，不代表生产吞吐量。

## 1.0 API 兼容范围

[声明基线](api-1.0.txt) 记录三个模块公开及受保护的源码声明。CI 会检查旧声明是否仍在，允许新增。此检查不能代替二进制兼容性或业务语义测试。升级时请特别检查条件分组、锁定读、字段类型与执行行数。发布物以仓库中的 Maven 源码为准。
