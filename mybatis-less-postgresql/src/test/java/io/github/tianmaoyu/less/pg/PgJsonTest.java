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
    public record Supplier(String name) {}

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

    @Test void previewAndGuardsWithoutDatabase() {
        Materials m = (Materials) Proxy.newProxyInstance(getClass().getClassLoader(), new Class<?>[]{Materials.class},
                (proxy, method, args) -> {
                    if (method.isDefault()) return InvocationHandler.invokeDefault(proxy, method, args);
                    throw new AssertionError(method);
                });
        var q = m.select().where(color).eq("O'Reilly").and(weight).gt(BigDecimal.TEN);
        var sql = q.preview();
        assertEquals(sql, q.preview());
        assertFalse(sql.sql().contains("color'key"));
        assertFalse(sql.sql().contains("O'Reilly"));
        assertEquals(List.of("color'key", "O'Reilly", "net_weight", BigDecimal.TEN), sql.parameters());
        var upd = m.update().set(color, "blue").set(status, "PASS").byId(1L);
        assertEquals(1, upd.preview().sql().split("attrs = ", -1).length - 1);
        assertThrows(IllegalArgumentException.class, () -> m.select().where(json(Material::getCode)).eq("A").preview());
        assertThrows(IllegalStateException.class, () -> m.update().set(status, "PASS").preview());
        assertThrows(IllegalArgumentException.class, () -> m.update().set(color, "A").set(color, "B").byId(1L).preview());
        assertThrows(IllegalArgumentException.class, () -> m.update().set(attrs.get(Attrs::getQuality),
                new Quality("A", 1)).set(status, "B").byId(1L).preview());
        assertThrows(IllegalArgumentException.class, () -> m.update().setNull(Material::getAttrs).set(status, "B"));
        assertThrows(IllegalArgumentException.class, () -> tags.at(-1));
        assertThrows(IllegalArgumentException.class, () -> m.update().set(attrs.get(Attrs::getColor), 42).byId(1L).preview());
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

    @Test void typedJsonbRoundTrip() throws Exception {
        String url = System.getenv("LESS_JDBC_URL");
        assumeTrue(url != null && url.startsWith("jdbc:postgresql:"));
        var cfg = new Configuration(new Environment("pg", new JdbcTransactionFactory(), new UnpooledDataSource()));
        JSON.register(cfg, Material.class);
        JSON.register(cfg, Material.class);
        cfg.addMapper(Materials.class);
        try (Connection conn = DriverManager.getConnection(url, System.getenv("LESS_USER"), System.getenv("LESS_PASSWORD"));
             Statement s = conn.createStatement()) {
            s.execute("CREATE TEMP TABLE less_doc (id bigint PRIMARY KEY, attrs jsonb, code text,"
                    + "update_id bigint, update_time timestamp)");
            conn.setAutoCommit(false);
            try (SqlSession session = new SqlSessionFactoryBuilder().build(cfg).openSession(conn)) {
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
                        .set(supplier, "new").set(tags, tags.append("C")).byId(1L).execute());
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
                assertEquals(0, m.update().set(status, "PASS").byId(1L).ifChanged().execute());
                assertEquals(saved.updateTime, m.findById(1L).orElseThrow().updateTime);
                assertEquals(1, m.update().set(tags, tags.remove("A")).where(color).eq("O'Reilly").execute());
                assertEquals(List.of("B", "C"), m.findById(1L).orElseThrow().attrs.tags);
                assertEquals(0, m.update().set(status, "X").byId(3L).execute());
                assertNull(m.findById(3L).orElseThrow().updateTime);
                assertEquals(0, m.update().set(tags.at(12), "x").byId(1L).execute());
                assertEquals(1, m.update().set(color, color.jsonNull()).byId(1L).execute());
                assertEquals(1, m.select().where(color.isJsonNull()).and(color.exists()).count());
                assertEquals(1, m.update().set(color, color.delete()).byId(1L).execute());
                assertEquals(2, m.select().where(color.missing()).count());
                assertEquals(1, m.update().set(Material::getAttrs, sample("white", 42)).byId(3L).execute());
                assertEquals(2, m.update(List.of(new Material(1, sample("green", 4)), new Material(2, null)))
                        .set(Material::getAttrs).execute());
                assertNull(m.findById(2L).orElseThrow().attrs);
                assertEquals("green", m.select(Material::getAttrs).where(Material::getId).eq(1L).value().orElseThrow().color);
                assertEquals(1, m.update().setNull(Material::getAttrs).byId(1L).execute());
                assertNull(m.findById(1L).orElseThrow().attrs);
                assertEquals(1, m.update().set(attrs, attrs.merge(sample("purple", 8))).byId(3L).execute());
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
}
