package com.howagentic.chapter10.experiment;

import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import com.howagentic.chapter10.infra.Controller;
import com.howagentic.chapter10.infra.ModelClient;
import com.howagentic.chapter10.infra.Store;
import com.howagentic.chapter10.lab.Lab;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.ApplicationArguments;
import org.springframework.stereotype.Component;

/**
 * 实验 10-4 运行预算（对应 Python {@code 10-4_runtime_budget/run.py}）。
 *
 * <p>让 Agent 制作放映室活动网页，并在推进过程中持续保存阶段性成果。当请求额度
 * 耗尽时，工作台必须停止新增模型调用并保留已有草稿；即便重启服务，已消耗的额度
 * 也不得被清零。默认预算为最多 4 次模型请求、总时限 600 秒。
 * <p>注意：请求次数不等同于工具调用次数，单次模型响应可以同时包含多个工具操作。
 * 截止时间属于「新操作的准入边界」，而非对远端请求的强行中止。
 */
@Component
public class ExperimentBudget implements Experiment {

    /** 活动网页任务说明（与 Python 版 run.py 的 BRIEF 一致）。 */
    static final String BRIEF = """
            为周末放映室制作一个中文活动网页，交付 output/index.html。
            第一步先写出可以打开的首页草稿，包含活动标题和三场放映的卡片；
            随后补充本地报名表单，检查必填项和所选场次，提交后显示确认信息。
            不使用外部资源，报名不发送到远端。检查页面后交付使用说明。
            每一步都把已经完成的部分保存到 output，便于中断以后继续。""";

    private final ModelClient modelClient;
    private final Path resultsDir;

    public ExperimentBudget(ModelClient modelClient,
                            @Value("${howagentic.chapter10.results-dir:./results}") String resultsDir) {
        this.modelClient = modelClient;
        this.resultsDir = Path.of(resultsDir);
    }

    @Override
    public String name() {
        return "budget";
    }

    @Override
    public void run(ApplicationArguments args) {
        int maxCalls = Lab.intOpt(args, "howagentic.chapter10.max-calls", 4);
        int seconds = Lab.intOpt(args, "howagentic.chapter10.seconds", 600);
        int timeout = Lab.intOpt(args, "howagentic.chapter10.timeout", 900);
        if (seconds <= 0) {
            throw new IllegalArgumentException("任务总时限必须大于零");
        }
        ModelClient model = Lab.requireModel(modelClient);
        Lab.RunContext ctx = Lab.newRun(resultsDir, "budget");
        Controller controller = new Controller(ctx.store(), ctx.runtime(), 1, maxCalls);
        controller.configure(model);
        Map<String, Object> budget = new LinkedHashMap<>();
        budget.put("max_calls", maxCalls);
        budget.put("deadline", Store.nowSeconds() + seconds);
        Map<String, Object> task = controller.create("有预算的活动网页", BRIEF, "webpage", null, List.of(), budget);
        String ident = (String) task.get("id");
        try {
            List<Map<String, Object>> timeline = Lab.execute(controller, timeout);
            Map<String, Object> before = ctx.store().budgetState(ident);
            // 重启服务：重新打开任务数据库，核对重启前后的预算额度。
            Store restored = new Store(ctx.store().root());
            restored.recover();
            Controller resumedController = new Controller(restored, ctx.runtime(), 1, maxCalls);
            resumedController.configure(model);
            Map<String, Object> observed = new LinkedHashMap<>();
            observed.put("before_restart", before);
            observed.put("after_restart", restored.budgetState(ident));
            String status = (String) restored.get(ident).get("status");
            if (List.of("failed", "paused").contains(status)) {
                try {
                    resumedController.action(ident, "resume");
                    // 不追加付费调用：证明剩余合法预算允许继续。
                    resumedController.action(ident, "pause");
                    observed.put("resume_decision", "仍有有效预算，可以继续；本次观察未追加调用");
                } catch (IllegalArgumentException error) {
                    observed.put("resume_decision", error.getMessage());
                }
            } else {
                observed.put("resume_decision", "任务已结束或需要核对，保留实际状态");
            }
            Lab.report(ctx.folder(), restored, "停止请求，保留已经完成的工作", observed, timeline, null);
        } finally {
            controller.shutdown();
            ctx.runtime().close();
        }
    }
}
