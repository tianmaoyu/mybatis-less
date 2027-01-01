# mybatis-less

基于原生 MyBatis 的轻量单表操作。目标是让常用的增删改查、分页与批量操作可以用 Java 方法引用表达，复杂 SQL 继续使用现有 Mapper 和 XML。

**本分支为设计评审稿。** 现有原型保持不变，三个新模块尚未发布。

- [仓库评审、基础版接口与 PostgreSQL / MySQL 插件设计](docs/core-dialects.md)
- [PostgreSQL 验证脚本](docs/sql/postgresql.sql)
- [MySQL 验证脚本](docs/sql/mysql.sql)
