package com.howagentic.chapter02;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.Map;

import com.howagentic.chapter02.agent.AgentLoop;
import com.howagentic.chapter02.agent.Harness;
import com.howagentic.chapter02.core.AgentConfig;
import com.howagentic.chapter02.experiment.RecoveryExperiment;
import com.howagentic.chapter02.experiment.RouteExperiment;
import com.howagentic.chapter02.experiment.ValidationExperiment;

import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.context.ApplicationContext;
import org.springframework.context.annotation.Bean;

/**
 * 第 2 章 工具与执行 —— 入口。
 *
 * <p>对应 Python 版 chapter02 目录下的主程序与五个实验，通过
 * {@code --howagentic.chapter02.mode=...} 切换运行模式：
 * <pre>
 *   base       基础版旅行助手（默认；--maps/--mcp/--skill/--discovery 可选插件）
 *   route      实验 2-3：通过 MCP 查询真实路线（本版为本地模拟地图服务）
 *   skill      实验 2-4：用 Skill 检查步行行程（对照组）
 *   discovery  实验 2-5：全量与按需加载工具定义（对照组）
 *   validation 实验 2-1：参数检查与版本冲突（无需模型）
 *   recovery   实验 2-2：未知结果与回读恢复（无需模型）
 *   check      只连接地图服务并查一个地点，不调用模型
 * </pre>
 * 环境变量：BOOK_BASE_URL / BOOK_API_KEY / BOOK_MODEL / TAVILY_API_KEY
 * （缺省值见 application.yml）。
 */
@SpringBootApplication
public class Chapter02Application {

    public static void main(String[] args) {
        SpringApplication.run(Chapter02Application.class, args);
    }

    @Bean
    ApplicationRunner runner(Harness harness, AgentLoop loop, AgentConfig config,
                             ApplicationContext context) {
        return new ApplicationRunner() {
            @Override
            public void run(ApplicationArguments args) throws Exception {
                String mode = first(args, "howagentic.chapter02.mode", "base");
                System.out.println(">>> 运行模式：" + mode);
                switch (mode) {
                    case "validation" -> runValidation(config);
                    case "recovery" -> runRecovery(config);
                    case "route", "skill", "discovery" ->
                            new RouteExperiment().run(mode, loop, harness, config);
                    case "check" -> new RouteExperiment().checkMaps();
                    case "base" -> runBase(args, harness, loop, config);
                    default -> throw new IllegalArgumentException("未知模式：" + mode);
                }
                SpringApplication.exit(context, () -> 0);
            }
        };
    }

    /** 基础版旅行助手（对应 run.py）：可选 --maps / --mcp / --skill / --discovery 插件。 */
    private void runBase(ApplicationArguments args, Harness harness, AgentLoop loop, AgentConfig config)
            throws Exception {
        AgentConfig.Plugins plugins = new AgentConfig.Plugins(
                has(args, "howagentic.chapter02.mcp"),
                has(args, "howagentic.chapter02.skill"),
                has(args, "howagentic.chapter02.discovery"),
                has(args, "howagentic.chapter02.maps"));
        AgentConfig runConfig = config.withPlugins(plugins);

        Path output = outputDir(config, "base");
        String answer = harness.runAgent(loop, runConfig, output);
        Files.writeString(output.resolve("answer.md"), answer);
        System.out.println(answer);
        System.out.println("\n请打开 " + output.resolve("itinerary.md") + "，核对实际保存的行程。");
    }

    private void runValidation(AgentConfig config) throws Exception {
        new ValidationExperiment().run(outputDir(config, "validation"));
    }

    private void runRecovery(AgentConfig config) throws Exception {
        new RecoveryExperiment().run(outputDir(config, "recovery"));
    }

    /** 每种模式独立的输出子目录：runs/&lt;模式&gt;-&lt;时间戳&gt;/。 */
    private Path outputDir(AgentConfig config, String mode) {
        Path root = Path.of(config.outputDir());
        Path out = root.resolve(mode + "-"
                + LocalDateTime.now().format(DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss-SSS")));
        try {
            Files.createDirectories(out);
        } catch (Exception e) {
            throw new IllegalStateException("无法创建输出目录：" + out, e);
        }
        return out;
    }

    private static String first(ApplicationArguments args, String option, String defaultValue) {
        var values = args.getOptionValues(option);
        return (values == null || values.isEmpty()) ? defaultValue : values.get(0);
    }

    private static boolean has(ApplicationArguments args, String option) {
        var values = args.getOptionValues(option);
        return values != null && !values.isEmpty();
    }
}
