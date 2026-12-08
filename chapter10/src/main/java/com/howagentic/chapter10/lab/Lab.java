package com.howagentic.chapter10.lab;

import java.nio.charset.StandardCharsets;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import com.howagentic.chapter10.infra.Json;
import com.howagentic.chapter10.infra.Materials;
import com.howagentic.chapter10.infra.ModelClient;
import com.howagentic.chapter10.infra.SandboxRuntime;
import com.howagentic.chapter10.infra.Store;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.SerializationFeature;

/**
 * 四个实验共享的 I/O 框架（对应 Python 版 {@code workbench/lab.py}）。
 * 任务执行始终复用真实 Controller/Harness，不存在脚本化假执行。
 */
public final class Lab {

    /** 一次运行的环境：输出目录、状态库与沙盒运行时。 */
    public record RunContext(java.nio.file.Path folder, Store store, SandboxRuntime runtime) {
    }

    private Lab() {
    }

    /** 读取命令行选项（形如 --howagentic.chapter10.xxx=值），缺省时返回默认值。 */
    public static String opt(org.springframework.boot.ApplicationArguments args, String name, String def) {
        List<String> values = args.getOptionValues(name);
        return (values == null || values.isEmpty()) ? def : values.get(values.size() - 1);
    }

    /** 读取整数选项，缺省或非法时返回默认值。 */
    public static int intOpt(org.springframework.boot.ApplicationArguments args, String name, int def) {
        String value = opt(args, name, null);
        if (value == null) {
            return def;
        }
        try {
            return Integer.parseInt(value);
        } catch (NumberFormatException e) {
            return def;
        }
    }

    /** 读取可重复选项（例如 --compare 两个路径；单个逗号分隔值也会拆分）。 */
    public static List<String> listOpt(org.springframework.boot.ApplicationArguments args, String name) {
        List<String> values = args.getOptionValues(name);
        if (values == null || values.isEmpty()) {
            return List.of();
        }
        List<String> result = new ArrayList<>();
        for (String value : values) {
            for (String part : value.split(",")) {
                if (!part.isBlank()) {
                    result.add(part.trim());
                }
            }
        }
        return result;
    }

    /** 新建本次运行的数据目录，返回 folder / store / runtime。 */
    public static RunContext newRun(java.nio.file.Path resultsDir, String name) {
        String stamp = LocalDateTime.now().format(DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss"))
                + "-" + Store.shortId();
        java.nio.file.Path folder = resultsDir.resolve(name + "-" + stamp);
        try {
            java.nio.file.Files.createDirectories(folder);
        } catch (java.io.IOException e) {
            throw new IllegalStateException("创建输出目录失败：" + e.getMessage(), e);
        }
        Store store = new Store(folder.resolve("workspace"));
        SandboxRuntime runtime = new SandboxRuntime(folder.resolve("workspaces"));
        System.out.println("本次工作台数据：" + store.root());
        return new RunContext(folder, store, runtime);
    }

    /** 校验模型配置（LLM_BASE_URL / LLM_MODEL_ID / LLM_API_KEY 或 BOOK_* 已解析进 Spring 配置）。 */
    public static ModelClient requireModel(ModelClient client) {
        String base = String.valueOf(client.identity().getOrDefault("base", ""));
        String model = String.valueOf(client.identity().getOrDefault("model", ""));
        if (base.isBlank() || model.isBlank()) {
            throw new IllegalStateException("请先配置 LLM_BASE_URL、LLM_MODEL_ID、LLM_API_KEY"
                    + "（或 BOOK_BASE_URL、BOOK_MODEL、BOOK_API_KEY）后再运行实验");
        }
        return client;
    }

    /**
     * 观察真实任务执行（对应 Python execute）：轮询状态变化，超时则暂停运行中的任务。
     * 返回状态变化样本列表。
     */
    public static List<Map<String, Object>> execute(com.howagentic.chapter10.infra.Controller controller,
                                                    int timeoutSeconds) {
        double started = System.nanoTime() / 1e9;
        List<Map<String, Object>> samples = new ArrayList<>();
        List<Map<String, Object>> last = null;
        controller.start();
        try {
            while (true) {
                List<Map<String, Object>> tasks = controller.store().tasks();
                List<Map<String, Object>> states = new ArrayList<>();
                for (Map<String, Object> task : tasks) {
                    Map<String, Object> state = new LinkedHashMap<>();
                    state.put("id", task.get("id"));
                    state.put("status", task.get("status"));
                    states.add(state);
                }
                if (!states.equals(last)) {
                    Map<String, Object> row = new LinkedHashMap<>();
                    row.put("seconds", Math.round((System.nanoTime() / 1e9 - started) * 1000.0) / 1000.0);
                    Map<String, Object> taskStates = new LinkedHashMap<>();
                    for (Map<String, Object> task : tasks) {
                        taskStates.put(String.valueOf(task.get("title")), task.get("status"));
                    }
                    row.put("tasks", taskStates);
                    samples.add(row);
                    last = states;
                    StringBuilder line = new StringBuilder();
                    for (Map<String, Object> task : tasks) {
                        if (line.length() > 0) {
                            line.append(" · ");
                        }
                        line.append(task.get("title")).append(": ").append(task.get("status"));
                    }
                    System.out.println(line);
                }
                boolean allDone = tasks.stream().noneMatch(t ->
                        List.of("queued", "running", "pausing", "cancelling").contains(t.get("status")));
                if (allDone) {
                    break;
                }
                if (System.nanoTime() / 1e9 - started >= timeoutSeconds) {
                    for (Map<String, Object> task : tasks) {
                        if (List.of("queued", "running").contains(task.get("status"))) {
                            controller.action((String) task.get("id"), "pause");
                        }
                    }
                    break;
                }
                Thread.sleep(300);
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        } finally {
            controller.shutdown();
        }
        return samples;
    }

    /** 汇总任务结果行（Python outcomes）。 */
    @SuppressWarnings("unchecked")
    public static List<Map<String, Object>> outcomes(Store store) {
        List<Map<String, Object>> rows = new ArrayList<>();
        for (Map<String, Object> task : store.tasks()) {
            String ident = (String) task.get("id");
            List<Map<String, Object>> events = store.events(ident);
            Double completedAt = null;
            for (int i = events.size() - 1; i >= 0; i--) {
                if ("completed".equals(events.get(i).get("kind"))) {
                    completedAt = ((Number) events.get(i).get("at")).doubleValue();
                    break;
                }
            }
            Map<String, Object> artifact = (Map<String, Object>) task.getOrDefault("artifact", Map.of());
            Map<String, Object> check = (Map<String, Object>) artifact.getOrDefault("check", Map.of());
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("id", ident);
            row.put("title", task.get("title"));
            row.put("status", task.get("status"));
            row.put("input_fingerprint", fingerprint(task));
            row.put("passed", "completed".equals(task.get("status")) && Boolean.TRUE.equals(check.get("passed")));
            row.put("check", check);
            row.put("delivery_seconds", completedAt == null ? null
                    : Math.round((completedAt - ((Number) task.get("created")).doubleValue()) * 1000.0) / 1000.0);
            Map<String, Object> timeline = store.timeline(ident);
            row.put("phases", timeline.get("seconds_by_phase"));
            row.put("incomplete_intervals", timeline.get("incomplete_intervals"));
            row.put("calls", task.get("calls"));
            row.put("tokens", task.get("tokens"));
            row.put("unknown_usage", task.get("unknown_usage"));
            row.put("budget", store.budgetState(ident));
            row.put("error", task.get("error"));
            row.put("files", artifact.getOrDefault("files", List.of()));
            rows.add(row);
        }
        return rows;
    }

    /** 输入指纹：prompt + kind + attachments 的 SHA-256（用于并发对照校验一致性）。 */
    private static String fingerprint(Map<String, Object> task) {
        Map<String, Object> digestSource = new LinkedHashMap<>();
        digestSource.put("prompt", task.get("prompt"));
        digestSource.put("kind", task.get("kind"));
        digestSource.put("attachments", task.get("attachments"));
        try {
            ObjectMapper sorted = new ObjectMapper().enable(SerializationFeature.ORDER_MAP_ENTRIES_BY_KEYS);
            String json = sorted.writeValueAsString(digestSource);
            return Materials.sha256Hex(json.getBytes(StandardCharsets.UTF_8));
        } catch (Exception e) {
            throw new IllegalStateException("指纹计算失败", e);
        }
    }

    /** 生成 result.json 与 report.html（Python report）。 */
    @SuppressWarnings("unchecked")
    public static Map<String, Object> report(java.nio.file.Path folder, Store store, String title,
                                             Map<String, Object> observations, List<Map<String, Object>> samples,
                                             Integer deadlineSeconds) {
        List<Map<String, Object>> rows = outcomes(store);
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("title", title);
        result.put("service", store.tasks().isEmpty() ? Map.of() : store.tasks().get(0).get("service"));
        result.put("tasks", rows);
        result.put("observations", observations == null ? Map.of() : observations);
        result.put("timeline", samples == null ? List.of() : samples);
        result.put("deadline_seconds", deadlineSeconds);
        result.put("measured_at", LocalDateTime.now().format(DateTimeFormatter.ISO_LOCAL_DATE_TIME));
        int submitted = rows.size();
        long qualified = rows.stream().filter(r -> Boolean.TRUE.equals(r.get("passed"))).count();
        long onTimeQualified = deadlineSeconds == null ? 0 : rows.stream()
                .filter(r -> Boolean.TRUE.equals(r.get("passed")) && r.get("delivery_seconds") != null
                        && ((Number) r.get("delivery_seconds")).doubleValue() <= deadlineSeconds)
                .count();
        long knownTokens = rows.stream().mapToLong(r -> ((Number) r.get("tokens")).longValue()).sum();
        long unknownRequests = rows.stream().mapToLong(r -> ((Number) r.get("unknown_usage")).longValue()).sum();
        Map<String, Object> summary = new LinkedHashMap<>();
        summary.put("submitted", submitted);
        summary.put("qualified", qualified);
        summary.put("on_time_qualified", deadlineSeconds == null ? null : onTimeQualified);
        summary.put("known_tokens", knownTokens);
        summary.put("unknown_usage_requests", unknownRequests);
        result.put("summary", summary);
        Json.write(folder.resolve("result.json"), result);
        writeReportHtml(folder, store, title, rows, observations, deadlineSeconds);
        System.out.println("打开结果：" + folder.resolve("report.html"));
        System.out.println("在工作台中打开同一批任务（先结束本实验进程）：");
        System.out.println("mvn spring-boot:run -Dspring-boot.run.arguments=\"--howagentic.chapter10.experiment=workbench"
                + " --howagentic.chapter10.data=" + store.root() + "\"");
        return result;
    }

    private static void writeReportHtml(java.nio.file.Path folder, Store store, String title,
                                        List<Map<String, Object>> rows, Map<String, Object> observations,
                                        Integer deadlineSeconds) {
        StringBuilder body = new StringBuilder();
        for (Map<String, Object> r : rows) {
            String ident = (String) r.get("id");
            boolean passed = Boolean.TRUE.equals(r.get("passed"));
            String link;
            if (java.nio.file.Files.isRegularFile(store.root().resolve("artifacts").resolve(ident + ".zip"))) {
                link = "<a href=\"workspace/artifacts/" + ident + ".zip\">下载实际成果</a>";
            } else {
                link = "尚无可下载成果";
            }
            body.append("<section><h2>").append(escape(String.valueOf(r.get("title")))).append("</h2><p>")
                    .append(escape(String.valueOf(r.get("status")))).append(" · ")
                    .append(passed ? "验收通过" : "尚未合格交付").append("　").append(link).append("</p>");
            body.append("<table><tr><th>提交至合格交付</th><th>请求数</th><th>已知 token</th><th>未知用量请求</th></tr>");
            Object delivery = r.get("delivery_seconds");
            body.append("<tr><td>").append(delivery == null ? "未完成" : escape(String.valueOf(delivery)) + " 秒")
                    .append("</td><td>").append(r.get("calls")).append("</td><td>").append(r.get("tokens"))
                    .append("</td><td>").append(r.get("unknown_usage")).append("</td></tr></table>");
            Map<String, Object> phases = (Map<String, Object>) r.get("phases");
            StringBuilder phaseLine = new StringBuilder();
            for (Map.Entry<String, Object> e : phases.entrySet()) {
                phaseLine.append(e.getKey()).append(": ").append(e.getValue()).append(" 秒　");
            }
            body.append("<p>").append(escape(phaseLine.toString())).append("</p>");
            if (r.get("error") != null && !String.valueOf(r.get("error")).isBlank()) {
                body.append("<p>").append(escape(String.valueOf(r.get("error")))).append("</p>");
            }
            Map<String, Object> detail = new LinkedHashMap<>();
            detail.put("check", r.get("check"));
            detail.put("budget", r.get("budget"));
            body.append("<details><summary>核对交付要求与预算</summary><pre>")
                    .append(escape(Json.toJson(detail))).append("</pre></details></section>");
        }
        if (observations != null && !observations.isEmpty()) {
            body.append("<section><h2>本次观察</h2><pre>")
                    .append(escape(Json.toJson(observations))).append("</pre></section>");
        }
        String page = "<!doctype html><html lang=\"zh\"><meta charset=\"utf-8\">"
                + "<meta name=\"viewport\" content=\"width=device-width\">"
                + "<title>" + escape(title) + "</title>"
                + "<style>body{max-width:1050px;margin:48px auto;padding:0 24px;background:#f3f5ef;color:#29463a;font:16px/1.8 system-ui}"
                + "section{background:white;padding:24px;margin:20px 0;border-radius:16px}table{width:100%;text-align:left}"
                + "th,td{padding:10px;border-bottom:1px solid #ddd}pre{white-space:pre-wrap;overflow-wrap:anywhere}a{color:#286c54}</style>"
                + "<h1>" + escape(title) + "</h1>"
                + "<p>通过本次配置的模型接口与 Java 受限沙盒执行。失败和未完成任务同样保留；未知用量不按零计算。</p>"
                + body + "</html>";
        try {
            java.nio.file.Files.writeString(folder.resolve("report.html"), page, StandardCharsets.UTF_8);
        } catch (java.io.IOException e) {
            throw new IllegalStateException("写入 report.html 失败", e);
        }
    }

    /**
     * 两次运行的并发对照（Python compare_runs）：校验服务、输入、预算与时间目标一致，
     * 输出 comparison.json + comparison.html。不调用模型。
     */
    public static void compareRuns(List<java.nio.file.Path> paths, java.nio.file.Path target) {
        List<Map<String, Object>> runs = new ArrayList<>();
        for (java.nio.file.Path path : paths) {
            runs.add(Json.readMap(path));
        }
        if (runs.size() != 2) {
            throw new IllegalArgumentException("对照需要恰好两份 result.json");
        }
        Map<String, Object> a = runs.get(0);
        Map<String, Object> b = runs.get(1);
        List<List<Object>> fingerprints = new ArrayList<>();
        List<List<Object>> budgets = new ArrayList<>();
        for (Map<String, Object> run : runs) {
            List<Map<String, Object>> tasks = (List<Map<String, Object>>) run.get("tasks");
            fingerprints.add(tasks.stream().map(t -> t.get("input_fingerprint")).toList());
            budgets.add(tasks.stream().map(t -> (Object) ((Map<?, ?>) t.get("budget")).get("max_calls")).toList());
        }
        checkEqual("服务与模型", List.of(a.get("service"), b.get("service")));
        checkEqual("输入与提交顺序", fingerprints);
        checkEqual("任务请求上限", budgets);
        checkEqual("交付时间目标", List.of(a.get("deadline_seconds"), b.get("deadline_seconds")));

        List<Map<String, Object>> columns = new ArrayList<>();
        for (Map<String, Object> run : runs) {
            List<Map<String, Object>> tasks = (List<Map<String, Object>>) run.get("tasks");
            List<Map<String, Object>> qualified = tasks.stream()
                    .filter(t -> Boolean.TRUE.equals(t.get("passed"))).toList();
            Map<String, Object> observations = (Map<String, Object>) run.get("observations");
            Map<String, Object> summary = (Map<String, Object>) run.get("summary");
            Map<String, Object> column = new LinkedHashMap<>();
            column.put("执行位置", observations.getOrDefault("slots", "-"));
            column.put("提交任务", tasks.size());
            column.put("合格交付", qualified.size());
            column.put("按时合格", summary.getOrDefault("on_time_qualified", 0));
            column.put("未合格或未完成", tasks.size() - qualified.size());
            column.put("合格任务平均完成秒数", qualified.isEmpty() ? null
                    : Math.round(qualified.stream().mapToDouble(t -> ((Number) t.get("delivery_seconds")).doubleValue())
                            .average().orElse(0) * 1000.0) / 1000.0);
            column.put("全部任务已知token", tasks.stream().mapToLong(t -> ((Number) t.get("tokens")).longValue()).sum());
            column.put("未知用量请求", tasks.stream().mapToLong(t -> ((Number) t.get("unknown_usage")).longValue()).sum());
            columns.add(column);
        }
        Map<String, Object> values = new LinkedHashMap<>();
        values.put("sources", paths.stream().map(p -> p.toAbsolutePath().toString()).toList());
        values.put("values", columns);
        Json.write(target.resolve("comparison.json"), values);
        StringBuilder table = new StringBuilder();
        table.append("<table><tr><th>观察项</th><th>第一次运行</th><th>第二次运行</th></tr>");
        for (String key : columns.get(0).keySet()) {
            table.append("<tr><td>").append(escape(key)).append("</td>");
            for (Map<String, Object> column : columns) {
                table.append("<td>").append(escape(String.valueOf(column.get(key)))).append("</td>");
            }
            table.append("</tr>");
        }
        String html = "<!doctype html><meta charset=\"utf-8\">"
                + "<style>body{max-width:900px;margin:50px auto;font:18px/1.8 system-ui;color:#29463a}"
                + "td,th{padding:12px;border-bottom:1px solid #ddd}</style>"
                + "<h1>并发设置怎样影响实际交付</h1>" + table + "</table>"
                + "<p>计时从各任务提交开始。未完成与失败均保留在分母中；平均完成时间只描述合格任务。"
                + "一次小批量对照用于定位现象，不能确定稳定性能或尾延迟。模型、服务负载与宿主状态可能影响结果。</p>";
        try {
            java.nio.file.Files.createDirectories(target);
            java.nio.file.Files.writeString(target.resolve("comparison.html"), html, StandardCharsets.UTF_8);
        } catch (java.io.IOException e) {
            throw new IllegalStateException("写入 comparison.html 失败", e);
        }
        System.out.println("打开对照：" + target.resolve("comparison.html"));
    }

    private static void checkEqual(String name, List<?> values) {
        if (!values.get(0).equals(values.get(1))) {
            throw new IllegalArgumentException(name + "不同，不能作为同条件并发对照");
        }
    }

    private static String escape(String value) {
        return value.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;")
                .replace("\"", "&quot;");
    }
}
