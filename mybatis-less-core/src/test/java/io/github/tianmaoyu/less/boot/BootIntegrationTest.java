package io.github.tianmaoyu.less.boot;

import io.github.tianmaoyu.less.*;
import io.github.tianmaoyu.less.plugin.SqlObserver;
import java.util.*;
import java.util.stream.LongStream;
import org.apache.ibatis.annotations.Mapper;
import org.junit.jupiter.api.Test;
import org.mybatis.spring.annotation.MapperScan;
import org.springframework.boot.*;
import org.springframework.boot.autoconfigure.EnableAutoConfiguration;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.context.annotation.Bean;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import static org.junit.jupiter.api.Assertions.*;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

class BootIntegrationTest {
    @Table("less_boot_sample")
    public static class Item {
        public Long id;
        public Integer qty;
        public Long getId() { return id; }
        public Integer getQty() { return qty; }
        public Item() {}
        Item(long id) { this.id = id; qty = 3; }
    }
    @Mapper public interface Items extends LessMapper<Item, Long> {}

    @SpringBootConfiguration
    @EnableAutoConfiguration
    @MapperScan(basePackageClasses = Items.class, annotationClass = Mapper.class)
    static class Application {
        final List<SqlObserver.Measurement> measurements = new ArrayList<>();
        @Bean SqlObserver observer() { return new SqlObserver(measurements::add); }
    }

    @Test void bootMapperRollsBackAndMeasuresBatchWrites() {
        String url = System.getenv("LESS_JDBC_URL");
        assumeTrue(url != null && !url.isBlank());
        try (var context = new SpringApplicationBuilder(Application.class)
                .web(WebApplicationType.NONE).bannerMode(Banner.Mode.OFF)
                .properties(Map.of("spring.datasource.url", url,
                        "spring.datasource.username", System.getenv("LESS_USER"),
                        "spring.datasource.password", System.getenv("LESS_PASSWORD"),
                        "spring.datasource.hikari.maximum-pool-size", "1")).run()) {
            var jdbc = context.getBean(JdbcTemplate.class);
            var items = context.getBean(Items.class);
            var events = context.getBean(Application.class).measurements;
            var tx = new TransactionTemplate(context.getBean(PlatformTransactionManager.class));
            // A single pooled connection keeps this isolated temporary table across transactions.
            jdbc.execute("CREATE TEMPORARY TABLE less_boot_sample (id BIGINT PRIMARY KEY, qty INT NOT NULL)");
            tx.executeWithoutResult(status -> {
                assertEquals(1, items.insert(new Item(1)));
                assertEquals(1, items.update().decrementIfEnough(Item::getQty, 1)
                        .where(Item::getId).eq(1L).executeOrThrow());
                assertEquals(2, items.findById(1L).orElseThrow().qty.intValue());
                status.setRollbackOnly();
            });
            assertEquals(0L, items.select().count());
            assertTrue(events.stream().anyMatch(e -> e.success() && e.parameters() == 3 && e.rows() == 1));
            var rows = LongStream.rangeClosed(1, 5000).mapToObj(Item::new).toList();
            long[] samples = new long[10];
            for (int i = -2; i < samples.length; i++) {
                long elapsed = Objects.requireNonNull(tx.execute(status -> {
                    long start = System.nanoTime();
                    assertEquals(rows.size(), items.insertBatch(rows));
                    long nanos = System.nanoTime() - start;
                    assertEquals(rows.size(), items.select().count());
                    status.setRollbackOnly();
                    return nanos;
                }));
                if (i >= 0) samples[i] = elapsed;
            }
            assertEquals(0L, items.select().count());
            Arrays.sort(samples);
            System.out.printf(Locale.ROOT, "LESS_BENCH boot insert rows=5000 chunk=500 runs=10 median_ms=%.2f max_ms=%.2f%n",
                    (samples[4] + samples[5]) / 2e6, samples[9] / 1e6);
        }
    }
}
