package com.howagentic.chapter10.experiment;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;

import com.howagentic.chapter10.infra.Controller;
import com.howagentic.chapter10.infra.Json;
import com.howagentic.chapter10.infra.ModelClient;
import com.howagentic.chapter10.infra.SandboxRuntime;
import com.howagentic.chapter10.infra.Store;
import com.howagentic.chapter10.lab.Lab;
import com.howagentic.chapter10.tasks.Settlement;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.ApplicationArguments;
import org.springframework.stereotype.Component;

/**
 * 实验 10-2 中断与恢复（对应 Python {@code 10-2_durable_execution/run.py}）。
 *
 * <p>Agent 正在编写汇总脚本，刚写出第一份非空文件（工具结果已落盘或尚未落盘）的
 * 瞬间，实验主动终止工作线程——模拟执行进程意外退出。随后程序重新打开同一状态库
 * 与任务工作卷，沿工作台恢复逻辑接续执行：
 * <ul>
 *   <li>{@code after-result}（默认）：结果已落盘，恢复后任务进入「已暂停」，
 *       继续请求直接复用已落盘的工具结果（观察到 result_reused 事件）；</li>
 *   <li>{@code before-result}：文件已变化但结果未落盘，任务进入「结果待核对」，
 *       直接继续请求必须被拒绝。</li>
 * </ul>
 * Java 版用 {@link CrashStore} 在指定边界抛出 {@link CrashSignal}（Error，不被
 * Controller 的异常处理捕获）来模拟 Python 的 {@code os._exit(73)}。
 */
@Component
public class ExperimentRecovery implements Experiment {

    /** 崩溃信号：模拟 os._exit(73)，跳过 controller 的异常转状态逻辑。 */
    static class CrashSignal extends Error {
        CrashSignal() {
            super("experiment worker crash at boundary");
        }
    }

    /**
     * 崩溃状态库：在「第一个产生非空交付文件的写文件/命令操作完成」时保存证据并终止。
     */
    static class CrashStore extends Store {
        private final String boundary;
        private SandboxRuntime runtime;

        CrashStore(Path root, String boundary) {
            super(root);
            this.boundary = boundary;
        }

        @Override
        public void finishOperation(String opId, Object result) {
            Map<String, Object> operation = operation(opId);
            String name = String.valueOf(operation.get("name"));
            if (!Set.of("write_file", "run_command").contains(name)) {
                super.finishOperation(opId, result);
                return;
            }
            String task = (String) operation.get("task");
            SandboxRuntime.ExportResult exported = runtime.export(task);
            boolean anyNonEmpty = exported.files().stream()
                    .anyMatch(f -> ((Number) f.get("size")).longValue() > 0);
            if (!anyNonEmpty) {
                super.finishOperation(opId, result);
                return;
            }
            if ("after-result".equals(boundary)) {
                super.finishOperation(opId, result);
            }
            // 保存证据（工具消息尚未补回对话）。
            try {
                Files.createDirectories(root());
                Files.write(root().getParent().resolve("interrupted.zip"), exported.data());
                Map<String, Object> evidence = new LinkedHashMap<>();
                evidence.put("operation_id", opId);
                evidence.put("tool", name);
                evidence.put("result_saved", "after-result".equals(boundary));
                evidence.put("files", exported.files());
                evidence.put("calls_before_restart", get(task).get("calls"));
                Json.write(root().getParent().resolve("interruption.json"), evidence);
            } catch (java.io.IOException e) {
                throw new IllegalStateException("保存中断证据失败：" + e.getMessage(), e);
            }
            throw new CrashSignal();
        }
    }

    private final ModelClient modelClient;
    private final Path resultsDir;

    public ExperimentRecovery(ModelClient modelClient,
                              @Value("${howagentic.chapter10.results-dir:./results}") String resultsDir) {
        this.modelClient = modelClient;
        this.resultsDir = Path.of(resultsDir);
    }

    @Override
    public String name() {
        return "recovery";
    }

    @Override
    public void run(ApplicationArguments args) throws Exception {
        int maxCalls = Lab.intOpt(args, "howagentic.chapter10.max-calls", 12);
        int timeout = Lab.intOpt(args, "howagentic.chapter10.timeout", 900);
        String boundary = Lab.opt(args, "howagentic.chapter10.boundary", "after-result");
        if (!Set.of("after-result", "before-result").contains(boundary)) {
            throw new IllegalArgumentException("--boundary 只接受 after-result / before-result");
        }
        ModelClient model = Lab.requireModel(modelClient);

        Lab.RunContext ctx = Lab.newRun(resultsDir, "recovery");
        Store store = ctx.store();
        SandboxRuntime runtime = ctx.runtime();
        Controller controller = new Controller(store, runtime, 1, maxCalls);
        controller.configure(model);
        Map<String, Object> task = controller.create("中断后继续收入汇总", Settlement.BRIEF,
                "settlement", null, List.of(Settlement.material()), null);
        String ident = (String) task.get("id");
        controller.shutdown();

        // 启动「子进程」工作线程（模拟 python run.py --worker ...）。
        CrashStore crashStore = new CrashStore(store.root(), boundary);
        crashStore.runtime = runtime;
        AtomicInteger returnCode = new AtomicInteger(-1);
        Thread worker = new Thread(() -> {
            try {
                Map<String, Object> t = crashStore.get(ident);
                int budget = ((Number) ((Map<?, ?>) t.get("budget")).get("max_calls")).intValue();
                Controller workerController = new Controller(crashStore, runtime, 1, budget);
                crashStore.endPhase(ident, "queue");
                crashStore.update(ident, Map.of("status", "running"));
                workerController.run(ident, model);
            } catch (CrashSignal signal) {
                returnCode.set(73);
            } catch (Throwable other) {
                returnCode.set(-2);
            }
        }, "recovery-worker");
        worker.start();
        worker.join(timeout * 1000L);
        if (worker.isAlive()) {
            worker.interrupt();
            worker.join(3000);
        }
        runtime.stop(ident);

        Controller resumedController = null;
        List<Map<String, Object>> timeline = new ArrayList<>();
        try {
            // 重新打开同一状态库，沿工作台恢复逻辑接续。
            Store restored = new Store(store.root());
            restored.recover();
            Map<String, Object> observed = new LinkedHashMap<>();
            observed.put("worker_exit", returnCode.get());
            observed.put("recovered_status", restored.get(ident).get("status"));
            Path evidencePath = ctx.folder().resolve("interruption.json");
            if (Files.isRegularFile(evidencePath)) {
                Map<String, Object> evidence = Json.readMap(evidencePath);
                observed.putAll(evidence);
                observed.put("calls_after_restart", restored.get(ident).get("calls"));
                // 把中断草稿放进同一文件面板（不确认操作、不再次运行模型/验收）。
                Path artifacts = restored.root().resolve("artifacts");
                Files.createDirectories(artifacts);
                byte[] data = Files.readAllBytes(ctx.folder().resolve("interrupted.zip"));
                Files.write(artifacts.resolve(ident + ".zip"), data);
                Map<String, Object> artifact = new LinkedHashMap<>();
                artifact.put("files", evidence.get("files"));
                artifact.put("bytes", data.length);
                artifact.put("saved_at", Store.nowSeconds());
                artifact.put("check", null);
                restored.update(ident, Map.of("artifact", artifact));
            }
            resumedController = new Controller(restored, runtime, 1, maxCalls);
            resumedController.configure(model);
            if (returnCode.get() == 73 && "after-result".equals(boundary)) {
                // 直接复用已落盘的工具结果继续。
                resumedController.action(ident, "resume");
                timeline = Lab.execute(resumedController, timeout);
                observed.put("saved_result_reused", restored.events(ident).stream().anyMatch(e ->
                        "result_reused".equals(e.get("kind"))
                                && e.get("body") instanceof Map<?, ?> body
                                && observed.get("operation_id") != null
                                && observed.get("operation_id").equals(body.get("operation_id"))));
            } else if (returnCode.get() == 73) {
                // before-result：存在未知副作用，自动继续必须被拒绝。
                boolean resumed = false;
                try {
                    resumedController.action(ident, "resume");
                    resumed = true;
                } catch (IllegalArgumentException error) {
                    observed.put("automatic_resume_blocked", true);
                }
                if (resumed) {
                    throw new AssertionError("未确认操作不应自动继续");
                }
            } else {
                observed.put("interruption_triggered", false);
            }
            Lab.report(ctx.folder(), restored, "保留真实成果，从检查点继续", observed, timeline, null);
            System.out.println("中断时的实际成果：" + ctx.folder().resolve("interrupted.zip"));
        } finally {
            if (worker.isAlive()) {
                worker.interrupt();
            }
            if (resumedController != null) {
                resumedController.shutdown();
            }
            runtime.stop(ident);
            runtime.close();
        }
    }
}
