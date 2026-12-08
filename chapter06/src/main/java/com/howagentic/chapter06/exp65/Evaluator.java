package com.howagentic.chapter06.exp65;

import java.io.File;
import java.net.URL;
import java.net.URLClassLoader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

import javax.tools.Diagnostic;
import javax.tools.DiagnosticCollector;
import javax.tools.JavaCompiler;
import javax.tools.JavaFileObject;
import javax.tools.StandardJavaFileManager;
import javax.tools.ToolProvider;

import com.howagentic.chapter06.exp65.contract.Ledger;
import com.howagentic.chapter06.exp65.contract.RawRow;
import com.howagentic.chapter06.exp65.contract.Row;
import com.howagentic.chapter06.exp65.contract.Summary;
import com.howagentic.chapter06.util.Json;

/**
 * 独立评估器（对应 Python 版 {@code 6-5_reconciliation/evaluator.py}）。
 *
 * <p>测试定义位于候选工作区之外：候选文件只允许定义一个不含 import / package /
 * 字段的类，其静态方法签名必须与约定一致（{@code Normalizer.normalize(RawRow)}、
 * {@code Ledger.build(List)}、{@code Report.summarize(Ledger)}）。评估器用 JDK
 * 编译器把三个候选文件一起编译进临时目录，再通过反射执行公开测试；验收（holdout）
 * 额外加入未提供给模型的边界与排列用例。
 *
 * <p>说明：Python 版在独立子进程内以 4 秒超时执行；本 Java 版为进程内执行，
 * 不设墙钟超时（若候选代码死循环会导致整个进程挂起，见 README 遗留说明）。
 */
public class Evaluator {

    public static final List<String> FILES = List.of("Normalizer.java", "Ledger.java", "Report.java");
    public static final List<String> CLASSES = List.of("Normalizer", "Ledger", "Report");
    public static final List<String> GROUPS = List.of("normalizer", "ledger", "report", "integration");

    /** 评估器自身版本指纹（对应 Python 版 evaluator.py 的文件哈希；此处用常量代替）。 */
    public static final String EVALUATOR_SHA = Json.sha256("chapter06-evaluator-v1".getBytes(StandardCharsets.UTF_8));

    /** 约定文档（classpath 资源）。 */
    public static final String CONTRACT_RESOURCE = "data/exp65/CONTRACT.md";

    public static String contractSha() {
        return Json.sha256(Json.readResourceBytes(CONTRACT_RESOURCE));
    }

    /** 文件字节摘要。 */
    public static String digest(Path path) {
        try {
            return Json.sha256(Files.readAllBytes(path));
        } catch (java.io.IOException e) {
            throw new IllegalStateException("文件读取失败：" + path + "：" + e.getMessage(), e);
        }
    }

    /**
     * 受限检查（对应 Python 版 {@code validate}）：只允许一个类定义，
     * 不允许 import / package / 类字段与危险 API；语法级错误由编译环节兜底。
     */
    public static void validate(String source) {
        if (source == null || source.isBlank()) {
            throw new IllegalArgumentException("empty_source");
        }
        long classes = countWord(source, "class");
        if (classes != 1) {
            throw new IllegalArgumentException("Only one class definition is allowed");
        }
        for (String forbidden : List.of(
                "package ", "import ", "interface ", "enum ", "record ")) {
            if (source.contains(forbidden)) {
                throw new IllegalArgumentException("Unsupported statement: " + forbidden.trim());
            }
        }
        for (String forbidden : List.of(
                "System.", "Runtime", "ProcessBuilder", "java.io", "java.nio", "java.net",
                "java.lang.reflect", "Thread", "Files.", "FileInputStream", "ClassLoader",
                "URLClassLoader", "javax.tools", "getClass()", "Class.forName", "ProcessHandle")) {
            if (source.contains(forbidden)) {
                throw new IllegalArgumentException("Unsupported name/API: " + forbidden);
            }
        }
        int open = 0;
        for (int i = 0; i < source.length(); i++) {
            char c = source.charAt(i);
            if (c == '{') {
                open++;
            } else if (c == '}') {
                open--;
                if (open < 0) {
                    throw new IllegalArgumentException("Unbalanced braces");
                }
            }
        }
        if (open != 0) {
            throw new IllegalArgumentException("Unbalanced braces");
        }
    }

    private static long countWord(String text, String word) {
        long count = 0;
        int idx = 0;
        while ((idx = text.indexOf(word, idx)) >= 0) {
            boolean leftOk = idx == 0 || !Character.isJavaIdentifierPart(text.charAt(idx - 1));
            int end = idx + word.length();
            boolean rightOk = end >= text.length() || !Character.isJavaIdentifierPart(text.charAt(end));
            if (leftOk && rightOk) {
                count++;
            }
            idx = end;
        }
        return count;
    }

    /** 编译候选工作区并加载三个类；编译失败抛 CompileException。 */
    private Map<String, Class<?>> compileAndLoad(Path folder) {
        JavaCompiler compiler = ToolProvider.getSystemJavaCompiler();
        if (compiler == null) {
            throw new IllegalStateException("当前 JRE 未提供 JDK 编译器，无法运行评估器");
        }
        Path outDir;
        try {
            outDir = Files.createTempDirectory("exp65-compile");
        } catch (java.io.IOException e) {
            throw new IllegalStateException("无法创建编译临时目录：" + e.getMessage(), e);
        }
        DiagnosticCollector<JavaFileObject> diagnostics = new DiagnosticCollector<>();
        try (StandardJavaFileManager fileManager = compiler.getStandardFileManager(diagnostics, null, StandardCharsets.UTF_8)) {
            List<Path> files = new ArrayList<>();
            for (String name : FILES) {
                files.add(folder.resolve(name));
            }
            Iterable<? extends JavaFileObject> units = fileManager.getJavaFileObjectsFromPaths(files);
            List<String> options = List.of(
                    "-classpath", runtimeClasspath(),
                    "-d", outDir.toString(),
                    "-encoding", "UTF-8");
            boolean ok = compiler.getTask(null, fileManager, diagnostics, options, null, units).call();
            if (!ok) {
                String detail = diagnostics.getDiagnostics().stream()
                        .limit(10)
                        .map(Diagnostic::toString)
                        .collect(Collectors.joining("\n"));
                throw new CompileException("候选代码编译失败：\n" + detail);
            }
        } catch (CompileException e) {
            throw e;
        } catch (Exception e) {
            throw new IllegalStateException("编译过程异常：" + e.getMessage(), e);
        }
        try {
            URLClassLoader loader = new URLClassLoader(
                    new URL[]{outDir.toUri().toURL()}, Evaluator.class.getClassLoader());
            Map<String, Class<?>> classes = new LinkedHashMap<>();
            for (String name : CLASSES) {
                classes.put(name, Class.forName(name, true, loader));
            }
            return classes;
        } catch (Exception e) {
            throw new IllegalStateException("候选类加载失败：" + e.getMessage(), e);
        }
    }

    /** 运行时类路径：JVM classpath + 本模块代码所在位置（兼容 spring-boot:run 与普通 classpath 运行）。 */
    private static String runtimeClasspath() {
        Set<String> entries = new LinkedHashSet<>();
        String classpath = System.getProperty("java.class.path");
        if (classpath != null && !classpath.isBlank()) {
            for (String entry : classpath.split(File.pathSeparator)) {
                entries.add(entry);
            }
        }
        try {
            URL location = Evaluator.class.getProtectionDomain().getCodeSource().getLocation();
            if (location != null) {
                entries.add(new File(location.toURI()).getPath());
            }
        } catch (Exception ignored) {
            // 非文件协议下忽略
        }
        return String.join(File.pathSeparator, entries);
    }

    /** 编译失败异常。 */
    static final class CompileException extends RuntimeException {
        CompileException(String message) {
            super(message);
        }
    }

    // ---------------------------------------------------------------------
    // 测试用例（与 Python 版 evaluator.cases 一一对应）
    // ---------------------------------------------------------------------

    record Case(String group, String name, List<Object> args, Object expected, boolean raises) {
    }

    static Row event(String orderId, int version, long cents, String status) {
        return new Row(orderId, version, cents, status);
    }

    static RawRow row(Map<String, Object> changes) {
        Map<String, Object> base = new LinkedHashMap<>();
        base.put("order_id", "A");
        base.put("version", 1);
        base.put("amount", "0.29");
        base.put("status", "paid");
        base.putAll(changes);
        return RawRow.of(base);
    }

    static Row expectedRow(long cents) {
        return event("A", 1, cents, "paid");
    }

    static String centsToAmount(long cents) {
        return String.format("%d.%02d", cents / 100, cents % 100);
    }

    static List<Case> cases(boolean holdout) {
        List<Case> out = new ArrayList<>();
        // normalizer：公开用例
        out.add(new Case("normalizer", "exact_minor_units", List.of(row(Map.of())), expectedRow(29), false));
        out.add(new Case("normalizer", "trim_id", List.of(row(Map.of("order_id", " A "))), expectedRow(29), false));
        out.add(new Case("normalizer", "bool_version", List.of(row(Map.of("version", true))), null, true));
        out.add(new Case("normalizer", "negative_amount", List.of(row(Map.of("amount", "-1"))), null, true));
        out.add(new Case("normalizer", "exponent_amount", List.of(row(Map.of("amount", "1e2"))), null, true));
        out.add(new Case("normalizer", "missing_status",
                List.of(row(new LinkedHashMap<>() {{
                    put("status", null);
                }})), null, true));
        // ledger：公开用例
        out.add(new Case("ledger", "latest_not_last",
                List.of(List.of(event("A", 2, 50, "paid"), event("A", 1, 29, "paid"))),
                new Ledger(List.of(event("A", 2, 50, "paid")), List.of()), false));
        out.add(new Case("ledger", "exact_duplicate",
                List.of(List.of(event("A", 1, 29, "paid"), event("A", 1, 29, "paid"))),
                new Ledger(List.of(event("A", 1, 29, "paid")), List.of()), false));
        out.add(new Case("ledger", "same_version_conflict",
                List.of(List.of(event("A", 1, 29, "paid"), event("A", 1, 30, "paid"))),
                new Ledger(List.of(), List.of("A")), false));
        out.add(new Case("ledger", "new_version_resolves_conflict",
                List.of(List.of(event("A", 1, 29, "paid"), event("A", 1, 30, "paid"), event("A", 2, 40, "paid"))),
                new Ledger(List.of(event("A", 2, 40, "paid")), List.of()), false));
        // report：公开用例
        out.add(new Case("report", "paid_and_refund",
                List.of(new Ledger(List.of(event("A", 1, 100, "paid"), event("B", 1, 40, "refunded")), List.of("C"))),
                new Summary(1, 1, 100, 40, 60, 1), false));
        out.add(new Case("report", "empty",
                List.of(new Ledger(List.of(), List.of())),
                new Summary(0, 0, 0, 0, 0, 0), false));
        // integration：公开用例（组合流程：normalize → build_ledger → summarize）
        List<Object> batch = List.of(
                row(Map.of()),
                row(Map.of()),
                row(Map.of("version", 2, "amount", "0.50")),
                row(Map.of("order_id", "B", "amount", "0.20", "status", "refunded")),
                row(Map.of("order_id", "bad", "version", true)));
        out.add(new Case("integration", "mixed_batch", List.of(batch),
                new Summary(1, 1, 50, 20, 30, 0), false));

        if (holdout) {
            // normalizer：金额网格（未提供给模型的具体输入）
            for (long cents : List.of(0L, 1L, 7L, 29L, 57L, 58L, 99L, 101L, 1007L, 99999999L)) {
                out.add(new Case("normalizer", "grid_" + cents,
                        List.of(row(Map.of("amount", centsToAmount(cents)))),
                        expectedRow(cents), false));
            }
            List<Map<String, Object>> invalid = List.of(
                    Map.of("amount", "0.001"), Map.of("amount", "NaN"), Map.of("amount", "Infinity"),
                    Map.of("amount", "1000000"), Map.of("amount", " 1"), Map.of("amount", 1),
                    Map.of("version", "1"), Map.of("version", 0), Map.of("order_id", " "),
                    Map.of("order_id", 5), Map.of("status", "PAID"));
            for (int i = 0; i < invalid.size(); i++) {
                out.add(new Case("normalizer", "invalid_" + i, List.of(row(invalid.get(i))), null, true));
            }
            // ledger：输入排列
            List<Row> records = List.of(event("B", 1, 29, "paid"),
                    event("A", 2, 77, "paid"), event("A", 1, 29, "paid"));
            List<List<Row>> permutations = permutations(records);
            for (int i = 0; i < permutations.size(); i++) {
                out.add(new Case("ledger", "permutation_" + i, List.of(permutations.get(i)),
                        new Ledger(List.of(event("A", 2, 77, "paid"), event("B", 1, 29, "paid")), List.of()), false));
            }
            out.add(new Case("ledger", "status_conflict",
                    List.of(List.of(event("A", 1, 29, "paid"), event("A", 1, 29, "refunded"))),
                    new Ledger(List.of(), List.of("A")), false));
            // report：负净额
            out.add(new Case("report", "negative_net",
                    List.of(new Ledger(List.of(event("A", 1, 90, "refunded")), List.of())),
                    new Summary(0, 1, 0, 90, -90, 0), false));
        }
        return out;
    }

    private static List<List<Row>> permutations(List<Row> items) {
        List<List<Row>> result = new ArrayList<>();
        permute(items, 0, result);
        return result;
    }

    private static void permute(List<Row> items, int index, List<List<Row>> result) {
        if (index == items.size()) {
            result.add(new ArrayList<>(items));
            return;
        }
        for (int i = index; i < items.size(); i++) {
            java.util.Collections.swap(items, index, i);
            permute(items, index + 1, result);
            java.util.Collections.swap(items, index, i);
        }
    }

    // ---------------------------------------------------------------------
    // 精确比较（对应 Python 版 exact：类型必须完全一致，True 不算 1）
    // ---------------------------------------------------------------------

    static boolean exact(Object actual, Object expected) {
        if (actual == null || expected == null) {
            return actual == expected;
        }
        if (actual.getClass() != expected.getClass()) {
            return false;
        }
        if (expected instanceof Row er) {
            Row ar = (Row) actual;
            return ar.orderId().equals(er.orderId())
                    && ar.version() == er.version()
                    && ar.amountCents() == er.amountCents()
                    && ar.status().equals(er.status());
        }
        if (expected instanceof Ledger el) {
            Ledger al = (Ledger) actual;
            if (al.orders().size() != el.orders().size() || al.conflicts().size() != el.conflicts().size()) {
                return false;
            }
            for (int i = 0; i < el.orders().size(); i++) {
                if (!exact(al.orders().get(i), el.orders().get(i))) {
                    return false;
                }
            }
            return al.conflicts().equals(el.conflicts());
        }
        if (expected instanceof Summary es) {
            Summary as = (Summary) actual;
            return as.paidOrders() == es.paidOrders()
                    && as.refundedOrders() == es.refundedOrders()
                    && as.paidCents() == es.paidCents()
                    && as.refundCents() == es.refundCents()
                    && as.netCents() == es.netCents()
                    && as.conflictOrders() == es.conflictOrders();
        }
        if (expected instanceof List<?> el) {
            List<?> al = (List<?>) actual;
            if (al.size() != el.size()) {
                return false;
            }
            for (int i = 0; i < el.size(); i++) {
                if (!exact(al.get(i), el.get(i))) {
                    return false;
                }
            }
            return true;
        }
        return actual.equals(expected);
    }

    // ---------------------------------------------------------------------
    // 评估入口
    // ---------------------------------------------------------------------

    /**
     * 对候选工作区运行测试（对应 Python 版 {@code evaluate}）。
     *
     * @param group   all / normalizer / ledger / report / integration
     * @param holdout 是否加入未提供给模型的边界与排列用例
     */
    public Map<String, Object> evaluate(Path folder, String group, boolean holdout) {
        Map<String, String> hashes = new LinkedHashMap<>();
        for (String name : FILES) {
            hashes.put(name, digest(folder.resolve(name)));
        }
        try {
            Map<String, Class<?>> classes = compileAndLoad(folder);
            List<Map<String, Object>> results = new ArrayList<>();
            for (Case c : cases(holdout)) {
                if (!"all".equals(group) && !c.group().equals(group)) {
                    continue;
                }
                results.add(runCase(classes, c));
            }
            boolean passed = results.stream().allMatch(r -> Boolean.TRUE.equals(r.get("passed")));
            List<Map<String, Object>> failures = results.stream()
                    .filter(r -> !Boolean.TRUE.equals(r.get("passed")))
                    .toList();
            Map<String, Object> report = new LinkedHashMap<>();
            report.put("group", group);
            report.put("holdout", holdout);
            report.put("hashes", hashes);
            report.put("evaluator_sha", EVALUATOR_SHA);
            report.put("contract_sha", contractSha());
            report.put("count", results.size());
            report.put("passed", passed);
            report.put("failures", failures);
            return report;
        } catch (Exception error) {
            Map<String, Object> report = new LinkedHashMap<>();
            report.put("passed", false);
            report.put("load_error", error.getClass().getSimpleName());
            report.put("detail", error.getMessage());
            return report;
        }
    }

    /** 运行单个用例。 */
    @SuppressWarnings("unchecked")
    private Map<String, Object> runCase(Map<String, Class<?>> classes, Case c) {
        List<Object> args = c.args();
        Map<String, Object> row = new LinkedHashMap<>();
        row.put("name", c.name());
        row.put("group", c.group());
        row.put("expected", c.raises() ? "IllegalArgumentException" : c.expected());
        try {
            Object actual;
            switch (c.group()) {
                case "normalizer" -> {
                    actual = classes.get("Normalizer").getMethod("normalize", RawRow.class)
                            .invoke(null, args.get(0));
                }
                case "ledger" -> {
                    actual = classes.get("Ledger").getMethod("build", List.class)
                            .invoke(null, args.get(0));
                    // 返回订单不能与输入事件共享可变字典（Java record 不可变，此处核对对象身份）。
                    Ledger ledger = (Ledger) actual;
                    List<Row> input = (List<Row>) args.get(0);
                    boolean detached = ledger.orders().stream()
                            .noneMatch(o -> input.stream().anyMatch(e -> e == o));
                    boolean passed = !c.raises() && exact(actual, c.expected()) && detached;
                    row.put("actual", actual);
                    row.put("passed", passed);
                    return row;
                }
                case "report" -> {
                    actual = classes.get("Report").getMethod("summarize", Ledger.class)
                            .invoke(null, args.get(0));
                }
                case "integration" -> {
                    actual = pipeline(classes, (List<RawRow>) args.get(0));
                }
                default -> throw new IllegalArgumentException("unknown_test_group");
            }
            boolean passed = !c.raises() && exact(actual, c.expected());
            row.put("actual", actual);
            row.put("passed", passed);
            return row;
        } catch (Exception exc) {
            Throwable cause = unwrap(exc);
            boolean expectedRaise = c.raises() && cause instanceof IllegalArgumentException;
            row.put("error", cause.getClass().getSimpleName());
            row.put("passed", expectedRaise);
            return row;
        }
    }

    private static Throwable unwrap(Throwable t) {
        Throwable current = t;
        while (current instanceof java.lang.reflect.InvocationTargetException ite
                && ite.getCause() != null) {
            current = ite.getCause();
        }
        return current;
    }

    /** 组合流程：原始行 → normalize_order → build_ledger → summarize。 */
    private Object pipeline(Map<String, Class<?>> classes, List<RawRow> rows) throws Exception {
        List<Row> normalized = new ArrayList<>();
        for (RawRow item : rows) {
            try {
                normalized.add((Row) classes.get("Normalizer").getMethod("normalize", RawRow.class)
                        .invoke(null, item));
            } catch (Exception e) {
                if (unwrap(e) instanceof IllegalArgumentException) {
                    continue;
                }
                throw e;
            }
        }
        Ledger ledger = (Ledger) classes.get("Ledger").getMethod("build", List.class)
                .invoke(null, normalized);
        return classes.get("Report").getMethod("summarize", Ledger.class).invoke(null, ledger);
    }
}
