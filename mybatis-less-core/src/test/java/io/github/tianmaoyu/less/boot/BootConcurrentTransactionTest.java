package io.github.tianmaoyu.less.boot;

import io.github.tianmaoyu.less.*;
import java.util.*;
import java.util.concurrent.*;
import org.apache.ibatis.annotations.Mapper;
import org.junit.jupiter.api.Test;
import org.mybatis.spring.annotation.MapperScan;
import org.springframework.boot.*;
import org.springframework.boot.autoconfigure.EnableAutoConfiguration;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.context.annotation.Bean;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.annotation.Transactional;
import static org.junit.jupiter.api.Assertions.*;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

/** Verifies annotation-driven Spring transactions and pooled multi-connection concurrency. */
class BootConcurrentTransactionTest {
    private static final String TABLE = "less_boot_tx_item";

    @Table(TABLE)
    public static class Item {
        public Long id;
        public Integer qty;
        public Item() {}
        public Item(long id, int qty) { this.id = id; this.qty = qty; }
        public Long getId() { return id; }
        public Integer getQty() { return qty; }
    }

    @Mapper public interface Items extends LessMapper<Item, Long> {}

    public static class TxService {
        private final Items items;
        public TxService(Items items) { this.items = items; }

        @Transactional
        public void deductThenFail(long id, int amount) {
            items.update().decrementIfEnough(Item::getQty, amount)
                    .where(Item::getId).eq(id).execute();
            throw new IllegalStateException("abort transaction after write");
        }

        @Transactional
        public int deduct(long id, int amount) {
            return items.update().decrementIfEnough(Item::getQty, amount)
                    .where(Item::getId).eq(id).execute();
        }
    }

    @SpringBootConfiguration
    @EnableAutoConfiguration
    @MapperScan(basePackageClasses = BootIntegrationTest.Items.class, annotationClass = Mapper.class)
    static class Application {
        @Bean TxService txService(Items items) { return new TxService(items); }
    }

    @Test void transactionalAnnotationAndConcurrentDeductionsHoldAcrossPooledConnections() throws Exception {
        String url = System.getenv("LESS_JDBC_URL");
        assumeTrue(url != null && !url.isBlank());
        ExecutorService pool = Executors.newFixedThreadPool(10);
        try (var context = new SpringApplicationBuilder(Application.class)
                .web(WebApplicationType.NONE).bannerMode(Banner.Mode.OFF)
                .properties(Map.of("spring.datasource.url", url,
                        "spring.datasource.username", System.getenv("LESS_USER"),
                        "spring.datasource.password", System.getenv("LESS_PASSWORD"),
                        "spring.datasource.hikari.maximum-pool-size", "6",
                        "logging.level.root", "WARN")).run()) {
            JdbcTemplate jdbc = context.getBean(JdbcTemplate.class);
            try {
                jdbc.execute("DROP TABLE IF EXISTS " + TABLE);
                jdbc.execute("CREATE TABLE " + TABLE + " (id BIGINT PRIMARY KEY, qty INT NOT NULL CHECK (qty >= 0))");
                jdbc.update("INSERT INTO " + TABLE + "(id, qty) VALUES (1, 100)");

                TxService service = context.getBean(TxService.class);
                assertThrows(IllegalStateException.class, () -> service.deductThenFail(1L, 30));
                assertEquals(100, jdbc.queryForObject("SELECT qty FROM " + TABLE + " WHERE id = 1", Integer.class),
                        "@Transactional rollback must revert writes made before the exception");
                assertEquals(1, service.deduct(1L, 10));
                assertEquals(90, context.getBean(Items.class).findById(1L).orElseThrow().qty.intValue());

                // Reset to 100, then run 200 concurrent attempts to deduct 3 with balance guards.
                jdbc.update("UPDATE " + TABLE + " SET qty = 100 WHERE id = 1");
                CountDownLatch start = new CountDownLatch(1);
                List<Future<Integer>> futures = new ArrayList<>();
                for (int t = 0; t < 10; t++) {
                    futures.add(pool.submit(() -> {
                        start.await(5, TimeUnit.SECONDS);
                        int sum = 0;
                        for (int i = 0; i < 20; i++) sum += service.deduct(1L, 3);
                        return sum;
                    }));
                }
                start.countDown();
                int totalDeducted = 0;
                for (Future<Integer> f : futures) totalDeducted += f.get(30, TimeUnit.SECONDS);
                assertEquals(33, totalDeducted, "Only 33 deductions of 3 can succeed on 100 units");
                assertEquals(1, jdbc.queryForObject("SELECT qty FROM " + TABLE + " WHERE id = 1", Integer.class).intValue());
            } finally {
                pool.shutdownNow();
                try { jdbc.execute("DROP TABLE IF EXISTS " + TABLE); } catch (Exception ignored) {}
            }
        } finally {
            pool.shutdownNow();
        }
    }
}
