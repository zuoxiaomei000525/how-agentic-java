package com.howagentic.chapter10.experiment;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import com.howagentic.chapter10.infra.Controller;
import com.howagentic.chapter10.infra.ModelClient;
import com.howagentic.chapter10.infra.SandboxRuntime;
import com.howagentic.chapter10.lab.Lab;
import com.howagentic.chapter10.tasks.Settlement;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.ApplicationArguments;
import org.springframework.stereotype.Component;

/**
 * 实验 10-1 独立工作空间（对应 Python {@code 10-1_execution_environment/run.py}）。
 *
 * <p>为工作日与周末两批放映室订单分别生成收入汇总。两份材料同名
 * {@code orders.csv}、同样要求交付 {@code summary.csv} + 计算脚本 + 说明，
 * 但场次、订单状态与金额各不相同。隔离边界由程序独立检验：先向周末任务
 * 工作空间写入独有标记，再尝试从工作日空间读取；同时核查挂载卷与网络配置。
 * 全部边界检查在调用模型之前完成。
 */
@Component
public class ExperimentIsolation implements Experiment {

    private final ModelClient modelClient;
    private final Path resultsDir;

    public ExperimentIsolation(ModelClient modelClient,
                               @Value("${howagentic.chapter10.results-dir:./results}") String resultsDir) {
        this.modelClient = modelClient;
        this.resultsDir = Path.of(resultsDir);
    }

    @Override
    public String name() {
        return "isolation";
    }

    @Override
    public void run(ApplicationArguments args) {
        int maxCalls = Lab.intOpt(args, "howagentic.chapter10.max-calls", 12);
        int timeout = Lab.intOpt(args, "howagentic.chapter10.timeout", 900);
        ModelClient model = Lab.requireModel(modelClient);

        Lab.RunContext ctx = Lab.newRun(resultsDir, "isolation");
        Controller controller = new Controller(ctx.store(), ctx.runtime(), 2, maxCalls);
        controller.configure(model);
        Map<String, Object> weekday = controller.create("工作日收入", Settlement.BRIEF,
                "settlement", null, List.of(Settlement.material("weekday")), null);
        Map<String, Object> weekend = controller.create("周末收入", Settlement.BRIEF,
                "settlement", null, List.of(Settlement.material("weekend")), null);
        String a = (String) weekday.get("id");
        String b = (String) weekend.get("id");
        Map<String, Object> observations = new LinkedHashMap<>();
        try {
            // 先为两项任务准备好工作空间，再执行边界检查；挂载不由模型选择。
            ctx.runtime().provision(a);
            ctx.runtime().provision(b);
            ctx.runtime().file(b, "write", "input/b-only.txt", "仅属于周末任务的边界检查材料");
            Map<String, Object> cross = ctx.runtime().shell(a, "cat input/b-only.txt");
            List<String> mountA = mountNames(ctx.runtime(), a);
            List<String> mountB = mountNames(ctx.runtime(), b);
            observations.put("independent_workspace_volumes", !mountA.equals(mountB));
            observations.put("other_task_marker_readable",
                    cross.get("exit_code") instanceof Number n && n.intValue() == 0);
            observations.put("network_modes", List.of(
                    networkMode(ctx.runtime(), a), networkMode(ctx.runtime(), b)));
            if (!Boolean.TRUE.equals(observations.get("independent_workspace_volumes"))
                    || Boolean.TRUE.equals(observations.get("other_task_marker_readable"))) {
                throw new IllegalStateException("工作空间边界检查失败，尚未调用模型");
            }
            List<Map<String, Object>> timeline = Lab.execute(controller, timeout);
            Lab.report(ctx.folder(), ctx.store(), "两份材料怎样各自完成交付", observations, timeline, null);
        } finally {
            controller.shutdown();
            ctx.runtime().stop(a);
            ctx.runtime().stop(b);
            ctx.runtime().close();
        }
    }

    /** 任务挂载的 /workspace 卷名（模拟 Docker inspect 输出）。 */
    @SuppressWarnings("unchecked")
    private static List<String> mountNames(SandboxRuntime runtime, String ident) {
        List<String> names = new ArrayList<>();
        Map<String, Object> inspect = runtime.inspect(ident);
        List<Map<String, Object>> mounts = (List<Map<String, Object>>) inspect.get("Mounts");
        for (Map<String, Object> mount : mounts) {
            if ("/workspace".equals(mount.get("Destination"))) {
                names.add(String.valueOf(mount.get("Name")));
            }
        }
        return names;
    }

    @SuppressWarnings("unchecked")
    private static String networkMode(SandboxRuntime runtime, String ident) {
        Map<String, Object> inspect = runtime.inspect(ident);
        Map<String, Object> hostConfig = (Map<String, Object>) inspect.get("HostConfig");
        return String.valueOf(hostConfig.get("NetworkMode"));
    }
}
