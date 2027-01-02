package io.github.tianmaoyu.less.pg;

import com.fasterxml.jackson.annotation.JsonProperty;
import com.fasterxml.jackson.databind.*;
import io.github.tianmaoyu.less.*;
import java.lang.reflect.InvocationHandler;
import java.lang.reflect.Proxy;
import java.math.BigDecimal;
import java.sql.*;
import java.time.LocalDateTime;
import java.util.List;
import org.apache.ibatis.datasource.unpooled.UnpooledDataSource;
import org.apache.ibatis.mapping.Environment;
import org.apache.ibatis.session.*;
import org.apache.ibatis.transaction.jdbc.JdbcTransactionFactory;
import org.junit.jupiter.api.Test;
import static io.github.tianmaoyu.less.pg.PgJson.json;
import static org.junit.jupiter.api.Assertions.*;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

class PgJsonTest {
    @Table("less_doc")
    public static class Material {
        public Long id;
        @Jsonb public Attrs attrs;
        public String code;
        public Long updateId;
        public LocalDateTime updateTime;
        public Material() {}
        Material(long id, Attrs attrs) { this.id = id; this.attrs = attrs; this.code = "A"; }
        public Long getId() { return id; }
        public Attrs getAttrs() { return attrs; }
        public String getCode() { return code; }
    }

    public static class Attrs {
        @JsonProperty("color'key") public String color;
        public BigDecimal netWeight;
        public boolean fragile;
        public Quality quality;
        public List<String> tags;
        public List<Supplier> suppliers;
        public String getColor() { return color; }
        public BigDecimal getNetWeight() { return netWeight; }
        public boolean isFragile() { return fragile; }
        public Quality getQuality() { return quality; }
        public List<String> getTags() { return tags; }
        public List<Supplier> getSuppliers() { return suppliers; }
    }
    public record Quality(String status, int level) {}
    public record Supplier(String name, String supplierCode) {
        public Supplier(String name) { this(name, null); }
    }

    private static final PgJson JSON = new PgJson(new JacksonCodec(new ObjectMapper()
            .setPropertyNamingStrategy(PropertyNamingStrategies.SNAKE_CASE)
            .disable(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES)));

    public interface Materials extends PgMapper<Material, Long> {
        @Override default PgJson columnDialect() { return JSON; }
        @Override default FillRules fillRules() { return FillRules.audit(() -> 88L, () -> "user"); }
    }

    private static Attrs sample(String color, int weight) {
        var a = new Attrs();
        a.color = color;
        a.netWeight = BigDecimal.valueOf(weight);
        a.fragile = true;
        a.quality = new Quality("WAIT", 1);
        a.tags = List.of("A", "B", "A");
        a.suppliers = List.of(new Supplier("ACME"));
        return a;
    }

    private final JsonPath<Material, Attrs> attrs = json(Material::getAttrs);
    private final JsonPath<Material, String> color = attrs.get(Attrs::getColor);
    private final JsonPath<Material, String> status = attrs.get(Attrs::getQuality, Quality::status);
    private final JsonPath<Material, BigDecimal> weight = attrs.get(Attrs::getNetWeight);
    private final JsonPath.ArrayPath<Material, String> tags = attrs.get(Attrs::getTags);

    private Materials previewMapper() {
        return (Materials) Proxy.newProxyInstance(getClass().getClassLoader(), new Class<?>[]{Materials.class},
                (proxy, method, args) -> {
                    if (method.isDefault()) return InvocationHandler.invokeDefault(proxy, method, args);
                    throw new AssertionError(method);
                });
    }

    @Test void previewAndGuardsWithoutDatabase() {
        Materials m = previewMapper();
        var q = m.select().where(color).eq("O'Reilly").and(weight).gt(BigDecimal.TEN);
        var sql = q.preview();
        assertEquals(sql, q.preview());
        assertFalse(sql.sql().contains("color'key"));
        assertFalse(sql.sql().contains("O'Reilly"));
        assertEquals(List.of("color'key", "O'Reilly", "net_weight", BigDecimal.TEN), sql.parameters());
        var upd = m.update().set(color, "blue").set(status, "PASS").where(Material::getId).eq(1L);
        assertEquals(1, upd.preview().sql().split("attrs = ", -1).length - 1);
        assertThrows(IllegalArgumentException.class, () -> m.select().where(json(Material::getCode)).eq("A").preview());
        assertThrows(IllegalStateException.class, () -> m.update().set(status, "PASS").preview());
        assertThrows(IllegalArgumentException.class, () -> m.update().set(color, "A").set(color, "B").where(Material::getId).eq(1L).preview());
        assertThrows(IllegalArgumentException.class, () -> m.update().set(attrs.get(Attrs::getQuality),
                new Quality("A", 1)).set(status, "B").where(Material::getId).eq(1L).preview());
        assertThrows(IllegalArgumentException.class, () -> m.update().setNull(Material::getAttrs).set(status, "B"));
        assertThrows(IllegalArgumentException.class, () -> tags.at(-1));
        assertThrows(IllegalArgumentException.class, () -> m.update().set(attrs.get(Attrs::getColor), 42).where(Material::getId).eq(1L).preview());
        assertThrows(IllegalArgumentException.class, () -> attrs.get((Getter<Attrs, String>) a -> a.getColor()));
    }

    @Test void defaultCodecAndWrongTypes() {
        var cfg = new Configuration();
        PgJson.DEFAULT.register(cfg, Material.class);
        assertInstanceOf(JsonbTypeHandler.class, cfg.getTypeHandlerRegistry().getTypeHandler(Attrs.class));
        assertThrows(IllegalArgumentException.class, () -> JSON.register(cfg, Material.class));
        assertFalse(cfg.getTypeHandlerRegistry().hasTypeHandler(java.util.Map.class));
        assertFalse(cfg.getTypeHandlerRegistry().hasTypeHandler(List.class));
    }

    private SqlSession fixture() throws Exception {
        String url = System.getenv("LESS_JDBC_URL");
        assumeTrue(url != null && url.startsWith("jdbc:postgresql:"));
        var cfg = new Configuration(new Environment("pg", new JdbcTransactionFactory(), new UnpooledDataSource()));
        JSON.register(cfg, Material.class);
        JSON.register(cfg, Material.class);
        cfg.addMapper(Materials.class);
        Connection conn = DriverManager.getConnection(url, System.getenv("LESS_USER"), System.getenv("LESS_PASSWORD"));
        try (Statement s = conn.createStatement()) {
            s.execute("CREATE TEMP TABLE less_doc (id bigint PRIMARY KEY, attrs jsonb, code text,"
                    + "update_id bigint, update_time timestamp)");
            conn.setAutoCommit(false);
            return new SqlSessionFactoryBuilder().build(cfg).openSession(conn);
        } catch (SQLException | RuntimeException e) {
            conn.close();
            throw e;
        }
    }

    @Test void patchAndJsonbShareTheSamePlanAndSafetyChecks() {
        Materials m = previewMapper();
        var doc = PgJson.jsonb(Material::getAttrs);
        var paint = doc.set(Attrs::getColor, "O'Reilly");
        var patch = m.update().patch(paint, doc.get(Attrs::getQuality).set(Quality::status, "READY"),
                doc.append(Attrs::getTags, "C")).where(Material::getId).eq(1L).preview();
        var block = m.update().jsonb(Material::getAttrs, j -> j
                .set(Attrs::getColor, "O'Reilly")
                .get(Attrs::getQuality, q -> q.set(Quality::status, "READY"))
                .append(Attrs::getTags, "C")).where(Material::getId).eq(1L).preview();
        var legacy = m.update().set(color, "O'Reilly").set(status, "READY")
                .set(tags, tags.append("C")).where(Material::getId).eq(1L).preview();
        for (var plan : List.of(patch, block)) {
            assertEquals(legacy.sql(), plan.sql());
            assertEquals(legacy.parameters().stream().filter(v -> !(v instanceof LocalDateTime)).toList(),
                    plan.parameters().stream().filter(v -> !(v instanceof LocalDateTime)).toList());
            assertFalse(plan.sql().contains("O'Reilly"));
            assertEquals(1, plan.sql().split("attrs = ", -1).length - 1);
        }
        assertThrows(IllegalArgumentException.class, () -> m.update().patch(paint)
                .jsonb(Material::getAttrs, j -> j.delete(Attrs::getColor)).where(Material::getId).eq(1L).preview());
        assertThrows(IllegalArgumentException.class, () -> m.update().patch(doc.delete(Attrs::getQuality))
                .set(status, "READY").where(Material::getId).eq(1L).preview());
        assertThrows(IllegalArgumentException.class, () -> m.update().setNull(Material::getAttrs).patch(paint));
        assertThrows(IllegalArgumentException.class, () -> m.update().patch());
        assertThrows(IllegalArgumentException.class, () -> m.update().jsonb(Material::getAttrs, j -> {}));
        assertThrows(IllegalArgumentException.class, () -> m.select().jsonb(Material::getAttrs, j -> j.get(Attrs::getColor)));
        assertThrows(IllegalArgumentException.class, () -> m.select().jsonb(Material::getAttrs, j -> {}));
        assertThrows(IllegalStateException.class, () -> m.update().patch(paint).execute());
        assertThrows(IllegalStateException.class, () -> m.update().jsonb(Material::getAttrs,
                j -> j.set(Attrs::getColor, "red")).execute());
    }

    @Test void arrayQueriesAndEditsPreserveOrderAndSkipNoOps() throws Exception {
        try (SqlSession session = fixture()) {
            Materials m = session.getMapper(Materials.class);
            var empty = sample("empty", 0);
            empty.tags = List.of();
            var absent = sample("null", 1);
            absent.tags = null;
            m.insert(List.of(new Material(1, sample("red", 10)), new Material(2, empty),
                    new Material(3, absent), new Material(4, null)));
            assertEquals(1, m.select().jsonb(Material::getAttrs, j -> j.size(Attrs::getTags).ge(3)
                    .containsAny(Attrs::getTags, List.of("Z", "A"))
                    .containsAll(Attrs::getTags, List.of("B", "A"))).count());
            assertEquals(1, m.select().where(tags.isEmpty()).count());
            assertEquals(1, m.select().where(tags.size()).eq(3).count());
            assertEquals(0, m.select().where(tags.containsAll(List.of("A", "Z"))).count());
            assertEquals(0, m.update().patch(attrs.appendIfAbsent(Attrs::getTags, "A")).where(Material::getId).eq(1L).execute());
            assertNull(m.findById(1L).orElseThrow().updateTime);
            assertEquals(1, m.update().jsonb(Material::getAttrs, j -> j.prepend(Attrs::getTags, "X")).where(Material::getId).eq(1L).execute());
            assertEquals(1, m.update().patch(attrs.removeAt(Attrs::getTags, 1)).where(Material::getId).eq(1L).execute());
            assertEquals(1, m.update().set(tags, tags.appendAll(List.of("Y", "Z"))).where(Material::getId).eq(1L).execute());
            assertEquals(List.of("X", "B", "A", "Y", "Z"), m.findById(1L).orElseThrow().attrs.tags);
            assertEquals(1, m.update().patch(attrs.appendIfAbsent(Attrs::getTags, "A"))
                    .where(Material::getId).ge(1L).ifChanged().execute());
            assertEquals(List.of("A"), m.findById(2L).orElseThrow().attrs.tags);
            assertEquals(0, m.update().patch(attrs.removeAt(Attrs::getTags, 20))
                    .where(Material::getId).ge(1L).ifChanged().execute());
            assertNull(m.findById(3L).orElseThrow().updateId);
            assertNull(m.findById(4L).orElseThrow().updateTime);
            session.rollback();
        }
    }

    @Test void objectArrayPredicatesApplyToOneElementAndKeepUnknownFields() throws Exception {
        try (SqlSession session = fixture(); Statement sql = session.getConnection().createStatement()) {
            Materials m = session.getMapper(Materials.class);
            sql.execute("""
                    INSERT INTO less_doc(id,attrs) VALUES
                    (1,'{"suppliers":[{"supplier_code":"A","name":"one","extra":7},
                     {"supplier_code":"B","name":"two"},{"supplier_code":"A","name":"three"},{"name":"no code"}]}'),
                    (2,'{"suppliers":[]}'), (3,'{"suppliers":null}'), (4,'{}'), (5,'{"suppliers":"wrong"}')
                    """);
            var array = attrs.get(Attrs::getSuppliers);
            assertEquals(0, m.select().where(array.anyMatch(s -> s.get(Supplier::supplierCode).eq("A")
                    .and(Supplier::name).eq("two"))).count());
            assertEquals(1, m.select().jsonb(Material::getAttrs, j -> j.anyMatch(Attrs::getSuppliers,
                    s -> s.get(Supplier::supplierCode).eq("B"))).count());
            String special = "O'Reilly";
            var write = m.update().jsonb(Material::getAttrs, j -> j.update(Attrs::getSuppliers, s -> s
                    .set(Supplier::name, special).where(Supplier::supplierCode).eq("A")))
                    .where(Material::getId).ge(1L).ifChanged();
            assertFalse(write.preview().sql().contains(special));
            assertFalse(write.preview().sql().contains("supplier_code"));
            assertEquals(1, write.execute());
            assertEquals(0, write.execute());
            var saved = m.findById(1L).orElseThrow();
            assertEquals(List.of(special, "two", special, "no code"), saved.attrs.suppliers.stream().map(Supplier::name).toList());
            assertEquals(88L, saved.updateId.longValue());
            try (var rs = sql.executeQuery("SELECT attrs #>> '{suppliers,0,extra}' FROM less_doc WHERE id=1")) {
                assertTrue(rs.next());
                assertEquals("7", rs.getString(1));
            }
            var remove = m.update().patch(attrs.removeIf(Attrs::getSuppliers, s -> s
                    .get(Supplier::supplierCode).eq("A"))).where(Material::getId).ge(1L);
            assertEquals(1, remove.execute());
            assertEquals(0, remove.execute());
            assertEquals(List.of("two", "no code"), m.findById(1L).orElseThrow().attrs.suppliers
                    .stream().map(Supplier::name).toList());
            try (var rs = sql.executeQuery("SELECT count(*) FROM less_doc WHERE id>1 AND update_time IS NOT NULL")) {
                assertTrue(rs.next());
                assertEquals(0, rs.getInt(1));
            }
            session.rollback();
        }
    }

    @Test void arrayOperationsRejectMissingConditionsAndInvalidInput() {
        var m = previewMapper();
        assertThrows(IllegalArgumentException.class, () -> tags.removeAt(-1));
        assertThrows(IllegalArgumentException.class, () -> attrs.appendAll(Attrs::getTags, List.of()));
        assertThrows(IllegalArgumentException.class, () -> tags.containsAny(List.of()));
        assertThrows(IllegalArgumentException.class, () -> attrs.removeIf(Attrs::getSuppliers, s -> {}));
        assertThrows(IllegalArgumentException.class, () -> attrs.anyMatch(Attrs::getSuppliers, s -> s.get(Supplier::name)));
        assertThrows(IllegalArgumentException.class, () -> attrs.update(Attrs::getSuppliers, s -> s.set(Supplier::name, "x")));
        assertThrows(IllegalArgumentException.class, () -> attrs.update(Attrs::getSuppliers, s -> s.where(Supplier::name).eq("a")));
        assertThrows(IllegalArgumentException.class, () -> m.update().patch(attrs.update(Attrs::getSuppliers,
                s -> s.set(Supplier::name, "x").set(Supplier::name, "y").where(Supplier::name).eq("a"))).where(Material::getId).eq(1L).preview());
        assertThrows(IllegalArgumentException.class, () -> m.update().patch(attrs.appendAll(Attrs::getTags, List.of("a")))
                .set(tags.at(0), "b").where(Material::getId).eq(1L).preview());
    }

    @Test void mixedJsonEditsAndQueryCallbackRoundTrip() throws Exception {
        try (SqlSession session = fixture()) {
            Materials m = session.getMapper(Materials.class);
            assertEquals(2, m.insert(List.of(new Material(1, sample("red", 10)), new Material(2, sample("blue", 8)))));
            var paint = attrs.set(Attrs::getColor, "O'Reilly");
            var write = m.update().set(Material::getCode, "X").patch(paint, attrs.append(Attrs::getTags, "NEW"))
                    .jsonb(Material::getAttrs, j -> j
                            .increment(Attrs::getNetWeight, BigDecimal.ONE)
                            .get(Attrs::getQuality, q -> q.set(Quality::status, "PASS").increment(Quality::level, 2)))
                    .where(Material::getId).eq(1L).ifChanged();
            assertEquals(1, write.preview().sql().split("attrs = ", -1).length - 1);
            Material saved = write.returningOne().orElseThrow();
            assertEquals("X", saved.code);
            assertEquals("O'Reilly", saved.attrs.color);
            assertEquals(new Quality("PASS", 3), saved.attrs.quality);
            assertEquals(List.of("A", "B", "A", "NEW"), saved.attrs.tags);
            assertEquals(BigDecimal.valueOf(11), saved.attrs.netWeight);
            assertEquals(88L, saved.updateId.longValue());
            assertEquals(1, m.select().where(Material::getCode).eq("X").jsonb(Material::getAttrs, j -> j
                    .get(Attrs::getColor).eq("O'Reilly").get(Attrs::getNetWeight).gt(BigDecimal.TEN)
                    .contains(Attrs::getTags, "NEW").exists(Attrs::getQuality)
                    .get(Attrs::getQuality, q -> q.get(Quality::level).ge(3))).count());
            assertEquals(0, m.update().patch(paint).where(Material::getId).eq(1L).ifChanged().execute());
            assertEquals(1, m.update().patch(paint).where(Material::getId).eq(2L).execute());
            assertEquals(1, m.update().patch(attrs.decrement(Attrs::getNetWeight, BigDecimal.ONE),
                    attrs.remove(Attrs::getTags, "A")).jsonb(Material::getAttrs, j -> j.setNull(Attrs::getColor))
                    .where(Material::getId).eq(1L).execute());
            var after = m.findById(1L).orElseThrow();
            assertEquals(List.of("B", "NEW"), after.attrs.tags);
            assertEquals(BigDecimal.TEN, after.attrs.netWeight);
            assertEquals(1, m.select().jsonb(Material::getAttrs, j -> j.isJsonNull(Attrs::getColor)).count());
            assertEquals(1, m.update().patch(attrs.delete(Attrs::getColor)).where(Material::getId).eq(1L).execute());
            assertEquals(1, m.select().jsonb(Material::getAttrs, j -> j.missing(Attrs::getColor)).count());
            session.rollback();
            assertEquals(0, m.select().count());
        }
    }

    @Test void topLevelOrCannotBypassJsonOrChangeGuards() throws Exception {
        try (SqlSession session = fixture()) {
            Materials m = session.getMapper(Materials.class);
            var incomplete = sample("red", 10);
            incomplete.quality = null;
            incomplete.netWeight = null;
            assertEquals(2, m.insert(List.of(new Material(1, incomplete), new Material(2, sample("blue", 9)))));
            assertEquals(1, m.update().set(Material::getCode, "B")
                    .jsonb(Material::getAttrs, j -> j.get(Attrs::getQuality, q -> q.set(Quality::status, "PASS")))
                    .where(Material::getId).eq(1L).or(Material::getId).eq(2L).execute());
            assertEquals(1, m.update().patch(attrs.increment(Attrs::getNetWeight, BigDecimal.ONE))
                    .where(Material::getId).eq(1L).or(Material::getId).eq(2L).ifChanged().execute());
            assertEquals(0, m.update().set(Material::getCode, "A")
                    .where(Material::getId).eq(1L).or(Material::getId).eq(3L).ifChanged().execute());
            var untouched = m.findById(1L).orElseThrow();
            assertEquals("A", untouched.code);
            assertNull(untouched.updateTime);
            assertNull(untouched.updateId);
            assertEquals("B", m.findById(2L).orElseThrow().code);
        }
    }

    @Test void typedProjectionReadsOnlyThePathAndPreservesNulls() throws Exception {
        try (var session = fixture()) {
            var m = session.getMapper(Materials.class);
            assertEquals(2, m.insertInto().unnest().values(List.of(new Material(1, sample("green", 3)),
                    new Material(2, null))).execute());
            var colors = m.select(color).orderBy(Material::getId).asc();
            assertEquals(java.util.Arrays.asList("green", null), colors.values());
            assertFalse(colors.preview().sql().contains("color'key"));
            assertEquals(new Quality("WAIT", 1), m.select(attrs.get(Attrs::getQuality))
                    .where(Material::getId).eq(1L).value().orElseThrow());
            assertEquals(List.of(new Supplier("ACME")), m.select(attrs.get(Attrs::getSuppliers))
                    .where(Material::getId).eq(1L).value().orElseThrow());
        }
    }

    @Test void typedJsonbRoundTrip() throws Exception {
        try (SqlSession session = fixture(); Statement s = session.getConnection().createStatement()) {
            Materials m = session.getMapper(Materials.class);
            var created = m.insertInto().values(new Material(1, sample("red", 100))).returning().get(0);
            assertEquals("red", created.attrs.color);
            assertEquals(2, m.insert(List.of(new Material(2, sample("blue", 9)), new Material(3, null))));
            assertNull(m.findById(3L).orElseThrow().attrs);
            assertEquals(1, m.select().where(weight).gt(BigDecimal.TEN).and(color).eq("red")
                    .and(attrs.get(Attrs::isFragile)).eq(true).and(status).eq("WAIT").count());
            var supplier = attrs.get(Attrs::getSuppliers).at(0).get(Supplier::name);
            assertEquals(2, m.select().where(supplier).eq("ACME").and(tags.contains("A")).count());
            assertEquals(2, m.select().where(Material::getCode).eq("A")
                    .and(g -> g.where(color).eq("red").or(weight).between(BigDecimal.ONE, BigDecimal.TEN))
                    .page(1, 1).total());
            s.executeUpdate("UPDATE less_doc SET attrs = attrs || '{\"extra\":17}'::jsonb WHERE id=1");
            assertEquals(1, m.update().set(status, "PASS").set(color, "O'Reilly").set(weight, BigDecimal.TEN)
                    .set(supplier, "new").set(tags, tags.append("C")).where(Material::getId).eq(1L).execute());
            var saved = m.findById(1L).orElseThrow();
            assertEquals("O'Reilly", saved.attrs.color);
            assertEquals(new Quality("PASS", 1), saved.attrs.quality);
            assertEquals("new", saved.attrs.suppliers.get(0).name());
            assertEquals(List.of("A", "B", "A", "C"), saved.attrs.tags);
            assertEquals(88L, saved.updateId.longValue());
            assertNotNull(saved.updateTime);
            try (var rs = s.executeQuery("SELECT attrs ->> 'extra' FROM less_doc WHERE id=1")) {
                assertTrue(rs.next());
                assertEquals("17", rs.getString(1));
            }
            assertEquals(0, m.update().set(status, "PASS").where(Material::getId).eq(1L).ifChanged().execute());
            assertEquals(saved.updateTime, m.findById(1L).orElseThrow().updateTime);
            assertEquals(1, m.update().set(tags, tags.remove("A")).where(color).eq("O'Reilly").execute());
            assertEquals(List.of("B", "C"), m.findById(1L).orElseThrow().attrs.tags);
            assertEquals(0, m.update().set(status, "X").where(Material::getId).eq(3L).execute());
            assertNull(m.findById(3L).orElseThrow().updateTime);
            assertEquals(0, m.update().set(tags.at(12), "x").where(Material::getId).eq(1L).execute());
            assertEquals(1, m.update().set(color, color.jsonNull()).where(Material::getId).eq(1L).execute());
            assertEquals(1, m.select().where(color.isJsonNull()).and(color.exists()).count());
            assertEquals(1, m.update().set(color, color.delete()).where(Material::getId).eq(1L).execute());
            assertEquals(2, m.select().where(color.missing()).count());
            assertEquals(1, m.update().set(Material::getAttrs, sample("white", 42)).where(Material::getId).eq(3L).execute());
            assertEquals(2, m.update(List.of(new Material(1, sample("green", 4)), new Material(2, null)))
                    .set(Material::getAttrs).execute());
            assertNull(m.findById(2L).orElseThrow().attrs);
            assertEquals("green", m.select(Material::getAttrs).where(Material::getId).eq(1L).value().orElseThrow().color);
            assertEquals(1, m.update().setNull(Material::getAttrs).where(Material::getId).eq(1L).execute());
            assertNull(m.findById(1L).orElseThrow().attrs);
            assertEquals(1, m.update().set(attrs, attrs.merge(sample("purple", 8))).where(Material::getId).eq(3L).execute());
            assertEquals("purple", m.findById(3L).orElseThrow().attrs.color);
            assertEquals(2, m.update(List.of(new Material(1, sample("blue", 7)), new Material(3, null)))
                    .set(Material::getAttrs).unnest().executeOrThrow());
            assertEquals("blue", m.findById(1L).orElseThrow().attrs.color);
            assertNull(m.findById(3L).orElseThrow().attrs);
            session.rollback();
            assertEquals(0, m.select().count());
        }
    }
}
