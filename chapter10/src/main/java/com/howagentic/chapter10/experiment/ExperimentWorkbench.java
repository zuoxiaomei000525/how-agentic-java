package com.howagentic.chapter10.experiment;

import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.Map;

import com.howagentic.chapter10.infra.ModelClient;
import com.howagentic.chapter10.lab.Lab;
import com.howagentic.chapter10.workbench.WorkbenchServer;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.ApplicationArguments;
import org.springframework.stereotype.Component;

/**
 * 工作台模式（对应 Python 版 {@code workbench/run.py serve}）。
 *
 * <p>启动本机智能体工作台：任务队列 + 模拟沙盒 + 浏览器界面。
 * 该模式为长驻进程，通过 Ctrl+C 退出；退出前自动关闭控制器、沙盒与端口。
 */
@Component
public class ExperimentWorkbench implements Experiment {

    private final ModelClient modelClient;
    private final Path dataDir;
    private final int port;
    private final int previewPort;
    private final int slots;
    private final int maxCalls;

    public ExperimentWorkbench(ModelClient modelClient,
                               @Value("${howagentic.chapter10.workbench-data:./.runtime}") String dataDir,
                               @Value("${howagentic.chapter10.workbench-port:18780}") int port,
                               @Value("${howagentic.chapter10.preview-port:18781}") int previewPort,
                               @Value("${howagentic.chapter10.slots:2}") int slots,
                               @Value("${howagentic.chapter10.max-calls:12}") int maxCalls) {
        this.modelClient = modelClient;
        this.dataDir = Path.of(dataDir);
        this.port = port;
        this.previewPort = previewPort;
        this.slots = slots;
        this.maxCalls = maxCalls;
    }

    @Override
    public String name() {
        return "workbench";
    }

    @Override
    public void run(ApplicationArguments args) throws Exception {
        Path data = Path.of(Lab.opt(args, "howagentic.chapter10.data", dataDir.toString()));
        int p = Lab.intOpt(args, "howagentic.chapter10.port", port);
        int pp = Lab.intOpt(args, "howagentic.chapter10.preview-port", previewPort);
        int s = Lab.intOpt(args, "howagentic.chapter10.slots", slots);
        int mc = Lab.intOpt(args, "howagentic.chapter10.max-calls", maxCalls);
        if (s < 1 || s > 4) {
            throw new IllegalArgumentException("slots 需要在 1–4 之间");
        }
        if (mc < 1 || mc > 200) {
            throw new IllegalArgumentException("max-calls 需要在 1–200 之间");
        }
        WorkbenchServer server = new WorkbenchServer(data, p, pp, s, mc);
        server.start(modelClient);
        Runtime.getRuntime().addShutdownHook(new Thread(server::stop, "workbench-shutdown"));
        System.out.println("工作台已启动；按 Ctrl+C 退出（退出前自动保存状态库与产物）");
        server.await();
    }
}
