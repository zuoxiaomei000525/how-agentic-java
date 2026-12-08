package com.howagentic.chapter07.component;

import java.io.ByteArrayOutputStream;
import java.net.URL;
import java.net.URLClassLoader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.regex.Pattern;
import java.util.stream.Stream;

import javax.tools.ToolProvider;

import com.howagentic.chapter07.town.World;

/**
 * 生成程序（核对组件）的校验、编译、执行与评分，对应 Python 版 town/component.py。
 *
 * <p>Python 版用 AST 白名单限制语法后在子进程里执行生成的 check(plan, task)；
 * Java 版等价做法是：<b>运行时编译</b>模型生成的 Java 源码（单一 {@code GeneratedChecker} 类、
 * 一个 {@code public boolean check(Map, Map)} 方法），用词法黑名单限制危险语法
 * （不允许导入非 java.util 包、反射、进程、线程、对象构造等），编译成功后
 * 加载执行并设置 4 秒超时。执行环境就是本进程 JVM，因此这是<b>教学级</b>限制，
 * 不是真正的沙箱——与 Python 版「NOT a general Python sandbox」的声明一致。
 *
 * <p>模型被要求生成的源码模板：
 * <pre>{@code
 * import java.util.*;
 * public class GeneratedChecker {
 *     public boolean check(Map plan, Map task) {
 *         // 规则全部来自 task，返回 boolean
 *     }
 * }
 * }</pre>
 */
public final class CheckerRunner {

    /** 源码长度上限（对应 Python 版 12000 字符）。 */
    private static final int MAX_SOURCE = 12000;

    /** 执行超时（秒，对应 Python 版 subprocess timeout=4）。 */
    private static final int TIMEOUT_SECONDS = 4;

    /** 允许的 import 前缀（仅 java.util 基础集合）。 */
    private static final Pattern ALLOWED_IMPORT = Pattern.compile(
            "^import java\\.util\\.(\\*|Map|List|ArrayList|HashMap|LinkedHashMap|Collections);$");

    /** 词法黑名单：出现即拒绝（对应 Python 版 AST 白名单的反面）。 */
    private static final List<String> FORBIDDEN_TOKENS = List.of(
            "package", "System.", "Runtime", "ProcessBuilder", "Process ",
            "Thread", "forName", "getDeclared", "ClassLoader", "Class.", "->", "::", "new ", "throw", "@");

    private static final ExecutorService EXECUTOR = Executors.newCachedThreadPool();

    private CheckerRunner() {
    }

    /** 校验生成源码（对应 Python 版 validate_source）。 */
    public static void validateSource(String source) {
        if (source == null || source.length() > MAX_SOURCE) {
            throw new IllegalArgumentException("组件源码长度不符");
        }
        if (!source.contains("class GeneratedChecker")) {
            throw new IllegalArgumentException("必须提供名为 GeneratedChecker 的类");
        }
        if (countOccurrences(source, "public boolean check(") != 1) {
            throw new IllegalArgumentException("只允许一个 public boolean check(plan, task) 方法");
        }
        // 逐个校验 import 行：只允许 java.util 基础集合
        for (String line : source.split("\n")) {
            String trimmed = line.trim();
            if (trimmed.startsWith("import")) {
                if (!ALLOWED_IMPORT.matcher(trimmed).matches()) {
                    throw new IllegalArgumentException("不允许的导入：" + trimmed);
                }
            }
        }
        for (String token : FORBIDDEN_TOKENS) {
            if (source.contains(token)) {
                throw new IllegalArgumentException("不允许的语法：" + token);
            }
        }
        // 递归防护：check(plan 出现两次以上视为方法体内递归调用自身
        if (countOccurrences(source, "check(plan") > 1) {
            throw new IllegalArgumentException("不允许递归调用 check");
        }
    }

    /** 对一组用例执行组件，返回逐用例的 boolean 判定（对应 Python 版 run_many）。 */
    public static List<Boolean> runMany(String source, List<Map<String, Object>> cases) {
        validateSource(source);
        Path workDir = null;
        try {
            workDir = Files.createTempDirectory("checker-run");
            Path sourceFile = workDir.resolve("GeneratedChecker.java");
            Files.writeString(sourceFile, source, StandardCharsets.UTF_8);
            ByteArrayOutputStream compileErrors = new ByteArrayOutputStream();
            int rc = ToolProvider.getSystemJavaCompiler().run(null, null, compileErrors,
                    "-encoding", "UTF-8", "-d", workDir.toString(), sourceFile.toString());
            if (rc != 0) {
                throw new IllegalArgumentException("组件执行失败（编译错误）："
                        + compileErrors.toString(StandardCharsets.UTF_8).trim());
            }
            try (URLClassLoader loader = new URLClassLoader(
                    new URL[]{workDir.toUri().toURL()}, CheckerRunner.class.getClassLoader())) {
                Class<?> clazz = loader.loadClass("GeneratedChecker");
                Object instance = clazz.getDeclaredConstructor().newInstance();
                java.lang.reflect.Method checkMethod = clazz.getMethod("check", Map.class, Map.class);
                List<Boolean> results = new ArrayList<>();
                for (Map<String, Object> item : cases) {
                    Object plan = item.get("plan");
                    Object task = item.get("task");
                    Future<Object> future = EXECUTOR.submit(() -> checkMethod.invoke(instance, plan, task));
                    try {
                        Object value = future.get(TIMEOUT_SECONDS, TimeUnit.SECONDS);
                        if (!(value instanceof Boolean bool)) {
                            throw new IllegalArgumentException("组件必须返回 bool");
                        }
                        results.add(bool);
                    } catch (TimeoutException e) {
                        future.cancel(true);
                        throw new IllegalArgumentException("组件执行超时（超过 " + TIMEOUT_SECONDS + " 秒）");
                    } catch (ExecutionException e) {
                        Throwable cause = e.getCause();
                        throw new IllegalArgumentException("组件执行失败（运行时异常）："
                                + (cause == null ? e : cause.getClass().getSimpleName()));
                    }
                }
                return results;
            }
        } catch (IllegalArgumentException e) {
            throw e;
        } catch (Exception e) {
            throw new IllegalArgumentException("组件执行失败（检查字段、类型与返回值）：" + e.getMessage(), e);
        } finally {
            if (workDir != null) {
                deleteRecursively(workDir);
            }
        }
    }

    /** 用固定任务与边界样例给组件评分（对应 Python 版 grade）。 */
    public static Map<String, Object> grade(String source) {
        List<World.Case> cases = World.checkerCases();
        List<Map<String, Object>> inputs = new ArrayList<>();
        for (World.Case item : cases) {
            Map<String, Object> input = new java.util.LinkedHashMap<>();
            input.put("plan", item.plan());
            input.put("task", item.task());
            inputs.add(input);
        }
        List<Boolean> actual = runMany(source, inputs);
        List<Map<String, Object>> rows = new ArrayList<>();
        boolean allOk = true;
        for (int i = 0; i < cases.size(); i++) {
            boolean expected = (Boolean) World.checkPlan(cases.get(i).plan(), cases.get(i).task()).get("ok");
            boolean got = actual.get(i);
            if (expected != got) {
                allOk = false;
            }
            Map<String, Object> row = new java.util.LinkedHashMap<>();
            row.put("case", cases.get(i).name());
            row.put("expected", expected);
            row.put("actual", got);
            rows.add(row);
        }
        Map<String, Object> result = new java.util.LinkedHashMap<>();
        result.put("ok", allOk);
        result.put("cases", rows);
        result.put("scope", "固定任务与边界样例；不代表任意 Java 程序或任意场景已安全、正确");
        return result;
    }

    private static int countOccurrences(String text, String token) {
        int count = 0;
        int index = 0;
        while ((index = text.indexOf(token, index)) >= 0) {
            count++;
            index += token.length();
        }
        return count;
    }

    /** 递归删除临时目录。 */
    private static void deleteRecursively(Path root) {
        if (root == null || !Files.exists(root)) {
            return;
        }
        try (Stream<Path> walk = Files.walk(root)) {
            walk.sorted(Comparator.reverseOrder()).forEach(p -> {
                try {
                    Files.deleteIfExists(p);
                } catch (Exception ignored) {
                    // 尽力清理，失败不影响主流程
                }
            });
        } catch (Exception ignored) {
            // 忽略清理失败
        }
    }
}
