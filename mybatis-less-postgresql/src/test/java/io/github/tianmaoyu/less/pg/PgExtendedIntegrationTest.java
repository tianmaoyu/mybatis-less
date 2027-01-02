package io.github.tianmaoyu.less.pg;

import io.github.tianmaoyu.less.*;
import java.math.BigDecimal;
import java.sql.*;
import java.util.*;
import org.apache.ibatis.datasource.unpooled.UnpooledDataSource;
import org.apache.ibatis.mapping.Environment;
import org.apache.ibatis.session.*;
import org.apache.ibatis.transaction.jdbc.JdbcTransactionFactory;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

class PgExtendedIntegrationTest {
    @Table("less_native_types")
    public static class ArrRow {
        public Long id;
        public Boolean[] flags;
        public UUID[] uuids;
        public BigDecimal[] amounts;
        public Double[] ratios;
        public Float[] weights;
        public Short[] shorts;
        public Long getId() { return id; }
        public Boolean[] getFlags() { return flags; }
        public UUID[] getUuids() { return uuids; }
        public BigDecimal[] getAmounts() { return amounts; }
        public Double[] getRatios() { return ratios; }
        public Float[] getWeights() { return weights; }
        public Short[] getShorts() { return shorts; }
    }
    public interface ArrMapper extends PgMapper<ArrRow, Long> {}

    public static class Doc {
        public String name;
        public Integer age;
        public List<String> tags;
        public List<Item> items;
        public Doc() {}
        public Doc(String name, Integer age, List<String> tags, List<Item> items) {
            this.name = name; this.age = age; this.tags = tags; this.items = items;
        }
        public String getName() { return name; }
        public Integer getAge() { return age; }
        public List<String> getTags() { return tags; }
        public List<Item> getItems() { return items; }
    }
    public static class Item {
        public String sku;
        public Integer n;
        public Item() {}
        public Item(String sku, Integer n) { this.sku = sku; this.n = n; }
        public String getSku() { return sku; }
        public Integer getN() { return n; }
    }
    @Table("less_path_doc")
    public static class DocRow {
        public Long id;
        @Jsonb public Doc doc;
        public Long getId() { return id; }
        public Doc getDoc() { return doc; }
    }
    public interface DocMapper extends PgMapper<DocRow, Long> {}

    @Table("less_unnest_guard")
    public static class DefRow {
        public Long id;
        public String name;
        @Column(defaultIfNull = true) public String tag;
        public String[] codes;
        public Long getId() { return id; }
        public String getName() { return name; }
        public String getTag() { return tag; }
        public String[] getCodes() { return codes; }
    }
    public interface DefMapper extends PgMapper<DefRow, Long> {}

    private static String pgUrl() {
        String url = System.getenv("LESS_JDBC_URL");
        assumeTrue(url != null && url.startsWith("jdbc:postgresql:"));
        return url;
    }

    private static Configuration baseConfig() {
        return new Configuration(new Environment("pg-ext", new JdbcTransactionFactory(), new UnpooledDataSource()));
    }

    private static void assertDecimalArray(BigDecimal[] expected, BigDecimal[] actual) {
        assertEquals(expected == null, actual == null);
        if (expected == null) return;
        assertEquals(expected.length, actual.length);
        for (int i = 0; i < expected.length; i++) {
            if (expected[i] == null) assertNull(actual[i]);
            else assertEquals(0, expected[i].compareTo(actual[i]), "BigDecimal mismatch at index " + i);
        }
    }

    @Test void remainingNativeArrayTypesRoundTripAndSupportEdits() throws Exception {
        Configuration cfg = baseConfig();
        PgArrays.register(cfg, Boolean[].class, UUID[].class, BigDecimal[].class,
                Double[].class, Float[].class, Short[].class);
        PgArrays.register(cfg, Boolean[].class); // Idempotent second registration.
        cfg.addMapper(ArrMapper.class);
        var factory = new SqlSessionFactoryBuilder().build(cfg);

        UUID u1 = UUID.fromString("11111111-1111-1111-1111-111111111111");
        UUID u2 = UUID.fromString("22222222-2222-2222-2222-222222222222");
        UUID u3 = UUID.fromString("33333333-3333-3333-3333-333333333333");

        try (Connection conn = DriverManager.getConnection(pgUrl(), System.getenv("LESS_USER"), System.getenv("LESS_PASSWORD"))) {
            try (Statement s = conn.createStatement()) {
                s.execute("CREATE TEMP TABLE less_native_types (id bigint PRIMARY KEY, flags boolean[], uuids uuid[],"
                        + "amounts numeric[], ratios double precision[], weights real[], shorts smallint[])");
            }
            conn.setAutoCommit(false);
            try (SqlSession session = factory.openSession(conn)) {
                ArrMapper m = session.getMapper(ArrMapper.class);
                ArrRow r1 = new ArrRow();
                r1.id = 1L;
                r1.flags = new Boolean[]{true, false};
                r1.uuids = new UUID[]{u1, u2};
                r1.amounts = new BigDecimal[]{new BigDecimal("12.50"), new BigDecimal("0.05")};
                r1.ratios = new Double[]{1.25, -2.5};
                r1.weights = new Float[]{0.5f, 2.25f};
                r1.shorts = new Short[]{7, -3};

                ArrRow r2 = new ArrRow();
                r2.id = 2L;
                r2.flags = new Boolean[0];
                r2.uuids = new UUID[0];
                r2.amounts = new BigDecimal[0];
                r2.ratios = new Double[0];
                r2.weights = new Float[0];
                r2.shorts = new Short[0];

                ArrRow r3 = new ArrRow();
                r3.id = 3L; // All native array columns stay SQL NULL.

                assertEquals(3, m.insertBatch(List.of(r1, r2, r3)));
                ArrRow saved = m.findById(1L).orElseThrow();
                assertArrayEquals(r1.flags, saved.flags);
                assertArrayEquals(r1.uuids, saved.uuids);
                assertDecimalArray(r1.amounts, saved.amounts);
                assertArrayEquals(r1.ratios, saved.ratios);
                assertArrayEquals(r1.weights, saved.weights);
                assertArrayEquals(r1.shorts, saved.shorts);
                assertArrayEquals(new Boolean[0], m.findById(2L).orElseThrow().flags);
                assertNull(m.findById(3L).orElseThrow().uuids);

                assertEquals(1, m.select().array(ArrRow::getFlags).contains(false).count());
                assertEquals(1, m.select().array(ArrRow::getUuids).containsAny(List.of(u2, u3)).count());
                assertEquals(1, m.select().array(ArrRow::getAmounts).contains(new BigDecimal("12.5")).count());
                assertEquals(1, m.select().array(ArrRow::getRatios).containsAll(List.of(-2.5)).count());
                assertEquals(1, m.select().array(ArrRow::getShorts).contains((short) 7).count());
                assertEquals(1, m.select().array(ArrRow::getWeights).size().eq(2).count());
                assertEquals(1, m.select().array(ArrRow::getUuids).isEmpty().count());

                // Local edits round-trip on non-text types and respect existing guards.
                assertEquals(1, m.update().array(ArrRow::getUuids).appendIfAbsent(u3).where(ArrRow::getId).eq(1L).execute());
                assertEquals(0, m.update().array(ArrRow::getUuids).appendIfAbsent(u3).where(ArrRow::getId).eq(1L).execute());
                assertArrayEquals(new UUID[]{u1, u2, u3}, m.findById(1L).orElseThrow().uuids);

                assertEquals(1, m.update().array(ArrRow::getUuids).remove(u1).where(ArrRow::getId).eq(1L).execute());
                assertArrayEquals(new UUID[]{u2, u3}, m.findById(1L).orElseThrow().uuids);

                assertEquals(1, m.update().array(ArrRow::getAmounts).prepend(new BigDecimal("5")).where(ArrRow::getId).eq(1L).execute());
                assertDecimalArray(new BigDecimal[]{new BigDecimal("5"), new BigDecimal("12.50"), new BigDecimal("0.05")},
                        m.findById(1L).orElseThrow().amounts);

                assertEquals(1, m.update().array(ArrRow::getFlags).appendAll(List.of(true)).where(ArrRow::getId).eq(1L).execute());
                assertArrayEquals(new Boolean[]{true, false, true}, m.findById(1L).orElseThrow().flags);
                assertEquals(1, m.update().array(ArrRow::getShorts).removeAt(0).where(ArrRow::getId).eq(1L).execute());
                assertArrayEquals(new Short[]{-3}, m.findById(1L).orElseThrow().shorts);

                // Guarded operations on SQL NULL rows affect zero rows.
                assertEquals(0, m.update().array(ArrRow::getUuids).append(u1).where(ArrRow::getId).eq(3L).execute());
                assertEquals(0, m.update().array(ArrRow::getFlags).removeAt(0).where(ArrRow::getId).eq(2L).execute());
            }
        }
    }

    private static DocRow docRow(long id, Doc doc) {
        DocRow row = new DocRow();
        row.id = id;
        row.doc = doc;
        return row;
    }

    @Test void pathProjectionCoversLimitFiltersNullsListsAndArrayIndex() throws Exception {
        Configuration cfg = baseConfig();
        PgJson.DEFAULT.register(cfg, DocRow.class);
        cfg.addMapper(DocMapper.class);
        var factory = new SqlSessionFactoryBuilder().build(cfg);

        try (Connection conn = DriverManager.getConnection(pgUrl(), System.getenv("LESS_USER"), System.getenv("LESS_PASSWORD"))) {
            try (Statement s = conn.createStatement()) {
                s.execute("CREATE TEMP TABLE less_path_doc (id bigint PRIMARY KEY, doc jsonb)");
            }
            conn.setAutoCommit(false);
            try (SqlSession session = factory.openSession(conn)) {
                DocMapper m = session.getMapper(DocMapper.class);
                m.insertInto().values(List.of(
                        docRow(1L, new Doc("b", 30, List.of("x", "y"), List.of(new Item("s1", 5), new Item("s2", 9)))),
                        docRow(2L, new Doc("a", 20, List.of("z"), List.of())),
                        docRow(3L, null),
                        docRow(4L, new Doc("a", null, null, null))
                )).execute();

                var namePath = PgJson.jsonb(DocRow::getDoc).get(Doc::getName);
                var agePath = PgJson.jsonb(DocRow::getDoc).get(Doc::getAge);

                assertEquals(Arrays.asList("b", "a", null, "a"),
                        m.select(namePath).orderBy(DocRow::getId).asc().values());
                assertEquals(Arrays.asList(30, 20, null, null),
                        m.select(agePath).orderBy(DocRow::getId).asc().values());
                assertEquals(Arrays.asList("a", null), m.select(namePath)
                        .orderBy(DocRow::getId).desc().limit(2).values());
                assertEquals(List.of("b"), m.select(namePath).where(DocRow::getId).eq(1L).values());

                assertEquals(Optional.of("b"), m.select(namePath).where(DocRow::getId).eq(1L).value());
                assertEquals(Optional.empty(), m.select(namePath).where(DocRow::getId).eq(3L).value());
                assertThrows(IllegalStateException.class, () -> m.select(namePath).where(DocRow::getId).ge(1L).value());
                assertThrows(IllegalStateException.class, () -> m.select(namePath).limit(1).value());

                // Projecting the first element of a JSON array by index.
                var firstSku = PgJson.jsonb(DocRow::getDoc).get(Doc::getItems).at(0).get(Item::getSku);
                assertEquals(Arrays.asList("s1", null, null, null),
                        m.select(firstSku).orderBy(DocRow::getId).asc().values());

                // Projecting whole JSON array paths preserves SQL NULL positions.
                var tags = PgJson.jsonb(DocRow::getDoc).get(Doc::getTags);
                List<List<String>> tagLists = m.select(tags).orderBy(DocRow::getId).asc().values();
                assertEquals(4, tagLists.size());
                assertEquals(List.of("x", "y"), tagLists.get(0));
                assertEquals(List.of("z"), tagLists.get(1));
                assertNull(tagLists.get(2));
                assertNull(tagLists.get(3));
            }
        }
    }

    @Test void unnestInsertRejectsPerRowDefaultsAndNativeArraysBeforeWriting() throws Exception {
        Configuration cfg = baseConfig();
        cfg.addMapper(DefMapper.class);
        var factory = new SqlSessionFactoryBuilder().build(cfg);

        try (Connection conn = DriverManager.getConnection(pgUrl(), System.getenv("LESS_USER"), System.getenv("LESS_PASSWORD"))) {
            try (Statement s = conn.createStatement()) {
                s.execute("CREATE TEMP TABLE less_unnest_guard (id bigint PRIMARY KEY, name text,"
                        + "tag text DEFAULT 'db', codes text[])");
            }
            conn.setAutoCommit(false);
            try (SqlSession session = factory.openSession(conn)) {
                DefMapper m = session.getMapper(DefMapper.class);
                DefRow custom = new DefRow();
                custom.id = 1L; custom.name = "one"; custom.tag = "custom";
                DefRow defaulted = new DefRow();
                defaulted.id = 2L; defaulted.name = "two"; // tag null -> per-cell DEFAULT

                var mixed = m.insertInto().values(List.of(custom, defaulted)).unnest();
                assertThrows(IllegalArgumentException.class, mixed::execute);
                assertEquals(0, m.select().count(), "Per-row DEFAULT rejection must happen before any chunk writes");

                DefRow withNativeArray = new DefRow();
                withNativeArray.id = 3L; withNativeArray.name = "three"; withNativeArray.codes = new String[]{"A"};
                var nativeArrayInsert = m.insertInto(DefRow::getId, DefRow::getName, DefRow::getCodes)
                        .values(List.of(withNativeArray)).unnest();
                assertThrows(IllegalArgumentException.class, nativeArrayInsert::execute);
                assertEquals(0, m.select().count());

                // Control check: ordinary VALUES insert supports per-row DEFAULT as documented.
                assertEquals(2, m.insertInto(DefRow::getId, DefRow::getName, DefRow::getTag)
                        .values(List.of(custom, defaulted)).execute());
                assertEquals("custom", m.findById(1L).orElseThrow().tag);
                assertEquals("db", m.findById(2L).orElseThrow().tag);
            }
        }
    }
}
