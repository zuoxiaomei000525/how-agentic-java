package com.howagentic.chapter10.experiment;

import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import com.howagentic.chapter10.infra.Controller;
import com.howagentic.chapter10.infra.ModelClient;
import com.howagentic.chapter10.lab.Lab;
import com.howagentic.chapter10.tasks.Settlement;
import com.howagentic.chapter10.tasks.TaskKinds;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.ApplicationArguments;
import org.springframework.stereotype.Component;

/**
 * 实验 10-3 任务调度（对应 Python {@code 10-3_task_scheduling/run.py}）。
 *
 * <p>三项真实任务（工作日收入、预约程序修复、周末收入）共享同一模型服务与
 * 有界执行位置。核心问题：增加并发执行位置（slots）究竟压缩了哪一段等待时间。
 * 默认两个执行位置；可用 {@code --howagentic.chapter10.slots=1} 改为单并发，
 * 再用 {@code --howagentic.chapter10.compare=<结果A>,<结果B>} 做同条件对照
 * （该命令不调用模型，先校验两次运行的输入、服务、预算与时间目标一致）。
 */
@Component
public class ExperimentScheduling implements Experiment {

    private final ModelClient modelClient;
    private final Path resultsDir;

    public ExperimentScheduling(ModelClient modelClient,
                                @Value("${howagentic.chapter10.results-dir:./results}") String resultsDir) {
        this.modelClient = modelClient;
        this.resultsDir = Path.of(resultsDir);
    }

    @Override
    public String name() {
        return "scheduling";
    }

    @Override
    public void run(ApplicationArguments args) {
        int slots = Lab.intOpt(args, "howagentic.chapter10.slots", 2);
        int targetSeconds = Lab.intOpt(args, "howagentic.chapter10.target-seconds", 600);
        int maxCalls = Lab.intOpt(args, "howagentic.chapter10.max-calls", 12);
        int timeout = Lab.intOpt(args, "howagentic.chapter10.timeout", 900);
        if (slots < 1 || slots > 3) {
            throw new IllegalArgumentException("--slots 只接受 1/2/3");
        }
        if (targetSeconds <= 0) {
            throw new IllegalArgumentException("交付目标必须大于零");
        }
        List<String> compare = Lab.listOpt(args, "howagentic.chapter10.compare");
        if (!compare.isEmpty()) {
            if (compare.size() != 2) {
                throw new IllegalArgumentException("--compare 需要两个 result.json 路径");
            }
            Lab.compareRuns(compare.stream().map(Path::of).toList(), resultsDir.resolve("comparison"));
            return;
        }
        ModelClient model = Lab.requireModel(modelClient);
        Lab.RunContext ctx = Lab.newRun(resultsDir, "scheduling");
        Controller controller = new Controller(ctx.store(), ctx.runtime(), slots, maxCalls);
        controller.configure(model);
        // 每次运行使用相同负载与提交顺序，仅并发设置不同。
        controller.create("工作日收入", Settlement.BRIEF, "settlement", null,
                List.of(Settlement.material("weekday")), null);
        controller.create("修复预约余量", TaskKinds.REPAIR_BRIEF, "code_repair", null, List.of(), null);
        controller.create("周末收入", Settlement.BRIEF, "settlement", null,
                List.of(Settlement.material("weekend")), null);
        try {
            List<Map<String, Object>> timeline = Lab.execute(controller, timeout);
            Map<String, Object> observations = new LinkedHashMap<>();
            observations.put("slots", slots);
            observations.put("max_calls_per_task", maxCalls);
            observations.put("workload",
                    List.of("weekday-settlement", "booking-repair", "weekend-settlement"));
            Lab.report(ctx.folder(), ctx.store(), "真实任务的排队与交付",
                    observations, timeline, targetSeconds);
        } finally {
            controller.shutdown();
            ctx.runtime().close();
        }
    }
}
