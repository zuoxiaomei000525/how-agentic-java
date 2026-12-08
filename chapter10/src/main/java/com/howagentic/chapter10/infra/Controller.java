package com.howagentic.chapter10.infra;

import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.ThreadFactory;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.locks.ReentrantLock;

import com.howagentic.chapter10.infra.Budget.BudgetExceeded;
import com.howagentic.chapter10.tasks.TaskKinds;
import com.howagentic.chapter10.tasks.Tasks;

/**
 * 有界调度器与任务生命周期（对应 Python 版 {@code workbench/controller.py}）。
 *
 * <p>职责：
 * <ul>
 *   <li>用线程池（slots 个执行位置）并发运行任务，排队任务不提前创建沙盒；</li>
 *   <li>调度线程每 400ms 巡检：清理过期查看会话、回收已完成 Future、按 FIFO 派发；</li>
 *   <li>任务停止后打包已有成果并释放沙盒；恢复前重新校验原有预算。</li>
 * </ul>
 * 与 Python 版一致：控制器故意与界面无关；查看桌面占用执行位置，暂停/取消/继续/核对
 * 全部走 {@link #action}。
 */
public class Controller {

    private final Store store;
    private final SandboxRuntime runtime;
    private final int slots;
    private final Harness harness;
    private final int maxCalls;

    private volatile ModelClient model;
    private final ReentrantLock lock = new ReentrantLock(true);
    private final Map<String, Future<?>> active = new ConcurrentHashMap<>();
    private final Map<String, Map<String, Object>> endpoints = new ConcurrentHashMap<>();
    /** 查看会话过期时间（Unix 秒），模拟 5 分钟自动关闭。 */
    private final Map<String, Double> inspections = new ConcurrentHashMap<>();

    private final ExecutorService executor;
    private volatile boolean halt = false;
    private Thread scheduleThread;

    public Controller(Store store, SandboxRuntime runtime, int slots, int maxCalls) {
        this.store = store;
        this.runtime = runtime;
        this.slots = slots;
        this.maxCalls = maxCalls;
        this.harness = new Harness(store, runtime, maxCalls);
        AtomicInteger seq = new AtomicInteger();
        ThreadFactory factory = r -> {
            Thread t = new Thread(r, "task-" + seq.incrementAndGet());
            t.setDaemon(true);
            return t;
        };
        this.executor = Executors.newFixedThreadPool(slots, factory);
    }

    public Store store() {
        return store;
    }

    public int slots() {
        return slots;
    }

    public int maxCalls() {
        return maxCalls;
    }

    public ModelClient model() {
        return model;
    }

    /** 当前运行中的任务数（供界面展示）。 */
    public int activeCount() {
        return active.size();
    }

    /** 当前查看中的桌面数（供界面展示）。 */
    public int inspectionCount() {
        return inspections.size();
    }

    /** 任务的端点信息（查看桌面时由 provision 写入）。 */
    public Map<String, Object> endpoint(String ident) {
        return endpoints.getOrDefault(ident, Map.of());
    }

    /** 查看会话过期时间（Unix 秒），未查看返回 null。 */
    public Double inspectionExpiry(String ident) {
        return inspections.get(ident);
    }

    /** 启动：先清理遗留沙盒再恢复状态，随后开始调度。 */
    public void start() {
        // 不要让重启后的控制器继承孤立运行的容器（Python：先 stop 全部任务）。
        for (Map<String, Object> task : store.tasks()) {
            runtime.stop((String) task.get("id"));
        }
        store.recover();
        scheduleThread = new Thread(this::schedule, "scheduler");
        scheduleThread.setDaemon(true);
        scheduleThread.start();
    }

    /** 配置模型连接；有任务执行中时拒绝更换。 */
    public void configure(ModelClient model) {
        lock.lock();
        try {
            if (!active.isEmpty()) {
                throw new IllegalArgumentException("有任务执行中，请先暂停任务再更换模型设置");
            }
            this.model = model;
        } finally {
            lock.unlock();
        }
    }

    /** 创建任务（含幂等、队列上限、预算校验）。 */
    @SuppressWarnings("unchecked")
    public Map<String, Object> create(String title, String prompt, String kind, String requestKey,
                                      List<Map<String, Object>> attachments, Map<String, Object> budget) {
        lock.lock();
        try {
            if (model == null) {
                throw new IllegalArgumentException("先连接模型，再提交任务");
            }
            if (!TaskKinds.KINDS.containsKey(kind)) {
                throw new IllegalArgumentException("不支持的任务类型");
            }
            if (requestKey != null && (requestKey.length() < 8 || requestKey.length() > 100)) {
                throw new IllegalArgumentException("提交标识长度应为 8–100 字符");
            }
            List<Map<String, Object>> normalized = Materials.normalize(attachments == null ? List.of() : attachments);
            Map<String, Object> prior = store.existingRequest(requestKey, title, prompt, model.identity(),
                    kind, normalized, budget);
            if (prior != null) {
                return prior;
            }
            Map<String, Object> normalizedBudget = Budget.normalize(budget, maxCalls);
            if (((Number) normalizedBudget.get("max_calls")).intValue() > maxCalls) {
                throw new IllegalArgumentException("任务预算不能超过工作台的请求上限");
            }
            long queued = store.tasks().stream().filter(t -> "queued".equals(t.get("status"))).count();
            if (queued >= 12) {
                throw new IllegalArgumentException("等待队列已满，请等待或取消部分任务");
            }
            return store.create(title, prompt, model.identity(), kind, requestKey, normalized, normalizedBudget);
        } finally {
            lock.unlock();
        }
    }

    /** 调度主循环：每 400ms 巡检一次。 */
    private void schedule() {
        while (!halt) {
            try {
                Thread.sleep(400);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                return;
            }
            lock.lock();
            try {
                double now = Store.nowSeconds();
                // 关闭过期查看会话。
                Iterator<Map.Entry<String, Double>> it = inspections.entrySet().iterator();
                while (it.hasNext()) {
                    Map.Entry<String, Double> e = it.next();
                    if (now >= e.getValue()) {
                        try {
                            closeDesktop(e.getKey());
                        } catch (Exception ex) {
                            inspections.put(e.getKey(), now + 30);
                            store.event(e.getKey(), "desktop_close_failed", "桌面未能停止，将再次尝试；占用位置仍保留");
                        }
                        it.remove();
                    }
                }
                // 回收已完成的工作线程。
                active.entrySet().removeIf(e -> e.getValue().isDone());
                if (model == null) {
                    continue;
                }
                List<Map<String, Object>> tasks = new ArrayList<>(store.tasks());
                // tasks() 按创建时间倒序；反转后即 FIFO（先提交先执行）。
                for (int i = tasks.size() - 1; i >= 0; i--) {
                    if (active.size() + inspections.size() >= slots) {
                        break;
                    }
                    Map<String, Object> task = tasks.get(i);
                    String ident = (String) task.get("id");
                    if (!"queued".equals(task.get("status")) || active.containsKey(ident)) {
                        continue;
                    }
                    if (!task.get("service").equals(model.identity())) {
                        continue;
                    }
                    try {
                        Budget.checkDeadline((Map<String, Object>) task.get("budget"));
                    } catch (BudgetExceeded error) {
                        store.endPhase(ident, "queue", "expired");
                        store.update(ident, Map.of(
                                "status", "failed",
                                "stage", "任务预算已停止派发",
                                "error", error.getMessage()));
                        store.event(ident, "budget_stopped", error.getMessage());
                        continue;
                    }
                    store.endPhase(ident, "queue");
                    store.update(ident, Map.of("status", "running", "stage", "创建独立工作空间", "error", ""));
                    active.put(ident, executor.submit(() -> run(ident, model)));
                }
            } finally {
                lock.unlock();
            }
        }
    }

    /** 打包当前产物并登记产物清单。 */
    @SuppressWarnings("unchecked")
    public Map<String, Object> snapshot(String ident, Map<String, Object> check) {
        SandboxRuntime.ExportResult exported = runtime.export(ident);
        SandboxRuntime.ExportResult packaged = Tasks.packageDelivery(store.get(ident), exported.data(), exported.files());
        Path folder = store.root().resolve("artifacts");
        Path target = folder.resolve(ident + ".zip");
        try {
            Files.createDirectories(folder);
            Path tmp = target.resolveSibling(target.getFileName() + ".tmp");
            Files.write(tmp, packaged.data());
            Files.move(tmp, target, StandardCopyOption.REPLACE_EXISTING);
        } catch (java.io.IOException e) {
            throw new IllegalStateException("产物打包落盘失败：" + e.getMessage(), e);
        }
        Map<String, Object> artifact = new LinkedHashMap<>();
        artifact.put("files", packaged.files());
        artifact.put("bytes", packaged.data().length);
        artifact.put("saved_at", Store.nowSeconds());
        artifact.put("check", check);
        store.update(ident, Map.of("artifact", artifact));
        return artifact;
    }

    /** 任务主流程：环境准备 → 工具循环 → 交付检查 → 打包 → 释放。 */
    @SuppressWarnings("unchecked")
    public void run(String ident, ModelClient model) {
        try {
            store.measure(ident, "environment", () -> {
                endpoints.put(ident, runtime.provision(ident));
                Tasks.prepare(runtime, store.get(ident));
            });
            store.event(ident, "environment_ready", "独立桌面、文件与浏览器已就绪");
            while ("running".equals(store.get(ident).get("status"))) {
                String result = harness.step(ident, model);
                if ("finished".equals(result)) {
                    Map<String, Object> task = store.get(ident);
                    Budget.checkDeadline((Map<String, Object>) task.get("budget"));
                    store.update(ident, Map.of("stage", "核对并打包交付物"));
                    Map<String, Object>[] checkHolder = new Map[1];
                    store.measure(ident, "delivery",
                            () -> checkHolder[0] = Tasks.checkDelivery(runtime, store.get(ident)));
                    Map<String, Object> check = checkHolder[0];
                    if (!Boolean.TRUE.equals(check.get("passed"))) {
                        Map<String, Object> current = store.get(ident);
                        List<Map<String, Object>> messages = new ArrayList<>(
                                (List<Map<String, Object>>) current.get("messages"));
                        messages.add(MessageCodec.user("交付检查未通过。请先检查现有文件并修复问题，再完成交付。检查结果："
                                + Json.toCompactJson(check)));
                        store.update(ident, Map.of("messages", messages));
                        store.event(ident, "delivery_check_failed", check);
                        throw new IllegalStateException("交付检查未通过；原因已保存，继续任务后模型会收到反馈");
                    }
                    Map<String, Object>[] artifactHolder = new Map[1];
                    store.measure(ident, "archive",
                            () -> artifactHolder[0] = snapshot(ident, check));
                    Map<String, Object> artifact = artifactHolder[0];
                    lock.lock();
                    try {
                        if ("running".equals(store.get(ident).get("status"))) {
                            String stage = "general".equals(store.get(ident).get("kind"))
                                    ? "交付文件已保存，请核对内容与要求"
                                    : "交付物已保存，可预览与下载";
                            store.update(ident, Map.of("status", "completed", "stage", stage));
                            store.event(ident, "completed", Map.of(
                                    "files", artifact.get("files") instanceof List<?> l ? l.size() : 0,
                                    "check", check));
                        }
                    } finally {
                        lock.unlock();
                    }
                    break;
                }
            }
        } catch (Exception error) {
            lock.lock();
            try {
                String status = (String) store.get(ident).get("status");
                if ("running".equals(status)) {
                    boolean uncertain = !store.pending(ident).isEmpty();
                    store.update(ident, Map.of(
                            "status", uncertain ? "needs_review" : "failed",
                            "stage", uncertain ? "操作结果未确认，请先核对" : "执行已停止，可检查后继续",
                            "error", truncate(error.getMessage(), 1600)));
                    store.event(ident, "failed", truncate(error.getMessage(), 1600));
                    if (error instanceof BudgetExceeded) {
                        store.event(ident, "budget_stopped", truncate(error.getMessage(), 1600));
                    }
                }
            } finally {
                lock.unlock();
            }
        } finally {
            String status = (String) store.get(ident).get("status");
            if (!"completed".equals(status)) {
                try {
                    store.measure(ident, "archive", () -> snapshot(ident, null));
                } catch (Exception e) {
                    store.event(ident, "snapshot_unavailable", "当前产物未能打包；原工作卷仍保留");
                }
            }
            try {
                store.measure(ident, "release", () -> runtime.stop(ident));
            } catch (Exception error) {
                store.update(ident, Map.of(
                        "status", "needs_review",
                        "stage", "沙盒停止失败，需要检查",
                        "error", truncate(error.getMessage(), 1000)));
                return;
            }
            endpoints.remove(ident);
            lock.lock();
            try {
                status = (String) store.get(ident).get("status");
                if ("pausing".equals(status)) {
                    store.update(ident, Map.of("status", "paused", "stage", "已暂停；文件和对话检查点已保存"));
                } else if ("cancelling".equals(status)) {
                    store.update(ident, Map.of("status", "cancelled", "stage", "已取消；沙盒进程已停止"));
                }
            } finally {
                lock.unlock();
            }
        }
    }

    /** 用户操作：打开桌面 / 关闭桌面 / 暂停 / 取消 / 继续 / 核对。 */
    @SuppressWarnings("unchecked")
    public Map<String, Object> action(String ident, String action) {
        lock.lock();
        try {
            Map<String, Object> task = store.get(ident);
            String status = (String) task.get("status");
            switch (action) {
                case "open_desktop" -> {
                    if (active.containsKey(ident)) {
                        throw new IllegalArgumentException("任务仍在退出或执行，请直接查看实时桌面");
                    }
                    if (!List.of("completed", "paused", "failed", "needs_review", "cancelled").contains(status)) {
                        throw new IllegalArgumentException("等待任务启动后即可查看");
                    }
                    if (!inspections.containsKey(ident) && active.size() + inspections.size() >= slots) {
                        throw new IllegalArgumentException("执行位置已占满，请先关闭另一台查看中的电脑");
                    }
                    try {
                        endpoints.put(ident, runtime.provision(ident));
                    } catch (Exception e) {
                        runtime.stop(ident);
                        throw e;
                    }
                    inspections.put(ident, Store.nowSeconds() + 300);
                    runtime.activity(ident, "查看工作现场", "当前未调用模型。桌面将在 5 分钟后自动关闭；任务文件继续保留。");
                }
                case "close_desktop" -> {
                    if (!inspections.containsKey(ident)) {
                        throw new IllegalArgumentException("只能关闭查看中的电脑；运行任务请使用暂停");
                    }
                    closeDesktop(ident);
                }
                case "pause" -> {
                    if ("queued".equals(status)) {
                        store.endPhase(ident, "queue", "paused");
                        store.update(ident, Map.of("status", "paused", "stage", "已移出等待队列"));
                    } else if ("running".equals(status)) {
                        store.update(ident, Map.of("status", "pausing", "stage", "当前步骤结束后暂停"));
                    } else {
                        throw new IllegalArgumentException("当前状态不能暂停");
                    }
                }
                case "cancel" -> {
                    if ("completed".equals(status) || "cancelled".equals(status)) {
                        throw new IllegalArgumentException("任务已经结束");
                    }
                    store.endPhase(ident, "queue", "cancelled");
                    if (inspections.containsKey(ident)) {
                        closeDesktop(ident);
                    }
                    boolean inActive = active.containsKey(ident);
                    store.update(ident, Map.of(
                            "status", inActive ? "cancelling" : "cancelled",
                            "stage", inActive ? "正在停止沙盒" : "已取消"));
                    runtime.stop(ident);
                }
                case "resume" -> {
                    if (!List.of("paused", "failed").contains(status)) {
                        throw new IllegalArgumentException("请先检查任务状态；未知操作需要核对");
                    }
                    if (!store.pending(ident).isEmpty()) {
                        throw new IllegalArgumentException("存在尚未确认的操作，请先核对");
                    }
                    if (model == null || !model.identity().equals(task.get("service"))) {
                        throw new IllegalArgumentException("请连接此任务原来的服务地址和模型");
                    }
                    if (active.containsKey(ident)) {
                        throw new IllegalArgumentException("上一次执行尚在退出，请稍候");
                    }
                    try {
                        Budget.checkDeadline((Map<String, Object>) task.get("budget"));
                    } catch (BudgetExceeded error) {
                        throw new IllegalArgumentException(error.getMessage());
                    }
                    Map<String, Object> budgetState = store.budgetState(ident);
                    Map<String, Object> budget = Budget.normalize((Map<String, Object>) task.get("budget"), maxCalls);
                    long limit = Math.min(maxCalls, ((Number) budget.get("max_calls")).intValue());
                    if (((Number) budgetState.get("reserved_calls")).longValue() >= limit) {
                        throw new IllegalArgumentException("本任务已到调用上限；不能通过恢复重置预算");
                    }
                    long queued = store.tasks().stream().filter(t -> "queued".equals(t.get("status"))).count();
                    if (queued >= 12) {
                        throw new IllegalArgumentException("等待队列已满，请稍后继续");
                    }
                    if (inspections.containsKey(ident)) {
                        closeDesktop(ident);
                    }
                    store.update(ident, Map.of("status", "queued", "stage", "从已保存步骤继续", "error", ""));
                    store.beginSpan(ident, "queue");
                }
                case "review" -> {
                    if (!"needs_review".equals(status)) {
                        throw new IllegalArgumentException("当前任务无需此操作");
                    }
                    if (inspections.containsKey(ident)) {
                        closeDesktop(ident);
                    } else {
                        runtime.stop(ident);
                    }
                    for (Map<String, Object> op : store.pending(ident)) {
                        if ("model_request".equals(op.get("name"))) {
                            store.failedModel(ident, (String) op.get("id"));
                        } else {
                            store.finishOperation((String) op.get("id"), Map.of(
                                    "error", "上次操作中断，效果未知。用户已核对并允许继续；必须先检查现有文件，不得假定操作未执行。"));
                        }
                    }
                    store.update(ident, Map.of(
                            "status", "paused",
                            "stage", "已确认未知结果；恢复时先核对现有产物",
                            "error", ""));
                }
                default -> throw new IllegalArgumentException("未知操作");
            }
            store.event(ident, "user_action", action);
            return store.get(ident);
        } finally {
            lock.unlock();
        }
    }

    private void closeDesktop(String ident) {
        runtime.stop(ident);
        inspections.remove(ident);
        endpoints.remove(ident);
    }

    /** 关闭调度：设置停止标志、关闭查看会话、等待工作线程退出。 */
    public void shutdown() {
        halt = true;
        lock.lock();
        try {
            for (String ident : new ArrayList<>(inspections.keySet())) {
                closeDesktop(ident);
            }
            for (Map.Entry<String, Future<?>> e : active.entrySet()) {
                String ident = e.getKey();
                if ("running".equals(store.get(ident).get("status"))) {
                    store.update(ident, Map.of("status", "pausing", "stage", "服务退出，等待当前步骤落盘"));
                }
            }
        } finally {
            lock.unlock();
        }
        executor.shutdown();
        try {
            executor.awaitTermination(120, TimeUnit.SECONDS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    /** 截断错误信息（Python 版限制 1600/1000 字符）。 */
    static String truncate(String message, int max) {
        if (message == null) {
            return "";
        }
        return message.length() > max ? message.substring(0, max) : message;
    }
}
