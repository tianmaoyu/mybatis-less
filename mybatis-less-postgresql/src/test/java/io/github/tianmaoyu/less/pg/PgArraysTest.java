package io.github.tianmaoyu.less.pg;

import io.github.tianmaoyu.less.*;
import java.sql.*;
import java.time.LocalDateTime;
import java.util.List;
import org.apache.ibatis.datasource.unpooled.UnpooledDataSource;
import org.apache.ibatis.mapping.Environment;
import org.apache.ibatis.session.*;
import org.apache.ibatis.transaction.jdbc.JdbcTransactionFactory;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

class PgArraysTest {
    @Table("less_array_item")
    public static class Item {
        public Long id;
        public String[] tags;
        public Long[] zones;
        public Integer[] bins;
        public Long updateId;
        public LocalDateTime updateTime;
        public Long getId() { return id; }
        public String[] getTags() { return tags; }
        public Long[] getZones() { return zones; }
        public Integer[] getBins() { return bins; }
    }
    public interface Items extends PgMapper<Item, Long> {
        @Override default FillRules fillRules() { return FillRules.audit(() -> 12L, () -> "Ada"); }
    }

    private SqlSession fixture() throws SQLException {
        String url = System.getenv("LESS_JDBC_URL");
        assumeTrue(url != null && url.startsWith("jdbc:postgresql:"));
        var config = new Configuration(new Environment("pg", new JdbcTransactionFactory(), new UnpooledDataSource()));
        PgArrays.register(config, String[].class, Long[].class, Integer[].class);
        PgArrays.register(config, String[].class);
        config.addMapper(Items.class);
        Connection conn = DriverManager.getConnection(url, System.getenv("LESS_USER"), System.getenv("LESS_PASSWORD"));
        try (var sql = conn.createStatement()) {
            sql.execute("CREATE TEMP TABLE less_array_item(id bigint PRIMARY KEY, tags text[], zones bigint[], bins int[],"
                    + "update_id bigint, update_time timestamp)");
            sql.execute("INSERT INTO less_array_item(id,tags,zones,bins) VALUES"
                    + "(1,'{A,B,A,NULL}','{7,8}','{1,2}'),(2,'{}','{}','{}'),(3,NULL,NULL,NULL)");
            conn.setAutoCommit(false);
            return new SqlSessionFactoryBuilder().build(config).openSession(conn);
        } catch (SQLException | RuntimeException e) {
            conn.close();
            throw e;
        }
    }

    @Test void nativeArrayBindingAndPredicates() throws Exception {
        try (var session = fixture()) {
            var m = session.getMapper(Items.class);
            var row = new Item();
            row.id = 4L;
            row.tags = new String[]{"O'Reilly", "A,B", null};
            row.zones = new Long[]{9L, 12L};
            row.bins = new Integer[]{6};
            assertEquals(1, m.insert(row));
            var read = m.findById(4L).orElseThrow();
            assertArrayEquals(row.tags, read.tags);
            assertArrayEquals(row.zones, read.zones);
            assertArrayEquals(row.bins, read.bins);
            var query = m.select().array(Item::getTags).contains("O'Reilly")
                    .array(Item::getZones).containsAny(List.of(12L, 17L)).array(Item::getBins).size().eq(1);
            assertFalse(query.preview().sql().contains("O'Reilly"));
            assertEquals(1, query.count());
            assertEquals(1, m.select().array(Item::getTags).containsAll(List.of("B", "A")).count());
            assertEquals(1, m.select().array(Item::getTags).isEmpty().count());
            assertEquals(1, m.update().set(Item::getTags, new String[]{"X"}).where(Item::getId).eq(4L).execute());
            assertArrayEquals(new String[]{"X"}, m.findById(4L).orElseThrow().tags);
            session.rollback();
            assertEquals(3, m.select().count());
        }
    }

    @Test void nativeArrayMutationsSkipNullMissingAndOutOfBounds() throws Exception {
        try (var session = fixture()) {
            var m = session.getMapper(Items.class);
            assertEquals(0, m.update().array(Item::getTags).appendIfAbsent("A").where(Item::getId).eq(1L).execute());
            assertEquals(0, m.update().array(Item::getZones).remove(20L).where(Item::getId).eq(1L).execute());
            assertEquals(0, m.update().array(Item::getTags).removeAt(4).where(Item::getId).eq(1L).execute());
            assertNull(m.findById(1L).orElseThrow().updateTime);
            var row = m.update().array(Item::getTags).removeAt(0)
                    .array(Item::getZones).prepend(6L).array(Item::getBins).appendAll(List.of(3,4))
                    .where(Item::getId).eq(1L).ifChanged().returningOne().orElseThrow();
            assertArrayEquals(new String[]{"B", "A", null}, row.tags);
            assertArrayEquals(new Long[]{6L,7L,8L}, row.zones);
            assertArrayEquals(new Integer[]{1,2,3,4}, row.bins);
            assertEquals(12L, row.updateId.longValue());
            assertEquals(1, m.update().array(Item::getTags).remove("A").where(Item::getId).eq(1L).execute());
            assertArrayEquals(new String[]{"B", null}, m.findById(1L).orElseThrow().tags);
            assertEquals(1, m.update().array(Item::getTags).appendIfAbsent("B").where(Item::getId).ge(1L).execute());
            assertEquals(1, m.update().array(Item::getTags).append("C").where(Item::getId).eq(2L).execute());
            assertArrayEquals(new String[]{"B", "C"}, m.findById(2L).orElseThrow().tags);
            assertNull(m.findById(3L).orElseThrow().updateId);
            assertThrows(IllegalArgumentException.class, () -> m.update().array(Item::getTags).removeAt(-1));
            assertThrows(IllegalArgumentException.class, () -> m.update().array(Item::getTags).append("A")
                    .array(Item::getTags).remove("B").where(Item::getId).eq(1L).preview());
            assertThrows(IllegalStateException.class, () -> m.update().array(Item::getTags).append("A").execute());
        }
    }
}
