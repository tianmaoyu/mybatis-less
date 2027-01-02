package io.github.tianmaoyu.less.mysql;

import io.github.tianmaoyu.less.*;
import java.lang.reflect.Proxy;
import java.math.BigDecimal;
import java.sql.*;
import java.time.LocalDateTime;
import java.util.*;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import org.apache.ibatis.datasource.unpooled.UnpooledDataSource;
import org.apache.ibatis.executor.keygen.Jdbc3KeyGenerator;
import org.apache.ibatis.exceptions.PersistenceException;
import org.apache.ibatis.mapping.BoundSql;
import org.apache.ibatis.mapping.Environment;
import org.apache.ibatis.mapping.MappedStatement;
import org.apache.ibatis.session.*;
import org.apache.ibatis.transaction.jdbc.JdbcTransactionFactory;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

@SuppressWarnings("unchecked")
class MySqlMapperTest {
    // ---------- Entities and mappers ----------

    @Table("less_mysql_product")
    public static class Product {
        @Id(generated = true) public Long id;
        public String code;
        public Long warehouseId;
        public String sku;
        public Integer qty;
        public String note;
        @Column(defaultIfNull = true) public String tag;
        public Long createId;
        public String createName;
        public Long updateId;
        public LocalDateTime updateTime;

        public Product() {}
        public Product(String code, long warehouseId, String sku, int qty) {
            this.code = code;
            this.warehouseId = warehouseId;
            this.sku = sku;
            this.qty = qty;
        }

        public Long getId() { return id; }
        public String getCode() { return code; }
        public Long getWarehouseId() { return warehouseId; }
        public String getSku() { return sku; }
        public Integer getQty() { return qty; }
        public String getNote() { return note; }
        public String getTag() { return tag; }
        public Long getCreateId() { return createId; }
        public String getCreateName() { return createName; }
        public Long getUpdateId() { return updateId; }
        public LocalDateTime getUpdateTime() { return updateTime; }
    }

    @Table("less_mysql_product")
    public static class ExplicitRow {
        @Id public Long id;
        public String code;
        public Long warehouseId;
        public String sku;
        public Integer qty;
        public String note;
        public Long createId;
        public String createName;
        public Long updateId;
        public LocalDateTime updateTime;
        public Long getId() { return id; }
        public String getCode() { return code; }
        public Long getWarehouseId() { return warehouseId; }
        public String getSku() { return sku; }
        public Integer getQty() { return qty; }
        public String getNote() { return note; }
        public Long getCreateId() { return createId; }
        public String getCreateName() { return createName; }
        public Long getUpdateId() { return updateId; }
        public LocalDateTime getUpdateTime() { return updateTime; }
    }

    public interface ProductMapper extends MySqlMapper<Product, Long> {
        AtomicLong USER = new AtomicLong(7);
        AtomicInteger TICKS = new AtomicInteger();
        AtomicInteger BATCH = new AtomicInteger(500);
        LocalDateTime BASE = LocalDateTime.of(2027, 1, 1, 12, 0);
        FillRules RULES = FillRules.builder()
                .audit(USER::get, () -> "U" + USER.get(), () -> BASE.plusSeconds(TICKS.incrementAndGet()))
                .build();
        @Override default FillRules fillRules() { return RULES; }
        @Override default int batchSize() { return BATCH.get(); }
    }

    public interface ExplicitProductMapper extends MySqlMapper<ExplicitRow, Long> {
        @Override default FillRules fillRules() { return ProductMapper.RULES; }
        @Override default int batchSize() { return ProductMapper.BATCH.get(); }
    }

    @Table("less_mysql_int_item")
    public static class IntItem {
        @Id(generated = true) @Column("item_id") public Integer itemId;
        public String label;
        public IntItem() {}
        public IntItem(String label) { this.label = label; }
        public Integer getItemId() { return itemId; }
        public String getLabel() { return label; }
    }
    public interface IntItemMapper extends MySqlMapper<IntItem, Integer> {}

    @Table("less_mysql_plain")
    public static class PlainItem {
        public Long id;
        public String label;
        public Long getId() { return id; }
        public String getLabel() { return label; }
    }
    public interface PlainItemMapper extends MySqlMapper<PlainItem, Long> {}
    public interface PlainCoreMapper extends LessMapper<PlainItem, Long> {}

    @Table("order")
    public static class OrderRow {
        public Long id;
        public String key;
        public Integer rank;
        public OrderRow() {}
        public OrderRow(long id, String key, int rank) { this.id = id; this.key = key; this.rank = rank; }
        public Long getId() { return id; }
        public String getKey() { return key; }
        public Integer getRank() { return rank; }
    }
    public interface OrderMapper extends MySqlMapper<OrderRow, Long> {}

    @Table(schema = "shop", value = "order")
    public static class ShopOrder {
        public Long id;
        public Integer rank;
        public Long getId() { return id; }
        public Integer getRank() { return rank; }
    }
    public interface ShopOrderMapper extends MySqlMapper<ShopOrder, Long> {}

    // ---------- Helpers ----------

    private static void resetState() {
        ProductMapper.USER.set(7);
        ProductMapper.TICKS.set(0);
        ProductMapper.BATCH.set(500);
    }

    private static Configuration config() {
        resetState();
        Configuration cfg = new Configuration(new Environment("test", new JdbcTransactionFactory(), new UnpooledDataSource()));
        registerMappers(cfg);
        return cfg;
    }

    private static void registerMappers(Configuration cfg) {
        cfg.addMapper(ProductMapper.class);
        cfg.addMapper(ExplicitProductMapper.class);
        cfg.addMapper(IntItemMapper.class);
        cfg.addMapper(PlainItemMapper.class);
        cfg.addMapper(OrderMapper.class);
        cfg.addMapper(ShopOrderMapper.class);
        cfg.addMapper(PlainCoreMapper.class);
    }

    /** Captures BoundSql from real MyBatis proxies without opening a connection. */
    private static <M> M mapper(Configuration cfg, List<BoundSql> captured, Class<M> type) {
        return mapper(cfg, captured, type, null);
    }

    private static <M> M mapper(Configuration cfg, List<BoundSql> captured, Class<M> type, BiIntAction onInsert) {
        SqlSession session = (SqlSession) Proxy.newProxyInstance(type.getClassLoader(), new Class<?>[]{SqlSession.class},
                (proxy, method, args) -> {
                    if (method.getName().equals("getConfiguration")) return cfg;
                    if (method.getName().equals("selectList")) {
                        var ms = cfg.getMappedStatement((String) args[0]);
                        captured.add(ms.getBoundSql(args[1]));
                        return List.of();
                    }
                    if (method.getName().equals("insert") || method.getName().equals("update") || method.getName().equals("delete")) {
                        var ms = cfg.getMappedStatement((String) args[0]);
                        captured.add(ms.getBoundSql(args[1]));
                        if (onInsert != null) onInsert.run(ms, args[1]);
                        return 1;
                    }
                    throw new AssertionError("Unexpected session call: " + method);
                });
        return cfg.getMapper(type, session);
    }

    @FunctionalInterface
    private interface BiIntAction {
        void run(MappedStatement ms, Object param);
    }

    private static List<Object> boundValues(Configuration cfg, BoundSql sql) {
        var meta = cfg.newMetaObject(sql.getParameterObject());
        return sql.getParameterMappings().stream().map(p -> meta.getValue(p.getProperty())).toList();
    }

    private static Throwable rootCause(Throwable e) {
        Throwable cur = e;
        while (cur.getCause() != null && cur.getCause() != cur) cur = cur.getCause();
        return cur;
    }

    private static String mysqlUrl() {
        String url = System.getenv("LESS_MYSQL_JDBC_URL");
        if (url == null || url.isBlank()) url = System.getenv("LESS_JDBC_URL");
        return url != null && url.startsWith("jdbc:mysql:") ? url : null;
    }

    private static void createTables(Connection conn) throws SQLException {
        try (Statement s = conn.createStatement()) {
            s.execute("""
                CREATE TEMPORARY TABLE IF NOT EXISTS less_mysql_product (
                    id BIGINT AUTO_INCREMENT PRIMARY KEY,
                    code VARCHAR(64) NOT NULL,
                    warehouse_id BIGINT NOT NULL,
                    sku VARCHAR(64) NOT NULL,
                    qty INTEGER NOT NULL CHECK (qty >= 0),
                    note VARCHAR(64) NULL,
                    tag VARCHAR(32) NOT NULL DEFAULT 'tag-db',
                    create_id BIGINT NOT NULL,
                    create_name VARCHAR(64) NOT NULL,
                    update_id BIGINT NULL,
                    update_time TIMESTAMP NULL,
                    UNIQUE KEY uk_product_code (code),
                    UNIQUE KEY uk_product_sku (warehouse_id, sku)
                ) ENGINE=InnoDB
                """);
            s.execute("CREATE TEMPORARY TABLE IF NOT EXISTS less_mysql_int_item ("
                    + "item_id INT AUTO_INCREMENT PRIMARY KEY, label VARCHAR(64) NOT NULL) ENGINE=InnoDB");
            s.execute("CREATE TEMPORARY TABLE IF NOT EXISTS less_mysql_plain ("
                    + "id BIGINT PRIMARY KEY, label VARCHAR(64) NOT NULL) ENGINE=InnoDB");
            s.execute("CREATE TEMPORARY TABLE IF NOT EXISTS `order` ("
                    + "`id` BIGINT PRIMARY KEY, `key` VARCHAR(64) NOT NULL, `rank` INTEGER NOT NULL) ENGINE=InnoDB");
        }
    }

    @FunctionalInterface
    private interface SessionWork {
        void run(SqlSession session) throws Exception;
    }

    private static void withDatabase(String urlSuffix, SessionWork work) throws Exception {
        String base = mysqlUrl();
        assumeTrue(base != null, "Specify LESS_JDBC_URL (jdbc:mysql:...) or LESS_MYSQL_JDBC_URL for MySQL integration");
        String url = urlSuffix == null ? base : base + (base.contains("?") ? "&" : "?") + urlSuffix;
        Configuration cfg = new Configuration(new Environment("mysql", new JdbcTransactionFactory(), new UnpooledDataSource()));
        registerMappers(cfg);
        resetState();
        try (Connection conn = DriverManager.getConnection(url, System.getenv("LESS_USER"), System.getenv("LESS_PASSWORD"))) {
            createTables(conn);
            conn.setAutoCommit(false);
            try (SqlSession session = new SqlSessionFactoryBuilder().build(cfg).openSession(conn)) {
                try {
                    work.run(session);
                } finally {
                    session.rollback();
                }
            }
        }
    }

    // ---------- Non-database tests ----------

    @Test void dedicatedStatementsUseExpectedMyBatisKeyAndCacheOptions() {
        Configuration cfg = config();
        List<BoundSql> captured = new ArrayList<>();
        IntItemMapper m = mapper(cfg, captured, IntItemMapper.class, (ms, param) -> {
            var meta = cfg.newMetaObject(param);
            GeneratedKeyHolder holder = (GeneratedKeyHolder) meta.getValue("holder");
            holder.setValue(42L);
        });
        IntItem row = new IntItem("alpha");
        assertEquals(1, m.insertWithGeneratedKey(row));
        assertEquals(Integer.valueOf(42), row.itemId);
        assertEquals(1, captured.size());
        String sql = captured.get(0).getSql();
        assertTrue(sql.startsWith("INSERT INTO `less_mysql_int_item` ("), sql);
        assertFalse(sql.contains("item_id"), "Generated key column must be omitted: " + sql);
        assertFalse(sql.contains("`label` AS"), "Insert columns are not projections: " + sql);

        MappedStatement ms = cfg.getMappedStatement(IntItemMapper.class.getName() + ".lessInsertGeneratedKey");
        assertInstanceOf(Jdbc3KeyGenerator.class, ms.getKeyGenerator());
        assertArrayEquals(new String[]{"holder.value"}, ms.getKeyProperties());
        assertFalse(ms.isUseCache());
    }

    @Test void plainLessMapperRemainsUnquotedWhileMySqlMapperQuotesEverything() {
        Configuration cfg = config();
        List<BoundSql> captured = new ArrayList<>();
        ShopOrderMapper my = mapper(cfg, captured, ShopOrderMapper.class);
        SqlPreview preview = my.select().where(ShopOrder::getRank).ge(1).orderBy(ShopOrder::getRank).desc().limit(10).preview();
        assertEquals("SELECT `id` AS `id`, `rank` AS `rank` FROM `shop`.`order` WHERE `rank` >= ? ORDER BY `rank` DESC, `id` ASC LIMIT ? OFFSET ?",
                preview.sql());

        PlainCoreMapper plain = mapper(cfg, captured, PlainCoreMapper.class);
        SqlPreview plainPreview = plain.select().where(PlainItem::getLabel).eq("x").preview();
        assertEquals("SELECT id AS id, label AS label FROM less_mysql_plain WHERE label = ?", plainPreview.sql());
    }

    @Test void upsertPreviewUsesRowAliasAndBindsAuditOncePerStatement() {
        Configuration cfg = config();
        ProductMapper m = mapper(cfg, new ArrayList<>(), ProductMapper.class);
        ProductMapper.USER.set(19);
        ProductMapper.TICKS.set(5);
        Product a = new Product("A", 1, "S1", 10);
        Product b = new Product("B", 1, "S2", 20);
        b.note = "keep";

        List<SqlPreview> previews = m.insertInto(Product::getCode, Product::getWarehouseId, Product::getSku,
                        Product::getQty, Product::getNote, Product::getTag)
                .values(List.of(a, b))
                .onDuplicateKeyUpdate(Product::getQty, Product::getNote, Product::getTag)
                .preview();

        assertEquals(1, previews.size());
        SqlPreview p = previews.get(0);
        assertTrue(p.sql().startsWith("INSERT INTO `less_mysql_product` (`code`, `warehouse_id`, `sku`, `qty`, `note`, `tag`, `create_id`, `create_name`) VALUES "), p.sql());
        assertTrue(p.sql().contains(" AS `less_new` ON DUPLICATE KEY UPDATE "
                + "`qty` = `less_new`.`qty`, `note` = `less_new`.`note`, `tag` = `less_new`.`tag`, "
                + "`update_id` = ?, `update_time` = ?"), p.sql());
        assertFalse(p.sql().contains("VALUES("), "Deprecated VALUES() function must not be emitted");
        assertFalse(p.sql().contains("EXCLUDED"), "PostgreSQL EXCLUDED syntax must not leak");
        assertFalse(p.sql().contains("`create_id` ="), "Creation columns stay untouched on update");
        // SqlPreview.parameters() follows placeholder appearance order: row tuples first, then UPDATE tail fills.
        assertEquals(16, p.parameters().size());
        assertEquals(Arrays.asList("A", 1L, "S1", 10, null, 19L, "U19"), p.parameters().subList(0, 7));
        assertEquals(List.of("B", 1L, "S2", 20, "keep", 19L, "U19"), p.parameters().subList(7, 14));
        assertEquals(19L, p.parameters().get(14));
        assertEquals(ProductMapper.BASE.plusSeconds(6), p.parameters().get(15));
    }

    @Test void insertWithoutUpsertDoesNotAddSuffix() {
        Configuration cfg = config();
        PlainItemMapper m = mapper(cfg, new ArrayList<>(), PlainItemMapper.class);
        PlainItem row = new PlainItem();
        row.id = 5L;
        row.label = "plain";
        SqlPreview p = m.insertInto(PlainItem::getId, PlainItem::getLabel).values(row).preview().get(0);
        assertEquals("INSERT INTO `less_mysql_plain` (`id`, `label`) VALUES (?, ?)", p.sql());
        assertEquals(List.of(5L, "plain"), p.parameters());
    }

    @Test void rejectsInvalidUpsertConfigurationBeforeSendingSql() {
        Configuration cfg = config();
        List<BoundSql> captured = new ArrayList<>();
        ProductMapper m = mapper(cfg, captured, ProductMapper.class);
        Product row = new Product("A", 1, "S1", 10);

        assertThrows(IllegalArgumentException.class, () -> m.insertInto().values(row).onDuplicateKeyUpdate());
        assertThrows(IllegalStateException.class, () -> m.insertInto().values(row)
                .onDuplicateKeyUpdate(Product::getQty).onDuplicateKeyUpdate(Product::getQty));
        assertThrows(IllegalArgumentException.class, () -> m.insertInto().values(row).onDuplicateKeyUpdate(Product::getId).preview());
        assertThrows(IllegalArgumentException.class, () -> m.insertInto().values(row).onDuplicateKeyUpdate(Product::getCreateId).preview());
        assertThrows(IllegalArgumentException.class, () -> m.insertInto().values(row).onDuplicateKeyUpdate(Product::getUpdateId).preview());
        assertThrows(IllegalArgumentException.class, () -> m.insertInto(Product::getCode).values(row)
                .onDuplicateKeyUpdate(Product::getQty).preview());
        assertThrows(IllegalArgumentException.class, () -> m.insertInto().values(row)
                .onDuplicateKeyUpdate(Product::getQty, Product::getQty).preview());
        assertEquals(List.of(), m.insertInto(Product::getCode).values(List.of())
                .onDuplicateKeyUpdate(Product::getCode).preview());
        assertEquals(0L, m.insertInto(Product::getCode).values(List.of())
                .onDuplicateKeyUpdate(Product::getCode).execute());

        // Non-generated primary keys cannot use insertWithGeneratedKey, and must fail before SQL.
        PlainItem plain = new PlainItem();
        plain.id = 1L;
        PlainItemMapper pm = mapper(cfg, captured, PlainItemMapper.class);
        assertThrows(IllegalArgumentException.class, () -> pm.insertWithGeneratedKey(plain));
        assertTrue(captured.isEmpty(), "No statement may reach MyBatis when validation fails");
    }

    @Test void dedicatedStatementsRejectKnownNonMysqlDatabaseIds() throws Exception {
        Configuration pgCfg = new Configuration(new Environment("pg", new JdbcTransactionFactory(), new UnpooledDataSource()));
        pgCfg.setDatabaseId("postgresql");
        registerMappers(pgCfg);
        ProductMapper pgMapper = mapper(pgCfg, new ArrayList<>(), ProductMapper.class);
        Product row = new Product("A", 1, "S1", 1);

        Exception up = assertThrows(Exception.class, () ->
                pgMapper.insertInto(Product::getCode, Product::getQty).values(row)
                        .onDuplicateKeyUpdate(Product::getQty).execute());
        assertInstanceOf(IllegalStateException.class, rootCause(up));

        Exception key = assertThrows(Exception.class, () -> pgMapper.insertWithGeneratedKey(row));
        assertInstanceOf(IllegalStateException.class, rootCause(key));

        // Custom databaseId values and mysql itself must pass the provider guard.
        for (String allowed : List.of("mysql", "MySQL", "m", "custom_mysql")) {
            Configuration c = new Configuration(new Environment("my", new JdbcTransactionFactory(), new UnpooledDataSource()));
            c.setDatabaseId(allowed);
            c.addMapper(ProductMapper.class);
            ProductMapper m = mapper(c, new ArrayList<>(), ProductMapper.class);
            assertEquals(1L, m.insertInto(Product::getCode, Product::getWarehouseId, Product::getSku, Product::getQty)
                    .values(row).onDuplicateKeyUpdate(Product::getQty).execute());
        }

        // Other known non-MySQL databaseIds are rejected through the real MyBatis provider path too.
        for (String other : List.of("PostgreSQL", "h2", "oracle", "SQLServer")) {
            Configuration c = new Configuration(new Environment("other", new JdbcTransactionFactory(), new UnpooledDataSource()));
            c.setDatabaseId(other);
            c.addMapper(ProductMapper.class);
            ProductMapper otherMapper = mapper(c, new ArrayList<>(), ProductMapper.class);
            Exception ex = assertThrows(Exception.class, () ->
                    otherMapper.insertInto(Product::getCode, Product::getQty).values(row)
                            .onDuplicateKeyUpdate(Product::getQty).execute());
            assertInstanceOf(IllegalStateException.class, rootCause(ex));
        }
    }

    // ---------- MySQL 8.4 integration tests ----------

    @Test void generatedKeyWritesBackLongAndIntegerWithCustomPropertyNames() throws Exception {
        withDatabase(null, session -> {
            ProductMapper m = session.getMapper(ProductMapper.class);
            IntItemMapper im = session.getMapper(IntItemMapper.class);

            Product a = new Product("K-A", 1, "S-A", 5);
            a.createId = -1L;
            a.createName = "forged";
            assertEquals(1, m.insertWithGeneratedKey(a));
            assertNotNull(a.id, "Generated Long key must be written back to entity");
            assertTrue(a.id > 0);
            assertEquals(-1L, a.createId.longValue(), "Auto-fill must not mutate input fields other than the generated id");
            assertEquals("forged", a.createName);

            Product b = new Product("K-B", 1, "S-B", 6);
            assertEquals(1, m.insertWithGeneratedKey(b));
            assertNotNull(b.id);
            assertNotEquals(a.id, b.id);

            Product loaded = m.findById(a.id).orElseThrow();
            assertEquals("K-A", loaded.code);
            assertEquals(7L, loaded.createId.longValue());
            assertEquals("U7", loaded.createName);
            assertNull(loaded.updateId);
            assertNull(loaded.updateTime);
            assertEquals("tag-db", loaded.tag, "defaultIfNull uses database DEFAULT");

            IntItem x = new IntItem("first");
            IntItem y = new IntItem("second");
            assertEquals(1, im.insertWithGeneratedKey(x));
            assertEquals(1, im.insertWithGeneratedKey(y));
            assertNotNull(x.itemId);
            assertEquals(x.itemId + 1, y.itemId.intValue());
            assertEquals("second", im.findById(y.itemId).orElseThrow().label);

            // Duplicate unique key fails in the database and does not write a fake id.
            Product dup = new Product("K-A", 1, "S-X", 3);
            assertThrows(PersistenceException.class, () -> m.insertWithGeneratedKey(dup));
            assertNull(dup.id);
            session.rollback();
            assertEquals(0, m.select().count());
            assertEquals(0, im.select().count());
        });
    }

    @Test void upsertHandlesMultipleUniqueKeysAuditNullsDefaultsAndExplicitPk() throws Exception {
        withDatabase(null, session -> {
            ProductMapper m = session.getMapper(ProductMapper.class);
            ExplicitProductMapper em = session.getMapper(ExplicitProductMapper.class);

            Product first = new Product("A", 1, "S1", 10);
            first.note = "original";
            assertEquals(1, m.insertWithGeneratedKey(first));
            Long originalId = first.id;

            // 1) Conflict on business UK `code` while code differs? Same code A, new (warehouse, sku).
            ProductMapper.USER.set(8);
            ProductMapper.TICKS.set(0);
            Product incoming = new Product("A", 2, "S2", 25);
            incoming.note = null;
            incoming.tag = null;
            long reported = m.insertInto(Product::getCode, Product::getWarehouseId, Product::getSku,
                            Product::getQty, Product::getNote, Product::getTag)
                    .values(incoming)
                    .onDuplicateKeyUpdate(Product::getQty, Product::getNote, Product::getTag)
                    .execute();
            assertEquals(2, reported, "Default Connector/J reports 2 for a changed upsert");

            assertEquals(1, m.select().count(), "UK conflict must update, not insert");
            Product updated = m.findById(originalId).orElseThrow();
            assertEquals(originalId, updated.id, "Existing id must be kept");
            assertEquals(25, updated.qty.intValue());
            assertNull(updated.note, "Explicit null update writes SQL NULL");
            assertEquals("tag-db", updated.tag, "DEFAULT entry in row alias resolves to column default");
            assertEquals(7L, updated.createId.longValue());
            assertEquals("U7", updated.createName);
            assertEquals(8L, updated.updateId.longValue());
            assertEquals(ProductMapper.BASE.plusSeconds(1), updated.updateTime);

            // 2) Single row conflicting on composite UK (warehouse_id, sku) with a brand new code.
            assertEquals(1, m.insertInto(Product::getCode, Product::getWarehouseId, Product::getSku, Product::getQty)
                    .values(new Product("B", 3, "S3", 11)).execute());
            assertEquals(2L, m.insertInto(Product::getCode, Product::getWarehouseId, Product::getSku, Product::getQty)
                    .values(new Product("NEW-C", 3, "S3", 40))
                    .onDuplicateKeyUpdate(Product::getQty).execute());
            assertEquals(2, m.select().count());
            Product byComposite = m.select().where(Product::getWarehouseId).eq(3L).and(Product::getSku).eq("S3").one().orElseThrow();
            assertEquals(40, byComposite.qty.intValue());
            assertEquals("B", byComposite.code, "code was not listed in onDuplicateKeyUpdate");

            // 2b) Two input rows in one statement hitting the same existing row via different unique indexes:
            // MySQL updates that row twice (2 + 2 = 4 reported rows) and the last assignment wins.
            assertEquals(4L, m.insertInto(Product::getCode, Product::getWarehouseId, Product::getSku, Product::getQty)
                    .values(List.of(new Product("B", 9, "S9", 100), new Product("NEW-C-2", 3, "S3", 41)))
                    .onDuplicateKeyUpdate(Product::getQty).execute());
            assertEquals(2, m.select().count());
            assertEquals(41, m.findById(byComposite.id).orElseThrow().qty.intValue());

            // 3) Explicit PK conflict updates the matching primary key row.
            ExplicitRow explicit = new ExplicitRow();
            explicit.id = originalId;
            explicit.code = "IGNORED-IN-UPDATE";
            explicit.warehouseId = 1L;
            explicit.sku = "S1";
            explicit.qty = 77;
            em.insertInto(ExplicitRow::getId, ExplicitRow::getCode, ExplicitRow::getWarehouseId,
                    ExplicitRow::getSku, ExplicitRow::getQty)
                    .values(explicit).onDuplicateKeyUpdate(ExplicitRow::getQty).execute();
            assertEquals(2, m.select().count());
            assertEquals(77, m.findById(originalId).orElseThrow().qty.intValue());
            assertEquals("A", m.findById(originalId).orElseThrow().code);

            session.rollback();
            assertEquals(0, m.select().count());
        });
    }

    @Test void upsertRowCountsRespectUseAffectedRowsSetting() throws Exception {
        SessionWork seed = session -> {
            PlainItem row = new PlainItem();
            row.id = 9001L;
            row.label = "5";
            session.getMapper(PlainItemMapper.class).insert(row);
        };
        // Default Connector/J (useAffectedRows=false): insert = 1, unchanged = 1, changed = 2.
        withDatabase(null, session -> {
            seed.run(session);
            PlainItemMapper m = session.getMapper(PlainItemMapper.class);
            assertEquals(1L, m.insertInto(PlainItem::getId, PlainItem::getLabel).values(plainRow(9002L, "new"))
                    .onDuplicateKeyUpdate(PlainItem::getLabel).execute());
            assertEquals(1L, m.insertInto(PlainItem::getId, PlainItem::getLabel).values(plainRow(9001L, "5"))
                    .onDuplicateKeyUpdate(PlainItem::getLabel).execute());
            assertEquals(2L, m.insertInto(PlainItem::getId, PlainItem::getLabel).values(plainRow(9001L, "6"))
                    .onDuplicateKeyUpdate(PlainItem::getLabel).execute());
        });
        // useAffectedRows=true: insert = 1, unchanged = 0, changed = 2.
        withDatabase("useAffectedRows=true", session -> {
            seed.run(session);
            PlainItemMapper m = session.getMapper(PlainItemMapper.class);
            assertEquals(1L, m.insertInto(PlainItem::getId, PlainItem::getLabel).values(plainRow(9002L, "new"))
                    .onDuplicateKeyUpdate(PlainItem::getLabel).execute());
            assertEquals(0L, m.insertInto(PlainItem::getId, PlainItem::getLabel).values(plainRow(9001L, "5"))
                    .onDuplicateKeyUpdate(PlainItem::getLabel).execute());
            assertEquals(2L, m.insertInto(PlainItem::getId, PlainItem::getLabel).values(plainRow(9001L, "8"))
                    .onDuplicateKeyUpdate(PlainItem::getLabel).execute());
        });
    }

    private static PlainItem plainRow(long id, String label) {
        PlainItem r = new PlainItem();
        r.id = id;
        r.label = label;
        return r;
    }

    @Test void crossChunkFailureAndGeneratedKeysParticipateInCallerTransaction() throws Exception {
        withDatabase(null, session -> {
            ProductMapper m = session.getMapper(ProductMapper.class);
            ProductMapper.BATCH.set(2);
            try {
                List<Product> batch = new ArrayList<>();
                for (int i = 0; i < 5; i++) {
                    // Row index 3 lands in chunk 2 (indices 2,3) and violates CHECK (qty >= 0).
                    batch.add(new Product("R-" + i, 1, "RS-" + i, i == 3 ? -1 : 10));
                }
                assertThrows(PersistenceException.class, () -> m.insertInto(Product::getCode, Product::getWarehouseId,
                        Product::getSku, Product::getQty).values(batch)
                        .onDuplicateKeyUpdate(Product::getQty).execute());
                assertEquals(2, m.select().count(), "Chunk 1 already executed inside the caller transaction");
                session.rollback();
                assertEquals(0, m.select().count(), "Rollback removes every chunk");

                List<Product> ok = List.of(new Product("OK-1", 1, "OK1", 1), new Product("OK-2", 1, "OK2", 2));
                long total = m.insertInto(Product::getCode, Product::getWarehouseId, Product::getSku, Product::getQty)
                        .values(ok).onDuplicateKeyUpdate(Product::getQty).execute();
                assertEquals(2L, total);
                Product single = new Product("OK-3", 1, "OK3", 3);
                assertEquals(1, m.insertWithGeneratedKey(single));
                assertNotNull(single.id);
                session.rollback();
                assertEquals(0, m.select().count());
            } finally {
                ProductMapper.BATCH.set(500);
            }
        });
    }

    @Test void reservedWordTableAndColumnsWorkAcrossInheritedCrud() throws Exception {
        withDatabase(null, session -> {
            OrderMapper m = session.getMapper(OrderMapper.class);
            List<OrderRow> seed = new ArrayList<>();
            for (int i = 1; i <= 5; i++) seed.add(new OrderRow(i, "K" + i, i * 10));
            assertEquals(5, m.insertBatch(seed));
            assertEquals(2, m.findByIds(List.of(1L, 3L)).size());
            assertEquals("K1", m.findById(1L).orElseThrow().key);

            var page = m.select(OrderRow::getKey, OrderRow::getRank)
                    .where(OrderRow::getRank).gt(10)
                    .orderBy(OrderRow::getRank).desc().page(1, 2);
            assertEquals(4, page.total());
            assertEquals(List.of(50, 40), page.records().stream().map(r -> r.rank).toList());
            assertEquals(List.of("K5", "K4"), page.records().stream().map(r -> r.key).toList());

            assertEquals(2, m.select(OrderRow::getKey).distinct().where(OrderRow::getRank).le(20).values().size());
            assertEquals(new BigDecimal("150"), m.select().sum(OrderRow::getRank));
            assertEquals(Integer.valueOf(50), m.select().max(OrderRow::getRank));
            assertEquals(Integer.valueOf(10), m.select().min(OrderRow::getRank));
            assertTrue(m.select().where(OrderRow::getRank).eq(50).exists());
            assertEquals(5, m.select().count());

            assertEquals(1, m.update().set(OrderRow::getRank, 99).where(OrderRow::getId).eq(1L).execute());
            assertEquals(99, m.findById(1L).orElseThrow().rank.intValue());

            // Batch CASE update with backticked columns.
            List<OrderRow> changes = List.of(new OrderRow(2, "K2-NEW", 200), new OrderRow(3, "K3-NEW", 300));
            assertEquals(2, m.update(changes).set(OrderRow::getKey).execute());
            assertEquals("K2-NEW", m.findById(2L).orElseThrow().key);
            assertEquals(20, m.findById(2L).orElseThrow().rank.intValue(), "Unselected rank column stays untouched");

            // Keyed batch update from DTOs with matchBy and additional filter.
            record KeyChange(String code, int targetRank) {}
            List<KeyChange> dto = List.of(new KeyChange("K4", 44), new KeyChange("K5", 55));
            assertEquals(2, m.updateFrom(dto)
                    .set(OrderRow::getRank, KeyChange::targetRank)
                    .on(OrderRow::getKey, KeyChange::code)
                    .where(OrderRow::getId).gt(3L)
                    .execute());
            assertEquals(44, m.findById(4L).orElseThrow().rank.intValue());
            assertEquals(55, m.findById(5L).orElseThrow().rank.intValue());

            assertEquals(0, m.update(changes).set(OrderRow::getKey).ifChanged().execute());
            assertEquals(1, m.update().set(OrderRow::getRank, 21).where(OrderRow::getId).eq(2L).ifChanged().execute());
            var locked = m.select().where(OrderRow::getId).eq(2L).forUpdate().skipLocked();
            assertTrue(locked.one().isPresent());
            assertTrue(locked.one().isPresent());
            assertTrue(locked.preview().sql().endsWith("FOR UPDATE SKIP LOCKED"));
            // Row lock and cursor pagination with backticks.
            assertTrue(m.select().where(OrderRow::getId).eq(2L).forUpdate().one().isPresent());
            var cursor = m.select().orderByAsc(OrderRow::getId).cursor(0L, 2);
            assertEquals(2, cursor.records().size());

            assertEquals(1, m.deleteById(1L));
            assertEquals(1, m.delete().where(OrderRow::getRank).gt(50).execute());
            assertEquals(3, m.select().count());
            session.rollback();
            assertEquals(0, m.select().count());
        });
    }

    @Test void cursorAndCountRemainConsistentWithBacktickedPredicates() throws Exception {
        withDatabase(null, session -> {
            OrderMapper m = session.getMapper(OrderMapper.class);
            m.insertInto(OrderRow::getId, OrderRow::getKey, OrderRow::getRank)
                    .values(List.of(new OrderRow(10, "a", 1), new OrderRow(20, "b", 2), new OrderRow(30, "c", 3)))
                    .execute();
            var first = m.select().cursor((Long) null, 2);
            assertEquals(2, first.records().size());
            assertTrue(first.hasNext());
            assertEquals(20L, first.nextCursor().longValue());
            var second = m.select().cursor(first.nextCursor(), 2);
            assertEquals(List.of(30L), second.records().stream().map(r -> r.id).toList());
            assertFalse(second.hasNext());
            assertEquals(2L, m.deleteByIds(List.of(10L, 20L)));
            assertEquals(1, m.select().count());
        });
    }

    @Test void databaseIdFromMyBatisVendorProviderIsAcceptedOnRealMysql() throws Exception {
        String url = mysqlUrl();
        assumeTrue(url != null && url.startsWith("jdbc:mysql:"));
        try (Connection probe = DriverManager.getConnection(url, System.getenv("LESS_USER"), System.getenv("LESS_PASSWORD"))) {
            // Mirror DB_VENDOR databaseIdProvider behavior: product name "MySQL" mapped to "mysql".
            assertEquals("MySQL", probe.getMetaData().getDatabaseProductName());
        }
        withDatabase(null, session -> {
            ProductMapper m = session.getMapper(ProductMapper.class);
            // Simulate a session configured with databaseId=mysql.
            Configuration cfg = new Configuration(new Environment("mysql", new JdbcTransactionFactory(), new UnpooledDataSource()));
            cfg.setDatabaseId("mysql");
            registerMappers(cfg);
            try (SqlSession scoped = new SqlSessionFactoryBuilder().build(cfg).openSession(session.getConnection())) {
                ProductMapper mm = scoped.getMapper(ProductMapper.class);
                Product p = new Product("DBID-1", 1, "D1", 3);
                assertEquals(1, mm.insertWithGeneratedKey(p));
                assertNotNull(p.id);
                assertEquals(2L, mm.insertInto(Product::getCode, Product::getWarehouseId, Product::getSku, Product::getQty)
                        .values(new Product("DBID-1", 1, "D1", 9)).onDuplicateKeyUpdate(Product::getQty).execute());
                scoped.rollback();
            }
        });
    }
}
