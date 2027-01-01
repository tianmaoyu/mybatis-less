package io.github.tianmaoyu.less.pg;

import io.github.tianmaoyu.less.*;
import java.sql.*;
import java.util.List;
import java.util.concurrent.atomic.AtomicLong;
import org.apache.ibatis.datasource.unpooled.UnpooledDataSource;
import org.apache.ibatis.mapping.Environment;
import org.apache.ibatis.session.*;
import org.apache.ibatis.transaction.jdbc.JdbcTransactionFactory;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

class PgMapperTest {
    @Table("less_material")
    public static class Material {
        @Id(generated = true) public Long id;
        public String code;
        public Integer qty;
        public Long createId;
        public String createName;
        public Long updateId;
        public java.time.LocalDateTime updateTime;
        public Material() {}
        Material(String code, int qty) { this.code = code; this.qty = qty; }
        public String getCode() { return code; }
        public Integer getQty() { return qty; }
        public Long getCreateId() { return createId; }
    }

    public interface Materials extends PgMapper<Material, Long> {
        AtomicLong USER = new AtomicLong(7);
        @Override default FillRules fillRules() {
            return FillRules.audit(USER::get, () -> "User " + USER.get());
        }
    }

    @Test @SuppressWarnings("unchecked")
    void returningAndConflictRespectAuditFieldsAndRollback() throws Exception {
        String url = System.getenv("LESS_JDBC_URL");
        assumeTrue(url != null && url.startsWith("jdbc:postgresql:"));
        Configuration config = new Configuration(new Environment("pg", new JdbcTransactionFactory(), new UnpooledDataSource()));
        config.addMapper(Materials.class);
        try (Connection conn = DriverManager.getConnection(url, System.getenv("LESS_USER"), System.getenv("LESS_PASSWORD"))) {
            try (Statement s = conn.createStatement()) {
                s.execute("CREATE TEMPORARY TABLE less_material (id bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY,"
                        + "code varchar(64) UNIQUE, qty integer NOT NULL, create_id bigint NOT NULL,"
                        + "create_name varchar(64) NOT NULL, update_id bigint, update_time timestamp)");
            }
            conn.setAutoCommit(false);
            try (SqlSession session = new SqlSessionFactoryBuilder().build(config).openSession(conn)) {
                var m = session.getMapper(Materials.class);
                var created = m.insertInto(Material::getCode, Material::getQty).values(new Material("A", 4)).returning().get(0);
                assertNotNull(created.id);
                assertEquals(7L, created.createId.longValue());
                assertEquals("User 7", created.createName);
                assertNull(created.updateId);
                assertNull(created.updateTime);
                assertEquals(4, m.findById(created.id).orElseThrow().qty.intValue());
                Materials.USER.set(8);
                var both = m.insertInto().values(List.of(new Material("A", 6), new Material("B", 3)))
                        .onConflict(Material::getCode).doUpdate(Material::getQty).returning();
                assertEquals(2, both.size());
                var changed = m.findById(created.id).orElseThrow();
                assertEquals(6, changed.qty.intValue());
                assertEquals(7L, changed.createId.longValue());
                assertEquals("User 7", changed.createName);
                assertEquals(8L, changed.updateId.longValue());
                assertNotNull(changed.updateTime);
                var inserted = both.stream().filter(row -> "B".equals(row.code)).findFirst().orElseThrow();
                assertEquals("User 8", inserted.createName);
                assertEquals(8L, inserted.createId.longValue());
                assertNull(inserted.updateId);
                assertNull(inserted.updateTime);
                assertTrue(m.insertInto().values(new Material("A", 9)).onConflict(Material::getCode).doNothing().returning().isEmpty());
                assertThrows(IllegalArgumentException.class, () -> m.insertInto().values(new Material("A", 9))
                        .onConflict(Material::getCode).doUpdate(Material::getCreateId).execute());
                session.rollback();
                assertEquals(0, m.select().count());
            }
        }
    }
}
