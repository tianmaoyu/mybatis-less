package io.github.tianmaoyu.less.contract;

import com.sun.source.tree.*;
import com.sun.source.util.JavacTask;
import java.io.IOException;
import java.nio.file.*;
import java.util.*;
import java.util.stream.Collectors;
import javax.lang.model.element.Modifier;
import javax.tools.ToolProvider;

/** Source-level compatibility check. Reads declarations without class loading or dependency resolution. */
final class ApiBaseline {
    public static void main(String[] args) throws IOException {
        for (var line : declarations(Path.of("."))) System.out.println(line);
    }

    static SortedSet<String> declarations(Path root) throws IOException {
        var result = new TreeSet<String>();
        var compiler = ToolProvider.getSystemJavaCompiler();
        try (var files = compiler.getStandardFileManager(null, Locale.ROOT, java.nio.charset.StandardCharsets.UTF_8)) {
            var sources = new ArrayList<Path>();
            for (String module : List.of("core", "mysql", "postgresql")) {
                try (var paths = Files.walk(root.resolve("mybatis-less-" + module + "/src/main/java"))) {
                    sources.addAll(paths.filter(p -> p.toString().endsWith(".java")).toList());
                }
            }
            var units = files.getJavaFileObjectsFromPaths(sources);
            var task = (JavacTask) compiler.getTask(null, files, null, List.of("-proc:none"), null, units);
            for (var unit : task.parse()) {
                String pkg = unit.getPackageName().toString().replace("io.github.tianmaoyu.less", "less");
                for (var member : unit.getTypeDecls())
                    if (member instanceof ClassTree type) collect(pkg, type, false, result);
            }
        }
        return result;
    }

    private static boolean visible(ModifiersTree modifiers, boolean implicit) {
        var flags = modifiers.getFlags();
        return !flags.contains(Modifier.PRIVATE) && (implicit || flags.contains(Modifier.PUBLIC)
                || flags.contains(Modifier.PROTECTED));
    }

    private static void collect(String owner, ClassTree type, boolean implicit, Set<String> api) {
        if (!visible(type.getModifiers(), implicit)) return;
        String name = owner + "." + type.getSimpleName();
        boolean iface = type.getKind() == Tree.Kind.INTERFACE || type.getKind() == Tree.Kind.ANNOTATION_TYPE;
        api.add((name + " " + type.getKind() + " " + type.getTypeParameters()).stripTrailing());
        for (var member : type.getMembers()) {
            if (member instanceof ClassTree nested) collect(name, nested, iface, api);
            if (member instanceof VariableTree v && type.getKind() == Tree.Kind.RECORD
                    && !v.getModifiers().getFlags().contains(Modifier.STATIC))
                api.add(name + "#" + v.getName() + "() -> " + v.getType());
            if (!(member instanceof MethodTree m) || !visible(m.getModifiers(), iface)) continue;
            String params = m.getParameters().stream().map(p -> p.getType().toString()).collect(Collectors.joining(", "));
            String kind = m.getModifiers().getFlags().contains(Modifier.STATIC) ? " static" : "";
            api.add((name + "#" + m.getName() + "(" + params + ") -> " +
                    (m.getReturnType() == null ? "constructor" : m.getReturnType()) + kind + " " +
                    m.getTypeParameters()).stripTrailing());
        }
    }
}
