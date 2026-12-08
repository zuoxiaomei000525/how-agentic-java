package com.howagentic.chapter07.lab;

import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.Set;
import java.util.function.Consumer;
import java.util.stream.Collectors;
import java.util.stream.Stream;

import com.howagentic.chapter07.llm.JsonUtil;
import com.howagentic.chapter07.llm.LlmClient;
import com.howagentic.chapter07.tools.LabToolExecutor;
import com.howagentic.chapter07.tools.ToolExecutor;
import com.howagentic.chapter07.tools.TownTools;
import com.howagentic.chapter07.town.World;

import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.chat.messages.Message;
import org.springframework.ai.chat.messages.SystemMessage;
import org.springframework.ai.chat.messages.ToolResponseMessage;
import org.springframework.ai.chat.messages.UserMessage;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.ai.tool.ToolCallback;
import org.springframework.ai.support.ToolCallbacks;

/**
 * 三个独立实验的共用机制，对应 Python 版 town/lab_core.py：
 * 新会话（每次执行全新工具上下文）、不可变的操作目录（operations/）、
 * 共用请求预算与验收，以及 execute / compare / new_task / checked_plan 等核心函数。
 */
public final class LabCore {

    /** 单个工作目录的请求预算缺省（对应 Python 版 CAP = 60）。 */
    public static final int CAP = 60;

    /** 独立实验的系统提示词（对应 Python 版 lab_core.SYSTEM）。 */
    public static final String SYSTEM = "你是活动筹备助手。通过工具查阅当前场地与本批库存，形成方案并调用 deliver 交付。"
            + "分钟数表示时间，规则以本次现场资料为准。可以使用 preview 核对方案。"
            + "若有技能，可读取后使用；若有核对组件，可调用它检查方案。"
            + "工具反馈可用于修订；不要以口头回答代替实际交付。不输出内部思考。";

    /** 每场执行的最大模型轮次（对应 Python 版 execute 的 range(6)）。 */
    private static final int MAX_ROUNDS = 6;

    /** 单次响应允许的最大并行工具调用（对应 Python 版 12 项）。 */
    private static final int MAX_PARALLEL_CALLS = 12;

    private LabCore() {
    }

    /** 实验装配（由各 Lab 构造）。 */
    public record Settings(ChatModel chatModel, String baseUrl, String model,
                           int cap, Path sourceDir, Path runsDir) {
    }

    /** 实验工作目录：不可变操作文件夹 + 惰性模型客户端 + 保存/草稿工具。 */
    public static class Operation {
        private final Path root;
        private final Path folder;
        private final Settings settings;
        private LlmClient client;

        Operation(Path root, Path folder, Settings settings) {
            this.root = root;
            this.folder = folder;
            this.settings = settings;
        }

        public Path root() {
            return root;
        }

        public Path folder() {
            return folder;
        }

        public int cap() {
            return settings.cap();
        }

        /** 惰性创建模型客户端：首次使用时解析配置（缺配置视为配置错误而非性能失败）。 */
        public synchronized LlmClient client() {
            if (client == null) {
                client = new LlmClient(settings.chatModel(), root, settings.cap(),
                        settings.baseUrl(), settings.model());
            }
            return client;
        }

        /** JSON 对象模式请求（对应 Python 版 op.object）。 */
        public Map<String, Object> object(String instruction, Object material) {
            return client().object(instruction, material);
        }

        /** 在操作目录里保存 JSON 证据。 */
        public void save(String name, Object value) {
            JsonUtil.writeJson(folder.resolve(name), value);
        }

        /** 在操作目录里保存文本。 */
        public void text(String name, String value) {
            Path path = folder.resolve(name);
            try {
                Files.createDirectories(path.getParent());
                Files.writeString(path, value);
            } catch (Exception e) {
                throw new IllegalStateException("文本落盘失败：" + path, e);
            }
        }

        /** 可编辑的工作副本：根目录同名文件不存在时放根目录，否则放 drafts/ 下。 */
        public Path draft(String name, String value) {
            Path path = root.resolve(name);
            if (Files.exists(path)) {
                path = root.resolve("drafts").resolve(folder.getFileName().toString()).resolve(name);
            }
            try {
                Files.createDirectories(path.getParent());
                Files.writeString(path, value);
            } catch (Exception e) {
                throw new IllegalStateException("草稿落盘失败：" + path, e);
            }
            return path;
        }
    }

    /**
     * 实验工作目录上下文（对应 Python 版 operation() 上下文管理器）：
     * 校验根目录、加锁、冻结源码快照、维护 operation.json / usage.json / call_range.json。
     */
    public static void run(Path root, String kind, Settings settings, Consumer<Operation> action) {
        Path rootAbs = root.toAbsolutePath().normalize();
        Path cwd = Path.of(System.getProperty("user.dir")).toAbsolutePath().normalize();
        if (rootAbs.equals(cwd)) {
            throw new IllegalArgumentException("实验工作目录不能是项目根目录；请使用 results/my-...");
        }
        if (Files.isRegularFile(rootAbs.resolve("state.json"))) {
            throw new IllegalArgumentException("实验工作目录不能是原始旅程；请使用 results/my-...");
        }
        try {
            Files.createDirectories(rootAbs);
        } catch (Exception e) {
            throw new IllegalStateException("无法创建实验工作目录：" + rootAbs, e);
        }
        String stamp = LocalDateTime.now().format(DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss"))
                + "-" + randomHex(6) + "-" + kind;
        Path folder = rootAbs.resolve("operations").resolve(stamp);
        Path lock = rootAbs.resolve(".lab.lock");
        try {
            Files.writeString(lock, JsonUtil.json(Map.of("pid", ProcessHandle.current().pid(),
                            "started_at", JsonUtil.now())),
                    StandardOpenOption.CREATE_NEW);
        } catch (java.nio.file.FileAlreadyExistsException e) {
            throw new IllegalArgumentException("工作目录已有实验锁；先核实该进程是否仍在运行，不要同时启动");
        } catch (Exception e) {
            throw new IllegalStateException("创建实验锁失败：" + e.getMessage(), e);
        }
        Operation op = new Operation(rootAbs, folder, settings);
        Map<String, Object> before = LlmClient.usageOf(rootAbs);
        try {
            Files.createDirectories(folder);
            freezeSources(settings.sourceDir(), folder);
            op.save("operation.json", Map.of("kind", kind, "status", "started", "started_at", JsonUtil.now()));
            action.accept(op);
            op.save("operation.json", Map.of("kind", kind, "status", "finished", "finished_at", JsonUtil.now()));
        } catch (Exception error) {
            if (Files.isDirectory(folder)) {
                op.save("operation.json", Map.of("kind", kind, "status", "failed",
                        "error_type", error.getClass().getSimpleName()));
            }
            // 保持运行时异常原样上抛，checked 异常包装为运行时异常
            throw error instanceof RuntimeException runtime ? runtime : new IllegalStateException(error);
        } finally {
            if (Files.isDirectory(folder)) {
                Map<String, Object> after = LlmClient.usageOf(rootAbs);
                Map<String, Object> delta = new LinkedHashMap<>();
                delta.put("requests", num(after.get("requests")) - num(before.get("requests")));
                delta.put("reported_tokens", num(after.get("reported_tokens")) - num(before.get("reported_tokens")));
                delta.put("unknown_usage", num(after.get("unknown_usage")) - num(before.get("unknown_usage")));
                op.save("usage.json", delta);
                op.save("call_range.json", Map.of("first", num(before.get("requests")) + 1,
                        "last", num(after.get("requests")), "workspace_cap", settings.cap()));
                System.out.println("记录：" + op.folder());
            }
            try {
                Files.deleteIfExists(lock);
            } catch (Exception ignored) {
                // 锁清理失败不阻塞主流程
            }
        }
    }

    /**
     * 全新上下文的工具循环执行（对应 Python 版 execute）。
     *
     * @param op            实验工作目录
     * @param task          任务（世界数据）
     * @param skill         技能文本（可空）
     * @param component     核对组件源码（可空）
     * @param label         记录目录名（如 source-task / lab-river/baseline）
     * @param requireCheck  交付入口是否要求本任务先有组件回执
     */
    public static Map<String, Object> execute(Operation op, Map<String, Object> task, String skill,
                                              String component, String label, boolean requireCheck) {
        if (requireCheck && (component == null || component.isBlank())) {
            throw new IllegalArgumentException("交付前检查需要指定组件");
        }
        String componentHash = component == null ? null : JsonUtil.sha256(component);
        // 配置错误属于环境问题而非智能体表现：先解析客户端再落记录，避免缺配置伪装成对比失败。
        LlmClient client = op.client();
        Map<String, Object> taskCopy = JsonUtil.deepCopy(task);
        op.save(label + "/task.json", taskCopy);
        op.text(label + "/skill.md", skill == null ? "" : skill);
        if (component != null) {
            op.text(label + "/checker.java", component);
        }
        String system = SYSTEM;
        if (component != null) {
            system += "\n本次使用已验证组件核对交付：在 deliver 前调用 run_component 检查最终方案，"
                    + "收到 accepted=true 后再交付同一方案。若修改方案，重新检查。"
                    + "preview 可以辅助排查，但不替代这一步。";
        }
        Map<String, Object> userData = new LinkedHashMap<>();
        userData.put("task", taskCopy.get("title"));
        userData.put("place", taskCopy.get("place"));
        userData.put("request", taskCopy.get("request"));
        userData.put("confirmed_choice", taskCopy.get("choice"));
        userData.put("available_skill", skill != null && !skill.isBlank());
        userData.put("available_component", component != null && !component.isBlank());
        List<Message> messages = new ArrayList<>();
        messages.add(new SystemMessage(system));
        messages.add(new UserMessage(JsonUtil.json(userData)));

        List<Map<String, Object>> events = new ArrayList<>();
        LabToolExecutor executor = new LabToolExecutor(taskCopy, skill, component,
                componentHash, requireCheck, events);
        TownTools tools = new TownTools(executor);
        List<ToolCallback> callbacks = List.of(ToolCallbacks.from(tools));

        Map<String, Object> delivered = null;
        String failure = null;
        Map<String, Object> before = client.usage();
        long startNanos = System.nanoTime();
        try {
            for (int round = 0; round < MAX_ROUNDS; round++) {
                AssistantMessage reply = client.call(messages, callbacks);
                messages.add(reply);
                op.save(label + "/messages.json", LlmClient.rawMessages(messages));
                List<AssistantMessage.ToolCall> calls = reply.getToolCalls();
                if (calls.isEmpty()) {
                    messages.add(new UserMessage("请通过工具完成交付。"));
                }
                if (calls.size() > MAX_PARALLEL_CALLS) {
                    throw new IllegalStateException("单次响应工具调用超过 12 项，保留响应后停止");
                }
                for (AssistantMessage.ToolCall call : calls) {
                    String name = call.name();
                    Map<String, Object> args = new LinkedHashMap<>();
                    Map<String, Object> result;
                    try {
                        Map<String, Object> parsed = JsonUtil.parseObject(call.arguments());
                        if (parsed == null) {
                            throw new IllegalArgumentException("工具参数应为对象");
                        }
                        args = parsed;
                        result = invoke(name, args, executor);
                    } catch (Exception error) {
                        result = new LinkedHashMap<>();
                        result.put("error", error.getClass().getSimpleName());
                    }
                    Map<String, Object> event = new LinkedHashMap<>();
                    event.put("id", String.format("e%03d", events.size() + 1));
                    event.put("kind", "tool");
                    event.put("tool", name);
                    event.put("arguments", args);
                    event.put("result", result);
                    events.add(event);
                    messages.add(ToolResponseMessage.builder().responses(List.of(
                            new ToolResponseMessage.ToolResponse(call.id(), name, JsonUtil.json(result)))).build());
                    op.save(label + "/events.json", events);
                    op.save(label + "/messages.json", LlmClient.rawMessages(messages));
                    if (executor.getDeliveredPlan() != null) {
                        delivered = executor.getDeliveredPlan();
                        break;
                    }
                }
                if (delivered != null) {
                    break;
                }
            }
        } catch (Exception error) {
            failure = error.getClass().getSimpleName();
        }
        Map<String, Object> after = client.usage();

        // 观察指标（对应 Python 版 row 的 observed）
        List<Object> submitted = new ArrayList<>();
        for (Map<String, Object> event : events) {
            if ("deliver".equals(event.get("tool"))
                    && event.get("arguments") instanceof Map<?, ?> args && args.get("plan") != null) {
                submitted.add(args.get("plan"));
            }
        }
        Set<String> distinct = submitted.stream().map(JsonUtil::canonical).collect(Collectors.toSet());
        int deliveryIndex = -1;
        for (int i = events.size() - 1; i >= 0; i--) {
            Map<String, Object> event = events.get(i);
            if (!"deliver".equals(event.get("tool"))) {
                continue;
            }
            Map<String, Object> result = asMap(event.get("result"));
            Object plan = event.get("arguments") instanceof Map<?, ?> args ? args.get("plan") : null;
            if (Boolean.TRUE.equals(result.get("ok")) && delivered != null
                    && JsonUtil.canonical(plan).equals(JsonUtil.canonical(delivered))) {
                deliveryIndex = i;
                break;
            }
        }
        boolean venueRead = false;
        boolean inventoryRead = false;
        boolean skillRead = false;
        for (Map<String, Object> event : events) {
            Map<String, Object> args = asMap(event.get("arguments"));
            Map<String, Object> result = asMap(event.get("result"));
            if ("inspect".equals(event.get("tool"))) {
                if (taskCopy.get("place").equals(args.get("place")) && result.containsKey("venue")) {
                    venueRead = true;
                }
                if (result.containsKey("inventory")) {
                    inventoryRead = true;
                }
            }
            if ("load_skill".equals(event.get("tool")) && result.containsKey("skill")) {
                skillRead = true;
            }
        }
        boolean componentChecked = deliveryIndex >= 0 && delivered != null
                && LabToolExecutor.checkedPlan(events.subList(0, deliveryIndex), delivered, componentHash);

        Map<String, Object> observed = new LinkedHashMap<>();
        observed.put("venue_read", venueRead);
        observed.put("inventory_read", inventoryRead);
        observed.put("skill_read", skillRead);
        observed.put("component_checked_delivery", componentChecked);

        Map<String, Object> usageDelta = new LinkedHashMap<>();
        usageDelta.put("requests", num(after.get("requests")) - num(before.get("requests")));
        usageDelta.put("reported_tokens", num(after.get("reported_tokens")) - num(before.get("reported_tokens")));
        usageDelta.put("unknown_usage", num(after.get("unknown_usage")) - num(before.get("unknown_usage")));

        Map<String, Object> row = new LinkedHashMap<>();
        row.put("task", taskCopy.get("id"));
        row.put("passed", delivered != null);
        row.put("plan", delivered);
        row.put("error_type", failure);
        row.put("submission_count", submitted.size());
        row.put("distinct_plans", distinct.size());
        row.put("observed", observed);
        row.put("usage", usageDelta);
        row.put("elapsed_seconds", Math.round((System.nanoTime() - startNanos) / 1e9 * 1000.0) / 1000.0);
        op.save(label + "/result.json", row);
        return row;
    }

    /** 按工具名分派（对应 Python 版 execute 里的 name 分派）。 */
    private static Map<String, Object> invoke(String name, Map<String, Object> args, ToolExecutor executor) {
        return switch (name) {
            case "inspect" -> executor.inspect(asString(args.get("place")));
            case "load_skill" -> executor.loadSkill();
            case "preview" -> executor.preview(asMapOrNull(args.get("plan")));
            case "run_component" -> executor.runComponent(asMapOrNull(args.get("plan")));
            case "deliver" -> executor.deliver(asMapOrNull(args.get("plan")));
            default -> throw new IllegalArgumentException("未知或未启用工具");
        };
    }

    /**
     * 配对比较：同一批新任务分别使用原版与候选技能（对应 Python 版 compare）。
     * 跨任务交替执行顺序，但单次配对运行无法消除采样波动。
     */
    public static Map<String, Object> compare(Operation op, String baseline, String candidate,
                                              List<Map<String, Object>> tasks) {
        int required = tasks.size() * 2 * MAX_ROUNDS;
        Map<String, Object> usageNow = LlmClient.usageOf(op.root());
        if (op.cap() - num(usageNow.get("requests")) < required) {
            throw new IllegalArgumentException("本次配对比较需预留 " + required
                    + " 次请求额度；当前工作目录余量不足，已有预算不重置");
        }
        op.text("baseline.md", baseline);
        op.text("candidate.md", candidate);
        op.text("diff.txt", simpleDiff(baseline, candidate));
        List<Map<String, Object>> rows = new ArrayList<>();
        for (int i = 0; i < tasks.size(); i++) {
            Map<String, Object> task = tasks.get(i);
            List<String> order = i % 2 == 0
                    ? List.of("baseline", "candidate")
                    : List.of("candidate", "baseline");
            for (String name : order) {
                String skill = "baseline".equals(name) ? baseline : candidate;
                Map<String, Object> result = execute(op, task, skill, null,
                        task.get("id") + "/" + name, false);
                Map<String, Object> row = new LinkedHashMap<>();
                row.put("condition", name);
                row.putAll(result);
                rows.add(row);
            }
        }
        Map<String, Object> prior = new LinkedHashMap<>();
        for (Map<String, Object> row : rows) {
            if ("baseline".equals(row.get("condition"))) {
                prior.put(String.valueOf(row.get("task")), row);
            }
        }
        List<Map<String, Object>> newRows = rows.stream()
                .filter(r -> "candidate".equals(r.get("condition"))).toList();
        boolean complete = rows.stream().allMatch(r -> r.get("error_type") == null);
        boolean compatible = complete && newRows.stream()
                .allMatch(r -> Boolean.TRUE.equals(r.get("passed")));
        int gain = 0;
        for (Map<String, Object> row : newRows) {
            Map<String, Object> previous = (Map<String, Object>) prior.get(row.get("task"));
            if (previous == null) {
                continue;
            }
            boolean newPassed = Boolean.TRUE.equals(row.get("passed"));
            boolean oldFailed = !Boolean.TRUE.equals(previous.get("passed"));
            if (newPassed && oldFailed) {
                gain++;
            }
        }
        Map<String, Object> report = new LinkedHashMap<>();
        report.put("rows", rows);
        report.put("candidate_sha256", JsonUtil.sha256(candidate));
        report.put("baseline_sha256", JsonUtil.sha256(baseline));
        report.put("compatible", compatible);
        report.put("observed_task_gains", gain);
        report.put("decision", compatible ? "compatible_on_these_tasks" : "keep_baseline");
        report.put("limitation", "单次配对运行；兼容不等于提高成功率，读取技能不等于语义遵循。");
        op.save("comparison.json", report);

        List<String> lines = new ArrayList<>();
        lines.add("本次新任务的实际执行");
        lines.add("");
        lines.add("| 条件 | 任务 | 交付 | 提交次数 | 请求 | token（服务报告） |");
        lines.add("|---|---|---|---:|---:|---:|");
        for (Map<String, Object> row : rows) {
            Map<String, Object> u = asMap(row.get("usage"));
            String status = Boolean.TRUE.equals(row.get("passed")) ? "通过"
                    : (row.get("error_type") != null ? "请求未完成" : "未通过");
            lines.add(String.format("| %s | %s | %s | %d | %d | %d（未知 %d 次） |",
                    row.get("condition"), row.get("task"), status,
                    num(row.get("submission_count")), num(u.get("requests")),
                    num(u.get("reported_tokens")), num(u.get("unknown_usage"))));
        }
        lines.add("");
        lines.add(compatible ? "候选在这些任务上兼容。" : "保留原版，查看失败反馈。");
        lines.add(String.valueOf(report.get("limitation")));
        op.text("RESULTS.md", String.join("\n", lines) + "\n");
        return report;
    }

    /** 独立实验的新任务（对应 Python 版 new_task）。 */
    public static Map<String, Object> newTask(String kind, String choice) {
        int number = switch (kind) {
            case "river" -> 2;
            case "square" -> 3;
            default -> 4;
        };
        Map<String, Object> task = World.mission(number, "library".equals(kind) ? choice : null);
        task.put("id", "lab-" + kind);
        task.put("title", switch (kind) {
            case "river" -> "河岸的新委托";
            case "square" -> "广场的新开场";
            default -> "图书馆的新活动";
        });
        asMap(task.get("request")).put("guests", switch (kind) {
            case "river" -> 14;
            case "square" -> 20;
            default -> 8;
        });
        asMap(task.get("venue")).put("power_limit", switch (kind) {
            case "river" -> 42;
            case "square" -> 48;
            default -> 38;
        });
        return task;
    }

    /** 报告路径必须位于当前工作目录 operations 内（对应 Python 版 report_path）。 */
    public static Path reportPath(Path root, Path value) {
        Path path = value.toAbsolutePath().normalize();
        Path operations = root.toAbsolutePath().normalize().resolve("operations");
        if (!path.startsWith(operations) || !Files.isRegularFile(path)) {
            throw new IllegalArgumentException("请指定当前工作目录 operations 中的检查报告");
        }
        return path;
    }

    /** 简易行级 diff（对应 Python 版 difflib.unified_diff 的替代：教学演示用 +/- 行）。 */
    static String simpleDiff(String baseline, String candidate) {
        List<String> a = baseline.lines().toList();
        List<String> b = candidate.lines().toList();
        int n = a.size();
        int m = b.size();
        int[][] dp = new int[n + 1][m + 1];
        for (int i = 1; i <= n; i++) {
            for (int j = 1; j <= m; j++) {
                dp[i][j] = a.get(i - 1).equals(b.get(j - 1))
                        ? dp[i - 1][j - 1] + 1
                        : Math.max(dp[i - 1][j], dp[i][j - 1]);
            }
        }
        List<String> out = new ArrayList<>();
        int i = n;
        int j = m;
        while (i > 0 && j > 0) {
            if (a.get(i - 1).equals(b.get(j - 1))) {
                out.add(" " + a.get(i - 1));
                i--;
                j--;
            } else if (dp[i - 1][j] >= dp[i][j - 1]) {
                out.add("-" + a.get(i - 1));
                i--;
            } else {
                out.add("+" + b.get(j - 1));
                j--;
            }
        }
        while (i > 0) {
            out.add("-" + a.get(i - 1));
            i--;
        }
        while (j > 0) {
            out.add("+" + b.get(j - 1));
            j--;
        }
        Collections.reverse(out);
        return String.join("\n", out);
    }

    /** 冻结模块源码快照到操作目录 source/（对应 Python 版「冻结可执行源码集」）。 */
    private static void freezeSources(Path sourceDir, Path folder) {
        Path src = sourceDir.toAbsolutePath().normalize();
        if (!Files.isDirectory(src)) {
            System.out.println("（提示）未找到源码目录 " + src + "，跳过源码快照");
            return;
        }
        Path target = folder.resolve("source");
        try (Stream<Path> walk = Files.walk(src)) {
            List<Path> files = walk.filter(Files::isRegularFile).toList();
            for (Path file : files) {
                Path relative = src.relativize(file);
                Path dest = target.resolve(relative.toString());
                try {
                    Files.createDirectories(dest.getParent());
                    Files.copy(file, dest, StandardCopyOption.REPLACE_EXISTING);
                } catch (Exception e) {
                    System.out.println("（提示）源码快照失败：" + relative);
                }
            }
        } catch (Exception e) {
            System.out.println("（提示）源码快照失败：" + e.getMessage());
        }
    }

    private static String randomHex(int length) {
        Random random = new Random();
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < length; i++) {
            sb.append("0123456789abcdef".charAt(random.nextInt(16)));
        }
        return sb.toString();
    }

    private static Map<String, Object> asMap(Object value) {
        return value instanceof Map<?, ?> map ? JsonUtil.castMap(map) : Map.of();
    }

    private static Map<String, Object> asMapOrNull(Object value) {
        return value instanceof Map<?, ?> map ? JsonUtil.castMap(map) : null;
    }

    private static String asString(Object value) {
        return value == null ? null : String.valueOf(value);
    }

    private static int num(Object value) {
        return value instanceof Number number ? number.intValue() : 0;
    }
}
