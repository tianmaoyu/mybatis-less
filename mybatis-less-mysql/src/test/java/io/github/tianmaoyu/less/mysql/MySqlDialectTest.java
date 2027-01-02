package io.github.tianmaoyu.less.mysql;

import static org.junit.jupiter.api.Assertions.*;
import org.junit.jupiter.api.Test;

class MySqlDialectTest {
    @Test void quotesEachQualifiedSegmentSeparately() {
        MySqlDialect d = MySqlDialect.DEFAULT;
        assertEquals("`less_stock`", d.table("less_stock"));
        assertEquals("`less_test`.`order`", d.table("less_test.order"));
        assertEquals("`order`", d.column("order"));
        assertEquals("`rank`", d.column("rank"));
    }

    @Test void rejectsMalformedIdentifiers() {
        MySqlDialect d = MySqlDialect.DEFAULT;
        assertThrows(IllegalArgumentException.class, () -> d.table(null));
        assertThrows(IllegalArgumentException.class, () -> d.table(""));
        assertThrows(IllegalArgumentException.class, () -> d.table("a..b"));
        assertThrows(IllegalArgumentException.class, () -> d.table("a.b.c"));
        assertThrows(IllegalArgumentException.class, () -> d.table("bad`table"));
        assertThrows(IllegalArgumentException.class, () -> d.column("a.b"));
        assertThrows(IllegalArgumentException.class, () -> d.column("bad`col"));
    }
}
