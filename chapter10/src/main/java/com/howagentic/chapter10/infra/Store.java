package com.howagentic.chapter10.infra;

import java.nio.file.Path;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.locks.ReentrantLock;

import com.howagentic.chapter10.infra.Budget.BudgetExceeded;

/**
 * 持久化状态库：任务身份、检查点与追加式操作账本。
 *
 * <p>对应 Python 版 {@code workbench/store.py}（原实现用 SQLite + WAL）。
 * Java 版把所有状态用 Jackson 序列化为 JSON 文件存放在 {@code root} 目录下：
 * <ul>
 *   <li>{@code tasks/<id>.json} —— 任务记录（含对话消息、预算、产物清单）；</li>
 *   <li>{@code events/<id>.json} —— 追加式事件日志；</li>
 *   <li>{@code operations/<id>.json} —— 操作账本（模型请求 / 工具执行，含中断标记）；</li>
 *   <li>{@code spans/<id>.json} —— 分阶段耗时区间。</li>
 * </ul>
 * 所有变更在同一把 {@link ReentrantLock} 下完成并通过 {@link Json#write} 原子落盘，
 * 等价于 Python 版「BEGIN IMMEDIATE 单写事务」的语义（单机多线程范围）。
 * 恢复语义与 Python 版完全一致：绝不在未确认的情况下静默重试外部命令。
 */
public class Store {

    /** 终态集合：completed / cancelled。 */
    public static final Set<String> TERMINAL = Set.of("completed", "cancelled");

    private static final Set<String> UPDATE_ALLOWED = Set.of(
            "status", "stage", "calls", "tokens", "unknown_usage", "messages", "error", "artifact");

    private final Path root;
    private final Path taskDir;
    private final Path eventDir;
    private final Path operationDir;
    private final Path spanDir;
    /** 单写锁：模拟 SQLite 单写事务的原子性。 */
    private final ReentrantLock lock = new ReentrantLock(true);

    public Store(Path root) {
        this.root = root.toAbsolutePath().normalize();
        this.taskDir = root.resolve("tasks");
        this.eventDir = root.resolve("events");
        this.operationDir = root.resolve("operations");
        this.spanDir = root.resolve("spans");
        // 预创建目录（对应 Python 版 root.mkdir(parents=True)）。
        try {
            java.nio.file.Files.createDirectories(taskDir);
            java.nio.file.Files.createDirectories(eventDir);
            java.nio.file.Files.createDirectories(operationDir);
            java.nio.file.Files.createDirectories(spanDir);
        } catch (java.io.IOException e) {
            throw new IllegalStateException("创建状态库目录失败：" + e.getMessage(), e);
        }
    }

    public Path root() {
        return root;
    }

    /** 所有需要原子执行的块都经过此锁。 */
    public void withLock(Runnable action) {
        lock.lock();
        try {
            action.run();
        } finally {
            lock.unlock();
        }
    }

    // ------------------------------------------------------------------ 任务

    /**
     * 幂等检查：相同 request_key + 相同内容 → 返回原任务；
     * 相同标识但内容不同 → 报错；无标识 → null。
     */
    @SuppressWarnings("unchecked")
    public Map<String, Object> existingRequest(String key, String title, String prompt,
                                               Map<String, Object> service, String kind,
                                               List<Map<String, Object>> attachments, Map<String, Object> budget) {
        if (key == null || key.isBlank()) {
            return null;
        }
        String id = null;
        lock.lock();
        try {
            for (Map<String, Object> task : tasksLocked()) {
                if (key.equals(task.get("request_key"))) {
                    id = (String) task.get("id");
                    break;
                }
            }
        } finally {
            lock.unlock();
        }
        if (id == null) {
            return null;
        }
        Map<String, Object> task = get(id);
        List<Map<String, Object>> savedAttachments = (List<Map<String, Object>>) task.getOrDefault("attachments", List.of());
        if (!(task.get("title").equals(title) && task.get("prompt").equals(prompt)
                && task.get("service").equals(service) && task.get("kind").equals(kind)
                && savedAttachments.equals(attachments == null ? List.of() : attachments))) {
            throw new IllegalArgumentException("此提交标识已用于不同的任务内容，请创建新的提交");
        }
        if (budget != null && !task.get("budget").equals(Budget.normalize(budget, 32))) {
            throw new IllegalArgumentException("同一次提交不能修改原预算");
        }
        return task;
    }

    /** 创建任务（含幂等去重、队列跨度与 created 事件）。 */
    @SuppressWarnings("unchecked")
    public Map<String, Object> create(String title, String prompt, Map<String, Object> service,
                                      String kind, String requestKey,
                                      List<Map<String, Object>> attachments, Map<String, Object> budget) {
        Map<String, Object> normalizedBudget = Budget.normalize(budget, 32);
        Map<String, Object> prior = existingRequest(requestKey, title, prompt, service, kind, attachments, normalizedBudget);
        if (prior != null) {
            return prior;
        }
        String ident = UUID.randomUUID().toString().replace("-", "").substring(0, 16);
        double now = nowSeconds();
        Map<String, Object> task = new LinkedHashMap<>();
        task.put("id", ident);
        task.put("title", title);
        task.put("prompt", prompt);
        task.put("status", "queued");
        task.put("stage", "等待执行位置");
        task.put("created", now);
        task.put("updated", now);
        task.put("calls", 0);
        task.put("tokens", 0);
        task.put("unknown_usage", 0);
        task.put("messages", List.of());
        task.put("error", "");
        task.put("service", service);
        task.put("kind", kind);
        task.put("request_key", requestKey);
        task.put("attachments", attachments == null ? List.of() : attachments);
        task.put("budget", normalizedBudget);
        task.put("artifact", Map.of());
        lock.lock();
        try {
            Json.write(taskDir.resolve(ident + ".json"), task);
            beginSpanLocked(ident, "queue");
        } finally {
            lock.unlock();
        }
        event(ident, "created", "任务已加入队列");
        return get(ident);
    }

    /** 读取任务（messages/service/artifact/attachments/budget 已反序列化）。 */
    public Map<String, Object> get(String ident) {
        Map<String, Object> task = Json.readMap(taskDir.resolve(ident + ".json"));
        if (task == null) {
            throw new IllegalArgumentException("任务不存在");
        }
        return task;
    }

    /** 全部任务，按创建时间倒序。 */
    public List<Map<String, Object>> tasks() {
        lock.lock();
        try {
            return tasksLocked();
        } finally {
            lock.unlock();
        }
    }

    private List<Map<String, Object>> tasksLocked() {
        List<Map<String, Object>> result = new ArrayList<>();
        try (var stream = java.nio.file.Files.list(taskDir)) {
            stream.filter(p -> p.toString().endsWith(".json"))
                    .sorted(Comparator.comparing(Path::getFileName))
                    .forEach(p -> result.add(Json.readMap(p)));
        } catch (java.io.IOException e) {
            throw new IllegalStateException("读取任务目录失败", e);
        }
        result.sort(Comparator.comparingDouble(t -> -((Number) t.get("created")).doubleValue()));
        return result;
    }

    /** 更新任务字段（白名单校验），自动刷新 updated。 */
    public void update(String ident, Map<String, Object> fields) {
        if (!UPDATE_ALLOWED.containsAll(fields.keySet())) {
            throw new IllegalArgumentException("Invalid state update");
        }
        Map<String, Object> task = get(ident);
        task.putAll(fields);
        task.put("updated", nowSeconds());
        lock.lock();
        try {
            Json.write(taskDir.resolve(ident + ".json"), task);
        } finally {
            lock.unlock();
        }
    }

    // ------------------------------------------------------------------ 事件

    /** 追加一条事件记录。body 可以是字符串或任意 JSON 结构。 */
    public void event(String ident, String kind, Object body) {
        Map<String, Object> record = new LinkedHashMap<>();
        record.put("task", ident);
        record.put("at", nowSeconds());
        record.put("kind", kind);
        record.put("body", body);
        lock.lock();
        try {
            Path path = eventDir.resolve(ident + ".json");
            List<Map<String, Object>> events = Json.readMapList(path);
            events.add(record);
            Json.write(path, events);
        } finally {
            lock.unlock();
        }
    }

    /** 按序号顺序返回任务的全部事件。 */
    public List<Map<String, Object>> events(String ident) {
        return Json.readMapList(eventDir.resolve(ident + ".json"));
    }

    // ------------------------------------------------------------------ 跨度（分阶段耗时）

    /** 开启一个执行区间，返回区间 id。 */
    private String beginSpanLocked(String ident, String phase) {
        String span = UUID.randomUUID().toString().replace("-", "");
        Map<String, Object> record = new LinkedHashMap<>();
        record.put("id", span);
        record.put("task", ident);
        record.put("phase", phase);
        record.put("started", nowSeconds());
        record.put("finished", null);
        record.put("outcome", "running");
        Path path = spanDir.resolve(ident + ".json");
        List<Map<String, Object>> spans = Json.readMapList(path);
        spans.add(record);
        Json.write(path, spans);
        return span;
    }

    /** 开启一个执行区间（对外）。 */
    public String beginSpan(String ident, String phase) {
        lock.lock();
        try {
            return beginSpanLocked(ident, phase);
        } finally {
            lock.unlock();
        }
    }

    /** 结束指定区间（按任务 id 与区间 id 定位记录）。 */
    public void endSpan(String ident, String span, String outcome) {
        lock.lock();
        try {
            Path path = spanDir.resolve(ident + ".json");
            List<Map<String, Object>> spans = Json.readMapList(path);
            List<Map<String, Object>> updated = new ArrayList<>();
            for (Map<String, Object> s : spans) {
                if (span.equals(s.get("id")) && s.get("finished") == null) {
                    Map<String, Object> copy = new LinkedHashMap<>(s);
                    copy.put("finished", nowSeconds());
                    copy.put("outcome", outcome);
                    updated.add(copy);
                } else {
                    updated.add(s);
                }
            }
            Json.write(path, updated);
        } finally {
            lock.unlock();
        }
    }

    /** 结束某任务某阶段中尚未闭合的区间（outcome 缺省为 ok）。 */
    public void endPhase(String ident, String phase) {
        endPhase(ident, phase, "ok");
    }

    /** 结束某任务某阶段中尚未闭合的区间。 */
    public void endPhase(String ident, String phase, String outcome) {
        lock.lock();
        try {
            Path path = spanDir.resolve(ident + ".json");
            List<Map<String, Object>> spans = Json.readMapList(path);
            List<Map<String, Object>> updated = new ArrayList<>();
            for (Map<String, Object> s : spans) {
                if (ident.equals(s.get("task")) && phase.equals(s.get("phase")) && s.get("finished") == null) {
                    Map<String, Object> copy = new LinkedHashMap<>(s);
                    copy.put("finished", nowSeconds());
                    copy.put("outcome", outcome);
                    updated.add(copy);
                } else {
                    updated.add(s);
                }
            }
            Json.write(path, updated);
        } finally {
            lock.unlock();
        }
    }

    /** 测量一段执行耗时：正常结束记 ok，抛异常记 error 并重抛。 */
    public void measure(String ident, String phase, Runnable action) {
        String span = beginSpan(ident, phase);
        try {
            action.run();
        } catch (RuntimeException | Error e) {
            endSpan(ident, span, "error");
            throw e;
        }
        endSpan(ident, span, "ok");
    }

    private Path spanPath(String ident) {
        return spanDir.resolve(ident + ".json");
    }

    private List<Map<String, Object>> spansOf(String ident) {
        return Json.readMapList(spanPath(ident));
    }

    /** 汇总任务时间线：区间列表、分阶段秒数、未知区间数。 */
    public Map<String, Object> timeline(String ident) {
        double now = nowSeconds();
        Map<String, Object> task = get(ident);
        List<Map<String, Object>> spans = Json.readMapList(spanDir.resolve(ident + ".json"));
        List<Map<String, Object>> operations = Json.readMapList(operationDir.resolve(ident + ".json"));
        List<Map<String, Object>> rows = new ArrayList<>();
        for (Map<String, Object> span : spans) {
            rows.add(new LinkedHashMap<>(span));
        }
        for (Map<String, Object> op : operations) {
            Object resultValue = op.get("result");
            Map<String, Object> result;
            if (resultValue == null) {
                result = Map.of();
            } else if (resultValue instanceof Map<?, ?> m) {
                result = (Map<String, Object>) m;
            } else if (resultValue instanceof String s) {
                try {
                    result = Json.parseMap(s);
                } catch (Exception e) {
                    result = Map.of("raw", s);
                }
            } else {
                result = Map.of("raw", String.valueOf(resultValue));
            }
            boolean failed = result.containsKey("error")
                    || (result.get("exit_code") instanceof Number n && n.intValue() != 0)
                    || Boolean.FALSE.equals(result.get("passed"));
            boolean interrupted = op.get("interrupted") instanceof Number n && n.intValue() == 1;
            String outcome;
            if (interrupted) {
                outcome = "unknown";
            } else if (op.get("finished") != null) {
                outcome = failed ? "error" : "ok";
            } else if ("running".equals(task.get("status"))) {
                outcome = "running";
            } else {
                outcome = "unknown";
            }
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("id", op.get("id"));
            row.put("phase", "model_request".equals(op.get("name")) ? "model" : "tool");
            row.put("name", op.get("name"));
            row.put("started", op.get("created"));
            row.put("finished", op.get("finished"));
            row.put("outcome", outcome);
            rows.add(row);
        }
        for (Map<String, Object> row : rows) {
            Double started = ((Number) row.get("started")).doubleValue();
            Number finishedValue = (Number) row.get("finished");
            String outcome = (String) row.get("outcome");
            boolean hasEnd = finishedValue != null || "running".equals(outcome);
            Double seconds = null;
            if (!"unknown".equals(outcome) && hasEnd) {
                double end = finishedValue != null ? finishedValue.doubleValue() : now;
                seconds = Math.round(Math.max(0, end - started) * 1000.0) / 1000.0;
            }
            row.put("seconds", seconds);
            row.remove("task");
        }
        rows.sort(Comparator.comparingDouble(r -> ((Number) r.get("started")).doubleValue()));
        List<String> phases = List.of("queue", "environment", "model", "tool", "delivery", "archive", "release");
        Map<String, Object> totals = new LinkedHashMap<>();
        for (String phase : phases) {
            double sum = rows.stream()
                    .filter(r -> phase.equals(r.get("phase")))
                    .filter(r -> r.get("seconds") != null)
                    .mapToDouble(r -> ((Number) r.get("seconds")).doubleValue())
                    .sum();
            totals.put(phase, Math.round(sum * 1000.0) / 1000.0);
        }
        long incomplete = rows.stream().filter(r -> "unknown".equals(r.get("outcome"))).count();
        boolean legacyPartial = spans.stream().noneMatch(r -> "environment".equals(r.get("phase")));
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("intervals", rows);
        result.put("seconds_by_phase", totals);
        result.put("incomplete_intervals", incomplete);
        result.put("legacy_partial", legacyPartial);
        result.put("limits", Map.of("cpu", 1, "memory_mb", 1536, "pids", 512, "network", "none"));
        return result;
    }

    // ------------------------------------------------------------------ 操作账本

    /** 登记一个操作（工具执行），可指定 op_id（恢复时用于结果复用）。 */
    public String beginOperation(String ident, String name, Map<String, Object> args, String opId) {
        String op = opId == null ? UUID.randomUUID().toString().replace("-", "") : opId;
        Map<String, Object> record = new LinkedHashMap<>();
        record.put("id", op);
        record.put("task", ident);
        record.put("name", name);
        record.put("args", args);
        record.put("status", "started");
        record.put("result", null);
        record.put("created", nowSeconds());
        record.put("finished", null);
        record.put("interrupted", 0);
        lock.lock();
        try {
            Path path = operationDir.resolve(ident + ".json");
            List<Map<String, Object>> ops = Json.readMapList(path);
            ops.add(record);
            Json.write(path, ops);
        } finally {
            lock.unlock();
        }
        return op;
    }

    /**
     * 原子预占一次模型请求额度：核验未确认操作、截止时间与已用额度。
     * 对应 Python 的 {@code reserve_model}（BEGIN IMMEDIATE 单写事务）。
     * 并发执行者无法同时抢占最后一个名额。失败或结果未知均不退还已占额度。
     */
    @SuppressWarnings("unchecked")
    public String reserveModel(String ident, String model, int maxCalls) {
        String opId = UUID.randomUUID().toString().replace("-", "");
        lock.lock();
        try {
            Map<String, Object> task = get(ident);
            Map<String, Object> budget = Budget.normalize((Map<String, Object>) task.get("budget"), maxCalls);
            Budget.checkDeadline(budget);
            if (!"running".equals(task.get("status"))) {
                throw new IllegalStateException("任务已经停止，不再发出请求");
            }
            List<Map<String, Object>> ops = Json.readMapList(operationDir.resolve(ident + ".json"));
            boolean hasStarted = ops.stream().anyMatch(o -> "started".equals(o.get("status")));
            if (hasStarted) {
                throw new IllegalStateException("上一次操作尚未确认，不能继续派发");
            }
            long used = ops.stream().filter(o -> "model_request".equals(o.get("name"))).count();
            long reserved = Math.max(used, ((Number) task.get("calls")).longValue());
            long limit = Math.min(maxCalls, ((Number) budget.get("max_calls")).intValue());
            if (reserved >= limit) {
                throw new BudgetExceeded("模型请求额度已用完；恢复任务不会重置额度");
            }
            Map<String, Object> record = new LinkedHashMap<>();
            record.put("id", opId);
            record.put("task", ident);
            record.put("name", "model_request");
            record.put("args", Map.of("model", model));
            record.put("status", "started");
            record.put("result", null);
            record.put("created", nowSeconds());
            record.put("finished", null);
            record.put("interrupted", 0);
            ops.add(record);
            Json.write(operationDir.resolve(ident + ".json"), ops);
        } finally {
            lock.unlock();
        }
        return opId;
    }

    /** 任务预算状态：额度、已预占、剩余。 */
    @SuppressWarnings("unchecked")
    public Map<String, Object> budgetState(String ident) {
        Map<String, Object> task = get(ident);
        lock.lock();
        long used;
        try {
            used = Json.readMapList(operationDir.resolve(ident + ".json")).stream()
                    .filter(o -> "model_request".equals(o.get("name"))).count();
        } finally {
            lock.unlock();
        }
        Map<String, Object> budget = Budget.normalize((Map<String, Object>) task.get("budget"), 32);
        long reserved = Math.max(used, ((Number) task.get("calls")).longValue());
        long limit = ((Number) budget.get("max_calls")).intValue();
        Map<String, Object> result = new LinkedHashMap<>(budget);
        result.put("reserved_calls", reserved);
        result.put("remaining_calls", Math.max(0, limit - reserved));
        return result;
    }

    /** 操作完成：写入结果与结束时间。 */
    public void finishOperation(String opId, Object result) {
        lock.lock();
        try {
            Map<String, Object> op = findOperationLocked(opId);
            if (op == null) {
                throw new IllegalArgumentException("操作不存在：" + opId);
            }
            String ident = (String) op.get("task");
            List<Map<String, Object>> ops = Json.readMapList(operationDir.resolve(ident + ".json"));
            List<Map<String, Object>> updated = new ArrayList<>();
            for (Map<String, Object> o : ops) {
                if (opId.equals(o.get("id"))) {
                    Map<String, Object> copy = new LinkedHashMap<>(o);
                    copy.put("status", "returned");
                    copy.put("result", result);
                    copy.put("finished", nowSeconds());
                    updated.add(copy);
                } else {
                    updated.add(o);
                }
            }
            Json.write(operationDir.resolve(ident + ".json"), updated);
        } finally {
            lock.unlock();
        }
    }

    /** 读取单个操作（args/result 已反序列化）。 */
    @SuppressWarnings("unchecked")
    public Map<String, Object> operation(String opId) {
        lock.lock();
        try {
            Map<String, Object> op = findOperationLocked(opId);
            if (op == null) {
                return null;
            }
            return op;
        } finally {
            lock.unlock();
        }
    }

    /** 任务尚未确认（status=started）的操作列表。 */
    public List<Map<String, Object>> pending(String ident) {
        lock.lock();
        try {
            List<Map<String, Object>> ops = Json.readMapList(operationDir.resolve(ident + ".json"));
            List<Map<String, Object>> result = new ArrayList<>();
            for (Map<String, Object> op : ops) {
                if (ident.equals(op.get("task")) && "started".equals(op.get("status"))) {
                    result.add(op);
                }
            }
            return result;
        } finally {
            lock.unlock();
        }
    }

    private Map<String, Object> findOperationLocked(String opId) {
        List<Map<String, Object>> all = new ArrayList<>();
        try (var stream = java.nio.file.Files.list(operationDir)) {
            stream.filter(p -> p.toString().endsWith(".json")).forEach(p -> all.addAll(Json.readMapList(p)));
        } catch (java.io.IOException e) {
            throw new IllegalStateException("读取操作账本失败", e);
        }
        for (Map<String, Object> op : all) {
            if (opId.equals(op.get("id"))) {
                Map<String, Object> copy = new LinkedHashMap<>(op);
                return copy;
            }
        }
        return null;
    }

    /** 模型响应与对话在同一「事务」内落盘：不存在付费响应回放窗口。 */
    @SuppressWarnings("unchecked")
    public void commitModel(String ident, String opId, Map<String, Object> message, long tokens, boolean usageKnown) {
        lock.lock();
        try {
            Map<String, Object> task = get(ident);
            List<Map<String, Object>> messages = new ArrayList<>((List<Map<String, Object>>) task.get("messages"));
            messages.add(message);
            List<Map<String, Object>> ops = Json.readMapList(operationDir.resolve(ident + ".json"));
            List<Map<String, Object>> updated = new ArrayList<>();
            for (Map<String, Object> o : ops) {
                if (opId.equals(o.get("id"))) {
                    Map<String, Object> copy = new LinkedHashMap<>(o);
                    copy.put("status", "returned");
                    copy.put("result", message);
                    copy.put("finished", nowSeconds());
                    updated.add(copy);
                } else {
                    updated.add(o);
                }
            }
            Json.write(operationDir.resolve(ident + ".json"), updated);
            task.put("messages", messages);
            task.put("calls", ((Number) task.get("calls")).longValue() + 1);
            task.put("tokens", ((Number) task.get("tokens")).longValue() + tokens);
            task.put("unknown_usage", ((Number) task.get("unknown_usage")).longValue() + (usageKnown ? 0 : 1));
            task.put("updated", nowSeconds());
            Json.write(taskDir.resolve(ident + ".json"), task);
        } finally {
            lock.unlock();
        }
    }

    /** 模型请求失败：占用额度，用量标记未知，不退还。 */
    public void failedModel(String ident, String opId) {
        lock.lock();
        try {
            Map<String, Object> task = get(ident);
            List<Map<String, Object>> ops = Json.readMapList(operationDir.resolve(ident + ".json"));
            List<Map<String, Object>> updated = new ArrayList<>();
            for (Map<String, Object> o : ops) {
                if (opId.equals(o.get("id"))) {
                    Map<String, Object> copy = new LinkedHashMap<>(o);
                    copy.put("status", "returned");
                    copy.put("result", Map.of("error", "request failed; usage unknown"));
                    copy.put("finished", nowSeconds());
                    updated.add(copy);
                } else {
                    updated.add(o);
                }
            }
            Json.write(operationDir.resolve(ident + ".json"), updated);
            task.put("calls", ((Number) task.get("calls")).longValue() + 1);
            task.put("unknown_usage", ((Number) task.get("unknown_usage")).longValue() + 1);
            task.put("updated", nowSeconds());
            Json.write(taskDir.resolve(ident + ".json"), task);
        } finally {
            lock.unlock();
        }
    }

    // ------------------------------------------------------------------ 恢复

    /**
     * 服务重启恢复：绝不在未确认的情况下静默启动被中断的外部命令。
     * 未闭合的执行区间全部标记为未知；运行中的任务按是否存在未确认操作
     * 转入「结果待核对」或「已暂停」。
     */
    public void recover() {
        lock.lock();
        try {
            // 所有未闭合、非 queue 阶段的区间标记为未知（严禁用重启时刻冒充真实耗时）。
            for (Map<String, Object> task : tasksLocked()) {
                String ident = (String) task.get("id");
                Path path = spanDir.resolve(ident + ".json");
                List<Map<String, Object>> spans = Json.readMapList(path);
                List<Map<String, Object>> updated = new ArrayList<>();
                for (Map<String, Object> s : spans) {
                    if (s.get("finished") == null && !"queue".equals(s.get("phase"))) {
                        Map<String, Object> copy = new LinkedHashMap<>(s);
                        copy.put("outcome", "unknown");
                        updated.add(copy);
                    } else {
                        updated.add(s);
                    }
                }
                Json.write(path, updated);
            }
        } finally {
            lock.unlock();
        }
        for (Map<String, Object> task : tasks()) {
            String status = (String) task.get("status");
            if (!Set.of("running", "pausing", "cancelling").contains(status)) {
                continue;
            }
            String ident = (String) task.get("id");
            List<Map<String, Object>> uncertain = pending(ident);
            List<String> uncertainIds = uncertain.stream().map(o -> (String) o.get("id")).toList();
            lock.lock();
            try {
                List<Map<String, Object>> ops = Json.readMapList(operationDir.resolve(ident + ".json"));
                List<Map<String, Object>> updated = new ArrayList<>();
                for (Map<String, Object> o : ops) {
                    if ("started".equals(o.get("status"))) {
                        Map<String, Object> copy = new LinkedHashMap<>(o);
                        copy.put("interrupted", 1);
                        updated.add(copy);
                    } else {
                        updated.add(o);
                    }
                }
                Json.write(operationDir.resolve(ident + ".json"), updated);
            } finally {
                lock.unlock();
            }
            boolean cancelled = "cancelling".equals(status);
            String newStatus = cancelled ? "cancelled"
                    : (uncertain.isEmpty() ? "paused" : "needs_review");
            if (cancelled) {
                for (Map<String, Object> op : uncertain) {
                    if ("model_request".equals(op.get("name"))) {
                        failedModel(ident, (String) op.get("id"));
                    }
                }
            }
            String stage = cancelled ? "取消已完成；遗留沙盒已停止"
                    : (uncertain.isEmpty() ? "已恢复检查点，可继续" : "服务重启，请核对后继续");
            update(ident, Map.of(
                    "status", newStatus,
                    "stage", stage,
                    "error", ""));
            event(ident, "recovered", Map.of("unconfirmed_operations", uncertainIds));
        }
    }

    // ------------------------------------------------------------------ 工具

    /** Unix 时间戳（秒）。 */
    public static double nowSeconds() {
        return Instant.now().toEpochMilli() / 1000.0;
    }

    /** 只读用途的短标识（供日志/文件名使用）。 */
    public static String shortId() {
        return UUID.randomUUID().toString().replace("-", "").substring(0, 6);
    }

    /** 中文小写辅助（供目录排序等使用）。 */
    static String lower(String value) {
        return value.toLowerCase(Locale.ROOT);
    }
}
