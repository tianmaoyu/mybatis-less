package io.github.tianmaoyu.less.contract;

import java.nio.file.*;
import java.util.*;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ApiContractTest {
    @Test void preserveOneZeroDeclarations() throws Exception {
        Path root = Path.of("..");
        var missing = new TreeSet<>(Files.readAllLines(root.resolve("docs/api-1.0.txt")));
        assertTrue(missing.size() > 100, "Missing 1.0 declarations");
        missing.removeAll(ApiBaseline.declarations(root));
        assertTrue(missing.isEmpty(), () -> "Review removed or modified declarations: " + missing);
    }
}
